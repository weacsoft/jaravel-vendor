package com.weacsoft.jaravel.vendor.springboot.queuedatabase;

import com.weacsoft.jaravel.vendor.springboot.condition.OnDriverInUseCondition;

/**
 * 仅当<b>显式选用</b> redis 作为队列连接时才装配 Redis 队列相关 Bean。
 *
 * <h3>命中条件（0.1.4 多连接改造后扩展）</h3>
 * 任一满足即装配：
 * <ul>
 *   <li>{@code jaravel.queue.driver=redis}（单值键，旧语义保留）</li>
 *   <li>{@code jaravel.queue.default-connection=redis}（默认连接选 redis）</li>
 *   <li>{@code jaravel.queue.queue-connections.*} 任一队列映射指向 redis
 *       （映射式键前缀 {@code jaravel.queue.queue-connections.}，值等于 redis 即命中）</li>
 * </ul>
 *
 * <h3>不自动回退</h3>
 * redis 队列依赖 RedisManager，不在回退列表；缺失时应回退到 {@code sync}（内存队列）。
 * 因此本条件<b>不认缺省</b>。此前使用 {@code @ConditionalOnProperty(..., havingValue = "redis")}，
 * 现统一到 vendor 模块组的 {@link OnDriverInUseCondition} 原则：<b>安装 ≠ 启用，用上了才注册</b>。
 *
 * @see OnDriverInUseCondition
 */
public class OnRedisQueueDriverCondition extends OnDriverInUseCondition {

    public OnRedisQueueDriverCondition() {
        super("redis", "jaravel.queue.queue-connections.", null,
                "jaravel.queue.driver", "jaravel.queue.default-connection");
    }
}