package com.weacsoft.jaravel.vendor.core.queue;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式注册队列连接（connection），替代「全局唯一驱动」的 {@code @RegisterQueueDriver}。
 * <p>
 * 标注在 {@code @Configuration} 类的方法上，方法返回 {@link QueueDriver}。
 * {@code QueueConnectionRegistrar} 会在所有 Bean 初始化完成后扫描此注解，调用方法并把返回的
 * 驱动按 {@link #value()} 指定的名称注册为一个 <b>connection</b> 到 {@link QueueConnectionManager}。
 *
 * <h3>与 {@code @RegisterQueueDriver} 的区别</h3>
 * 旧注解强制全局唯一（一个应用只有一个队列后端）。本注解支持<b>多连接</b>：
 * database / redis 可同时注册为两个命名连接，再由「队列名 → connection」映射
 * （{@link QueueConnectionManager#mapQueue}）决定各队列落到哪个连接，对齐 Laravel
 * {@code config/queue.php} 的多连接 + 队列路由。
 *
 * <h3>使用示例</h3>
 * <pre>
 * &#64;Configuration
 * public class QueueConfig {
 *
 *     &#64;RegisterQueueConnection("database", defaultConnection = true)
 *     public QueueDriver databaseQueue(DataSource dataSource) {
 *         return new DatabaseQueueDriver(dataSource, "jobs", 1800);
 *     }
 *
 *     &#64;RegisterQueueConnection("redis")
 *     public QueueDriver redisQueue(RedisManager redis) {
 *         return new RedisQueueDriver(redis, "default", 1800, 7);
 *     }
 * }
 * </pre>
 *
 * @see QueueDriver
 * @see QueueConnectionManager
 * @see QueueConnectionRegistrar
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterQueueConnection {

    /**
     * 连接名，用于 {@code QueueConnectionManager.driverForQueue} 解析。
     */
    String value();

    /**
     * 是否设为默认连接。
     * <p>
     * 设为 {@code true} 时，等效于调用 {@link QueueConnectionManager#setDefaultConnection(String)}，
     * 未建立「队列名 → connection」映射的队列都走该连接。若多个注解同时标记，最后注册的生效。
     *
     * @return 是否为默认连接，默认 {@code false}
     */
    boolean defaultConnection() default false;
}