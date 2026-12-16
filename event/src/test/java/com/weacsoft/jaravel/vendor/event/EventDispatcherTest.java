package com.weacsoft.jaravel.vendor.event;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link EventDispatcher} 事件调度器测试。
 * <p>
 * 覆盖监听器注册、事件同步分发、多监听器、getListeners、清理，
 * 以及 {@link ShouldQueue} 异步队列分发。
 */
class EventDispatcherTest {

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

    /** 简单测试事件 */
    static class LoginEvent implements Event {
        final String username;
        LoginEvent(String username) { this.username = username; }
    }

    @Test
    void testRegisterAndDispatchSynchronously() {
        AtomicReference<String> received = new AtomicReference<>();
        dispatcher.listen(LoginEvent.class, (Listener<LoginEvent>) event -> received.set(event.username));

        dispatcher.dispatch(new LoginEvent("alice"));

        assertEquals("alice", received.get(), "同步监听器应在 dispatch 返回前执行");
    }

    @Test
    void testMultipleListenersAllInvoked() {
        AtomicInteger counter = new AtomicInteger();
        dispatcher.listen(LoginEvent.class, (Listener<LoginEvent>) event -> counter.incrementAndGet());
        dispatcher.listen(LoginEvent.class, (Listener<LoginEvent>) event -> counter.addAndGet(10));

        dispatcher.dispatch(new LoginEvent("bob"));

        assertEquals(11, counter.get(), "同一事件的多个监听器都应被触发");
    }

    @Test
    void testGetListenersAndClear() {
        Listener<LoginEvent> l1 = event -> {};
        Listener<LoginEvent> l2 = event -> {};
        dispatcher.listen(LoginEvent.class, l1);
        dispatcher.listen(LoginEvent.class, l2);

        List<Listener<LoginEvent>> listeners = dispatcher.getListeners(LoginEvent.class);
        assertEquals(2, listeners.size());

        // 未注册的事件类型返回空列表
        assertTrue(dispatcher.getListeners(Event.class).isEmpty());

        dispatcher.clearListeners(LoginEvent.class);
        assertTrue(dispatcher.getListeners(LoginEvent.class).isEmpty());
    }

    @Test
    void testClearAllListeners() {
        dispatcher.listen(LoginEvent.class, event -> {});
        dispatcher.listen(LoginEvent.class, event -> {});
        assertEquals(2, dispatcher.getListeners(LoginEvent.class).size());

        dispatcher.clearAllListeners();
        assertTrue(dispatcher.getListeners(LoginEvent.class).isEmpty());
    }

    @Test
    void testDispatchWithNoListenersIsNoop() {
        // 无监听器时分发不应抛异常
        assertDoesNotThrow(() -> dispatcher.dispatch(new LoginEvent("nobody")));
    }

    /**
     * 验证实现 {@link ShouldQueue} 的监听器被异步执行：
     * dispatch 立即返回，监听器在后台线程执行。
     */
    @Test
    void testShouldQueueListenerExecutedAsynchronously() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> threadName = new AtomicReference<>();

        dispatcher.listen(LoginEvent.class, new AsyncLoginListener(latch, threadName));

        long start = System.currentTimeMillis();
        dispatcher.dispatch(new LoginEvent("async-user"));
        long elapsed = System.currentTimeMillis() - start;

        // dispatch 应立即返回（异步提交，不等监听器执行完）
        assertTrue(elapsed < 1000, "ShouldQueue 监听器应异步提交，dispatch 不应阻塞");

        // 等待异步监听器执行完毕
        assertTrue(latch.await(5, TimeUnit.SECONDS), "异步监听器应在 5 秒内执行");
        assertEquals("async-user", ((LoginEvent) AsyncLoginListener.lastEvent.get()).username);
        assertNotNull(threadName.get());
        // 执行线程应是队列工作线程（守护线程，名称以 jaravel-event 开头）
        assertTrue(threadName.get().startsWith("jaravel-event"),
                "应在队列线程池中执行，实际线程: " + threadName.get());
    }

    /** 异步登录监听器，实现 ShouldQueue 标记为队列化执行 */
    static class AsyncLoginListener implements Listener<LoginEvent>, ShouldQueue {
        private final CountDownLatch latch;
        private final AtomicReference<String> threadName;
        static final AtomicReference<Object> lastEvent = new AtomicReference<>();

        AsyncLoginListener(CountDownLatch latch, AtomicReference<String> threadName) {
            this.latch = latch;
            this.threadName = threadName;
        }

        @Override
        public void handle(LoginEvent event) {
            threadName.set(Thread.currentThread().getName());
            lastEvent.set(event);
            latch.countDown();
        }
    }

    // ==================== 队列门槛与队列名解析（接口为主、注解为辅） ====================

    /** 实现 ShouldQueue（不重写 queue()）+ @QueueName 补名的监听器：应异步投递到注解指定队列 */
    @QueueName("log")
    static class LogLoginListener implements Listener<LoginEvent>, ShouldQueue {
        final CountDownLatch latch;
        static final AtomicReference<String> lastThread = new AtomicReference<>();

        LogLoginListener(CountDownLatch latch) {
            this.latch = latch;
        }

        @Override
        public void handle(LoginEvent event) {
            lastThread.set(Thread.currentThread().getName());
            latch.countDown();
        }
    }

    /** ShouldQueue 显式指定队列名 + @QueueName 同时标注：以接口为准 */
    @QueueName("priority-log")
    static class DualAnnotatedListener implements Listener<LoginEvent>, ShouldQueue {
        final CountDownLatch latch;
        static final AtomicReference<String> lastThread = new AtomicReference<>();

        DualAnnotatedListener(CountDownLatch latch) {
            this.latch = latch;
        }

        @Override
        public String queue() {
            return "should-queue-name";
        }

        @Override
        public void handle(LoginEvent event) {
            lastThread.set(Thread.currentThread().getName());
            latch.countDown();
        }
    }

    /** 记录入队队列名的持久化分发器桩（不真正落库） */
    static class RecordingDispatcher implements QueueDispatcher {
        final List<String> dispatchedQueues = new ArrayList<>();

        @Override
        public void dispatch(String queueName, Object listener, Event event, long delayMs) {
            dispatchedQueues.add(queueName);
        }

        @Override
        public boolean isAvailable() {
            return true;
        }
    }

    /** 入队即抛异常的持久化分发器桩（模拟配置错误/后端故障） */
    static class FailingDispatcher implements QueueDispatcher {
        @Override
        public void dispatch(String queueName, Object listener, Event event, long delayMs) {
            throw new IllegalStateException("模拟入队失败：connection 未解析");
        }

        @Override
        public boolean isAvailable() {
            return true;
        }
    }

    /** 不可用的持久化分发器桩（未配置/后端未就绪，属合法降级路径） */
    static class UnavailableDispatcher implements QueueDispatcher {
        @Override
        public void dispatch(String queueName, Object listener, Event event, long delayMs) {
            throw new IllegalStateException("不应被调用");
        }

        @Override
        public boolean isAvailable() {
            return false;
        }
    }

    @Test
    void testQueueNameAnnotationDispatchesToAnnotatedQueue() throws InterruptedException {
        dispatcher.setQueueEnabled(true);
        RecordingDispatcher recorder = new RecordingDispatcher();
        dispatcher.setQueueDispatcher(recorder);

        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LogLoginListener(latch));

        dispatcher.dispatch(new LoginEvent("queue-user"));

        assertEquals(1, recorder.dispatchedQueues.size());
        assertEquals("log", recorder.dispatchedQueues.get(0),
                "接口未显式指定队列名时，应由 @QueueName 补位投递到注解指定的队列");
        // RecordingDispatcher 只记录不执行监听器：监听器应留在持久化后端，
        // 由 worker 消费，不在 dispatch 线程执行（latch 保持未释放）
        assertEquals(1, latch.getCount(), "持久化分发器接管时 dispatch 线程不应执行监听器");
    }

    @Test
    void testShouldQueueTakesPrecedenceOverQueueName() {
        dispatcher.setQueueEnabled(true);
        RecordingDispatcher recorder = new RecordingDispatcher();
        dispatcher.setQueueDispatcher(recorder);

        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new DualAnnotatedListener(latch));

        dispatcher.dispatch(new LoginEvent("dual-user"));

        assertEquals(1, recorder.dispatchedQueues.size());
        assertEquals("should-queue-name", recorder.dispatchedQueues.get(0),
                "接口显式指定的队列名应优先于 @QueueName（接口为主、注解为辅）");
    }

    @Test
    void testQueueNameFallsBackToMemoryQueueWhenDispatcherUnavailable() throws InterruptedException {
        // 未设置 QueueDispatcher（或不可用）时，队列任务降级到内存队列执行。
        // 注意：监听器实现 ShouldQueue（接口门槛），queue() 未显式指定、由 @QueueName 补名。
        dispatcher.setQueueEnabled(true);
        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LogLoginListener(latch));

        dispatcher.dispatch(new LoginEvent("fallback-user"));

        assertTrue(latch.await(5, TimeUnit.SECONDS), "降级内存队列后任务应仍被执行");
        assertTrue(LogLoginListener.lastThread.get() != null
                        && LogLoginListener.lastThread.get().startsWith("jaravel-event"),
                "应在内存队列线程池中执行，实际线程: " + LogLoginListener.lastThread.get());
    }

    // ==================== 门槛：未实现 ShouldQueue 不入队 ====================

    @Test
    void testAnnotationOnlyListenerRunsSynchronouslyWhenQueueDisabled() {
        // 仅标注 @QueueName 而未实现 ShouldQueue：不入队（「不标记不走队列」），
        // queueEnabled=false（默认）时同步执行
        RecordingDispatcher recorder = new RecordingDispatcher();
        dispatcher.setQueueDispatcher(recorder);

        AtomicReference<String> threadName = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LoggingListener(latch, threadName));

        dispatcher.dispatch(new LoginEvent("disabled-user"));

        assertEquals(0, recorder.dispatchedQueues.size(),
                "未实现 ShouldQueue 的监听器不应入队");
        // 同步执行：dispatch 返回时监听器已执行
        assertEquals(0, latch.getCount(), "同步执行应在 dispatch 返回前完成");
        assertNotNull(threadName.get());
        assertFalse(threadName.get().startsWith("jaravel-event"),
                "应同步执行（调用线程），实际线程: " + threadName.get());
    }

    /** 仅 @QueueName、未实现 ShouldQueue 的监听器（门槛测试用）：记录执行线程 */
    @QueueName("gate-test")
    static class LoggingListener implements Listener<LoginEvent> {
        final CountDownLatch latch;
        final AtomicReference<String> threadName;

        LoggingListener(CountDownLatch latch, AtomicReference<String> threadName) {
            this.latch = latch;
            this.threadName = threadName;
        }

        @Override
        public void handle(LoginEvent event) {
            threadName.set(Thread.currentThread().getName());
            latch.countDown();
        }
    }

    @Test
    void testAnnotationOnlyListenerGoesToDefaultQueueWhenQueueEnabled() {
        // 未实现 ShouldQueue 但全局 queueEnabled=true：入默认队列（保持全局异步语义），
        // @QueueName 不再补位到注解队列——注解只对实现接口的监听器生效
        dispatcher.setQueueEnabled(true);
        RecordingDispatcher recorder = new RecordingDispatcher();
        dispatcher.setQueueDispatcher(recorder);

        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LoggingListener(latch, new AtomicReference<>()));

        dispatcher.dispatch(new LoginEvent("enabled-user"));

        assertEquals(1, recorder.dispatchedQueues.size());
        assertEquals(QueueManager.DEFAULT_QUEUE, recorder.dispatchedQueues.get(0),
                "未实现 ShouldQueue 的监听器在 queueEnabled=true 时应入默认队列，而非 @QueueName 注解队列");
    }

    // ==================== S6：持久分发器入队失败 fail-fast ====================

    @Test
    void testEnqueueFailureThrowsByDefault() {
        // 持久分发器「可用」却入队失败：默认 fail-fast，异常必须向上抛出，
        // 不得静默降级内存队列（重启丢任务）
        dispatcher.setQueueEnabled(true);
        dispatcher.setQueueDispatcher(new FailingDispatcher());
        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LoggingListener(latch, new AtomicReference<>()));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> dispatcher.dispatch(new LoginEvent("fail-user")));
        assertTrue(error.getMessage().contains("入队队列"), "异常信息应说明入队失败");
    }

    @Test
    void testEnqueueFailureFallsBackWhenFailFastDisabled() throws InterruptedException {
        // 显式允许降级（旧行为）：入队失败降级内存队列，任务仍被执行
        dispatcher.setFailFastOnEnqueueError(false);
        dispatcher.setQueueEnabled(true);
        dispatcher.setQueueDispatcher(new FailingDispatcher());
        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LoggingListener(latch, new AtomicReference<>()));

        assertDoesNotThrow(() -> dispatcher.dispatch(new LoginEvent("fallback-user")));
        assertTrue(latch.await(5, TimeUnit.SECONDS), "降级内存队列后任务应仍被执行");
    }

    @Test
    void testUnavailableDispatcherStillFallsBackWithoutThrowing() throws InterruptedException {
        // 分发器「不可用」（未配置/未就绪）是合法降级路径，不触发 fail-fast
        dispatcher.setQueueEnabled(true);
        dispatcher.setQueueDispatcher(new UnavailableDispatcher());
        CountDownLatch latch = new CountDownLatch(1);
        dispatcher.listen(LoginEvent.class, new LoggingListener(latch, new AtomicReference<>()));

        assertDoesNotThrow(() -> dispatcher.dispatch(new LoginEvent("unavailable-user")));
        assertTrue(latch.await(5, TimeUnit.SECONDS), "不可用分发器降级内存队列后任务应仍被执行");
    }
}
