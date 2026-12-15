package com.weacsoft.jaravel.vendor.core.queue;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 队列连接管理器：维护多个命名 {@link QueueDriver}（connection）与「队列名 → connection」映射，
 * 对齐 Laravel {@code config/queue.php} 的多连接设计。
 * <p>
 * 与 {@code LockProviderManager} / {@code CacheManager} 同构：多种注册方式共存，
 * 注解声明优先，产物不进 Spring 容器，只存入本 Manager 的内部注册表。
 *
 * <h3>注册方式</h3>
 * <ol>
 *   <li><b>注解声明式</b>（推荐）：通过 {@link RegisterQueueConnection @RegisterQueueConnection} 声明</li>
 *   <li><b>编程式</b>：直接调用 {@link #addConnection(String, QueueDriver)} / {@link #mapQueue(String, String)}</li>
 * </ol>
 *
 * <h3>解析规则（对齐 Laravel）</h3>
 * <ul>
 *   <li>每个 {@link QueueDriver} 以名称注册为一个 <b>connection</b>（如 {@code database}、{@code redis}）；</li>
 *   <li>{@code defaultConnection} 为默认连接（可配置，不写死），未命中映射的队列走它；</li>
 *   <li>「队列名 → connection」映射为<b>一对多</b>：多个队列可指向同一 connection，
 *       一个队列也可改指向不同 connection；</li>
 *   <li>队列名解析：先查映射，未命中回落 {@code defaultConnection}。</li>
 * </ul>
 */
public class QueueConnectionManager {

    private static final Logger logger = LoggerFactory.getLogger(QueueConnectionManager.class);

    /** 已注册的连接：name -> QueueDriver，进程级共享，线程安全 */
    private final Map<String, QueueDriver> connections = new ConcurrentHashMap<>();

    /** 队列名 -> connection 名映射（一对多） */
    private final Map<String, String> queueConnections = new ConcurrentHashMap<>();

    /** 默认连接名（可配置，不写死；未配置时为空串表示「尚未指定」） */
    private volatile String defaultConnection = "";

    /**
     * 注册一个命名连接（connection）。
     *
     * @param name   连接名，如 {@code database}、{@code redis}
     * @param driver 该连接的队列驱动
     */
    public void addConnection(String name, QueueDriver driver) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("队列连接名不能为空");
        }
        if (driver == null) {
            throw new IllegalArgumentException("队列连接 '" + name + "' 的驱动不能为 null");
        }
        connections.put(name, driver);
        // 首个连接自动成为默认连接（若尚未指定）
        if (defaultConnection.isEmpty()) {
            defaultConnection = name;
            logger.info("[queue] 连接 '{}' 成为默认连接（首个注册）", name);
        }
        logger.info("[queue] 注册队列连接: name={}, driver={}", name, driver.getClass().getSimpleName());
    }

    /**
     * 设置默认连接名。
     *
     * @param name 连接名
     */
    public void setDefaultConnection(String name) {
        this.defaultConnection = name == null ? "" : name;
        logger.info("[queue] 默认队列连接设为: {}", this.defaultConnection);
    }

    /**
     * @return 默认连接名（未指定时为空串）
     */
    public String getDefaultConnection() {
        return defaultConnection;
    }

    /**
     * 建立「队列名 → connection」映射（一对多：多个队列可指向同一 connection）。
     *
     * @param queueName    队列名
     * @param connectionName connection 名
     */
    public void mapQueue(String queueName, String connectionName) {
        if (queueName == null || queueName.isEmpty()) {
            throw new IllegalArgumentException("队列名不能为空");
        }
        if (connectionName == null || connectionName.isEmpty()) {
            throw new IllegalArgumentException("队列 '" + queueName + "' 的目标连接名不能为空");
        }
        queueConnections.put(queueName, connectionName);
        logger.info("[queue] 队列连接映射: queue={} -> connection={}", queueName, connectionName);
    }

    /**
     * 解析队列名对应的连接名：先查映射，未命中回落默认连接。
     *
     * @param queueName 队列名
     * @return 连接名；未指定默认连接且无映射时返回空串
     */
    public String resolveConnection(String queueName) {
        String mapped = queueName == null ? null : queueConnections.get(queueName);
        if (mapped != null && !mapped.isEmpty()) {
            return mapped;
        }
        return defaultConnection;
    }

    /**
     * 解析队列名对应的队列驱动：连接名 → 连接驱动。
     * <p>
     * 未注册任何连接时返回 {@code null}（调用方据此降级为内存 / sync 队列）。
     *
     * @param queueName 队列名
     * @return 队列驱动；无可用驱动返回 {@code null}
     */
    public QueueDriver driverForQueue(String queueName) {
        String connection = resolveConnection(queueName);
        if (connection == null || connection.isEmpty()) {
            return null;
        }
        QueueDriver driver = connections.get(connection);
        if (driver == null) {
            logger.warn("[queue] 队列 '{}' 解析到未注册的连接 '{}'，降级为内存队列", queueName, connection);
        }
        return driver;
    }

    /**
     * 检查是否注册了指定名称的连接。
     *
     * @param name 连接名
     * @return 已注册返回 true
     */
    public boolean hasConnection(String name) {
        return name != null && connections.containsKey(name);
    }

    /**
     * 是否注册了任意连接（用于判定持久化队列是否可用）。
     *
     * @return 至少一个连接返回 true
     */
    public boolean hasAnyConnection() {
        return !connections.isEmpty();
    }

    /**
     * @return 所有已注册连接名
     */
    public Set<String> connectionNames() {
        return Set.copyOf(connections.keySet());
    }

    /**
     * @return 所有已建立映射的队列名
     */
    public Set<String> queueNames() {
        return Set.copyOf(queueConnections.keySet());
    }

    /**
     * 批量建立「队列名 → connection」映射（来自配置文件 {@code jaravel.queue.queue-connections}）。
     * <p>
     * 与 {@link #mapQueue(String, String)} 等价，仅作为配置灌入的便捷入口；
     * 映射为<b>一对多</b>：多个队列可指向同一 connection。
     *
     * @param mappings 队列名 → connection 名
     */
    public void mapQueues(Map<String, String> mappings) {
        if (mappings == null || mappings.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : mappings.entrySet()) {
            mapQueue(entry.getKey(), entry.getValue());
        }
    }
}