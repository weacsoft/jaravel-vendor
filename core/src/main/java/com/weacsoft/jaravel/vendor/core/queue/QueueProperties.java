package com.weacsoft.jaravel.vendor.core.queue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 队列全局配置属性，前缀 {@code jaravel.queue}，对齐 Laravel {@code config/queue.php}（零 Spring 依赖）。
 * <p>
 * 多连接改造后承载三类配置：
 * <ol>
 *   <li><b>连接路由</b>：{@code defaultConnection}（默认连接，可配置不写死）＋
 *       {@code queueConnections}（队列名 → connection 映射，一对多）；</li>
 *   <li><b>worker 调优</b>：{@code queues}/{@code maxAttempts}/{@code retryDelayMs}/
 *       {@code pollIntervalMs}/{@code workerThreads}/{@code autoStart}；</li>
 *   <li><b>驱动门控（旧口径，保留兼容）</b>：{@code driver}。</li>
 * </ol>
 *
 * <pre>
 * jaravel:
 *   queue:
 *     default-connection: database      # 默认连接（可配置，不写死；未指定队列名的队列走它）
 *     queue-connections:                # 队列名 → connection 映射（一对多）
 *       log: database
 *       mail: redis
 *     queues: [default]                 # worker 守护的队列名
 *     max-attempts: 3
 *     retry-delay-ms: 1000
 *     poll-interval-ms: 1000
 *     worker-threads: 1
 *     auto-start: false
 *     driver: database                  # 驱动门控（database / redis / sync，旧口径保留）
 * </pre>
 * <p>
 * 数据库 / Redis 驱动的细分配置分别在 queue-database 模块的 {@code QueueDatabaseProperties}
 * （前缀 {@code jaravel.queue.database}）与 queue-redis 模块的 {@code QueueRedisProperties}
 * （前缀 {@code jaravel.queue.redis}）中。
 * <p>
 * <h3>解耦说明</h3>
 * 本类为纯 POJO（移除 {@code @ConfigurationProperties} 注解）；
 * Spring 宿主的属性绑定由 springboot 模块的队列自动装配以
 * {@code @Bean @ConfigurationProperties(prefix = "jaravel.queue")} 方式完成，
 * 字段与默认值保持不变。
 */
public class QueueProperties {

    // ==================== 驱动门控（旧口径，保留兼容） ====================

    private String driver = "sync";

    /**
     * @deprecated 多连接改造后由 {@link #defaultConnection} 与
     * {@code jaravel.queue.redis} 前缀下的连接名取代，仅为兼容旧配置保留。
     */
    @Deprecated
    private String redisConnection = "";

    private int failedJobRetentionDays = 7;

    // ==================== 连接路由（多连接） ====================

    /**
     * 默认连接名：未建立「队列名 → connection」映射、且任务未指定队列名
     * （实现 {@code ShouldQueue} 的监听器 {@code queue()} 返回默认值且无
     * {@code @QueueName} 补位）的队列走该连接。<b>可配置，不写死</b>；
     * 为空时由注册顺序决定（首个注册的连接自动成为默认）。
     */
    private String defaultConnection = "";

    /**
     * 队列名 → connection 名映射（一对多：多个队列可指向同一 connection）。
     * <p>
     * 与 {@code @RegisterQueueConnection}/{@code @QueueName} 注解注册互补：
     * 注解面向代码声明，本映射面向配置文件（对齐 Laravel {@code config/queue.php}
     * 的 {@code connections} + 队列路由思路）。
     */
    private Map<String, String> queueConnections = new LinkedHashMap<>();

    // ==================== worker 调优 ====================

    /** worker 守护的队列名列表。 */
    private List<String> queues = List.of("default");

    /** 单任务最大尝试次数。 */
    private int maxAttempts = 3;

    /** 失败重试延迟（毫秒）。 */
    private long retryDelayMs = 1000;

    /** 空轮询间隔（毫秒）。 */
    private long pollIntervalMs = 1000;

    /** 每个队列的 worker 线程数。 */
    private int workerThreads = 1;

    /** 应用启动时是否自动启动 worker。 */
    private boolean autoStart = false;

    // ==================== getter / setter ====================

    public String getDriver() { return driver; }
    public void setDriver(String driver) { this.driver = driver; }

    /** @deprecated 见字段注释。 */
    @Deprecated
    public String getRedisConnection() { return redisConnection; }

    /** @deprecated 见字段注释。 */
    @Deprecated
    public void setRedisConnection(String redisConnection) { this.redisConnection = redisConnection; }

    public int getFailedJobRetentionDays() { return failedJobRetentionDays; }
    public void setFailedJobRetentionDays(int failedJobRetentionDays) { this.failedJobRetentionDays = failedJobRetentionDays; }

    public String getDefaultConnection() { return defaultConnection; }
    public void setDefaultConnection(String defaultConnection) { this.defaultConnection = defaultConnection; }

    public Map<String, String> getQueueConnections() { return queueConnections; }
    public void setQueueConnections(Map<String, String> queueConnections) { this.queueConnections = queueConnections; }

    public List<String> getQueues() { return queues; }
    public void setQueues(List<String> queues) { this.queues = queues; }

    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }

    public long getRetryDelayMs() { return retryDelayMs; }
    public void setRetryDelayMs(long retryDelayMs) { this.retryDelayMs = retryDelayMs; }

    public long getPollIntervalMs() { return pollIntervalMs; }
    public void setPollIntervalMs(long pollIntervalMs) { this.pollIntervalMs = pollIntervalMs; }

    public int getWorkerThreads() { return workerThreads; }
    public void setWorkerThreads(int workerThreads) { this.workerThreads = workerThreads; }

    public boolean isAutoStart() { return autoStart; }
    public void setAutoStart(boolean autoStart) { this.autoStart = autoStart; }
}
