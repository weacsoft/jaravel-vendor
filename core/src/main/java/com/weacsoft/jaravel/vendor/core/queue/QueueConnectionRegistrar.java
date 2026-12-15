package com.weacsoft.jaravel.vendor.core.queue;

import com.weacsoft.jaravel.vendor.core.registrar.AnnotationDrivenRegistrar;

import java.lang.reflect.Method;

/**
 * 扫描 {@link RegisterQueueConnection} 注解方法，调用并把返回的 {@link QueueDriver}
 * 注册到 {@link QueueConnectionManager}（零 Spring 依赖）。
 * <p>
 * 继承 {@link AnnotationDrivenRegistrar}，宿主在 Bean 就绪后调用 {@link #scan()} 执行扫描，
 * 从宿主容器按类型解析方法参数后反射调用，将返回的驱动按 {@link RegisterQueueConnection#value()}
 * 指定的名称注册为一个 <b>connection</b>；{@link RegisterQueueConnection#defaultConnection()}
 * 为 {@code true} 时同时设为默认连接。
 *
 * <h3>与旧 {@code QueueDriverRegistrar}（{@code @RegisterQueueDriver}）的区别</h3>
 * <ul>
 *   <li>旧版强制全局唯一（一个应用一个队列后端），由 {@code SingletonRegistrar} 承载唯一性校验；</li>
 *   <li>本类继承 {@link AnnotationDrivenRegistrar}，<b>允许多连接共存</b>：database / redis
 *       可同时注册，再经「队列名 → connection」映射（{@link QueueConnectionManager#mapQueue}）
 *       路由各队列，对齐 Laravel {@code config/queue.php} 的多连接设计。</li>
 * </ul>
 *
 * <h3>设计说明</h3>
 * <ul>
 *   <li>产物不注册为 {@code @Bean}，因此 connection 名称不会与 Spring bean name 冲突</li>
 *   <li>方法参数从宿主容器按类型自动注入，行为与宿主 {@code @Bean} 方法一致</li>
 *   <li>定义于 core 模块，由各业务模块使用</li>
 * </ul>
 *
 * @see RegisterQueueConnection
 * @see QueueConnectionManager
 */
public class QueueConnectionRegistrar extends AnnotationDrivenRegistrar<RegisterQueueConnection> {

    private final QueueConnectionManager manager;

    public QueueConnectionRegistrar(QueueConnectionManager manager) {
        super(RegisterQueueConnection.class);
        this.manager = manager;
    }

    /**
     * 登记 {@link RegisterQueueConnection @RegisterQueueConnection} 方法返回的队列驱动。
     */
    @Override
    protected void register(Object result, Method method, RegisterQueueConnection annotation) {
        QueueDriver driver = requireType(result, QueueDriver.class, method);
        String name = annotation.value();

        manager.addConnection(name, driver);
        log.info("[queue] @RegisterQueueConnection 注册 connection: name={}, type={}{}",
                name, driver.getClass().getSimpleName(),
                annotation.defaultConnection() ? " (默认)" : "");

        if (annotation.defaultConnection()) {
            manager.setDefaultConnection(name);
            log.info("[queue] @RegisterQueueConnection 设置默认 connection: {}", name);
        }
    }
}
