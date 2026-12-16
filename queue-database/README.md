# queue-database

数据库队列驱动，对齐 Laravel `Illuminate\Queue` 的 database 连接。将任务持久化到 `jobs` 表，支持多实例消费、延迟执行、重试机制与失败队列（`failed_jobs`），用于事件监听器的异步队列处理。

> **0.1.4 多连接改造**：Redis 队列驱动已拆分为独立模块 **queue-redis**（`com.weacsoft.jaravel.vendor.queue.redis`），本模块只保留 database 驱动；队列分发与工作线程已泛化到 event 模块（`ConnectionQueueDispatcher` / `QueueWorker`），database 与 redis 以连接名注册进 `QueueConnectionManager` 并存，由「队列名 → connection」映射决定任务落到哪个连接。

## 依赖

- `core` — 基础设施（含 `core.lookup` BeanLookup SPI，监听器 bean 解析经此）
- `database` — SQL 执行（`JdbcExecutor`）与建表（`Schema`）
- `jackson-databind` — 任务负载 JSON 序列化
- `slf4j-api` — 日志

> **Spring 解耦**：本模块主源码零 Spring import（pom 不含
> `spring-jdbc` / `spring-context` 编译依赖，仅测试态保留 `spring-jdbc`）：
> `DatabaseQueueDriver` 的 SQL 采用原生 JDBC（沿用 `cache-database` 驱动模板），
> 监听器 bean 解析经 `core.lookup.BeanLookup` SPI；Spring 宿主接线见 `jaravel-springboot` 的
> `springboot.queuedatabase` / `springboot.queueconnection` 包（`ContextBeanProvider` 适配 `ApplicationContext`）。
> 队列分发（`ConnectionQueueDispatcher`）与工作线程（`QueueWorker`）位于 **event** 模块。

## 连接与驱动选择

0.1.4 起队列不再绑定单一驱动：每个驱动以**连接名**注册进 `QueueConnectionManager`（database / redis 可并存），「队列名 → connection」映射决定任务落到哪个连接，未命中映射的队列回落默认连接（对齐 Laravel `config/queue.php`）。

本模块提供 `database` 连接；`redis` 连接由 queue-redis 模块提供。

**按需注册（安装 ≠ 启用）**：`database` 驱动通过 `OnDatabaseQueueDriverCondition` **严格按需**装配——仅当用户显式选用 database（`jaravel.queue.driver=database`、`jaravel.queue.default-connection=database` 或任一 `jaravel.queue.queue-connections.*` 指向 database）且存在 `DataSource` Bean 时才创建。sync 始终作为无驱动时的内存回退（`EventDispatcher` 降级 `QueueManager`，不创建数据库表）。

## 核心接口

### QueueDriver

队列驱动接口（core 模块），对齐 Laravel `Illuminate\Contracts\Queue\Queue`。抽象队列存储后端，含失败队列方法（对齐 `failed_jobs`）。

```java
public interface QueueDriver {
    // 队列操作
    long push(String queueName, String payload);                 // 推送任务立即执行
    long push(String queueName, String payload, long delayMs);   // 延迟推送任务
    QueuedJob pop(String queueName);                              // 弹出一个到期任务（多实例竞争）
    void delete(long jobId);                                       // 标记成功，删除任务
    void release(long jobId);                                      // 标记失败，释放锁以便重试
    void release(long jobId, long delayMs);                       // 标记失败，释放锁并设置重试延迟
    int size(String queueName);                                    // 待处理任务数
    void clear(String queueName);                                  // 清空队列

    // 失败队列（对齐 Laravel failed_jobs）
    void fail(long jobId, String queue, String payload, int attempts, String exception); // 归档到失败队列
    List<QueuedJob> getFailedJobs();                              // 查询失败任务（最新失败在前）
    void retryFailedJob(long failedJobId);                        // 重试失败任务（对齐 queue:retry）
    void deleteFailedJob(long failedJobId);                       // 删除失败任务（对齐 queue:forget）
    void clearFailedJobs();                                       // 清空失败任务（对齐 queue:flush）
}
```

### DatabaseQueueDriver

数据库队列驱动实现。将任务持久化到 `jobs` 表，使用基于 `reserved_at` 的乐观锁实现多实例抢占式消费。失败任务归档到 `failed_jobs` 表。**不会自动建表**：需通过 `artisan queue:table` 命令或手动调用 `createTable()` 方法创建表。

```java
public class DatabaseQueueDriver implements QueueDriver {
    public DatabaseQueueDriver(DataSource dataSource, String table, long retryAfterSeconds);
    public DatabaseQueueDriver(DataSource dataSource, String table, long retryAfterSeconds, int failedJobRetentionDays);
    public DatabaseQueueDriver(DataSource dataSource, String table, String failedTable,
                               long retryAfterSeconds, int failedJobRetentionDays);
    public void purgeOldFailedJobs();  // 清理超过保留天数的失败任务（对齐 queue:prune-failed-jobs）
}
```

### QueuedJob

队列任务实体（core 模块），对齐 Laravel `Illuminate\Queue\Jobs\DatabaseJob`。失败任务也包装为本类，此时 `getException()` 携带失败异常信息，`getId()` 为失败任务 ID。

```java
public class QueuedJob {
    public long getId();             // 任务 ID（失败任务场景为失败任务 ID）
    public String getQueue();
    public String getPayload();      // JSON 序列化的监听器 + 事件数据
    public int getAttempts();
    public long getReservedAt();
    public long getAvailableAt();    // 失败任务场景为失败时间
    public long getCreatedAt();
    public String getException();    // 失败异常信息（仅失败任务非 null）
}
```

> 队列消费由 event 模块的 `QueueWorker`（后台 Bean）承担，分发由 `ConnectionQueueDispatcher` 承担，均不在本模块。

## 配置

```yaml
jaravel:
  queue:
    driver: sync                    # 兼容旧键：sync（默认，内存队列）| database | redis
    default-connection: database   # 默认连接（未指定队列名的队列走它，0.1.4）
    queue-connections:             # 队列名 -> connection 映射（一对多，0.1.4）
      log: database
      mail: redis
    queues: [default]              # worker 消费的队列名列表
    max-attempts: 3                # 最大重试次数
    retry-delay-ms: 1000           # 重试延迟毫秒
    poll-interval-ms: 1000         # 轮询间隔毫秒
    worker-threads: 1              # 每队列工作线程数
    auto-start: false              # 是否自动启动 worker（默认 false）
    failed-job-retention-days: 7   # 失败任务保留天数
    database:
      table: jobs                  # 任务表名
      retry-after: 1800            # 重试超时秒数（30 分钟）
```

### 数据库表结构

需通过 `artisan queue:table` 命令生成迁移文件后执行 `artisan migrate` 创建（建表经迁移模块 `Schema.createIfAbsent`：方言感知的存在性检查后再生成建表语句），对齐 Laravel `jobs` / `failed_jobs` 表：

```sql
CREATE TABLE jobs (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  queue VARCHAR(255) NOT NULL,
  payload LONGTEXT NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  reserved_at BIGINT NULL,
  available_at BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  INDEX jobs_queue_index (queue)
);

CREATE TABLE failed_jobs (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  queue VARCHAR(255) NOT NULL,
  payload LONGTEXT NOT NULL,
  exception LONGTEXT,
  attempts INT NOT NULL DEFAULT 0,
  failed_at BIGINT NOT NULL,
  INDEX failed_jobs_queue_index (queue)
);
```

### artisan queue:table 命令

使用 database 队列驱动前，需先执行建表命令：

```bash
java -jar app.jar artisan queue:table
```

该命令调用 `DatabaseQueueDriver.createTable()` 创建任务表和失败任务表（经迁移模块 `Schema.createIfAbsent`：方言感知的存在性检查后再生成建表语句，不手写 `CREATE TABLE IF NOT EXISTS`），并创建队列索引。也可手动调用 `createTable()` 方法：

```java
@Autowired
private DatabaseQueueDriver queueDriver;

queueDriver.createTable();  // 创建 jobs 和 failed_jobs 表
```

> **重要**：`DatabaseQueueDriver` **不会在构造时自动建表**。使用 database 队列驱动前，必须先执行 `artisan queue:table` 命令或手动调用 `createTable()` 方法。

## 使用示例

### 多连接（database + redis 并存）

```yaml
jaravel:
  queue:
    default-connection: database
    queue-connections:
      log: database
      mail: redis
    redis:
      connection: ""            # Redis 连接名，空 = RedisManager 默认连接
      retry-after: 1800
      failed-job-retention-days: 7
```

```java
// 队列门槛：监听器须实现 ShouldQueue 接口才入队（仅标 @QueueName 不实现接口 = 同步执行）
// 队列名以接口 queue() 为准；接口未显式指定时由 @QueueName 补位
@QueueName("log")
public class LogListener implements Listener<LogEvent>, ShouldQueue { ... }

@QueueName("mail")
public class MailListener implements Listener<MailEvent>, ShouldQueue { ... }
```

### 失败任务管理

```java
@Autowired
private DatabaseQueueDriver queueDriver;

// 查看失败任务（最新失败在前，QueuedJob.getException() 携带异常信息）
List<QueuedJob> failed = queueDriver.getFailedJobs();

// 重试一个失败任务（重新入队并从失败队列移除，对齐 queue:retry）
queueDriver.retryFailedJob(failedJobId);

// 删除一个失败任务（对齐 queue:forget）
queueDriver.deleteFailedJob(failedJobId);

// 清空所有失败任务（对齐 queue:flush）
queueDriver.clearFailedJobs();
```

### 手动推送任务

```java
@Autowired
private DatabaseQueueDriver queueDriver;

public void dispatchAsync(String queueName, Object listener, Object event) {
    Map<String, Object> payload = Map.of(
        "listenerClass", listener.getClass().getName(),
        "eventClass", event.getClass().getName(),
        "eventData", event
    );
    String json = objectMapper.writeValueAsString(payload);
    queueDriver.push(queueName, json);          // 立即执行
    queueDriver.push(queueName, json, 5 * 60 * 1000L);  // 延迟 5 分钟
}
```

## 自动装配

> **说明**：本模块的 driver 层不含 Spring（见上方「依赖」节的 Spring 解耦注记）；
> 装配条件类 `OnDatabaseQueueDriverCondition` / `OnRedisQueueDriverCondition`
> 位于 `jaravel-springboot` 的 `springboot.queuedatabase` 包
> （避免 springboot → queue-database 反向形成循环依赖；条件逻辑不变）。
> 队列分发与工作线程已泛化到 event 模块（`ConnectionQueueDispatcher` / `QueueWorker`），
> Spring 接线见 `springboot` 模块的 `queueconnection` / `queuedatabase` 包。

通过 `@AutoConfiguration` 注册，自动配置类在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 中声明：

- `QueueConnectionAutoConfiguration`（`vendor.springboot.queueconnection`）：连接管理器 / 注册器 / 分发器 / worker 装配
- `RedisQueueAutoConfiguration`（先处理）：受 `@Conditional(OnRedisQueueDriverCondition.class)` 约束，仅当
  `redis` 在类路径、存在 `RedisManager` bean、且显式选用 redis（`jaravel.queue.driver=redis` /
  `default-connection=redis` / 任一 `jaravel.queue.queue-connections.*` 指向 redis）时注册 `RedisQueueDriver`（queue-redis 模块），
  并在单例就绪后以连接名 `redis` 注册进 `QueueConnectionManager`
- `QueueDatabaseAutoConfiguration`：受 `@Conditional(OnDatabaseQueueDriverCondition.class)` 约束，仅当
  显式选用 database（`jaravel.queue.driver=database` / `default-connection=database` / 任一 `jaravel.queue.queue-connections.*` 指向 database）
  且存在 `DataSource` bean 时注册 `DatabaseQueueDriver`，并在单例就绪后以连接名 `database` 注册进 `QueueConnectionManager`
- database / redis 可并存（多连接）；显式选用任一驱动时都不再命中时，`EventDispatcher` 使用内存队列（`QueueManager`），不会创建数据库表

创建的 bean：
- `DatabaseQueueDriver` — 数据库队列驱动（按连接名 `database` 注册进 `QueueConnectionManager`）
- `QueueWorker`（event 模块）— 多连接队列工作线程，由后台 Bean 承担消费。框架**不提供** `artisan queue:work` 命令（与 Laravel 不同）；生产环境设置 `jaravel.queue.auto-start=true` 随应用启动 worker，或业务方自行注入 `QueueWorker` 调用其启动方法。
- `ConnectionQueueDispatcher`（event 模块）— 多连接持久化队列分发器（`@ConditionalOnMissingBean(QueueDispatcher.class)`），桥接 event 模块