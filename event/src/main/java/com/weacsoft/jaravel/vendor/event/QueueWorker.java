package com.weacsoft.jaravel.vendor.event;

import com.weacsoft.jaravel.vendor.core.lookup.BeanLookup;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import com.weacsoft.jaravel.vendor.core.queue.QueuedJob;
import com.weacsoft.jaravel.vendor.json.Json;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 多连接队列工作线程，对齐 Laravel {@code php artisan queue:work}。
 * <p>
 * 由 queue-database 的 {@code DatabaseQueueWorker} 泛化迁移而来：不再绑定单一
 * {@link QueueDriver}，而是每轮轮询时经 {@link QueueConnectionManager} 按队列名
 * 解析目标 connection 的驱动——队列名 → connection 映射（如 {@code "log" -> "database"}）
 * 决定任务从哪个连接弹出，未命中映射的队列回落默认 connection。
 *
 * <h3>任务执行</h3>
 * 任务负载（payload）为 JSON 格式，包含：
 * <ul>
 *   <li>{@code listenerClass}：监听器类名（宿主 bean 名或全限定类名）</li>
 *   <li>{@code eventData}：事件数据（JSON 对象）</li>
 *   <li>{@code eventClass}：事件类名（用于反序列化）</li>
 * </ul>
 * 工作线程通过 {@link BeanLookup} SPI 获取监听器 bean，
 * 将事件数据反序列化后调用监听器的 {@code handle} 方法。
 *
 * <h3>多实例消费</h3>
 * 多个应用实例可同时运行 worker，数据库驱动经行锁竞争任务，
 * 同一任务只会被一个实例获取并执行。
 *
 * <h3>重试机制</h3>
 * 任务执行失败时，若尝试次数未超过最大重试次数，则释放任务并设置重试延迟；
 * 超过最大重试次数则删除任务（或移入失败任务表）。
 */
public class QueueWorker {

    private static final Logger logger = LoggerFactory.getLogger(QueueWorker.class);

    /** 多连接管理器：队列名 → connection → 驱动 */
    private final QueueConnectionManager manager;

    /** Bean 查找 SPI，用于获取监听器 bean */
    private final BeanLookup beanLookup;

    /** 要消费的队列名列表 */
    private final List<String> queues;

    /** 最大重试次数 */
    private final int maxAttempts;

    /** 重试延迟毫秒 */
    private final long retryDelayMs;

    /** 轮询间隔毫秒 */
    private final long pollIntervalMs;

    /** 任务执行线程池 */
    private final ExecutorService executor;

    /**
     * 在飞任务许可（背压）。
     * <p>
     * 必须先 {@code acquire()} 再 {@code pop()}：保证「已 reserve 但尚未执行」的任务数量有上界。
     * 否则轮询线程会把大量任务提前 reserve（进程重启后它们在 visibility timeout 内无人可消费），
     * 且内存随 pop 线性增长。
     */
    private final Semaphore inFlight;

    /** 每队列工作线程数（构造参数 {@code workerThreads}），start 时按此数量启动轮询线程 */
    private final int workerThreads;

    /** 工作线程（队列名 → 该队列的轮询线程列表，每队列 {@code workerThreads} 个） */
    private final Map<String, List<Thread>> workerThreadsByQueue = new ConcurrentHashMap<>();

    /** 是否正在运行 */
    private volatile boolean running = false;

    /**
     * 构造多连接队列工作线程。
     *
     * @param manager        队列连接管理器（按队列名解析目标 connection 的驱动）
     * @param beanLookup     Bean 查找 SPI（Spring 宿主传 {@code ContextBeanProvider}，非 Spring 宿主传 Map 版适配器或 {@code null}）
     * @param queues         要消费的队列名列表
     * @param maxAttempts    最大重试次数
     * @param retryDelayMs   重试延迟毫秒
     * @param pollIntervalMs 轮询间隔毫秒
     * @param workerThreads  每队列工作线程数
     */
    public QueueWorker(QueueConnectionManager manager, BeanLookup beanLookup,
                       List<String> queues, int maxAttempts, long retryDelayMs,
                       long pollIntervalMs, int workerThreads) {
        this.manager = manager;
        this.beanLookup = beanLookup;
        this.queues = queues;
        this.maxAttempts = maxAttempts;
        this.retryDelayMs = retryDelayMs;
        this.pollIntervalMs = pollIntervalMs;
        this.workerThreads = Math.max(1, workerThreads);
        int capacity = Math.max(1, queues.size() * this.workerThreads);
        // 背压：有界队列 + 许可（inFlight）双重约束，避免无界 pop 导致任务提前 reserve、
        // 内存随提交线性增长。
        this.executor = new ThreadPoolExecutor(
                capacity, capacity, 0L, TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(capacity),
                r -> {
                    Thread t = new Thread(r, "jaravel-queue-worker-" + System.nanoTime());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
        // 允许在飞任务数 = 2 × 槽位（1 个在执行 + 1 个排队），既不打塌吞吐也保证有上界
        this.inFlight = new Semaphore(capacity * 2);
    }

    /**
     * 启动工作线程。
     * <p>
     * 每个队列启动 {@code workerThreads} 个轮询线程（与配置语义一致）：多个轮询线程
     * 并发 pop，配合共享的 {@link #inFlight} 背压许可与执行线程池，提升单队列吞吐。
     */
    public void start() {
        if (running) {
            return;
        }
        running = true;
        for (String queue : queues) {
            List<Thread> threads = new java.util.ArrayList<>(workerThreads);
            for (int i = 0; i < workerThreads; i++) {
                Thread worker = new Thread(() -> workLoop(queue), "jaravel-queue-" + queue + "-" + i);
                worker.setDaemon(true);
                worker.start();
                threads.add(worker);
            }
            workerThreadsByQueue.put(queue, threads);
        }
        logger.info("[queue-worker] 启动工作线程: queues={}, 每队列线程数={}", queues, workerThreads);
    }

    /**
     * 工作循环：持续轮询指定队列（每轮按队列名解析目标连接的驱动）。
     */
    private void workLoop(String queueName) {
        logger.info("[queue-worker] 队列 '{}' 工作线程启动", queueName);
        while (running) {
            try {
                // 每轮解析目标连接的驱动：队列名 → connection → 驱动。
                // 解析不到（该队列未映射且无默认连接）时等待连接注册后再消费。
                QueueDriver driver = manager.driverForQueue(queueName);
                if (driver == null) {
                    Thread.sleep(pollIntervalMs);
                    continue;
                }
                // 背压：先取得许可再 pop —— 保证「已 reserve 但尚未执行」的任务数有上界。
                inFlight.acquire();
                QueuedJob job;
                try {
                    job = driver.pop(queueName);
                } catch (Exception popError) {
                    inFlight.release();
                    throw popError;
                }
                if (job == null) {
                    // 无任务，等待
                    inFlight.release();
                    Thread.sleep(pollIntervalMs);
                    continue;
                }
                // 提交到线程池执行（执行完毕释放许可）
                QueuedJob acquired = job;
                executor.submit(() -> {
                    try {
                        executeJob(acquired, driver);
                    } finally {
                        inFlight.release();
                    }
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                logger.error("[queue-worker] 队列 '{}' 轮询异常: {}", queueName, e.getMessage(), e);
                try {
                    Thread.sleep(pollIntervalMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        logger.info("[queue-worker] 队列 '{}' 工作线程停止", queueName);
    }

    /**
     * 执行单个任务。
     *
     * @param driver 本轮解析到的目标连接驱动（与 pop 时一致，保证 delete/release/fail 作用于同一后端）
     */
    private void executeJob(QueuedJob job, QueueDriver driver) {
        try {
            logger.info("[queue-worker] 执行任务: {}", job);

            // 解析负载
            Map<String, Object> payload = Json.parseToMap(job.getPayload());
            String listenerBeanName = (String) payload.get("listenerBeanName");
            String listenerClassName = (String) payload.get("listenerClass");

            // 获取监听器 bean（经 BeanLookup SPI；bean 名优先，类名回退）
            Object listener = null;
            if (beanLookup != null) {
                if (listenerBeanName != null && beanLookup.contains(listenerBeanName)) {
                    listener = beanLookup.bean(listenerBeanName);
                } else if (listenerClassName != null) {
                    try {
                        Class<?> clazz = Class.forName(listenerClassName);
                        listener = beanLookup.bean(clazz);
                    } catch (ClassNotFoundException e) {
                        logger.error("[queue-worker] 监听器类不存在: {}", listenerClassName);
                    }
                }
            }

            if (listener == null) {
                logger.error("[queue-worker] 找不到监听器: beanName={}, class={}", listenerBeanName, listenerClassName);
                // 监听器缺失为永久性错误，直接归档到失败队列（不重试）
                driver.fail(job.getId(), job.getQueue(), job.getPayload(), job.getAttempts(),
                        "找不到监听器: beanName=" + listenerBeanName + ", class=" + listenerClassName);
                return;
            }

            // 获取事件数据
            Object eventData = payload.get("eventData");
            String eventClassName = (String) payload.get("eventClass");

            // 反序列化事件
            Object event = null;
            if (eventData != null && eventClassName != null) {
                try {
                    Class<?> eventClass = Class.forName(eventClassName);
                    event = Json.convert(eventData, eventClass);
                } catch (ClassNotFoundException e) {
                    logger.warn("[queue-worker] 事件类不存在，使用原始数据: {}", eventClassName);
                    event = eventData;
                }
            }

            // 调用监听器的 handle 方法
            invokeListener(listener, event);

            // 执行成功，删除任务
            driver.delete(job.getId());
            logger.info("[queue-worker] 任务执行成功: {}", job);

        } catch (Exception e) {
            logger.error("[queue-worker] 任务执行失败: {} - {}", job, e.getMessage(), e);
            // 重试或归档到失败队列。release/fail 自身可能抛异常，必须再包一层 try/catch，
            // 否则会逃出本 catch 且无人消费该异常 → 任务状态不变、日志缺失。
            try {
                if (job.getAttempts() < maxAttempts) {
                    driver.release(job.getId(), retryDelayMs);
                    logger.info("[queue-worker] 任务重试: {}, attempts={}/{}", job, job.getAttempts(), maxAttempts);
                } else {
                    // 超过最大重试次数，归档到失败队列（对齐 Laravel failed_jobs）
                    driver.fail(job.getId(), job.getQueue(), job.getPayload(), job.getAttempts(), e.toString());
                    logger.warn("[queue-worker] 任务超过最大重试次数，已归档到失败队列: {}, attempts={}", job, job.getAttempts());
                }
            } catch (Exception stateError) {
                logger.error("[queue-worker] 任务状态更新失败（release/fail 抛异常）: {} - {}",
                        job, stateError.getMessage(), stateError);
            }
        }
    }

    /** 反射调用监听器的 handle 方法 */
    private void invokeListener(Object listener, Object event) throws Exception {
        try {
            // 尝试调用 handle(Object) 方法
            var method = listener.getClass().getMethod("handle", Object.class);
            method.invoke(listener, event);
        } catch (NoSuchMethodException e) {
            // 尝试调用 handle(eventType) 方法
            if (event != null) {
                var method = listener.getClass().getMethod("handle", event.getClass());
                method.invoke(listener, event);
            } else {
                throw new RuntimeException("监听器没有 handle 方法: " + listener.getClass().getName());
            }
        }
    }

    /**
     * 停止工作线程。
     */
    @PreDestroy
    public void stop() {
        logger.info("[queue-worker] 正在停止...");
        running = false;
        // 中断工作线程
        for (List<Thread> threads : workerThreadsByQueue.values()) {
            for (Thread t : threads) {
                t.interrupt();
            }
        }
        // 关闭线程池
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        logger.info("[queue-worker] 已停止");
    }
}
