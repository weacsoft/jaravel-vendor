package com.weacsoft.jaravel.vendor.springboot.queuedatabase;

import com.weacsoft.jaravel.vendor.core.publish.PublishableRegistry;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueProperties;
import com.weacsoft.jaravel.vendor.queue.redis.QueueRedisProperties;
import com.weacsoft.jaravel.vendor.queue.redis.QueueRedisPublishableConfig;
import com.weacsoft.jaravel.vendor.queue.redis.RedisQueueDriver;
import com.weacsoft.jaravel.vendor.redis.RedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

/**
 * Redis 队列驱动自动装配（0.1.4 多连接改造）。
 * <p>
 * 驱动来自独立模块 <b>queue-redis</b>（{@link RedisQueueDriver} 位于
 * {@code com.weacsoft.jaravel.vendor.queue.redis}），与 queue-database 并存：
 * redis 以连接名 {@code redis} 注册进 {@link QueueConnectionManager}，
 * 不再带「全局唯一驱动」的 {@code @ConditionalOnMissingBean(QueueDriver.class)} 限制，
 * 也不再使用 {@code before = QueueDatabaseAutoConfiguration.class} 抢占顺序。
 * <p>
 * 仅当以下条件全部满足时启用：
 * <ul>
 *   <li>{@code queue-redis} 模块在类路径上（{@link RedisQueueDriver} 可加载）</li>
 *   <li>{@code redis} 模块在类路径上且容器中存在 {@link RedisManager} Bean</li>
 *   <li>显式选用 redis：{@code jaravel.queue.driver=redis}、
 *       {@code jaravel.queue.default-connection=redis} 或 {@code jaravel.queue.queue-connections}
 *       任一映射指向 redis（{@link OnRedisQueueDriverCondition}）</li>
 * </ul>
 * <p>
 * redis 为 optional 依赖，未引入时本配置类不会被加载（{@code @ConditionalOnClass} 保护），
 * 因此 {@link RedisManager} / {@link RedisQueueDriver} 的类引用不会引发 {@code NoClassDefFoundError}。
 */
@AutoConfiguration
@ConditionalOnClass({RedisManager.class, RedisQueueDriver.class, QueueRedisProperties.class})
@ConditionalOnBean(RedisManager.class)
@Conditional(OnRedisQueueDriverCondition.class)
public class RedisQueueAutoConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(RedisQueueAutoConfiguration.class);

    static {
        // 发布声明随装配注册（惯例：publishable 跟随模块自动装配，同 QueueDatabaseAutoConfiguration）
        PublishableRegistry.register(new QueueRedisPublishableConfig());
    }

    /**
     * Redis 队列配置 Bean，绑定 {@code jaravel.queue.redis.*}。
     *
     * @return Redis 队列配置
     */
    @Bean
    @ConfigurationProperties(prefix = "jaravel.queue.redis")
    @ConditionalOnMissingBean
    public QueueRedisProperties queueRedisProperties() {
        return new QueueRedisProperties();
    }

    /**
     * 注册 Redis 队列驱动（连接 {@code redis}）。
     *
     * <p>多连接改造：连接参数改读 {@link QueueRedisProperties}（{@code jaravel.queue.redis.*}），
     * {@code connection} 为空时回退兼容旧键 {@code jaravel.queue.redis-connection}（deprecated）。
     *
     * @param redisManager Redis 管理器
     * @param props        队列全局配置（failed-job-retention-days 与 deprecated redis-connection 回退用）
     * @param redisProps   Redis 队列配置
     * @return RedisQueueDriver 实例
     */
    @Bean
    @ConditionalOnMissingBean(RedisQueueDriver.class)
    public RedisQueueDriver redisQueueDriver(RedisManager redisManager,
                                             QueueProperties props,
                                             QueueRedisProperties redisProps) {
        String redisConnection = redisProps.getConnection();
        if (redisConnection == null || redisConnection.isEmpty()) {
            redisConnection = props.getRedisConnection();
        }
        logger.info("[queue] 使用 redis 驱动: connection={}, retryAfter={}s, failedRetention={}d",
                redisConnection == null || redisConnection.isEmpty() ? "default" : redisConnection,
                redisProps.getRetryAfter(), props.getFailedJobRetentionDays());
        return new RedisQueueDriver(redisManager, redisConnection,
                redisProps.getRetryAfter(), props.getFailedJobRetentionDays());
    }

    /**
     * redis 驱动连接注册器：所有单例就绪后，若 redis 驱动 Bean 与
     * {@link QueueConnectionManager} 同时存在，则以连接名 {@code redis}
     * 注册进管理器（database / redis 可并存，未命中映射的队列回落默认连接）。
     */
    @Bean
    public SmartInitializingSingleton redisQueueConnectionRegistrar(
            ObjectProvider<RedisQueueDriver> driverProvider,
            ObjectProvider<QueueConnectionManager> managerProvider) {
        return () -> {
            RedisQueueDriver driver = driverProvider.getIfAvailable();
            QueueConnectionManager manager = managerProvider.getIfAvailable();
            if (driver == null || manager == null) {
                return;
            }
            manager.addConnection("redis", driver);
            logger.info("[queue] redis 驱动已注册为连接 'redis'");
        };
    }
}