package com.weacsoft.jaravel.vendor.core.queue;

import com.weacsoft.jaravel.vendor.core.lookup.GlobalBeanProvider;
import com.weacsoft.jaravel.vendor.core.lookup.GlobalLookup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QueueConnectionRegistrar} 单元测试（零 Spring）：仿 {@code SingletonRegistrarTest}，
 * 经 {@code GlobalLookup} 安装的 Map 版 {@link GlobalBeanProvider} 驱动扫描，
 * 验证多连接注册、默认连接标记与类型校验。
 */
class QueueConnectionRegistrarTest {

    /** 最小队列驱动桩。 */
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

    /** Map 版 GlobalBeanProvider（非 Spring 宿主的最小实现）。 */
    private static class MapProvider implements GlobalBeanProvider {
        final Map<String, Object> registry = new LinkedHashMap<>();

        @Override
        public Object bean(Class<?> type) {
            for (Object bean : registry.values()) {
                if (type.isInstance(bean)) {
                    return bean;
                }
            }
            throw new IllegalStateException("No bean of type " + type.getName());
        }

        @Override
        public Object bean(String name) {
            if (!registry.containsKey(name)) {
                throw new IllegalStateException("No bean named " + name);
            }
            return registry.get(name);
        }

        @Override
        public Object bean(String name, Class<?> type) {
            Object bean = bean(name);
            if (!type.isInstance(bean)) {
                throw new IllegalStateException("Bean '" + name + "' 不是 " + type.getName());
            }
            return bean;
        }

        @Override
        public boolean contains(String name) {
            return registry.containsKey(name);
        }

        @Override
        public List<String> beanNames() {
            return new ArrayList<>(registry.keySet());
        }

        @Override
        public void registerSingleton(String name, Object instance) {
            registry.put(name, instance);
        }
    }

    // ==================== 测试源（普通类 + 注解方法，零 Spring） ====================

    static class DatabaseSource {
        @RegisterQueueConnection("database")
        public QueueDriver database() {
            return new StubDriver();
        }
    }

    static class DefaultSource {
        @RegisterQueueConnection(value = "redis", defaultConnection = true)
        public QueueDriver redis() {
            return new StubDriver();
        }
    }

    static class MultiConnectionSource {
        @RegisterQueueConnection("database")
        public QueueDriver database() {
            return new StubDriver();
        }

        @RegisterQueueConnection(value = "redis", defaultConnection = true)
        public QueueDriver redis() {
            return new StubDriver();
        }
    }

    // ==================== 测试用例 ====================

    private MapProvider provider;
    private QueueConnectionManager manager;

    @BeforeEach
    void setUp() {
        provider = new MapProvider();
        GlobalLookup.install(provider);
        manager = new QueueConnectionManager();
    }

    @AfterEach
    void tearDown() {
        GlobalLookup.uninstall();
    }

    @Test
    void testRegistersSingleConnection() {
        provider.registry.put("source", new DatabaseSource());
        new QueueConnectionRegistrar(manager).scan();

        assertTrue(manager.hasConnection("database"));
        assertTrue(manager.hasAnyConnection());
    }

    @Test
    void testDefaultConnectionFlagSetsDefault() {
        provider.registry.put("source", new DefaultSource());
        new QueueConnectionRegistrar(manager).scan();

        assertTrue(manager.hasConnection("redis"));
        assertEquals("redis", manager.getDefaultConnection(), "defaultConnection=true 应设为默认");
    }

    @Test
    void testMultipleConnectionsCoexist() {
        provider.registry.put("source", new MultiConnectionSource());
        new QueueConnectionRegistrar(manager).scan();

        assertTrue(manager.hasConnection("database"));
        assertTrue(manager.hasConnection("redis"));
        assertEquals("redis", manager.getDefaultConnection(), "defaultConnection 标记的连接为默认");
    }

    @Test
    void testScanIsIdempotent() {
        provider.registry.put("source", new DatabaseSource());
        QueueConnectionRegistrar registrar = new QueueConnectionRegistrar(manager);
        registrar.scan();
        int before = manager.connectionNames().size();
        registrar.scan(); // 幂等：不重复登记
        assertEquals(before, manager.connectionNames().size());
    }

    @Test
    void testNoAnnotationLeavesManagerEmpty() {
        provider.registry.put("unrelated", new Object());
        new QueueConnectionRegistrar(manager).scan();

        assertFalse(manager.hasAnyConnection(), "无注解方法时不应注册任何连接");
    }

    @Test
    void testRegisteredDriverResolvableByQueue() {
        provider.registry.put("source", new DatabaseSource());
        new QueueConnectionRegistrar(manager).scan();
        manager.mapQueue("log", "database");

        QueueDriver driver = manager.driverForQueue("log");
        assertSame(manager.driverForQueue("database"), driver);
    }
}
