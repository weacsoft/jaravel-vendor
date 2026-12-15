package com.weacsoft.jaravel.vendor.event;

import com.weacsoft.jaravel.vendor.core.lookup.BeanLookup;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import com.weacsoft.jaravel.vendor.core.queue.QueuedJob;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConnectionQueueDispatcher} 任务分发单元测试（使用伪造驱动，不依赖真实后端）。
 * <p>
 * 监听器 bean 解析经 {@link BeanLookup} SPI（零 Spring），测试用空 Map 版适配器；
 * 队列名 → connection 解析经 {@link QueueConnectionManager}。
 */
class ConnectionQueueDispatcherTest {

    /** 空容器版 {@link BeanLookup} 适配器（本测试断言不要求 bean 名存在） */
    private static final class EmptyLookup implements BeanLookup {
        @Override
        public Object bean(Class<?> type) {
            throw new IllegalStateException("测试空容器无此 Bean: " + type);
        }

        @Override
        public Object bean(String name) {
            throw new IllegalStateException("测试空容器无此 Bean: " + name);
        }

        @Override
        public Object bean(String name, Class<?> type) {
            throw new IllegalStateException("测试空容器无此 Bean: " + name);
        }

        @Override
        public boolean contains(String name) {
            return false;
        }

        @Override
        public List<String> beanNames() {
            return List.of();
        }
    }

    /** 记录推送内容的伪造驱动 */
    static class FakeDriver implements QueueDriver {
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
        public QueuedJob pop(String queueName) { return null; }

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
        public List<QueuedJob> getFailedJobs() { return List.of(); }

        @Override
        public void retryFailedJob(long failedJobId) { }

        @Override
        public void deleteFailedJob(long failedJobId) { }

        @Override
        public void clearFailedJobs() { }
    }

    /** 测试事件 */
    static class UserRegistered implements Event {
        public final Long userId;

        public UserRegistered(Long userId) {
            this.userId = userId;
        }

        public Long getUserId() {
            return userId;
        }
    }

    /** 测试监听器 */
    static class UserRegisteredListener implements Listener<UserRegistered> {
        @Override
        public void handle(UserRegistered event) {
        }
    }

    @Test
    void isAvailableReflectsConnectionPresence() {
        QueueConnectionManager manager = new QueueConnectionManager();
        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());

        assertFalse(dispatcher.isAvailable(), "无连接时不可用");

        manager.addConnection("database", new FakeDriver());
        assertTrue(dispatcher.isAvailable(), "注册连接后可用");
    }

    @Test
    void dispatchRoutesByQueueConnectionMapping() {
        QueueConnectionManager manager = new QueueConnectionManager();
        FakeDriver databaseDriver = new FakeDriver();
        FakeDriver redisDriver = new FakeDriver();
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);
        manager.mapQueue("log", "database");
        manager.mapQueue("mail", "redis");

        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());
        dispatcher.dispatch("log", new UserRegisteredListener(), new UserRegistered(1L), 0);
        dispatcher.dispatch("mail", new UserRegisteredListener(), new UserRegistered(2L), 0);

        assertEquals(1, databaseDriver.pushed.size(), "log 队列应落到 database 连接");
        assertEquals(1, redisDriver.pushed.size(), "mail 队列应落到 redis 连接");
        assertTrue(databaseDriver.pushed.get(0).startsWith("log|"));
        assertTrue(redisDriver.pushed.get(0).startsWith("mail|"));
    }

    @Test
    void dispatchSerializesListenerAndEventAndPushes() {
        QueueConnectionManager manager = new QueueConnectionManager();
        FakeDriver driver = new FakeDriver();
        manager.addConnection("database", driver);
        manager.setDefaultConnection("database");

        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());
        dispatcher.dispatch("users", new UserRegisteredListener(), new UserRegistered(42L), 0);

        assertEquals(1, driver.pushed.size());
        String payload = driver.pushed.get(0);
        // payload 结构：queueName|payloadJson
        assertTrue(payload.startsWith("users|"));
        String json = payload.substring("users|".length());
        assertTrue(json.contains("listenerClass"));
        assertTrue(json.contains(UserRegisteredListener.class.getName()));
        assertTrue(json.contains("eventClass"));
        assertTrue(json.contains(UserRegistered.class.getName()));
        assertTrue(json.contains("eventData"));
        assertTrue(json.contains("\"userId\":42"), "事件数据应被序列化");
    }

    @Test
    void dispatchWithDelayIncludesDelayMs() {
        QueueConnectionManager manager = new QueueConnectionManager();
        FakeDriver driver = new FakeDriver();
        manager.addConnection("database", driver);
        manager.setDefaultConnection("database");

        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());
        dispatcher.dispatch("users", new UserRegisteredListener(), new UserRegistered(1L), 1000);

        assertEquals(1, driver.pushed.size());
        // 延迟推送记录格式：queueName|delayMs|payloadJson
        String record = driver.pushed.get(0);
        assertTrue(record.startsWith("users|1000|"));
    }

    @Test
    void dispatchThrowsWhenNoConnectionResolvable() {
        QueueConnectionManager manager = new QueueConnectionManager();
        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());

        // 无连接：isAvailable 为 false，EventDispatcher 会降级；直接调用 dispatch 应抛异常
        assertThrows(IllegalStateException.class,
                () -> dispatcher.dispatch("users", new UserRegisteredListener(), new UserRegistered(1L), 0));
    }

    @Test
    void unmappedQueueFallsBackToDefaultConnection() {
        QueueConnectionManager manager = new QueueConnectionManager();
        FakeDriver defaultDriver = new FakeDriver();
        FakeDriver otherDriver = new FakeDriver();
        manager.addConnection("database", defaultDriver);
        manager.addConnection("redis", otherDriver);
        manager.setDefaultConnection("database");
        manager.mapQueue("log", "redis");

        ConnectionQueueDispatcher dispatcher = new ConnectionQueueDispatcher(manager, new EmptyLookup());
        dispatcher.dispatch("unmapped", new UserRegisteredListener(), new UserRegistered(3L), 0);

        assertEquals(1, defaultDriver.pushed.size(), "未映射队列回落默认连接");
        assertEquals(0, otherDriver.pushed.size());
    }
}
