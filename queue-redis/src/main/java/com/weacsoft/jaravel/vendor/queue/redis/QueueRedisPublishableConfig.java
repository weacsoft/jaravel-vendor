package com.weacsoft.jaravel.vendor.queue.redis;

import com.weacsoft.jaravel.vendor.core.publish.PublishableConfig;

/**
 * queue-redis 模块的可发布配置类模板，
 * 由 {@code artisan vendor:publish --tag=queue-redis} 发布。
 * <p>
 * 发布后在业务工程生成 {@code config/QueueRedisConfig.java}，
 * 内含 {@code jaravel.queue.redis.*} 配置项说明与多连接注册示例。
 */
public class QueueRedisPublishableConfig implements PublishableConfig {

    @Override
    public String tag() {
        return "queue-redis";
    }

    @Override
    public String className() {
        return "QueueRedisConfig";
    }

    @Override
    public String description() {
        return "Redis 队列驱动配置（连接、重试超时、失败任务保留）";
    }

    @Override
    public String source(String basePackage) {
        return "package " + basePackage + ".config;\n"
                + """

                import com.weacsoft.jaravel.vendor.queue.redis.QueueRedisProperties;
                import org.springframework.beans.factory.ObjectProvider;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                import java.util.LinkedHashMap;

                /**
                 * Redis 队列配置，对齐 Laravel config/queue.php 的 redis 连接。
                 * <p>
                 * 由 {@code artisan vendor:publish --tag=queue-redis} 发布生成，可自由修改。
                 *
                 * <h3>配置项（application.yml）</h3>
                 * <pre>
                 * jaravel:
                 *   queue:
                 *     default-connection: database      # 默认连接（未写 @QueueName 的队列走它）
                 *     queue-connections:                # 队列名 -> connection 映射（一对多）
                 *       log: database
                 *       mail: redis
                 *     redis:
                 *       connection: ""                  # Redis 连接名，空 = jaravel.redis 默认连接
                 *       retry-after: 1800               # 任务超时回收秒数，默认 1800
                 *       failed-job-retention-days: 7    # 失败任务保留天数，默认 7
                 * </pre>
                 *
                 * <h3>说明</h3>
                 * <ul>
                 *   <li>Redis 队列驱动以连接名 {@code redis} 注册进 QueueConnectionManager，
                 *       与 database 连接并存；用 {@code @RegisterQueueConnection("redis")} 可自定义注册。</li>
                 *   <li>本类只读取配置生成一份快照，<b>不会</b>覆盖框架自动装配的连接。</li>
                 *   <li>删除本文件不影响启动。</li>
                 * </ul>
                 */
                @Configuration
                public class QueueRedisConfig {

                    /**
                     * Redis 队列生效配置快照。
                     *
                     * @param provider QueueRedisProperties 提供者（模块未启用时为空）
                     * @return 解析后的配置键值对
                     */
                    @Bean
                    public LinkedHashMap<String, Object> queueRedisConfigMetadata(
                            ObjectProvider<QueueRedisProperties> provider) {
                        LinkedHashMap<String, Object> metadata = new LinkedHashMap<>();
                        QueueRedisProperties properties = provider.getIfAvailable();
                        if (properties == null) {
                            metadata.put("jaravel.queue.redis", "未装配（未引入 queue-redis 或未启用 redis 队列）");
                            return metadata;
                        }
                        metadata.put("jaravel.queue.redis.connection", properties.getConnection());
                        metadata.put("jaravel.queue.redis.retry-after", properties.getRetryAfter());
                        metadata.put("jaravel.queue.redis.failed-job-retention-days",
                                properties.getFailedJobRetentionDays());
                        return metadata;
                    }
                }
                """;
    }
}