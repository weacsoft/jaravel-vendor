package com.weacsoft.jaravel.vendor.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 队列名注解，对齐 Laravel「队列名指定」的替代方案：用注解声明监听器所属的队列名，
 * 而非在业务代码里硬编码字符串。
 * <p>
 * 标注在实现了 {@link Listener} 的类上，声明该监听器投递到的<b>队列名</b>。
 * 队列名到 connection 的映射由配置或 Provider 注册完成（如 {@code "log" -> "database"}，
 * 见 {@code jaravel.queue.queue-connections} 或 {@code @RegisterQueueConnection} +
 * {@code QueueConnectionManager#mapQueue}）；<b>未标注本注解</b>的监听器走默认 connection。
 *
 * <h3>派发优先级</h3>
 * {@link EventDispatcher} 按以下优先级决策监听器的执行方式：
 * <ol>
 *   <li>标注 {@code @QueueName} 且全局 {@code queueEnabled} 开启 → 异步投递到注解指定的队列（<b>优先级最高</b>）；</li>
 *   <li>实现 {@link ShouldQueue} → 异步投递到 {@code queue()} 返回的队列（显式标记，不受 {@code queueEnabled} 门控）；</li>
 *   <li>全局 {@code queueEnabled} → 异步投递到默认队列；</li>
 *   <li>否则 → 同步执行。</li>
 * </ol>
 * <b>注意</b>：全局 {@code queueEnabled} 关闭时，{@code @QueueName} 监听器不投递队列，
 * 与无注解监听器一致同步执行——队列功能整体关闭后不再悄悄入队。
 *
 * <h3>使用示例</h3>
 * <pre>
 * &#64;Component
 * &#64;ListensTo(UserRegistered.class)
 * &#64;QueueName("log")
 * public class LogUserRegistered implements Listener&lt;UserRegistered&gt; {
 *     &#64;Override
 *     public void handle(UserRegistered event) { ... }
 * }
 * </pre>
 * 配合配置 {@code jaravel.queue.queue-connections.log=database}，
 * 该监听器的任务会经 {@code log} 队列路由到 {@code database} 连接。
 *
 * @see QueueDispatcher
 * @see ShouldQueue
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
public @interface QueueName {

    /**
     * @return 队列名，如 {@code "log"}；到 connection 的映射由配置或 Provider 注册
     */
    String value();
}
