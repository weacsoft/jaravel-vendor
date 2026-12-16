# 模块注册、依赖回退与发布配置

本文档说明 jaravel-vendor 各模块的**注解式注册机制**、**模块间依赖与回退策略**、
**artisan / migration 使用要求**以及**数据库表要求**。

> 与代码不一致处，以代码为准。

---

## 一、注解式注册机制

### 1.1 注解一览

| 注解 | 所属模块 | 产物类型 | 多实例 | 说明 |
|------|---------|---------|-------|------|
| `@RegisterGuard` | auth | `GuardDefinition` | ✅ 命名多实例 | 守卫，`defaultGuard = true` 设为默认 |
| `@RegisterProvider` | auth | `UserProvider` | ✅ 命名多实例 | 用户提供者 |
| `@RegisterSessionStore` | session | `SessionStore` | ❌ **全局唯一** | Session 存储（归属 session 模块） |
| `@RegisterCacheStore` | cache | `CacheStore` | ✅ 命名多实例 | 缓存 store，`defaultStore = true` 设为默认 |
| `@RegisterDisk` | storage | `DiskDefinition` / `Filesystem` | ✅ 命名多实例 | 文件磁盘，`defaultDisk = true` 设为默认 |
| `@RegisterConnection` | database | `GaarasonDataSource` | ✅ 命名多实例 | 数据源连接 |
| `@RegisterQueueDriver` | core（queue-database 使用） | `QueueDriver` | ❌ 全局唯一（**已废弃**） | 队列驱动（旧「唯一驱动」注册，0.1.4 起被 `@RegisterQueueConnection` 取代，保留至后续版本移除） |
| `@RegisterQueueConnection` | core（queue-database / queue-redis 使用） | `QueueDriver` | ✅ 命名多实例（connection） | 队列连接，`defaultConnection = true` 设为默认；队列名经「队列名 → connection」映射路由（见 §3.8） |
| `@RegisterCommand` | artisan | `ArtisanCommand` | ✅ 命名多实例 | Artisan 命令（通过 CommandRegistrar 注册到 ArtisanApplication，不作为 Spring Bean） |
| `@RegisterDirective` | jblade | `Handler` / `Condition` | ✅ 命名多实例 | Blade 自定义指令 |
| `@RegisterView` | jblade | `View` | ✅ 命名多实例 | 自定义视图 |
| `@RegisterLockProvider` | core | `LockProvider` | ✅ 命名多实例 | 分布式锁提供者，`defaultProvider = true` 设为默认 |
| `@RegisterSchedule` | schedule | 定时任务 | ✅ 命名多实例 | 定时任务注册 |

**jwt 模块没有自己的注解**：它提供 `JwtGuardDriver`，通过 auth 的
`@RegisterGuard("api")` + `GuardDefinition.of("jwt", "users")` 接入，
避免同一概念存在两套注册表。

### 1.2 命名多实例 vs 全局唯一

**命名多实例**（guard / provider / cache store / disk / directive / view）：
一个应用可注册任意多个不同名字的实例，通过名称选用，同名后注册者覆盖先注册者。

**全局唯一**（SessionStore）：这类组件语义上只能有一个
（如：会话存储于何处）。框架**强制唯一性**，
扫描到多个时**启动直接报错**，避免隐式歧义。

> **queue 的多连接例外**：队列驱动曾是「全局唯一」，0.1.4 起改为**多连接**设计——
> 每个驱动以名称注册为一个 connection（`@RegisterQueueConnection("database")`），
> database / redis 可并存；「队列名 → connection」映射（`jaravel.queue.queue-connections.*`）
> 决定任务落到哪个连接，未命中映射的队列回落默认连接（对齐 Laravel `config/queue.php`）。

需要覆盖框架默认时，使用 `override = true`：

```java
@RegisterSessionStore(override = true)   // 优先生效
public SessionStore mySessionStore() { ... }
```

同时存在多个 `override = true` 仍会报错。

### 1.3 注册优先级

以 SessionStore 为例（其他单实例组件同理）：

1. `@RegisterSessionStore(override = true)` 注解方法
2. `@RegisterSessionStore` 注解方法
3. 容器中已有的 `SessionStore` Bean（兼容旧的 `@Bean` 写法）
4. 回退默认：`CookieSessionStore`（Servlet HttpSession）

对命名多实例组件，**注解式注册优先于配置式注册**（如 `jaravel.storage.disks`），
同名时注解覆盖配置。

### 1.4 底层实现

位于 `core` 模块 `com.weacsoft.jaravel.vendor.core.registrar` 包：

| 类 | 用途 |
|----|------|
| `AnnotationDrivenRegistrar<A>` | 单注解扫描注册基类，提供 `beforeScan()` / `register()` / `afterScan()` 钩子 |
| `SingletonRegistrar<A, T>` | 单实例注册基类，在上者基础上增加唯一性校验与 `applyFallback()` 回退 |
| `AnnotationScanner` | 扫描工具，供需扫描**多种注解**或**控制扫描顺序**的场景使用 |
| `RegistrarException` | 注册异常（重复注册、返回类型不匹配、方法调用失败） |

扫描使用 `getMethods()` 而非 `getDeclaredMethods()`，
以正确处理 CGLIB 代理的 `@Configuration` 类与继承自父类的注解方法。

---

## 二、模块依赖与回退策略

### 2.1 总原则

**core 是唯一强依赖**，其余模块之间遵循"**有则使用，无则回退默认**"。
默认实现通常采用**内存方式**（如 queue 的 sync）或**文件方式**（如 storage 的 local）。

### 2.2 驱动型模块：安装 ≠ 启用

把依赖放进 classpath 只表示"可用"，不表示"启用"。
只有用户显式选用（或按默认回退规则选用）了该驱动，才进行注册和配置；否则完全静默。

以下**所有驱动**统一通过 core 的 `OnDriverInUseCondition`（仅依赖 `spring-context`）
判定，子类声明"驱动名 + 配置键"即可：

| 驱动模块 | 驱动名 | 启用条件（满足其一） | 未启用时 |
|---------|-------|-------------------|---------|
| **session-redis** | `redis` | `jaravel.session.driver: redis` | 不装配，Session 回退 `CookieSessionStore` |
| **redis-cache** | `redis` | 任一 `jaravel.cache.stores.*.driver: redis` | 不装配，不连接 Redis |
| **cache 的 database 驱动** | `database` | 任一 `jaravel.cache.stores.*.driver: database` | 不装配，无需数据源 |
| **queue-redis** | `redis` | `jaravel.queue.driver: redis` / `jaravel.queue.default-connection: redis` / 任一 `jaravel.queue.queue-connections.*: redis` | 不装配，回退 `sync` |
| **queue-database** | `database` | `jaravel.queue.driver: database` / `jaravel.queue.default-connection: database` / 任一 `jaravel.queue.queue-connections.*: database` | 不装配，回退 `sync` |
| **auth (session 守卫)** | `session` | 任一 `jaravel.auth.guards.*.driver: session` 或**未写 driver（默认回退）** | —（自身即默认回退） |
| **auth (jwt 守卫)** | `jwt` | 任一 `jaravel.auth.guards.*.driver: jwt` | 不装配（**JWT 不在默认回退之列**） |
| **storage (local 磁盘)** | `local` / `public` | 任一 `jaravel.storage.disks.*.driver: local` 或**未写 driver（默认回退）** | —（自身即默认回退） |
| **storage (database 磁盘)** | `database` | 任一 `jaravel.storage.disks.*.driver: database` | 不装配 |

每个驱动模块还提供一个**覆盖开关**（优先级最高）：

```yaml
jaravel:
  session:
    redis:
      auto-register: true     # true=强制启用；false=强制关闭；不配置=按 driver 自动判定
  cache:
    redis:
      auto-register: false
```

> **不要用 `@ConditionalOnBean(DataSource.class)` 之类判断驱动是否可用。**
> 正确做法是**运行时惰性解析**：先查 jaravel 的注册表，再回退 Spring 容器。

### 2.3 功能型模块：默认启用

不需要外部资源的**功能模块**（wire、storage 的 local、schedule、captcha、
plugin-* 等）默认启用，通过 `jaravel.<模块>.enabled: false` 关闭。

> **发布配置独立于运行开关**：各模块的 `PublishableConfig` 注册在独立的
> `*PublishAutoConfiguration` 中，**不受 `jaravel.<模块>.enabled` 控制**。

### 2.4 数据源解析顺序：先框架，后 Spring

任何需要数据源的模块（cache 的 database 驱动、migration、storage 的 database 磁盘）
都**不直接依赖 Spring 的 `DataSource` Bean**，而是按以下顺序在**运行时**解析：

1. **jaravel `ConnectionManager` 注册表** —— 由 `@RegisterConnection` 声明的连接；
2. **Spring 容器** —— 同名 Bean → 主 `DataSource` Bean。

默认连接：标记了 `@RegisterConnection(defaultConnection = true)` 的连接即为默认连接；
若一个都没标记，则第一个注册的连接自动成为默认连接。
该默认连接会以 `JaravelDataSource`（惰性委托）的形式注册为 Spring Bean。

### 2.5 各模块回退矩阵

| 模块 | 有依赖时 | 无依赖时的回退 |
|------|---------|--------------|
| **cache** | `redis`（引入 redis-cache 并选用）/ `database`（选用且有连接）/ `file` | **array 内存驱动**（进程内，重启丢失） |
| **storage** | `database` 磁盘（有连接，自动建表） | **local 文件驱动**，根目录 `storage/app` |
| **queue** | 引入 queue-redis + `driver=redis` / queue-database + `driver=database`（0.1.4 起支持多连接并存，队列名可映射到任一连接） | **sync 同步模式**，任务在当前线程立即执行 |
| **session** | 引入 session-redis **且** `driver=redis` → `RedisSessionStore`（多机同步） | **CookieSessionStore**（Servlet HttpSession） |
| **auth** | 引入 jwt → `jwt` 守卫驱动可用（严格按需） | 仅 `session` 守卫驱动（写了 guards 但未写 driver 时默认回退为 session） |
| **artisan** | 引入 artisan → 各模块注册各自命令 | **不注册任何命令**，不影响 HTTP 服务 |
| **migration** | 引入 migration → `migrate` 系列命令可用 | 无连接时仅告警，**不阻断启动** |
| **schedule** | 引入 redis → Redis 分布式锁防多机重复执行 | 单机执行，无锁 |
| **model-cache** | 引入 cache → 模型查询缓存生效 | 不缓存，直接查库 |

### 2.6 artisan 的可选性

artisan 在各模块的 pom 中均为 `optional`。模块注册命令的方式是
`@RegisterCommand` 注解（对齐 `@RegisterGuard` / `@RegisterDisk` 等模式）：

- **引入了 artisan** → `@ConditionalOnClass(ArtisanCommand.class)` 条件满足，
  `*ArtisanAutoConfiguration` 类被装配，其中的 `@RegisterCommand` 方法被
  `CommandRegistrar` 扫描，命令实例注册到 `ArtisanApplication` 内部注册表
  （**不作为 Spring Bean**）
- **没引入 artisan** → 相关 `*ArtisanAutoConfiguration` 不装配，
  `@RegisterCommand` 方法不被扫描，模块其余功能照常工作

### 2.7 vendor:publish 的可选依赖处理

`PublishableConfig` 接口定义在 **core** 而非 artisan，因此各模块声明可发布配置
**无需依赖 artisan**。`vendor:publish` 命令通过
`ObjectProvider<PublishableConfig>` 收集，收集不到时提示"没有可发布的配置"而非报错。

---

### 2.8 `starter` 聚合清单与依赖方向（0.1.3 起）

`starter` 是「开箱装配」聚合包，当前聚合 **13 个** jaravel 模块（已按「契约 / 实现 / 存储」分层）：

| 层 | 模块 | 说明 |
|---|---|---|
| 基础 | `core`、`http`、`springboot`、`event`、`artisan` | 内核、HTTP/路由、Spring 装配、事件、命令 |
| 认证（契约） | `auth` | `AuthManager` + 契约 + `@RegisterGuard`；**不依赖** `session`，缺实现时回退内置空守卫 |
| 认证（实现） | `auth-session` | 把 auth 标准落到 Session 存储（`SessionGuard` / `SessionGuardDriver`） |
| 会话（存储） | `session` | `SessionStore` 契约 + `CookieSessionStore` + `@RegisterSessionStore`（依赖 `core` + `http`） |
| 数据/资源 | `database`、`migration`、`cache`、`storage`、`schedule` | 数据源与查询、迁移、缓存、文件存储、定时任务 |

**依赖方向（不可倒置）**：
- `auth-session → auth + session`（实现依赖两侧契约）
- `session → core + http`（**`auth` 不依赖 `session`**：仅引入 `auth` 的应用不会连带装配 Session 组件）
- `session-redis → session`（存储实现，**不在 starter 内**，按需引入）

> `auth` 默认守卫驱动为 `session`：若 `starter` 中排除了 `auth-session`，`AuthManager` 会回退到内置
> 空守卫（`check()` 始终 false）并打印一次性 WARN；**显式声明了其它无人支持的 driver 则直接抛错**
> （避免把配置错误静默变成「始终未登录」）。

---

## 三、artisan 命令与数据库表要求

> **重要**：以下要求**仅在使用对应功能时才需要满足**。
> 不使用 artisan、不使用 migration 也能正常运行框架。
>
> **设计原则（0.1.3 起）**：建表统一走迁移能力，推荐工作流对齐 Laravel：
>
> `artisan vendor:publish --tag=migrations` → `artisan migrate`
>
> 三个数据库驱动模块（storage-database / cache-database / queue-database）把各自需要的表结构
> **打包为内置迁移 Java 源文件**，`vendor:publish --tag=migrations` 一条命令发布到业务工程迁移目录
> （落点与包名由 `jaravel.artisan.make.*` 决定，包名自动重写为工程迁移包，发布后直接可编译，
> 已存在的文件默认跳过、`--force` 覆盖），然后 `artisan migrate` 完成建表。
> 单模块发布用 `--tag=storage-database` / `--tag=cache-database` / `--tag=queue-database`。
>
> **备选工作流**：`xxx:table` 命令（`storage:table`、`cache:table`、`queue:table`）
> **不直接建表**，而是生成一个迁移 Java 文件（生成到与 `vendor:publish` 相同的迁移目录，
> 由 `jaravel.artisan.make.*` 配置），随后执行 `artisan migrate` 即可建表。
> `xxx:table` 适合需要自定义表名/前缀/列名的场景。

### 3.1 storage 模块

**artisan 命令**（需引入 artisan）：`storage:table`

**数据库表要求**：仅在使用 `database` 磁盘驱动时需要。
使用 `local`（默认）时**不需要任何数据库**。

`database` 磁盘采用**分片存储**，需要两张表，表名前缀由 `tablePrefix`
配置决定（默认 `storage_`，即 `storage_file` 与 `storage_file_chunk`）。

> **注意**：执行 `artisan storage:table` 会在工程迁移目录（`jaravel.artisan.make.output-dir/<base-package>/database/migrations`，
> 与 `vendor:publish --tag=migrations` 落点一致）下生成一个迁移文件，
> 包含 `storage_file` 和 `storage_file_chunk` 两张表的建表代码。随后执行 `artisan migrate` 即可创建表。
> 磁盘首次使用时**不再自动建表**，需先执行迁移。

### 3.2 queue-database 模块

**artisan 命令**（需引入 artisan）：`queue:table`

**数据库表要求**：仅在 `driver=database` 时需要。
使用 `sync`（默认回退）或 `redis` 时**不需要数据库**。

> **注意**：执行 `artisan queue:table` 会在工程迁移目录生成一个迁移文件，包含
> `jobs` 和 `failed_jobs` 两张表的建表代码。随后执行 `artisan migrate` 即可创建表。

队列消费者 `QueueWorker`（event 模块）是**后台 Bean**，
消费队列名由 `jaravel.queue.queues` 列表指定，
由 `jaravel.queue.auto-start` 控制随应用启动（默认 `false`），**不是** artisan 命令。

### 3.3 auth 模块

**artisan 命令**：无。**数据库表要求**取决于所用的 `UserProvider` 实现。
使用内存或自定义 Provider 时**不需要数据库**。

### 3.4 cache 模块

**artisan 命令**（需引入 artisan）：`cache:table`

**数据库表要求**：仅在使用 `database` 缓存驱动时需要。
`array`（默认回退）、`file`、`redis` 驱动**均不需要数据库**。

数据源在真正创建驱动时才解析，顺序为「jaravel 连接注册表 → Spring 容器」。

### 3.5 session 模块

**artisan 命令**：无。**数据库表要求**：无。
默认 `CookieSessionStore` 基于 Servlet HttpSession；`session-redis` 基于 Redis。

### 3.6 migration 模块

**artisan 命令**：`migrate` / `migrate:rollback` / `migrate:reset` / `migrate:refresh` / `migrate:status` / `make:model-from-table` / `make:model-from-migration`

**数据库表要求**：迁移记录表 `migrations` 由
`MigrationRepository.createRepository()` **自动创建**，无需手动建表。

### 3.7 完全不使用 artisan / migration 的场景

框架**不强制**使用 artisan 与 migration。若不引入：

- 所有 `@ConditionalOnClass(ArtisanCommand.class)` 的命令 Bean 不装配
- 队列、存储等功能若需要数据库表，需**手动建表**
- 其余功能（路由、认证、缓存、模板、Wire 等）完全不受影响

最小可用组合：仅 `core` + `http` + `springboot`，
缓存走内存、存储走本地文件、队列走同步执行、Session 走 Cookie，
**无需数据库、无需 Redis、无需 artisan**。

### 3.8 queue-redis 模块

Redis 队列驱动（0.1.4 新增模块，`com.weacsoft.jaravel.vendor.queue.redis`）。

**依赖**：`redis`（提供 `RedisManager`）、`core`、`jackson-databind`。零 Spring 依赖。

**配置**（`jaravel.queue.redis.*`）：

```yaml
jaravel:
  queue:
    redis:
      connection: ""            # Redis 连接名；留空走 RedisManager 默认连接
      retry-after: 1800         # 任务预留超时（秒），超时后回队重试
      failed-job-retention-days: 7   # 失败任务保留天数
```

**多连接用法**：

```java
@RegisterQueueConnection("redis")
public RedisQueueDriver redisQueueDriver(RedisManager redisManager) { ... }
```

```yaml
jaravel:
  queue:
    default-connection: database
    queue-connections:
      log: database
      mail: redis
```

驱动以连接名 `redis` 注册进 `QueueConnectionManager`，与 `database` 并存；
实现 `ShouldQueue`（队列门槛）的监听器，队列名以接口 `queue()` 为准、接口未显式指定时由
`@QueueName("mail")` 补位，经映射落到 redis 连接；未指定队列名的走默认连接。
`RedisQueueDriver` 的延迟/重试/失败归档语义与 queue-database 对齐（Lua 原子脚本实现，
键前缀默认 `jaravel:queue`，见 queue-redis/README.md）。

---

## 四、快速对照：Laravel → Jaravel

| Laravel | Jaravel |
|---------|---------|
| `config/auth.php` guards | `@RegisterGuard` |
| `config/auth.php` providers | `@RegisterProvider` |
| `config/cache.php` stores | `@RegisterCacheStore` |
| `config/filesystems.php` disks | `@RegisterDisk` |
| `config/queue.php` connections | `@RegisterQueueConnection`（队列名→connection 映射：`ShouldQueue` 接口 + `@QueueName` 补位 + `jaravel.queue.queue-connections`） |
| `config/database.php` connections | `@RegisterConnection` |
| `Blade::directive()` | `@RegisterDirective` |
| `Blade::if()` | `@RegisterDirective(condition = true)` |
| `php artisan vendor:publish` | `artisan vendor:publish` |
| `php artisan migrate` | `artisan migrate` |
| `php artisan queue:work` | 无对应命令：消费由后台 Bean `QueueWorker` 承担 |
