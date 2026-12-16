package com.weacsoft.jaravel.vendor.event;

/**
 * 标记监听器应通过队列异步执行，对齐 Laravel 的 ShouldQueue。
 * <b>本接口是唯一的队列门槛</b>：实现此接口的监听器才会入队（不受全局
 * {@code queueEnabled} 门控），未实现的监听器一律同步执行——即使标注了
 * {@link QueueName} 注解也不入队（「不标记不走队列」）。
 * <p>
 * 队列名解析「接口为主、注解为辅」：{@link #queue()} 返回非默认值时以接口为准；
 * 返回默认 {@code "default"} 时由 {@link QueueName} 注解补位。
 * {@link #delay()} 仅由接口提供（注解无延迟语义）。
 */
public interface ShouldQueue {

    /**
     * 队列名称，默认为 "default"。
     * <b>接口为主</b>：返回非默认值时以本方法为准（此时 {@link QueueName} 不生效）；
     * 返回默认值时由 {@link QueueName} 补位。
     *
     * @return 队列名称
     */
    default String queue() {
        return "default";
    }

    /**
     * 延迟执行毫秒数，默认为 0
     *
     * @return 延迟毫秒数
     */
    default long delay() {
        return 0;
    }
}
