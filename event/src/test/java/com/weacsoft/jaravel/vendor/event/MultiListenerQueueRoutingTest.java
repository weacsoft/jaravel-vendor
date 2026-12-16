package com.weacsoft.jaravel.vendor.event;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 扇出路由测试：一个事件触发多个监听器，各监听器走不同队列。
 * <p>
 * 覆盖三个维度：
 * <ol>
 *   <li><b>扇出完整性</b>：dispatch 一次事件，所有监听器都被触发，一个不漏；</li>
 *   <li><b>队列路由</b>：ShouldQueue 接口指定 / @QueueName 补位 指定不同队列名，互不干扰；</li>
 *   <li><b>连接映射</b>：不同队列名落到不同 connection（经 QueueConnectionManager + FakeDriver）。</li>
 * </ol>
 */
class MultiListenerQueueRoutingTest {

    private QueueManager queueManager;
    private EventDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        queueManager = new QueueManager(new EventConfig());
        dispatcher = new EventDispatcher(queueManager);
    }

    @AfterEach
    void tearDown() {
        dispatcher.clearAllListeners();
        queueManager.shutdown();
    }

    // ==================== 测试事件 ====================

    static class OrderPlaced implements Event {
        final String orderId;
        OrderPlaced(String orderId) { this.orderId = orderId; }
    }

    // ==================== 监听器桩：三种队列指定方式 ====================

    /** 监听器A：实现 ShouldQueue（不重写 queue()）+ @QueueName 补位指定队列名 */
    @QueueName("queue-a")
    static class AnnotationListener implements Listener<OrderPlaced>, ShouldQueue {
        final CountDownLatch latch;
        static final CopyOnWriteArrayList<String> executed = new CopyOnWriteArrayList<>();

        AnnotationListener(CountDownLatch latch) { this.latch = latch; }

        @Override
        public void handle(OrderPlaced event) {
            executed.add(event.orderId);
            latch.countDown();
        }
    }

    /** 监听器B：ShouldQueue 接口重写 queue() 返回固定队列名 */
    static class InterfaceListenerB implements Listener<OrderPlaced>, ShouldQueue {
        final CountDownLatch latch;
        static final CopyOnWriteArrayList<String> executed = new CopyOnWriteArrayList<>();

        InterfaceListenerB(CountDownLatch latch) { this.latch = latch; }

        @Override
        public String queue() { return "queue-b"; }

        @Override
        public void handle(OrderPlaced event) {
            executed.add(event.orderId);
            latch.countDown();
        }
    }

    /** 监听器C：ShouldQueue 接口动态返回队列名（演示字符串方式） */
    static class InterfaceListenerC implements Listener<OrderPlaced>, ShouldQueue {
        final CountDownLatch latch;
        private final String dynamicQueue;
        static final CopyOnWriteArrayList<String> executed = new CopyOnWriteArrayList<>();

        InterfaceListenerC(String dynamicQueue, CountDownLatch latch) {
            this.dynamicQueue = dynamicQueue;
            this.latch = latch;
        }

        @Override
        public String queue() { return dynamicQueue; }

        @Override
        public void handle(OrderPlaced event) {
            executed.add(event.orderId);
            latch.countDown();
        }
    }

    // ==================== 记录器桩 ====================

    /** 记录入队队列名的持久化分发器桩（不真正落库、不执行监听器） */
    static class QueueNameRecorder implements QueueDispatcher {
        final List<String> dispatchedQueues = new ArrayList<>();

        @Override
        public void dispatch(String queueName, Object listener, Event event, long delayMs) {
            dispatchedQueues.add(queueName);
        }

        @Override
        public boolean isAvailable() { return true; }
    }

    /** 记录推送内容的伪造驱动（用于连接映射测试） */
    static class FakeDriver implements com.weacsoft.jaravel.vendor.core.queue.QueueDriver {
        final List<String> pushed = new ArrayList<>();
        long nextId = 1;

        @Override
        public long push(String queueName, String payload) {
            pushed.add(queueName + "|" + payload);
            return nextId++;
        }

        @Override
        public long push(String queueName, String payload, long delayMs) {
            pushed.add(queueName + "|" + delayMs + "|" + payload);
            return nextId++;
        }

        @Override
        public com.weacsoft.jaravel.vendor.core.queue.QueuedJob pop(String queueName) { return null; }

        @Override
        public void delete(long jobId) { }

        @Override
        public void release(long jobId) { }

        @Override
        public void release(long jobId, long delayMs) { }

        @Override
        public int size(String queueName) { return 0; }

        @Override
        public void clear(String queueName) { }

        @Override
        public void fail(long jobId, String queue, String payload, int attempts, String exception) { }

        @Override
        public List<com.weacsoft.jaravel.vendor.core.queue.QueuedJob> getFailedJobs() { return List.of(); }

        @Override
        public void retryFailedJob(long failedJobId) { }

        @Override
        public void deleteFailedJob(long failedJobId) { }

        @Override
        public void clearFailedJobs() { }
    }

    /** 空容器版 BeanLookup 适配器 */
    static class EmptyLookup implements com.weacsoft.jaravel.vendor.core.lookup.BeanLookup {
        @Override
        public Object bean(Class<?> type) { throw new IllegalStateException("空容器"); }
        @Override
        public Object bean(String name) { throw new IllegalStateException("空容器"); }
        @Override
        public Object bean(String name, Class<?> type) { throw new IllegalStateException("空容器"); }
        @Override
        public boolean contains(String name) { return false; }
        @Override
        public List<String> beanNames() { return List.of(); }
    }

    // ==================== 测试用例 ====================

    /**
     * 扇出完整性 + 队列路由：一个事件触发 3 个监听器，各走不同队列。
     * <p>
     * 监听器A（ShouldQueue 未重写 queue() + @QueueName("queue-a") 补位）、监听器B（ShouldQueue queue()="queue-b"）、
     * 监听器C（ShouldQueue 动态 "queue-c"）都监听 OrderPlaced 事件。
     * 用 QueueNameRecorder 记录入队队列名，断言三个队列名互不相同且与指定一致。
     */
    @Test
    void fanOutThreeListenersToDistinctQueues() {
        dispatcher.setQueueEnabled(true);
        QueueNameRecorder recorder = new QueueNameRecorder();
        dispatcher.setQueueDispatcher(recorder);

        CountDownLatch latchA = new CountDownLatch(1);
        CountDownLatch latchB = new CountDownLatch(1);
        CountDownLatch latchC = new CountDownLatch(1);

        // 重置静态执行记录
        AnnotationListener.executed.clear();
        InterfaceListenerB.executed.clear();
        InterfaceListenerC.executed.clear();

        dispatcher.listen(OrderPlaced.class, new AnnotationListener(latchA));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerB(latchB));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerC("queue-c", latchC));

        dispatcher.dispatch(new OrderPlaced("order-001"));

        // 扇出完整性：3 个监听器都被分发到持久化队列（RecordingDispatcher 不执行监听器，
        // 所以 latch 保持未释放——这是预期行为，任务留在持久化后端由 worker 消费）
        assertEquals(3, recorder.dispatchedQueues.size(),
                "一个事件应触发 3 个监听器，各入队一次");

        // 队列路由：三个队列名互不相同
        List<String> queues = new ArrayList<>(recorder.dispatchedQueues);
        assertEquals(3, queues.stream().distinct().count(),
                "三个监听器应走三个不同的队列");

        // 与接口/注解返回值一致（接口为主：A 未重写 queue()，由 @QueueName 补位；B 接口显式指定）
        assertTrue(queues.contains("queue-a"), "监听器A应入队 queue-a（ShouldQueue 未重写 queue()，@QueueName 补位）");
        assertTrue(queues.contains("queue-b"), "监听器B应入队 queue-b（ShouldQueue）");
        assertTrue(queues.contains("queue-c"), "监听器C应入队 queue-c（ShouldQueue 动态）");

        // RecordingDispatcher 不执行监听器：latch 保持未释放（任务在持久化后端）
        assertEquals(1, latchA.getCount(), "持久化分发器接管时监听器A不应在 dispatch 线程执行");
        assertEquals(1, latchB.getCount(), "持久化分发器接管时监听器B不应在 dispatch 线程执行");
        assertEquals(1, latchC.getCount(), "持久化分发器接管时监听器C不应在 dispatch 线程执行");
    }

    /**
     * 扇出完整性（降级内存队列路径）：无持久化分发器时，3 个监听器都降级到内存队列执行。
     * 验证 latch 全部释放（监听器确实被后台线程执行）。
     */
    @Test
    void fanOutThreeListenersViaMemoryQueueWhenNoDispatcher() throws InterruptedException {
        dispatcher.setQueueEnabled(true);
        // 不设置 QueueDispatcher：降级内存队列

        CountDownLatch latchA = new CountDownLatch(1);
        CountDownLatch latchB = new CountDownLatch(1);
        CountDownLatch latchC = new CountDownLatch(1);

        AnnotationListener.executed.clear();
        InterfaceListenerB.executed.clear();
        InterfaceListenerC.executed.clear();

        dispatcher.listen(OrderPlaced.class, new AnnotationListener(latchA));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerB(latchB));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerC("queue-c", latchC));

        dispatcher.dispatch(new OrderPlaced("order-002"));

        // 内存队列路径：3 个监听器都应在后台线程执行
        assertTrue(latchA.await(5, TimeUnit.SECONDS), "监听器A应在内存队列执行");
        assertTrue(latchB.await(5, TimeUnit.SECONDS), "监听器B应在内存队列执行");
        assertTrue(latchC.await(5, TimeUnit.SECONDS), "监听器C应在内存队列执行");

        assertEquals(1, AnnotationListener.executed.size());
        assertEquals(1, InterfaceListenerB.executed.size());
        assertEquals(1, InterfaceListenerC.executed.size());
        assertEquals("order-002", AnnotationListener.executed.get(0));
        assertEquals("order-002", InterfaceListenerB.executed.get(0));
        assertEquals("order-002", InterfaceListenerC.executed.get(0));
    }

    /**
     * 连接映射路由：不同队列名落到不同 connection（database / redis）。
     * <p>
     * 用 QueueConnectionManager 注册两个 FakeDriver 作为连接，
     * 映射 "queue-a"->"database"、"queue-b"->"redis"，
     * 经 ConnectionQueueDispatcher 分发，断言任务落到各自 connection 的驱动。
     */
    @Test
    void queueConnectionMappingRoutesToDistinctDrivers() {
        com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager manager =
                new com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager();
        FakeDriver databaseDriver = new FakeDriver();
        FakeDriver redisDriver = new FakeDriver();
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);
        manager.setDefaultConnection("database");
        manager.mapQueue("queue-a", "database");
        manager.mapQueue("queue-b", "redis");

        ConnectionQueueDispatcher connectionDispatcher =
                new ConnectionQueueDispatcher(manager, new EmptyLookup());

        dispatcher.setQueueEnabled(true);
        dispatcher.setQueueDispatcher(connectionDispatcher);

        AnnotationListener.executed.clear();
        InterfaceListenerB.executed.clear();

        dispatcher.listen(OrderPlaced.class, new AnnotationListener(new CountDownLatch(1)));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerB(new CountDownLatch(1)));

        dispatcher.dispatch(new OrderPlaced("order-003"));

        // 连接映射：queue-a 落 database，queue-b 落 redis
        assertEquals(1, databaseDriver.pushed.size(), "queue-a 应落到 database 连接");
        assertEquals(1, redisDriver.pushed.size(), "queue-b 应落到 redis 连接");
        assertTrue(databaseDriver.pushed.get(0).startsWith("queue-a|"),
                "database 驱动应收到 queue-a 的任务");
        assertTrue(redisDriver.pushed.get(0).startsWith("queue-b|"),
                "redis 驱动应收到 queue-b 的任务");

        // ConnectionQueueDispatcher 不执行监听器（只推送到驱动）：latch 保持未释放
        // （这里用新 CountDownLatch(1) 传入监听器，不会被释放）
    }

    /**
     * 混合扇出：同一事件同时有 ShouldQueue+@QueueName 补位、ShouldQueue 显式、无接口监听器。
     * queueEnabled=true 时：实现 ShouldQueue 的入队（注解补位/接口指定），
     * 无接口监听器也入默认队列（全局开关兜底）——即使它带 @QueueName 也不会入注解队列。
     */
    @Test
    void mixedFanOutAllListenersDispatched() {
        dispatcher.setQueueEnabled(true);
        QueueNameRecorder recorder = new QueueNameRecorder();
        dispatcher.setQueueDispatcher(recorder);

        CountDownLatch latchAnno = new CountDownLatch(1);
        CountDownLatch latchSq = new CountDownLatch(1);
        CountDownLatch latchSync = new CountDownLatch(1);

        AnnotationListener.executed.clear();
        InterfaceListenerB.executed.clear();

        dispatcher.listen(OrderPlaced.class, new AnnotationListener(latchAnno));
        dispatcher.listen(OrderPlaced.class, new InterfaceListenerB(latchSq));
        // 无接口监听器：@QueueName 不补位（注解只对实现接口的监听器生效），
        // queueEnabled=true 时入默认队列
        dispatcher.listen(OrderPlaced.class, new AnnotationOnlyListener(latchSync));

        dispatcher.dispatch(new OrderPlaced("order-004"));

        // 三个监听器都被分发（ShouldQueue+@QueueName 补位 / ShouldQueue 显式 / 默认队列）
        assertEquals(3, recorder.dispatchedQueues.size(),
                "混合扇出：3 个监听器都应入队");

        List<String> queues = new ArrayList<>(recorder.dispatchedQueues);
        assertTrue(queues.contains("queue-a"), "应包含 @QueueName 补位的 queue-a（监听器A 实现 ShouldQueue 未重写 queue()）");
        assertTrue(queues.contains("queue-b"), "应包含 ShouldQueue 指定的 queue-b");
        // 第三个是默认队列（QueueManager.DEFAULT_QUEUE = "default"），而非 @QueueName 的 queue-x
        assertTrue(queues.contains("default"), "无接口监听器应入默认队列（@QueueName 不补位）");
        assertFalse(queues.contains("queue-x"), "无接口监听器的 @QueueName 不应生效");
    }

    /** 仅 @QueueName、未实现 ShouldQueue 的监听器（混合扇出测试用）：验证注解不补位 */
    @QueueName("queue-x")
    static class AnnotationOnlyListener implements Listener<OrderPlaced> {
        final CountDownLatch latch;

        AnnotationOnlyListener(CountDownLatch latch) { this.latch = latch; }

        @Override
        public void handle(OrderPlaced event) {
            latch.countDown();
        }
    }
}
