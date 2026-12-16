package com.weacsoft.jaravel.vendor.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 事件调度器默认实现，对齐 Laravel {@code Illuminate\Events\Dispatcher}。
 * <p>
 * 使用 {@link ConcurrentHashMap} + {@link CopyOnWriteArrayList} 维护事件与监听器的映射，
 * 保证多线程并发注册与分发时的线程安全。分发时采用 per-listener 队列决策：
 * 实现 {@link ShouldQueue} 接口的监听器是唯一的队列门槛——未实现该接口的监听器
 * （即使标注 {@link QueueName}）一律同步执行，不入队；
 * 实现接口的监听器投递到接口指定的队列（接口为主），接口未显式指定队列名时
 * 由 {@link QueueName} 注解补位（注解为辅）；
 * 未实现接口的监听器在全局 {@link #queueEnabled} 开启时投递到默认队列。
 * 队列化语义对齐 Laravel 的「队列化事件」。
 * <p>
 * <b>多队列能力</b>：每个命名队列（由 {@link ShouldQueue#queue()} 返回或 {@link QueueName} 补位）
 * 拥有独立的线程池，不同队列的监听器互不阻塞。队列大小、重试次数等通过 {@link EventConfig} 配置。
 * <p>
 * <b>重试机制</b>：监听器执行抛出异常时，按 {@code retry.max-attempts} 配置自动重试，
 * 重试间隔由 {@code retry.delay-ms} 配置。队列化监听器的重试以「延迟重投」方式回到调度器，
 * 不占用队列工作线程等待；同步分发路径在当前线程上等待重试间隔。
 * <p>
 * 单个监听器最终失败（重试耗尽）后仅记录日志，不会中断其它监听器的执行。
 */
public class EventDispatcher implements Dispatcher {

    private static final Logger logger = LoggerFactory.getLogger(EventDispatcher.class);

    /** 事件类型 -&gt; 监听器列表，使用并发安全容器 */
    private final ConcurrentHashMap<Class<? extends Event>, CopyOnWriteArrayList<Listener<? extends Event>>> listeners =
            new ConcurrentHashMap<>();

    /** 是否启用异步队列分发，默认关闭（同步分发） */
    private volatile boolean queueEnabled = false;

    /** 队列管理器，管理命名队列的线程池与重试配置 */
    private final QueueManager queueManager;

    /** 持久化队列分发器（可选，存在时优先使用数据库队列等持久化后端） */
    private QueueDispatcher queueDispatcher;

    /**
     * 持久分发器入队失败时是否 fail-fast（向上抛出），默认 {@code true}。
     * <p>
     * 默认 fail-fast：持久队列已配置且「可用」却入队失败，属于配置错误
     * （连接解析不到、后端写入失败等），静默降级内存队列会让任务悄悄改走进程内
     * 队列、重启即丢。显式置 {@code false} 可恢复「降级内存队列」的旧行为。
     */
    private volatile boolean failFastOnEnqueueError = true;

    /**
     * 无参构造器，内部创建默认 {@link QueueManager}（便于纯同步场景和测试）。
     */
    public EventDispatcher() {
        this(new QueueManager());
    }

    /**
     * 构造事件调度器。
     *
     * @param queueManager 队列管理器，为 {@code null} 时内部创建默认实例
     */
    public EventDispatcher(QueueManager queueManager) {
        this.queueManager = queueManager != null ? queueManager : new QueueManager();
    }

    /**
     * 设置持久化队列分发器（由 Spring 自动注入，可选）。
     *
     * @param queueDispatcher 队列分发器
     */
    public void setQueueDispatcher(QueueDispatcher queueDispatcher) {
        this.queueDispatcher = queueDispatcher;
        logger.info("[event] 启用持久化队列分发器: {}", queueDispatcher.getClass().getName());
    }

    /**
     * 设置持久分发器入队失败时的行为。
     *
     * @param failFast {@code true}（默认）入队失败向上抛出，让配置错误立即暴露；
     *                 {@code false} 降级为内存队列（旧行为，任务重启会丢）
     */
    public void setFailFastOnEnqueueError(boolean failFast) {
        this.failFastOnEnqueueError = failFast;
    }

    @Override
    public void listen(Class<? extends Event> eventClass, Listener<? extends Event> listener) {
        listeners.computeIfAbsent(eventClass, key -> new CopyOnWriteArrayList<>()).add(listener);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void dispatch(Event event) {
        CopyOnWriteArrayList<Listener<? extends Event>> list = listeners.get(event.getClass());
        if (list == null || list.isEmpty()) {
            return;
        }
        for (Listener<? extends Event> listener : list) {
            final Listener<Event> typed = (Listener<Event>) listener;
            final String listenerName = listener.getClass().getName();
            if (listener instanceof ShouldQueue sq) {
                // 接口为主：实现 ShouldQueue 的监听器才入队，接口显式指定的队列名优先；
                // 接口未显式指定（返回默认 "default"）时由 @QueueName 注解补位。
                // 显式标记的监听器不受 queueEnabled 门控（对齐 Laravel：实现接口即队列化）。
                final String queueName = sq.queue();
                final long delay = sq.delay();
                if (!"default".equals(queueName)) {
                    dispatchToQueue(queueName, typed, event, listenerName, delay);
                } else {
                    QueueName queueNameAnno = listener.getClass().getAnnotation(QueueName.class);
                    if (queueNameAnno != null) {
                        // 注解为辅：接口未指定队列名，用注解值补位
                        dispatchToQueue(queueNameAnno.value(), typed, event, listenerName, delay);
                    } else {
                        dispatchToQueue(queueName, typed, event, listenerName, delay);
                    }
                }
            } else if (queueEnabled) {
                // 全局开关：未实现 ShouldQueue 的监听器不入队；
                // 全局开启异步时投递到默认队列（保持 queueEnabled 全局异步语义）。
                // 仅标注 @QueueName 而未实现接口的监听器在此被同步执行（「不标记不走队列」）。
                dispatchToQueue(QueueManager.DEFAULT_QUEUE, typed, event, listenerName, 0);
            } else {
                // 同步执行（含重试）：未实现 ShouldQueue 且未开启全局异步
                invokeWithRetry(typed, event, listenerName, QueueManager.DEFAULT_QUEUE);
            }
        }
    }

    /**
     * 将监听器异步分发到指定队列。
     * <p>
     * 当 {@link QueueDispatcher} 可用时，优先使用持久化队列（数据库/Redis），
     * 实现多实例消费和任务持久化；不可用时降级为内存队列（{@link QueueManager}）。
     *
     * @param queueName    队列名
     * @param listener     监听器
     * @param event        被分发的事件
     * @param listenerName 监听器类名（用于日志）
     * @param delayMs      延迟毫秒数（0 表示立即执行）
     */
    private void dispatchToQueue(String queueName, Listener<Event> listener, Event event,
                                 String listenerName, long delayMs) {
        if (queueDispatcher != null && queueDispatcher.isAvailable()) {
            try {
                queueDispatcher.dispatch(queueName, listener, event, delayMs);
                return;
            } catch (Exception e) {
                // fail-fast（默认）：持久队列已配置且「可用」，入队失败说明配置错误
                // （连接解析不到、后端写入失败等），静默降级内存队列会让任务悄悄改走
                // 进程内队列、重启即丢——故默认向上抛出，让配置错误立即暴露。
                // 显式允许降级的宿主可调用 setFailFastOnEnqueueError(false) 恢复旧行为。
                if (failFastOnEnqueueError) {
                    throw new IllegalStateException("事件 [" + event.getClass().getSimpleName()
                            + "] 的监听器 [" + listenerName + "] 入队队列 [" + queueName + "] 失败，"
                            + "持久队列已配置但分发异常（不静默降级内存队列，避免重启丢任务）", e);
                }
                logger.error("事件 [{}] 的监听器 [{}] 入队队列 [{}] 失败，已降级为内存队列",
                        event.getClass().getSimpleName(), listenerName, queueName, e);
            }
        }
        // 降级为内存队列
        if (delayMs > 0) {
            queueManager.schedule(queueName,
                () -> invokeInQueue(listener, event, listenerName, queueName, 1), delayMs);
        } else {
            queueManager.submit(queueName,
                () -> invokeInQueue(listener, event, listenerName, queueName, 1));
        }
    }

    /**
     * 在队列线程中执行监听器，失败时延迟重投。
     * <p>
     * 重试不再占用工作线程等待：失败后把任务按重试间隔重新投回调度器，
     * 由调度器在到期时再次提交，避免持续失败的监听器长期占住线程池工作线程。
     *
     * @param listener     监听器
     * @param event        被分发的事件
     * @param listenerName 监听器类名（用于日志）
     * @param queueName    队列名（用于日志与重投）
     * @param attempt      当前已执行次数（首次执行为 1）
     */
    private void invokeInQueue(Listener<Event> listener, Event event, String listenerName,
                               String queueName, int attempt) {
        try {
            listener.handle(event);
        } catch (Exception e) {
            int maxAttempts = queueManager.getRetryMaxAttempts();
            if (attempt > maxAttempts) {
                logger.error("事件监听器执行失败（已重试 {} 次）, queue={}, event={}, listener={}",
                    maxAttempts, queueName, event.getClass().getName(), listenerName, e);
                return;
            }
            logger.warn("事件监听器执行异常，将延迟重试 ({}/{}), queue={}, event={}, listener={}",
                attempt, maxAttempts, queueName, event.getClass().getName(), listenerName, e);
            queueManager.schedule(queueName,
                () -> invokeInQueue(listener, event, listenerName, queueName, attempt + 1),
                queueManager.getRetryDelayMs());
        }
    }

    /**
     * 执行单个监听器，支持自动重试（同步分发路径）。
     * <p>
     * 若监听器抛出异常，按 {@link QueueManager#getRetryMaxAttempts()} 配置的重试次数自动重试，
     * 重试间隔由 {@link QueueManager#getRetryDelayMs()} 配置。同步分发时重试等待发生在
     * 当前线程上（调用方即请求线程），与 Laravel 的同步事件重试语义一致。
     * 所有重试耗尽后仅记录错误日志。
     * <p>
     * 线程安全：本方法无共享可变状态，{@code listener} 与 {@code event} 由调用方保证可见性
     * （通过线程池提交时的 happens-before 关系）。
     *
     * @param listener     监听器
     * @param event        被分发的事件
     * @param listenerName 监听器类名（用于日志）
     * @param queueName    队列名（用于日志）
     */
    private void invokeWithRetry(Listener<Event> listener, Event event, String listenerName, String queueName) {
        int maxAttempts = queueManager.getRetryMaxAttempts();
        int attempt = 0;
        while (true) {
            try {
                listener.handle(event);
                return;
            } catch (Exception e) {
                attempt++;
                if (attempt > maxAttempts) {
                    logger.error("事件监听器执行失败（已重试 {} 次）, queue={}, event={}, listener={}",
                        maxAttempts, queueName, event.getClass().getName(), listenerName, e);
                    return;
                }
                logger.warn("事件监听器执行异常，将重试 ({}/{}), queue={}, event={}, listener={}",
                    attempt, maxAttempts, queueName, event.getClass().getName(), listenerName, e);
                try {
                    Thread.sleep(queueManager.getRetryDelayMs());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    logger.error("事件监听器重试等待被中断, listener={}", listenerName, ie);
                    return;
                }
            }
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Event> List<Listener<T>> getListeners(Class<T> eventClass) {
        CopyOnWriteArrayList<Listener<? extends Event>> list = listeners.get(eventClass);
        if (list == null) {
            return new ArrayList<>();
        }
        List<Listener<T>> result = new ArrayList<>(list.size());
        for (Listener<? extends Event> listener : list) {
            result.add((Listener<T>) listener);
        }
        return result;
    }

    @Override
    public void clearListeners(Class<? extends Event> eventClass) {
        listeners.remove(eventClass);
    }

    @Override
    public void clearAllListeners() {
        listeners.clear();
    }

    /**
     * 设置是否启用异步队列分发。
     *
     * @param queueEnabled 是否启用
     */
    public void setQueueEnabled(boolean queueEnabled) {
        this.queueEnabled = queueEnabled;
    }

    /**
     * @return 是否启用异步队列分发
     */
    public boolean isQueueEnabled() {
        return queueEnabled;
    }

    /**
     * @return 队列管理器
     */
    public QueueManager getQueueManager() {
        return queueManager;
    }
}
