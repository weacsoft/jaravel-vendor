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
 * <b>前提</b>：监听器必须同时实现 {@link ShouldQueue} 接口——注解只补位队列名，
 * 不构成入队门槛；未实现接口的监听器（即使标注本注解）一律同步执行，不入队。
 * 队列名到 connection 的映射由配置或 Provider 注册完成（如 {@code "log" -> "database"}，
 * 见 {@code jaravel.queue.queue-connections} 或 {@code @RegisterQueueConnection} +
 * {@code QueueConnectionManager#mapQueue}）；<b>未指定队列名</b>的监听器走默认 connection。
 *
 * <h3>派发优先级（接口为主、注解为辅）</h3>
 * {@link EventDispatcher} 按以下顺序决策监听器的执行方式：
 * <ol>
 *   <li><b>门槛</b>：只有实现 {@link ShouldQueue} 接口的监听器才入队（对齐 Laravel：
 *       「不标记不走队列」）；仅标注 {@code @QueueName} 而未实现接口的监听器同步执行，不入队；</li>
 *   <li>实现接口的监听器，队列名<b>以接口为准</b>：{@code queue()} 返回非默认值
 *       （非 {@code "default"}）→ 用接口值（<b>接口为主</b>）；</li>
 *   <li>接口未显式指定（{@code queue()} 返回默认 {@code "default"}）且类上有本注解 →
 *       用注解值补位（<b>注解为辅</b>）；</li>
 *   <li>都没有 → 用 {@code "default"}；</li>
 *   <li>未实现接口但全局 {@code queueEnabled} 开启 → 异步投递到默认队列；否则同步执行。</li>
 * </ol>
 * <b>注意</b>：实现接口的监听器是显式标记，不受 {@code queueEnabled} 门控；
 * 未实现接口的监听器受 {@code queueEnabled} 门控（开启入默认队列、关闭同步执行）。
 *
 * <h3>使用示例</h3>
 * <pre>
 * &#64;Component
 * &#64;ListensTo(UserRegistered.class)
 * &#64;QueueName("log")        // 接口未重写 queue()，由本注解补位队列名
 * public class LogUserRegistered implements Listener&lt;UserRegistered&gt;, ShouldQueue {
 *     &#64;Override
 *     public void handle(UserRegistered event) { ... }
 * }
 * </pre>
 * <p>
 * 接口显式指定队列名时，注解不生效（接口为主）：
 * <pre>
 * &#64;Component
 * &#64;ListensTo(UserRegistered.class)
 * &#64;QueueName("log")        // 被接口 queue()="mail" 覆盖，不生效
 * public class NotifyUserRegistered implements Listener&lt;UserRegistered&gt;, ShouldQueue {
 *     &#64;Override
 *     public String queue() { return "mail"; }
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
