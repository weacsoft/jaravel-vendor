package com.weacsoft.jaravel.vendor.queue.redis;

/**
 * Redis 队列配置属性，前缀 {@code jaravel.queue.redis}，对齐 Laravel {@code config/queue.php} redis 段。
 * <pre>
 * jaravel:
 *   queue:
 *     redis:
 *       connection: ""                # Redis 连接名，空 = 默认连接（jaravel.redis 中的命名连接）
 *       retry-after: 1800             # 重试超时秒数（任务预约超时后被重新投递）
 *       failed-job-retention-days: 7  # 失败任务保留天数
 * </pre>
 * <p>
 * <b>独立于 SpringBoot</b>：纯 POJO，无 Spring 注解。SpringBoot 环境中经 springboot 模块
 * {@code vendor.springboot.queuedatabase.RedisQueueAutoConfiguration} 的
 * {@code @Bean @ConfigurationProperties} 方法完成绑定，并注册为队列连接 {@code redis}。
 */
public class QueueRedisProperties {

    /** Redis 连接名（对应 jaravel.redis.connections 中的命名连接），空 = 默认连接 */
    private String connection = "";

    /** 重试超时秒数，默认 1800（30 分钟） */
    private long retryAfter = 1800;

    /** 失败任务保留天数，默认 7 */
    private int failedJobRetentionDays = 7;

    public String getConnection() {
        return connection;
    }

    public void setConnection(String connection) {
        this.connection = connection;
    }

    public long getRetryAfter() {
        return retryAfter;
    }

    public void setRetryAfter(long retryAfter) {
        this.retryAfter = retryAfter;
    }

    public int getFailedJobRetentionDays() {
        return failedJobRetentionDays;
    }

    public void setFailedJobRetentionDays(int failedJobRetentionDays) {
        this.failedJobRetentionDays = failedJobRetentionDays;
    }
}