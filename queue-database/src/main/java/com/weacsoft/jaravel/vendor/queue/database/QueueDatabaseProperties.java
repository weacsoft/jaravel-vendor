package com.weacsoft.jaravel.vendor.queue.database;

/**
 * 数据库队列<b>驱动级</b>配置属性，前缀 {@code jaravel.queue.database}。
 * <p>
 * 0.1.4 多连接改造后只保留驱动级配置（任务表名、重试超时）；worker 调优键
 * （max-attempts / retry-delay-ms / poll-interval-ms / worker-threads / queues / auto-start）
 * 已上移到全局 {@code jaravel.queue.*}（{@link com.weacsoft.jaravel.vendor.core.queue.QueueProperties}），
 * 由所有 connection 共享。
 * <pre>
 * jaravel:
 *   queue:
 *     database:
 *       table: jobs                  # 任务表名
 *       retry-after: 1800            # 重试超时秒数（30 分钟）
 * </pre>
 * <p>
 * <b>独立于 SpringBoot</b>：纯 POJO，无 Spring 注解；{@code DatabaseQueueDriver} 直接消费。
 * SpringBoot 环境中经 springboot 模块
 * {@code vendor.springboot.queuedatabase.QueueDatabaseAutoConfiguration} 的
 * {@code @Bean @ConfigurationProperties} 方法完成绑定。
 */
public class QueueDatabaseProperties {

    /** 任务表名 */
    private String table = "jobs";

    /** 重试超时秒数 */
    private long retryAfter = 1800;

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public long getRetryAfter() {
        return retryAfter;
    }

    public void setRetryAfter(long retryAfter) {
        this.retryAfter = retryAfter;
    }
}