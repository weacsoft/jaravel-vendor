# queue-redis

Redis 队列驱动模块（零 Spring 依赖），对齐 Laravel `Illuminate\Queue\RedisQueue`。

## 功能

- **持久化任务存储**：任务以 JSON 存于 Redis（就绪 List + 延迟 ZSET + 预约 ZSET + 失败 List）
- **多实例消费**：RPOP 原子领取，同一任务只被一个实例获取
- **延迟执行**：`push(queue, payload, delayMs)` 到期自动迁移到就绪队列
- **重试机制**：预约超时（`retry-after`）未确认的任务自动回到就绪队列，`attempts` 递增
- **失败归档**：超过最大重试次数归档到失败队列，支持重试 / 删除 / 清理过期
- **键前缀跟随全局配置**：`jaravel.redis.options.prefix` 非空时前缀为 `<prefix>queue`，
  避免运维做命名空间隔离时队列落在隔离之外

## 配置（application.yml）

```yaml
jaravel:
  queue:
    redis:
      connection: ""                  # Redis 连接名，空 = jaravel.redis 默认连接
      retry-after: 1800               # 任务超时回收秒数，默认 1800
      failed-job-retention-days: 7    # 失败任务保留天数，默认 7
```

## 多连接用法

本驱动注册为队列连接 `redis`，与 `database` 连接并存：

```yaml
jaravel:
  queue:
    default-connection: database
    queue-connections:      # 队列名 -> connection 映射（一对多）
      log: database
      mail: redis
```

或代码声明：

```java
@RegisterQueueConnection("redis")
public QueueDriver redisQueue(RedisManager redis, QueueRedisProperties props) {
    return new RedisQueueDriver(redis, props.getConnection(),
            props.getRetryAfter(), props.getFailedJobRetentionDays());
}
```

实现 `ShouldQueue`（队列门槛）的监听器，队列名以接口 `queue()` 为准、接口未显式指定时由 `@QueueName("mail")` 补位，任务即落到 `mail -> redis` 映射的连接。

## Redis 数据结构

| 键 | 类型 | 说明 |
|---|---|---|
| `<prefix>:<queue>` | List | 就绪队列（LPUSH 入队 / RPOP 出队） |
| `<prefix>:<queue>:delayed` | ZSET | 延迟队列（score=到期时间戳） |
| `<prefix>:<queue>:reserved` | ZSET | 预约队列（score=预约超时时间戳） |
| `<prefix>:failed` | List | 失败队列（最新失败在前） |
| `<prefix>:seq` / `<prefix>:failed:seq` | String | 任务 / 失败任务 ID 序列 |
| `<prefix>:index` | Hash | jobId -> 队列名+成员（delete/release 定位） |

`<prefix>` 默认 `jaravel:queue`，配置了 `jaravel.redis.options.prefix` 时为 `<prefix>queue`。

## Spring 装配

Spring 装配在 springboot 模块 `vendor.springboot.queuedatabase.RedisQueueAutoConfiguration`：
仅当 redis 模块在类路径、容器有 `RedisManager` Bean 且显式选用（`jaravel.queue.driver=redis`
或 `jaravel.queue.default-connection=redis` / `queue-connections` 指向 redis）时，
注册连接 `redis` 并创建 `RedisQueueDriver`。

## 已知未验证项

- Lua 脚本的**原子语义本身**需要真实 Redis 环境验证；当前单元测试（8 例，mock
  RedisManager + RedisCommands）只覆盖调用的脚本、键与参数。