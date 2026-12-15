package com.weacsoft.jaravel.vendor.springboot.queuedatabase;

import com.weacsoft.jaravel.vendor.core.publish.PublishableRegistry;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import com.weacsoft.jaravel.vendor.queue.database.DatabaseQueueDriver;
import com.weacsoft.jaravel.vendor.queue.database.QueueDatabaseMigrationPublishable;
import com.weacsoft.jaravel.vendor.queue.database.QueueDatabaseProperties;
import com.weacsoft.jaravel.vendor.queue.database.QueueDatabasePublishableConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

import javax.sql.DataSource;

/**
 * 数据库队列驱动自动装配（多连接改造后）。
 * <p>
 * 0.1.4 多连接改造：本类不再持有全局唯一的 {@link QueueDriver} 相关 beans
 * （QueueDriverHolder / QueueDriverRegistrar / worker / dispatcher 已删除，
 * 由 {@code vendor.springboot.queueconnection.QueueConnectionAutoConfiguration}
 * 与 {@code RedisQueueAutoConfiguration} 接管）。本类只做两件事：
 * <ul>
 *   <li>绑定 {@code jaravel.queue.database.*} 驱动级配置（table / retry-after）；</li>
 *   <li>条件装配 {@link DatabaseQueueDriver} Bean，并在单例就绪后以连接名
 *       {@code database} 注册进 {@link QueueConnectionManager}。</li>
 * </ul>
 * 不再存在「redis 不可用回退 database」逻辑：redis 与 database 各自独立按需装配，
 * 无驱动时 EventDispatcher 自动降级为内存队列（sync）。
 *
 * <p>配置项：
 * <pre>
 * jaravel:
 *   queue:
 *     default-connection: database   # 默认连接（可配置，不写死）
 *     database:
 *       table: jobs
 *       retry-after: 1800
 * </pre>
 *
 * <b>建表</b>：使用 database 连接前需先执行 {@code artisan queue:table} 创建
 * jobs/failed_jobs 表，或手动调用 {@link DatabaseQueueDriver#createTable()}。
 */
@AutoConfiguration
@ConditionalOnClass({QueueDriver.class, QueueDatabaseProperties.class, DatabaseQueueDriver.class})
public class QueueDatabaseAutoConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(QueueDatabaseAutoConfiguration.class);

    /**
     * 数据库队列配置 Bean，绑定 {@code jaravel.queue.database.*} 配置。
     * <p>
     * {@link QueueDatabaseProperties} 为纯 POJO（保留在 queue-database 模块，
     * {@code DatabaseQueueDriver} 直接消费），经此 {@code @Bean @ConfigurationProperties} 完成绑定。
     *
     * @return 数据库队列配置
     */
    @Bean
    @ConfigurationProperties(prefix = "jaravel.queue.database")
    @ConditionalOnMissingBean
    public QueueDatabaseProperties queueDatabaseProperties() {
        return new QueueDatabaseProperties();
    }

    /**
     * 数据库队列驱动 bean。
     * <p>
     * 仅当显式选用 database 连接（{@code jaravel.queue.driver=database}、
     * {@code default-connection=database} 或 {@code queue-connections} 指向 database）
     * 且存在 {@link DataSource} 时创建。多连接共存：不再带
     * {@code @ConditionalOnMissingBean(QueueDriver.class)} 全局唯一限制。
     */
    @Bean
    @ConditionalOnBean(DataSource.class)
    @Conditional(OnDatabaseQueueDriverCondition.class)
    public DatabaseQueueDriver databaseQueueDriver(DataSource dataSource,
                                                   QueueDatabaseProperties dbProps,
                                                   com.weacsoft.jaravel.vendor.core.queue.QueueProperties props) {
        // 数据源解析顺序（0.1.3 对齐 cache/storage）：先 database 模块 ConnectionManager，再回退 Spring DataSource
        DataSource resolved = com.weacsoft.jaravel.vendor.database.ConnectionManager.defaultRawDataSource();
        if (resolved == null) {
            resolved = dataSource;
        }
        logger.info("[queue] 使用 database 驱动: table={}", dbProps.getTable());
        return new DatabaseQueueDriver(resolved, dbProps.getTable(),
                dbProps.getRetryAfter(), props.getFailedJobRetentionDays());
    }

    /**
     * database 驱动连接注册器：所有单例就绪后，若 database 驱动 Bean 与
     * {@link QueueConnectionManager} 同时存在，则以连接名 {@code database}
     * 注册进管理器（成为首个连接时自动为默认连接，之后由
     * {@code jaravel.queue.default-connection} 配置覆盖）。
     */
    @Bean
    public SmartInitializingSingleton databaseQueueConnectionRegistrar(
            ObjectProvider<DatabaseQueueDriver> driverProvider,
            ObjectProvider<QueueConnectionManager> managerProvider) {
        return () -> {
            DatabaseQueueDriver driver = driverProvider.getIfAvailable();
            QueueConnectionManager manager = managerProvider.getIfAvailable();
            if (driver == null || manager == null) {
                return;
            }
            manager.addConnection("database", driver);
            logger.info("[queue] database 驱动已注册为连接 'database'");
        };
    }

    static {
        PublishableRegistry.register(new QueueDatabasePublishableConfig());
        // 0.1.3：注册迁移发布声明（vendor:publish --tag=migrations / --tag=queue-database）。
        // 本类已被 @ConditionalOnClass(DatabaseQueueDriver.class) 守卫，
        // QueueDatabaseMigrationPublishable 与驱动同属 queue-database 模块，加载安全。
        PublishableRegistry.register(new QueueDatabaseMigrationPublishable());
    }
}