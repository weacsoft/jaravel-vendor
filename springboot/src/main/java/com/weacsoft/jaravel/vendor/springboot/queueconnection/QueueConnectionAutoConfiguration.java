package com.weacsoft.jaravel.vendor.springboot.queueconnection;

import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionRegistrar;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import com.weacsoft.jaravel.vendor.core.queue.QueueProperties;
import com.weacsoft.jaravel.vendor.event.ConnectionQueueDispatcher;
import com.weacsoft.jaravel.vendor.event.QueueDispatcher;
import com.weacsoft.jaravel.vendor.event.QueueWorker;
import com.weacsoft.jaravel.vendor.springboot.core.ContextBeanProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 队列多连接自动装配：连接管理器、注册器、分发器与工作线程。
 * <p>
 * 0.1.4 多连接改造后，队列不再绑定单一驱动：每个 {@link QueueDriver} 以名称注册为一个
 * <b>connection</b>（如 {@code database}、{@code redis}），「队列名 → connection」映射
 * （如 {@code "log" -> "database"}）决定任务落到哪个连接，未命中映射的队列回落默认连接。
 * 对齐 Laravel {@code config/queue.php} 的多连接设计。
 *
 * <h3>注册的 Bean</h3>
 * <ul>
 *   <li>{@link QueueProperties}：{@code jaravel.queue.*} 全局配置（default-connection /
 *       queue-connections / worker 调优键）</li>
 *   <li>{@link QueueConnectionManager}：连接注册表（构造时灌入配置的默认连接与队列映射）</li>
 *   <li>{@link QueueConnectionRegistrar}：扫描 {@code @RegisterQueueConnection} 注解方法，
 *       经 {@code SmartInitializingSingleton} 在所有单例就绪后触发</li>
 *   <li>{@link ConnectionQueueDispatcher}：桥接 event 模块，由 {@code EventDispatcher}
 *       经 {@code ObjectProvider<QueueDispatcher>} 自动注入</li>
 *   <li>{@link QueueWorker}：多连接工作线程，{@code jaravel.queue.auto-start=true} 时自动启动</li>
 * </ul>
 *
 * <h3>类加载守卫</h3>
 * event 模块的 {@link ConnectionQueueDispatcher} / {@link QueueWorker} 与 database / redis 驱动
 * 各自是可选依赖：外层类级 {@code @ConditionalOnClass} 只引用 core 类型（方法签名不出现可选
 * 模块类型，保证类加载安全），event 桥接 beans 放在带自身类级守卫的内部配置类中，
 * 沿用 springboot 模块既有惯例（如 AutoConfigurationGuardSmokeTest 的教训）。
 *
 * <h3>配置项</h3>
 * <pre>
 * jaravel:
 *   queue:
 *     default-connection: database   # 默认连接（未指定队列名的队列走它）
 *     queue-connections:             # 队列名 -> connection 映射（一对多）
 *       log: database
 *       mail: redis
 *     queues: [default]              # worker 消费的队列名列表
 *     max-attempts: 3                # 最大重试次数
 *     retry-delay-ms: 1000           # 重试延迟毫秒
 *     poll-interval-ms: 1000         # 轮询间隔毫秒
 *     worker-threads: 1              # 每队列工作线程数
 *     auto-start: false              # 应用启动时是否自动拉起 worker
 * </pre>
 */
@AutoConfiguration
@ConditionalOnClass({QueueConnectionManager.class, QueueDriver.class, QueueProperties.class})
public class QueueConnectionAutoConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(QueueConnectionAutoConfiguration.class);

    /**
     * 队列全局配置 Bean，绑定 {@code jaravel.queue.*}。
     * <p>
     * 从 {@code QueueDatabaseAutoConfiguration} 移入（多连接改造）：worker 调优键与
     * 连接/映射键都属于全局配置，与具体驱动模块解耦。
     */
    @Bean
    @ConfigurationProperties(prefix = "jaravel.queue")
    @ConditionalOnMissingBean
    public QueueProperties queueProperties() {
        return new QueueProperties();
    }

    /**
     * 队列连接管理器：构造时灌入 {@code jaravel.queue} 配置的默认连接与「队列名 → connection」映射。
     * <p>
     * 注解注册的连接（{@code @RegisterQueueConnection}）由各驱动装配/注册器扫描后追加。
     */
    @Bean
    @ConditionalOnMissingBean
    public QueueConnectionManager queueConnectionManager(QueueProperties props) {
        QueueConnectionManager manager = new QueueConnectionManager();
        String defaultConnection = props.getDefaultConnection();
        if (defaultConnection != null && !defaultConnection.isBlank()) {
            manager.setDefaultConnection(defaultConnection);
        }
        manager.mapQueues(props.getQueueConnections());
        return manager;
    }

    /**
     * 注册 {@link QueueConnectionRegistrar}，扫描 {@code @RegisterQueueConnection}
     * 注解方法并把返回的驱动注册为命名 connection（允许多连接共存）。
     */
    @Bean
    @ConditionalOnMissingBean
    public QueueConnectionRegistrar queueConnectionRegistrar(QueueConnectionManager manager) {
        return new QueueConnectionRegistrar(manager);
    }

    /**
     * 队列连接注册器扫描触发：所有单例初始化完成后执行 {@code @RegisterQueueConnection}
     * 扫描（扫描与 Spring 生命周期解耦，由宿主按原有时序显式触发）。
     */
    @Bean
    public SmartInitializingSingleton queueConnectionRegistrarScanner(QueueConnectionRegistrar registrar) {
        return registrar::scan;
    }

    /**
     * event 桥接配置类：分发器与工作线程。
     * <p>
     * event 模块是可选依赖（springboot 不强制传递），类级守卫保证未引入时整类跳过。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ConnectionQueueDispatcher.class, QueueWorker.class})
    static class EventQueueBridgeConfiguration {

        /**
         * 多连接持久化队列分发器 bean，桥接 event 模块。
         * <p>
         * 实现 {@link QueueDispatcher}，由 {@code EventDispatcher} 通过
         * {@code ObjectProvider<QueueDispatcher>} 自动注入，把实现 {@code ShouldQueue}
         * 的监听器事件按队列名（接口 {@code queue()} 为准、{@code @QueueName} 补位）
         * 分发到对应 connection 的驱动。
         */
        @Bean
        @ConditionalOnMissingBean(QueueDispatcher.class)
        public ConnectionQueueDispatcher connectionQueueDispatcher(
                QueueConnectionManager manager, ApplicationContext applicationContext) {
            logger.info("[queue] 注册 ConnectionQueueDispatcher，桥接 event 模块到队列连接");
            return new ConnectionQueueDispatcher(manager, new ContextBeanProvider(applicationContext));
        }

        /**
         * 多连接队列工作线程 bean，消费所有已注册 connection 的任务。
         * <p>
         * 仅当 {@code jaravel.queue.auto-start=true} 时自动启动；worker 调优键
         * （max-attempts / retry-delay-ms / poll-interval-ms / worker-threads / queues）
         * 来自 {@code jaravel.queue.*}，与驱动无关。
         */
        @Bean
        @ConditionalOnMissingBean(QueueWorker.class)
        public QueueWorker queueWorker(QueueConnectionManager manager,
                                       ApplicationContext applicationContext,
                                       QueueProperties props) {
            QueueWorker worker = new QueueWorker(
                    manager,
                    new ContextBeanProvider(applicationContext),
                    props.getQueues(),
                    props.getMaxAttempts(),
                    props.getRetryDelayMs(),
                    props.getPollIntervalMs(),
                    props.getWorkerThreads()
            );
            if (props.isAutoStart()) {
                worker.start();
            }
            return worker;
        }
    }
}