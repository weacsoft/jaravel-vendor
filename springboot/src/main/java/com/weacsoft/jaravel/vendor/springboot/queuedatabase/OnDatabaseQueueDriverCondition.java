package com.weacsoft.jaravel.vendor.springboot.queuedatabase;

import com.weacsoft.jaravel.vendor.springboot.condition.OnDriverInUseCondition;

/**
 * 仅当<b>显式选用</b> database 作为队列连接时才装配 {@link DatabaseQueueDriver}。
 *
 * <h3>命中条件（0.1.4 多连接改造后扩展）</h3>
 * 任一满足即装配：
 * <ul>
 *   <li>{@code jaravel.queue.driver=database}（单值键，旧语义保留）</li>
 *   <li>{@code jaravel.queue.default-connection=database}（默认连接选 database）</li>
 *   <li>{@code jaravel.queue.queue-connections.*} 任一队列映射指向 database
 *       （映射式键前缀 {@code jaravel.queue.queue-connections.}，值等于 database 即命中）</li>
 * </ul>
 *
 * <h3>不自动回退</h3>
 * database 队列依赖 DataSource，不在回退列表；缺失时应回退到 {@code sync}（内存队列）。
 * 因此本条件<b>不认缺省</b>。
 *
 * @see OnDriverInUseCondition
 */
public class OnDatabaseQueueDriverCondition extends OnDriverInUseCondition {

    public OnDatabaseQueueDriverCondition() {
        super("database", "jaravel.queue.queue-connections.", null,
                "jaravel.queue.driver", "jaravel.queue.default-connection");
    }
}