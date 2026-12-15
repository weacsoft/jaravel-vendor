package com.weacsoft.jaravel.vendor.queue.database;

import com.weacsoft.jaravel.vendor.core.publish.PublishableConfig;

/**
 * queue-database 模块的可发布配置类模板，
 * 由 {@code artisan vendor:publish --tag=queue-database} 发布。
 * <p>
 * 发布后在业务工程生成 {@code config/QueueDatabaseConfig.java}，
 * 内含 {@code jaravel.queue.database.*} 驱动级配置项说明与多连接注册示例。
 */
public class QueueDatabasePublishableConfig implements PublishableConfig {

    @Override
    public String tag() {
        return "queue-database";
    }

    @Override
    public String className() {
        return "QueueDatabaseConfig";
    }

    @Override
    public String description() {
        return "数据库队列驱动配置（jobs 表、重试超时）";
    }

    @Override
    public String source(String basePackage) {
        return "package " + basePackage + ".config;\n"
                + """

                import com.weacsoft.jaravel.vendor.queue.database.QueueDatabaseProperties;
                import org.springframework.beans.factory.ObjectProvider;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                import java.util.LinkedHashMap;

                /**
                 * 数据库队列驱动配置，对齐 Laravel config/queue.php 的 database 连接。
                 * <p>
                 * 由 {@code artisan vendor:publish --tag=queue-database} 发布生成，可自由修改。
                 *
                 * <h3>配置项（application.yml）</h3>
                 * <pre>
                 * jaravel:
                 *   queue:
                 *     default-connection: database      # 默认连接（未写 @QueueName 的队列走它）
                 *     queue-connections:                # 队列名 -> connection 映射（一对多）
                 *       log: database
                 *     max-attempts: 3                   # 最大重试次数
                 *     retry-delay-ms: 1000              # 重试延迟毫秒
                 *     poll-interval-ms: 1000            # 轮询间隔毫秒
                 *     worker-threads: 1                 # 每队列工作线程数
                 *     queues: [default]                 # 要消费的队列名列表
                 *     auto-start: false                 # 应用启动时是否自动拉起 worker
                 *     database:
                 *       table: jobs                     # 队列表名，默认 jobs
                 *       retry-after: 1800               # 任务超时回收秒数，默认 1800
                 * </pre>
                 *
                 * <h3>说明</h3>
                 * <ul>
                 *   <li>database 驱动以连接名 {@code database} 注册进 QueueConnectionManager，
                 *       与 redis 等连接并存；用 {@code @RegisterQueueConnection("database")} 可自定义注册。</li>
                 *   <li>worker 调优键（max-attempts 等）是全局的，位于 {@code jaravel.queue.*}，
                 *       不再放在 {@code jaravel.queue.database.*} 下。</li>
                 *   <li>本类只读取配置生成一份快照，<b>不会</b>覆盖框架自动装配的连接。</li>
                 *   <li>建表可用 {@code artisan queue:table} 生成迁移。</li>
                 *   <li>删除本文件不影响启动。</li>
                 * </ul>
                 */
                @Configuration
                public class QueueDatabaseConfig {

                    /**
                     * 数据库队列生效配置快照。
                     *
                     * @param databaseProvider QueueDatabaseProperties 提供者（模块未启用时为空）
                     * @return 解析后的配置键值对
                     */
                    @Bean
                    public LinkedHashMap<String, Object> queueDatabaseConfigMetadata(
                            ObjectProvider<QueueDatabaseProperties> databaseProvider) {
                        LinkedHashMap<String, Object> metadata = new LinkedHashMap<>();
                        QueueDatabaseProperties database = databaseProvider.getIfAvailable();
                        if (database == null) {
                            metadata.put("jaravel.queue.database", "未装配（database 队列未启用）");
                            return metadata;
                        }
                        metadata.put("jaravel.queue.database.table", database.getTable());
                        metadata.put("jaravel.queue.database.retry-after", database.getRetryAfter());
                        return metadata;
                    }
                }
                """;
    }
}