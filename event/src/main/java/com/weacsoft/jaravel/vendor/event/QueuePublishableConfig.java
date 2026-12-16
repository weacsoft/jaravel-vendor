package com.weacsoft.jaravel.vendor.event;

import com.weacsoft.jaravel.vendor.core.publish.PublishableConfig;

/**
 * queue 模块的可发布配置类模板，由 {@code artisan vendor:publish --tag=queue} 发布。
 * <p>
 * 发布后在业务工程生成 {@code config/QueueConfig.java}，
 * 内含多连接注册（{@code @RegisterQueueConnection}）与队列路由示例，
 * 对齐 Laravel {@code config/queue.php} 的 connections + 队列路由。
 * <p>
 * 置于 {@code event} 基础模块（队列原始功能所在），不依赖 {@code queue-database}，
 * 因此只要引入框架基础（starter）即可发布队列配置，无需引入额外的驱动模块。
 */
public class QueuePublishableConfig implements PublishableConfig {

    @Override
    public String tag() {
        return "queue";
    }

    @Override
    public String className() {
        return "QueueConfig";
    }

    @Override
    public String description() {
        return "队列多连接注册与队列路由（@RegisterQueueConnection / @QueueName）";
    }

    @Override
    public String source(String basePackage) {
        return "package " + basePackage + ".config;\n"
                + "\n"
                + "import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;\n"
                + "import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;\n"
                + "import com.weacsoft.jaravel.vendor.core.queue.RegisterQueueConnection;\n"
                + "import org.springframework.context.annotation.Configuration;\n"
                + "import org.springframework.context.annotation.PostConstruct;\n"
                + "\n"
                + "/**\n"
                + " * 队列多连接配置，对齐 Laravel config/queue.php。\n"
                + " * <p>\n"
                + " * 由 {@code artisan vendor:publish --tag=queue} 发布生成，可自由修改。\n"
                + " *\n"
                + " * <h3>多连接模型</h3>\n"
                + " * <ol>\n"
                + " *   <li>每个 {@link QueueDriver} 以名称注册为一个 <b>connection</b>（如 database、redis），\n"
                + " *       用 {@code @RegisterQueueConnection(\"名称\")} 声明，支持多连接共存；</li>\n"
                + " *   <li>{@code defaultConnection = true} 的连接为默认连接（可配置，不写死）；</li>\n"
                + " *   <li>「队列名 → connection」映射为<b>一对多</b>：多个队列可指向同一 connection；</li>\n"
                + " *   <li>监听器须实现 {@link ShouldQueue} 接口（队列门槛），队列名以接口 queue() 为准，接口未显式指定时用 {@code @QueueName(\"队列名\")} 补位，都没有时走默认 connection。</li>\n"
                + " * </ol>\n"
                + " *\n"
                + " * <h3>yaml 配置键（application.yml）</h3>\n"
                + " * <pre>\n"
                + " * jaravel:\n"
                + " *   queue:\n"
                + " *     default-connection: database      # 默认连接（可配置，不写死）\n"
                + " *     queue-connections:                # 队列名 -> connection 映射（一对多）\n"
                + " *       log: database\n"
                + " *       mail: redis\n"
                + " *     queues: [default]                # worker 守护的队列名\n"
                + " *     max-attempts: 3\n"
                + " *     retry-delay-ms: 1000\n"
                + " *     poll-interval-ms: 1000\n"
                + " *     worker-threads: 1\n"
                + " *     auto-start: false\n"
                + " * </pre>\n"
                + " *\n"
                + " * <h3>数据库表要求</h3>\n"
                + " * 使用 database 连接时需要 {@code jobs} 与 {@code failed_jobs} 两张表，\n"
                + " * 执行 {@code artisan queue:table} 生成迁移后再 {@code artisan migrate}。\n"
                + " */\n"
                + "@Configuration\n"
                + "public class QueueConfig {\n"
                + "\n"
                + "    private final QueueConnectionManager queueConnectionManager;\n"
                + "\n"
                + "    public QueueConfig(QueueConnectionManager queueConnectionManager) {\n"
                + "        this.queueConnectionManager = queueConnectionManager;\n"
                + "    }\n"
                + "\n"
                + "    // 注册 database 连接并设为默认（多个连接可同时注册，互不冲突）\n"
                + "    //\n"
                + "    // @RegisterQueueConnection(value = \"database\", defaultConnection = true)\n"
                + "    // public QueueDriver databaseQueue(DataSource dataSource) {\n"
                + "    //     return new DatabaseQueueDriver(dataSource, \"jobs\", 1800);\n"
                + "    // }\n"
                + "    //\n"
                + "    // @RegisterQueueConnection(\"redis\")\n"
                + "    // public QueueDriver redisQueue(RedisManager redis) {\n"
                + "    //     return new RedisQueueDriver(redis, \"default\", 1800, 7);\n"
                + "    // }\n"
                + "\n"
                + "    // 「队列名 -> connection」映射（一对多）：也可改用 yaml 的 jaravel.queue.queue-connections\n"
                + "    @PostConstruct\n"
                + "    public void mapQueues() {\n"
                + "        // queueConnectionManager.mapQueue(\"log\", \"database\");\n"
                + "        // queueConnectionManager.mapQueue(\"mail\", \"redis\");\n"
                + "    }\n"
                + "}\n";
    }
}
