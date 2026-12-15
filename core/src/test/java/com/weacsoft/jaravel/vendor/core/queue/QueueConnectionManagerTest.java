package com.weacsoft.jaravel.vendor.core.queue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QueueConnectionManager} 单元测试（零 Spring）：验证多连接注册、
 * 「队列名 → connection」映射（一对多）、默认连接回落与驱动解析。
 */
class QueueConnectionManagerTest {

    /** 最小队列驱动桩：仅用于身份比对，不做真实入队。 */
    private static final class StubDriver implements QueueDriver {
        @Override public long push(String queueName, String payload) { return 1L; }
        @Override public long push(String queueName, String payload, long delayMs) { return 1L; }
        @Override public QueuedJob pop(String queueName) { return null; }
        @Override public void delete(long jobId) { }
        @Override public void release(long jobId) { }
        @Override public void release(long jobId, long delayMs) { }
        @Override public int size(String queueName) { return 0; }
        @Override public void clear(String queueName) { }
        @Override public void fail(long jobId, String queue, String payload, int attempts, String exception) { }
        @Override public List<QueuedJob> getFailedJobs() { return List.of(); }
        @Override public void retryFailedJob(long id) { }
        @Override public void deleteFailedJob(long id) { }
        @Override public void clearFailedJobs() { }
    }

    private QueueConnectionManager manager;
    private StubDriver databaseDriver;
    private StubDriver redisDriver;

    @BeforeEach
    void setUp() {
        manager = new QueueConnectionManager();
        databaseDriver = new StubDriver();
        redisDriver = new StubDriver();
    }

    @Test
    void testEmptyManagerHasNoConnection() {
        assertFalse(manager.hasAnyConnection());
        assertEquals("", manager.getDefaultConnection());
        assertNull(manager.driverForQueue("anything"), "无连接时驱动解析应返回 null 供降级");
    }

    @Test
    void testFirstConnectionBecomesDefault() {
        manager.addConnection("database", databaseDriver);

        assertEquals("database", manager.getDefaultConnection());
        assertTrue(manager.hasConnection("database"));
        assertTrue(manager.hasAnyConnection());
    }

    @Test
    void testAddConnectionDoesNotOverrideExistingDefault() {
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);

        assertEquals("database", manager.getDefaultConnection(), "第二个连接不应改写已有默认");
        assertTrue(manager.hasConnection("redis"));
        assertEquals(2, manager.connectionNames().size());
    }

    @Test
    void testSetDefaultConnectionExplicitly() {
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);
        manager.setDefaultConnection("redis");

        assertEquals("redis", manager.getDefaultConnection());
        assertSame(redisDriver, manager.driverForQueue("whatever"), "未映射队列走显式默认连接");
    }

    @Test
    void testQueueMappingIsManyToMany() {
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);

        manager.mapQueue("log", "database");
        manager.mapQueue("mail", "database");
        manager.mapQueue("notify", "redis");

        assertSame(databaseDriver, manager.driverForQueue("log"));
        assertSame(databaseDriver, manager.driverForQueue("mail"), "多队列可指向同一 connection");
        assertSame(redisDriver, manager.driverForQueue("notify"));
    }

    @Test
    void testUnmappedQueueFallsBackToDefault() {
        manager.addConnection("database", databaseDriver);
        manager.mapQueue("log", "database");

        assertSame(databaseDriver, manager.driverForQueue("unmapped"), "未映射队列回落默认连接");
        assertEquals("database", manager.resolveConnection("unmapped"));
    }

    @Test
    void testMappingPointsToUnregisteredConnectionYieldsNull() {
        manager.addConnection("database", databaseDriver);
        manager.mapQueue("log", "ghost");

        assertNull(manager.driverForQueue("log"), "映射到未注册连接应返回 null 供降级");
    }

    @Test
    void testResolveConnectionPrecedence() {
        manager.addConnection("database", databaseDriver);
        manager.setDefaultConnection("redis");
        manager.mapQueue("log", "database");

        assertEquals("database", manager.resolveConnection("log"), "映射优先于默认");
        assertEquals("redis", manager.resolveConnection("other"), "未映射回落默认");
    }

    @Test
    void testMapQueuesBatchFromConfig() {
        manager.addConnection("database", databaseDriver);
        manager.addConnection("redis", redisDriver);

        Map<String, String> mappings = new LinkedHashMap<>();
        mappings.put("log", "database");
        mappings.put("mail", "redis");
        manager.mapQueues(mappings);

        assertSame(databaseDriver, manager.driverForQueue("log"));
        assertSame(redisDriver, manager.driverForQueue("mail"));
        assertTrue(manager.queueNames().containsAll(List.of("log", "mail")));
    }

    @Test
    void testAddConnectionRejectsBlankName() {
        assertThrows(IllegalArgumentException.class, () -> manager.addConnection("", databaseDriver));
        assertThrows(IllegalArgumentException.class, () -> manager.addConnection(null, databaseDriver));
    }

    @Test
    void testAddConnectionRejectsNullDriver() {
        assertThrows(IllegalArgumentException.class, () -> manager.addConnection("database", null));
    }

    @Test
    void testMapQueueRejectsBlankArgs() {
        assertThrows(IllegalArgumentException.class, () -> manager.mapQueue("", "database"));
        assertThrows(IllegalArgumentException.class, () -> manager.mapQueue("log", ""));
    }

    @Test
    void testConnectionAndQueueNamesSnapshots() {
        manager.addConnection("database", databaseDriver);
        manager.mapQueue("log", "database");

        // 快照应包含已注册项
        assertTrue(manager.connectionNames().contains("database"));
        assertTrue(manager.queueNames().contains("log"));
        assertNotNull(manager.connectionNames());
        assertNotNull(manager.queueNames());
    }

    @Test
    void testDriverForQueueWithNullQueueFallsBackToDefault() {
        manager.addConnection("database", databaseDriver);

        // null 队列名应回落默认连接而非 NPE
        assertSame(databaseDriver, manager.driverForQueue(null));
    }
}
