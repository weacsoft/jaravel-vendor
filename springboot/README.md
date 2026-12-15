# springboot 模块

> Jaravel-Vendor 的 Spring Boot 集成模块，将 `http` 模块的 Laravel 风格路由、中间件、Request / Response 与 Spring MVC（`RouterFunction`、`HandlerMethodArgumentResolver`、`HandlerMethodReturnValueHandler`、`ResponseBodyAdvice`）桥接。包名统一为 `com.weacsoft.jaravel.vendor.springboot`。

---

## 目录

- [1. 模块概述](#1-模块概述)
- [2. 依赖信息](#2-依赖信息)
- [3. 类总览](#3-类总览)
- [4. 中间件别名扫描 —— SpringBootRouteAutoConfiguration 内置扫描](#4-中间件别名扫描--springbootrouteautoconfiguration-内置扫描)
- [5. SpringBootRouteAutoConfiguration —— 路由自动装配](#5-springbootrouteautoconfiguration--路由自动装配)
- [6. ResponseAutoConfiguration —— 响应自动装配](#6-responseautoconfiguration--响应自动装配)
- [7. SpringBootRequestMVCResolver —— 请求参数解析器](#7-springbootrequestmvcresolver--请求参数解析器)
- [8. SpringBootResponseMVCResolver —— 响应体处理器](#8-springbootresponsemvcresolver--响应体处理器)
- [9. ResponseReturnValueHandler —— 返回值处理器](#9-responsereturnvaluehandler--返回值处理器)
- [10. 自动装配清单](#10-自动装配清单)
- [11. 配置选项](#11-配置选项)
- [12. 缓存自动装配 —— CacheAutoConfiguration](#12-缓存自动装配--cacheautoconfiguration)
- [13. 存储自动装配 —— StorageAutoConfiguration](#13-存储自动装配--storageautoconfiguration)

---

## 1. 模块概述

`springboot` 模块是 Jaravel-Vendor 与 Spring Boot 3.2.12 / Spring 6.x 的适配层，对齐 Laravel 的以下集成特性：

| Laravel 特性 | springboot 对应实现 | 说明 |
| --- | --- | --- |
| `App\Http\Kernel::$middleware` 全局中间件 | 根 `Router.middleware()` | 全局中间件直接在根 Router 上声明，所有路由通过 `getAllMiddlewares()` 继承 |
| `App\Http\Kernel::$routeMiddleware` 别名中间件 | `@MiddlewareAlias` + `SpringBootRouteAutoConfiguration` | 注解声明别名，构建路由前由 `SpringBootRouteAutoConfiguration.scanMiddlewareAliases()` 扫描并注册到 `MiddlewareAliasRegistry` |
| `Route::` 路由注册 | `SpringBootRouteAutoConfiguration` | 将 `Router` 转为 Spring `RouterFunction` |
| Request 注入 | `SpringBootRequestMVCResolver` | Controller 方法可直接声明 `Request` 参数 |
| Response 处理 | `SpringBootResponseMVCResolver` / `ResponseReturnValueHandler` | Controller 可直接返回 `Response` |
| 中间件管道执行 | `SpringBootRouteAutoConfiguration` | 逆序折叠中间件链，洋葱模型 |

本模块通过 Spring Boot 的 `@AutoConfiguration` 机制自动装配，引入依赖后无需额外配置即可生效。自动装配类注册在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 中。

---

## 2. 依赖信息

### Maven 坐标

```xml
<dependency>
    <groupId>io.github.lijialong1313</groupId>
    <artifactId>springboot</artifactId>
    <version>0.1.3</version>
</dependency>
```

### 传递依赖

| 依赖 | scope | 用途 |
| --- | --- | --- |
| `io.github.lijialong1313:http` | compile | 路由、中间件、Request 
| `io.github.lijialong1313:jblade` | optional | Blade 模板引擎集成（`BladeIntegrationConfiguration` / `ViewAutoConfiguration` / `JbladeArtisanAutoConfiguration`；`@ConditionalOnClass` 保护，jblade 模块零 Spring）/ Response |
| `io.github.lijialong1313:auth` | optional | `AuthContext` / `AuthManager`（认证上下文） |
| `io.github.lijialong1313:storage` | compile | 存储核心（纯 Java，`StorageManager` / `Filesystem` 契约 / local 驱动，零 Spring） |
| `io.github.lijialong1313:storage-database` | optional | database 磁盘驱动装配（`DatabaseFilesystemDriver`） |
| `io.github.lijialong1313:redis` | optional | Redis 连接管理装配（`RedisManager`，redis 模块零 Spring） |
| `io.github.lijialong1313:redis-cache` | optional | Redis 缓存驱动装配（`RedisCacheDriverFactory`） |
| `io.github.lijialong1313:session-redis` | optional | Redis Session 存储装配（`RedisSessionStore`） |
| `io.github.lijialong1313:event` | optional | 事件装配（`EventAutoConfiguration` / `QueueManager`，event 模块零 Spring） |
| `io.github.lijialong1313:jwt` | optional | JWT 装配（`JwtAutoConfiguration` / `JwtService`，jwt 模块零 Spring） |
| `io.github.lijialong1313:migration` | optional | 迁移装配（`MigrationAutoConfiguration` / `MigrationRunner`，migration 模块零 Spring） |
| `io.github.lijialong1313:model-cache` | optional | 模型缓存装配（`ModelCacheAutoConfiguration` / `ModelCacheService`，model-cache 模块零 Spring） |
| `io.github.lijialong1313:captcha` | optional | 验证码装配（`CaptchaAutoConfiguration` / `CaptchaManager`，captcha 模块零 Spring） |
| `io.github.lijialong1313:aether-upload` | optional | 大文件上传装配（`AetherUploadAutoConfiguration` / `AetherUploadManager`，aether-upload 模块零 Spring） |
| `io.github.lijialong1313:schedule` | optional | 定时任务装配（`ScheduleAutoConfiguration` / `ScheduleRunner`，schedule 模块零 Spring） |
| `io.github.lijialong1313:wire` | optional | Wire 响应式 UI 装配（`WireAutoConfiguration`，wire 模块零 Spring） |
| `io.github.lijialong1313:queue-database` | optional | 队列驱动装配（`QueueDatabaseAutoConfiguration` 等；queue-database 亦零 Spring——worker/dispatcher 监听器解析经 `core.lookup.BeanLookup`，Spring 侧由本模块 `ContextBeanProvider` 适配） |
| `io.github.lijialong1313:wechat-sdk` | optional | 微信 SDK 装配（`WechatAutoConfiguration` / `WechatPublishAutoConfiguration` 等，模块零 Spring，SDK 纯 + publish 模板） |
| `org.springframework:spring-webmvc` | compile | `RouterFunction`、`HandlerMethodArgumentResolver` 等 |
| `org.springframework.boot:spring-boot-autoconfigure` | compile | `@AutoConfiguration` 自动装配支持 |
| `jakarta.servlet:jakarta.servlet-api` | provided | Servlet API |

> `auth` 为可选依赖：当应用引入 auth 模块时，路由处理会设置 `AuthContext` 并在结束时清理；未引入时通过 `ObjectProvider` 安全跳过。

---

## 3. 类总览

```
com.weacsoft.jaravel.vendor.springboot
├── SpringBootRouteAutoConfiguration    // 路由自动装配（@AutoConfiguration，内置中间件别名扫描）
├── ResponseAutoConfiguration           // 响应自动装配（@AutoConfiguration）
├── SpringBootRequestMVCResolver        // Request 参数解析器（@Component）
├── SpringBootResponseMVCResolver       // Response 响应体处理器（@ControllerAdvice）
├── ResponseReturnValueHandler          // Response 返回值处理器
├── JsonCodecAutoConfiguration          // JsonCodec 自动装配（按 classpath 选择 Jackson2/3 实现，注入 JsonCodecHolder）
├── BladeDirectiveRegistrar             // 纯扫描器（core.lookup 驱动）；BladeIntegrationConfiguration 的 SmartInitializingSingleton 触发扫描
├── core
│   ├── CoreSpringConfiguration         // 解耦适配层：安装 GlobalBeanProvider（ContextBeanProvider），保留 core 静态门面能力
│   └── ContextBeanProvider             // ApplicationContext → core.lookup.BeanLookup 适配器（含 destroySingleton+registerSingleton 更新语义）
├── condition
│   └── OnDriverInUseCondition          // 驱动按需装配条件基类（spring-context Condition）
├── queuedatabase
│   ├── QueueDriverRegistrar            // @RegisterQueueDriver 扫描器（纯类，已废弃，不参与自动装配）
│   ├── OnDatabaseQueueDriverCondition  // 「database 被选用」判定（driver/default-connection/queue-connections）
│   └── OnRedisQueueDriverCondition     // 「redis 被选用」判定（driver/default-connection/queue-connections）
├── queueconnection
│   └── QueueConnectionAutoConfiguration // 队列多连接装配：QueueProperties / QueueConnectionManager / 注册器 / ConnectionQueueDispatcher / QueueWorker
├── RouteAuthHandler                    // 路由认证处理器接口（解耦 springboot 对 auth 的 optional 依赖）
├── AuthRouteAuthHandler                // auth 存在时的实现：请求前后设置/清理 AuthContext（@ConditionalOnClass）
├── DefaultRouteAuthHandler             // auth 模块不存在时的 no-op 回退实现
├── JsonPublishableConfig               // json 模块发布配置模板（json 零 Spring 依赖 + core 反向依赖 json，放本模块避免循环依赖）
├── ViewPublishableConfig               // jblade 视图模块发布配置模板（@RegisterDirective 示例、静态资源配置）
└── annotation
    └── MiddlewareAlias                // 中间件别名注解（纯注解，不组合 @Component）
```

自动装配注册文件（`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`，共 44 项
（共 44 项，其中 `database.DatabaseAutoConfiguration` /
`database\EloquentUserProviderAutoConfiguration`，数据库装配自 database 模块迁入；
首行 `core.CoreSpringConfiguration` 负责安装 core 所需的 `GlobalBeanProvider`（见下文「解耦适配层」））：

```
com.weacsoft.jaravel.vendor.springboot.core.CoreSpringConfiguration
com.weacsoft.jaravel.vendor.springboot.JsonCodecAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.SpringBootRouteAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.BladeIntegrationConfiguration
com.weacsoft.jaravel.vendor.springboot.ResponseAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.cache.CacheAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.cache.CacheArtisanAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.storage.StorageAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.storage.StoragePublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.storage.StorageArtisanAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.redis.RedisAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.redis.RedisPublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.rediscache.RedisCacheAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.rediscache.RedisCachePublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.sessionredis.SessionRedisAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.sessionredis.SessionRedisPublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.auth.AuthAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.auth.AuthPublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.database.DatabaseAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.database\EloquentUserProviderAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.event.EventAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.jwt.JwtAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.migration.MigrationAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.migration.MigrationArtisanAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.migration.MigrationPublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.modelcache.ModelCacheAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.aetherupload.AetherUploadAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.aetherupload.AetherUploadPublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.schedule.ScheduleAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.schedule.SchedulePublishAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.jblade.ViewAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.jblade.JbladeArtisanAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.queueconnection.QueueConnectionAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.queuedatabase.QueueDatabaseAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.queuedatabase.RedisQueueAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.queuedatabase.QueueArtisanAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.wire.WireAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.captcha.CaptchaAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.wechat.WechatAutoConfiguration
com.weacsoft.jaravel.vendor.springboot.wechat.WechatPublishAutoConfiguration
```

### 解耦适配层（core 零 Spring 后的 Spring 宿主支持）

`CoreSpringConfiguration`（`com.weacsoft.jaravel.vendor.springboot.core`）是解耦改造后新增的唯一入口：

| Bean | 条件 | 职责 |
| --- | --- | --- |
| `globalBeanProvider` | `@ConditionalOnMissingBean(GlobalBeanProvider)` | 创建 `ContextBeanProvider`（基于 `ApplicationContext`）并 `GlobalLookup.install(provider)`——恢复 core 静态门面（`SpringContext` / `Facade` / `App` / `Config`）与全部注解扫描器（`@RegisterCommand` / `@RegisterSessionStore` / `@RegisterConnection` / `@RegisterDisk` / `@RegisterCacheStore` / `@RegisterSchedule` / `@RegisterQueueDriver` …）的宿主侧能力；业务方可自定义 `GlobalBeanProvider` Bean 覆盖 |
| `appKey` | `@ConditionalOnMissingBean(AppKey)` | 迁移自 core 原自动装配的 `DefaultAppKey`（`${jaravel.key:}` 注入），语义不变 |

配套装配方式（各注册器的统一模式）：

- **注册器 Bean 化（纯类）**：`BladeDirectiveRegistrar` / `CacheStoreRegistrar` / `StorageRegistrar` /
  `ScheduleRegistrar` / `LockProviderRegistrar` / `CommandRegistrar`（artisan）/ `SessionStoreRegistrar`（http）/
  `ConnectionRegistrar`（database）/ `QueueDriverRegistrar` 等，构造器不再接收 `ApplicationContext`；
- **扫描时机保持原样**：各自动配置类新增一个 `SmartInitializingSingleton` Bean（如
  `cacheStoreRegistrarScanner`），在所有单例初始化完成后调用 `registrar.scan()`，
  与改造前的 `afterSingletonsInstantiated()` 时序完全一致；
- **queue 配置**：`QueueConnectionAutoConfiguration`（`vendor.springboot.queueconnection`）提供
  `@ConfigurationProperties(prefix = "jaravel.queue") QueueProperties` Bean，并自建
  `QueueConnectionRegistrar`（纯类，`@RegisterQueueConnection` 扫描，多连接共存）；
  `QueueDriverRegistrar`（`@RegisterQueueDriver`）已废弃，不再参与自动装配；
- **条件基类**：`OnDriverInUseCondition` 自 core 迁入本模块 `condition` 包（Spring 条件设施，329 行逻辑原样保留），
  各 `On*DriverCondition` 子类更新基类引用；queue 相关的 `OnDatabaseQueueDriverCondition` /
  `OnRedisQueueDriverCondition` 自 queue-database 迁入本模块 `queuedatabase` 包（避免反向依赖）；
- **测试同步**：`OnDriverInUseConditionTest` 同步迁入本模块条件包（断言逐行保留，仅基类引用随包前缀更新）。

> 行为对照（改造前 → 改造后）：`SpringContext.bean/beanOrNull/registerSingleton`、
> `Application` 三种注册方式、各 `@Register*` 注解扫描、`Config` 三层优先级、
> 服务提供者两阶段引导——全部不变；变化仅在“宿主如何安装”：Spring 宿主由本模块自动完成，
> 非 Spring 宿主可手动安装 `GlobalBeanProvider`（见 core 模块 README §6）。

---

## 4. 中间件别名扫描 —— SpringBootRouteAutoConfiguration 内置扫描

对齐 Laravel `App\Http\Kernel::$routeMiddleware` 别名注册机制。别名中间件扫描逻辑现已合并到 `SpringBootRouteAutoConfiguration` 中（不再使用独立的注册器组件）。`jaravelRouterFunction` Bean 方法现在接收 `ApplicationContext` 作为第三个参数，并在构建路由前调用 `scanMiddlewareAliases(applicationContext)`，通过 **classpath 扫描**（非 Bean 扫描）发现 `@MiddlewareAlias` 注解的中间件类，反射实例化（非 Spring Bean）后注册到 `MiddlewareAliasRegistry.getGlobal()` 全局注册表，使路由可通过别名、Class 对象或类名字符串引用中间件。同时调用 `scanControllers(applicationContext)` 扫描控制器并注册到 `ControllerRegistry`，使路由可通过字符串（`"ControllerName::method"`）或类对象引用控制器方法。`scanControllers` 支持两种扫描模式：**手动指定扫描包**（用户调用 `ControllerRegistry.setScanBasePackages(...)` 指定基础包后，框架通过 classpath 扫描这些包下所有实现了 `Controllers` 的类，使用 `AutowireCapableBeanFactory` 实例化并自动注入依赖，控制器无需标注 `@Component`）与**自动扫描**（默认，扫描容器中所有实现了 `Controllers` 的 Bean，需标注 `@Component`）。

### scanMiddlewareAliases 方法

`SpringBootRouteAutoConfiguration.scanMiddlewareAliases(ApplicationContext applicationContext)` 为包级可见方法：

- 通过 `ClassPathScanningCandidateComponentProvider` + `AnnotationTypeFilter(MiddlewareAlias.class)` 扫描 classpath（非 Bean 扫描）。
- 基础包由 `AutoConfigurationPackages.get(applicationContext)` 确定（即 `@SpringBootApplication` 类所在包及其子包）。
- 对扫描到的类通过反射实例化（要求有无参构造器），**中间件不是 Spring Bean**。
- 根据注解 `value()` 是否为空，决定按别名 + 类或仅按类注册到 `MiddlewareAliasRegistry.getGlobal()`。
- 对 `null` 上下文安全处理（直接返回，不抛异常）。
- 在 `jaravelRouterFunction` 构建路由前一次性调用，启动阶段完成后注册表只读。
- 另有包级可见重载 `scanMiddlewareAliases(ApplicationContext, List<String> basePackages)` 供测试直接指定扫描包。

### scanControllers 方法

`SpringBootRouteAutoConfiguration.scanControllers(ApplicationContext applicationContext)` 为包级可见方法，扫描控制器并注册到 `ControllerRegistry.getGlobal()`。与中间件不同，控制器是 Spring Bean（需要 `@Autowired` 依赖注入），支持两种扫描模式：

| 模式 | 触发条件 | 扫描方式 | 控制器要求 |
| --- | --- | --- | --- |
| **手动指定扫描包**（推荐） | `ControllerRegistry.hasScanBasePackages()` 为 `true` | classpath 扫描（`ClassPathScanningCandidateComponentProvider` + `AssignableTypeFilter(Controllers.class)`）指定包下所有 `Controllers` 实现类，通过 `AutowireCapableBeanFactory.createBean()` 实例化并自动注入依赖 | 无需标注 `@Component`，框架通过反射发现并实例化 |
| **自动扫描**（默认） | `ControllerRegistry.hasScanBasePackages()` 为 `false` | `applicationContext.getBeansOfType(Controllers.class)` 获取容器中所有 `Controllers` Bean | 需标注 `@Component`（或被组件扫描发现为 Bean） |

- `scanControllers` 在 `jaravelRouterFunction` 构建路由前一次性调用，启动阶段完成后注册表只读。
- 对 `null` 上下文安全处理（直接返回，不抛异常）。
- 手动指定扫描包模式对齐 Laravel RouteServiceProvider 中手动指定路由文件加载范围。

#### scanControllersByClasspath 方法

`SpringBootRouteAutoConfiguration.scanControllersByClasspath(ApplicationContext applicationContext, List<String> basePackages)` 为包级可见方法，由 `scanControllers` 在手动指定扫描包模式下内部调用：

- 通过 `ClassPathScanningCandidateComponentProvider` + `AssignableTypeFilter(Controllers.class)` 扫描指定基础包中的 `Controllers` 实现类（非 Bean 扫描）。
- 使用 `AutowireCapableBeanFactory.createBean(clazz)` 实例化并自动注入依赖，控制器无需标注 `@Component`。
- 对 `null` 上下文或空包列表安全处理（直接返回，不抛异常）。
- 实例化失败的类会记录警告日志并跳过，不中断启动。

#### ControllerRegistry 扫描包配置

用户通过 `ControllerRegistry.setScanBasePackages(String...)` 静态方法指定控制器扫描基础包（对齐 Laravel RouteServiceProvider）：

```java
import com.weacsoft.jaravel.vendor.http.controller.ControllerRegistry;

@Configuration
public class RouteServiceProvider {

    @Bean
    public Router router() {
        // 指定控制器扫描基础包（推荐）
        // 设置后框架通过 classpath 扫描这些包下所有 Controllers 实现类，
        // 使用 AutowireCapableBeanFactory 实例化并自动注入依赖（控制器无需 @Component）
        ControllerRegistry.setScanBasePackages(
            "com.example.app.http.controller",
            "com.example.app.api.controller"
        );

        Router router = new Router();
        // 控制器无需 @Component，框架会自动扫描注册
        router.get("/users", "UserController::list");
        router.get("/users/{id}", UserController.class, "show");
        return router;
    }
}
```

> 若未调用 `setScanBasePackages(...)`，框架回退自动扫描模式，扫描容器中所有 `Controllers` Bean（需标注 `@Component`）。调用 `setScanBasePackages()`（传 `null` 或空数组）可清除设置，回退自动扫描。

### @MiddlewareAlias 注解

`com.weacsoft.jaravel.vendor.springboot.annotation.MiddlewareAlias`（**纯注解，不组合 `@Component`**），`value()` 可选（`default ""`）。标注在实现了 `Middleware` 接口的类上，由 `SpringBootRouteAutoConfiguration` 通过 classpath 扫描发现并反射实例化（非 Spring Bean），其 `handle(Request request, NextFunction next, String... params)` 方法通过 `params` 接收别名表达式中的参数。根据是否标注及 `value()` 取值，存在三种场景：

| 场景 | 注解形式 | 扫描注册 | 路由引用方式 |
| --- | --- | --- | --- |
| 无注解 | 不标注 | 用户自建中间件，模块与 SpringBoot 均不扫描注册 | 仅能通过实例（`router.middleware(instance)`）或全局中间件声明使用 |
| 仅按类注册 | `@MiddlewareAlias`（无 value） | 被扫描并按类注册到 `MiddlewareAliasRegistry` | 通过 Class 对象或类名字符串引用 |
| 按别名 + 类注册 | `@MiddlewareAlias("auth")` | 被扫描并按别名与类同时注册到 `MiddlewareAliasRegistry` | 通过别名、Class 对象或类名字符串引用 |

> 注解命名为 `@MiddlewareAlias` 而非 `@Middleware`，是为了避免与 `com.weacsoft.jaravel.vendor.http.middleware.Middleware` 接口同名冲突。`@MiddlewareAlias` 是纯注解，不组合 `@Component`，标注后类不会被注册为 Spring Bean，而是由框架通过反射实例化。全局中间件（对所有路由生效的中间件）无需别名注册，直接在根 `Router` 上通过类对象声明即可（如 `router.middleware(AppTrimStrings.class)`），路由会通过 `Router.getAllMiddlewares()` 继承。

### 路由中引用中间件的三种模式

别名表达式语法（冒号分隔别名/类名与参数，逗号分隔多个参数）：

| 表达式 | 别名 / 类名 | 参数 |
| --- | --- | --- |
| `"auth"` | `auth` | 无 |
| `"auth:api"` | `auth` | `["api"]` |
| `"auth:api,admin"` | `auth` | `["api", "admin"]` |

三种引用模式：

1. **别名**：`middleware("auth:api")` —— 适用于 `@MiddlewareAlias("auth")` 标注的中间件。
2. **Class 对象**：`middleware(AuthMiddleware.class)` 或带参数 `middleware(AuthMiddleware.class, "api", "admin")` —— 适用于 `@MiddlewareAlias` 或 `@MiddlewareAlias("auth")` 标注的中间件。
3. **类名字符串**：`middleware("AuthMiddleware:api")` —— 语法与别名相同，适用于 `@MiddlewareAlias` 或 `@MiddlewareAlias("auth")` 标注的中间件。

### 使用示例

```java
// 1. 声明中间件并注册别名（纯注解，非 Spring Bean，由 classpath 扫描发现并反射实例化）
//    @MiddlewareAlias("auth")：按别名 + 类注册，路由可用别名/Class/类名引用
@MiddlewareAlias("auth")
public class AuthMiddleware implements Middleware {
    @Override
    public Response handle(Request request, NextFunction next, String... params) {
        // params 来自别名表达式：auth:api → params = ["api"]
        String guard = params.length > 0 ? params[0] : "web";
        // 认证逻辑...
        return next.apply(request);
    }
}

//    @MiddlewareAlias（无 value）：仅按类注册，路由可用 Class/类名引用
@MiddlewareAlias
public class LogMiddleware implements Middleware {
    @Override
    public Response handle(Request request, NextFunction next, String... params) {
        return next.apply(request);
    }
}

// 2. 路由中引用中间件（三种模式）
//    别名：auth:api → AuthMiddleware.handle(request, next, "api")
router.get("/api/users", action).middleware("auth:api");

//    Class 对象（可带参数）
router.get("/api/admin", action).middleware(AuthMiddleware.class, "api", "admin");

//    类名字符串（语法同别名）
router.get("/api/posts", action).middleware("AuthMiddleware:api");

// 或在路由组上使用：
router.group(Map.of(Route.Group.PREFIX, "api"), api -> {
    api.middleware("auth:api", "log");
    api.get("/users", action);
});

// 3. 全局中间件直接在根 Router 上声明（通过类对象引用，无需 getBean 或 new）
router.middleware(AppTrimStrings.class).middleware(AppConvertEmptyStringsToNull.class);
```

> 别名注册流程：用户标注 `@MiddlewareAlias("auth")` → `jaravelRouterFunction` 构建路由前调用 `SpringBootRouteAutoConfiguration.scanMiddlewareAliases(applicationContext)` 通过 classpath 扫描发现 `@MiddlewareAlias` 注解的类 → 反射实例化 → 注册到 `MiddlewareAliasRegistry.getGlobal()` → 路由中 `middleware("auth:api")` 调用 `route.getMiddlewares()` 时解析别名表达式，通过闭包烘焙参数并返回 `Middleware` 实例。

---

## 5. SpringBootRouteAutoConfiguration —— 路由自动装配

`com.weacsoft.jaravel.vendor.springboot.SpringBootRouteAutoConfiguration`

核心自动装配类，将 Jaravel `Router` 中注册的路由转换为 Spring `RouterFunction`，并在请求处理时执行中间件链。适配 Spring Boot 3.2.12 / Spring 6.x（`jakarta.servlet`、`org.springframework.web.servlet.function`）。

### 注册的 Bean

| Bean 方法 | 类型 | 条件 | 说明 |
| --- | --- | --- | --- |
| `baseRouter()` | `Router` | `@ConditionalOnMissingBean` | 基础路由器，用户可覆盖 |
| `jaravelRouterFunction(...)` | `RouterFunction<ServerResponse>` | 无 | 接收 `Router`、`RouteAuthHandler`、`ApplicationContext` 三参；构建路由前先调用 `scanMiddlewareAliases(applicationContext)` 扫描 `@MiddlewareAlias` Bean 注册到 `MiddlewareAliasRegistry.getGlobal()`，再调用 `scanControllers(applicationContext)` 扫描控制器注册到 `ControllerRegistry.getGlobal()`（支持手动指定扫描包与自动扫描两种模式），最后将 `Router` 的所有路由转为 Spring 路由函数 |

### 处理流程

```
0. scanMiddlewareAliases(applicationContext)
   │   扫描 @MiddlewareAlias Bean → 注册到 MiddlewareAliasRegistry.getGlobal()
   │
   ▼
0.5. scanControllers(applicationContext)
   │   扫描控制器 → 注册到 ControllerRegistry.getGlobal()
   │   ├── 手动指定扫描包模式：classpath 扫描 + AutowireCapableBeanFactory 实例化（无需 @Component）
   │   └── 自动扫描模式：getBeansOfType(Controllers.class)（需 @Component）
   │
   ▼
1. 遍历 Router.getAllRoutes()
   │
   ▼ 每条路由
2. 构造 RequestPredicate（HTTP 方法 + 完整 URI）
   │
   ▼
3. 构造 HandlerFunction：
   ├── RequestFactory.buildFromServerRequest 构建 Laravel 风格 Request
   ├── 提取路径参数（如 /api/users/{id} 中的 id）写入 routeParams
   ├── 设置 AuthContext（使认证中间件能读取 Authorization 头）
   ├── 获取路由中间件（含根 Router 全局中间件 + 路由组中间件 + 路由级中间件）
   ├── 逆序折叠中间件链（洋葱模型）
   ├── 终点调用 Route.getAction()::handle
   └── finally 清理 AuthContext / AuthManager
   │
   ▼
4. 将 Response 的状态码、响应头、Cookie、内容转为 Spring ServerResponse
```

### 中间件链折叠逻辑

中间件按 `根 Router 中间件 + 路由组中间件 + 路由级中间件` 顺序排列，然后**逆序折叠**为嵌套调用：

```java
// 伪代码
Middleware.NextFunction finalHandler = route.getAction()::handle;
for (int i = allMiddlewares.size() - 1; i >= 0; i--) {
    Middleware middleware = allMiddlewares.get(i);
    Middleware.NextFunction next = finalHandler;
    finalHandler = request -> middleware.handle(request, next);
}
Response response = finalHandler.apply(customRequest);
```

执行顺序：`根 Router 中间件[0] -> ... -> 路由组中间件[0] -> ... -> 路由级中间件[0] -> action`，响应则反向返回。

### 异常处理

路由处理过程中抛出异常时，记录错误日志并返回 500 状态码：

```json
{
  "error": "异常类简名",
  "message": "异常消息"
}
```

### 使用示例

```java
@Configuration
public class RouteConfig {

    @Bean
    public Router router(ApplicationContext context) {
        Router router = new Router();

        // 全局中间件直接在根 Router 上声明（对齐 Laravel Kernel $middleware）
        router.middleware(
            context.getBean(TrimStrings.class),
            context.getBean(ConvertEmptyStringsToNull.class)
        );

        // 注册路由
        router.get("/api/users", request ->
            ResponseBuilder.json(userService.list()));

        router.group(Map.of(Route.Group.PREFIX, "api"), api -> {
            api.get("/posts", postController::index);
            api.post("/posts", postController::store)
               .middleware("auth:api");  // 通过别名引用中间件
        });

        return router;
    }
}
```

---

## 6. ResponseAutoConfiguration —— 响应自动装配

`com.weacsoft.jaravel.vendor.springboot.ResponseAutoConfiguration`

响应自动装配类，将 `ResponseReturnValueHandler` 前置注入到 `RequestMappingHandlerAdapter` 的返回值处理器链，使传统 `@RequestMapping` 风格的 Controller 方法可直接返回 `Response` 类型。

### 装配条件

- `@AutoConfiguration`
- `@ConditionalOnWebApplication(type = SERVLET)`：仅在 Servlet Web 应用中生效

### 装配逻辑

```java
// 构造器中执行
List<HandlerMethodReturnValueHandler> handlers = new ArrayList<>();
handlers.addAll(originalHandlers);   // 保留原有处理器
handlers.add(0, new ResponseReturnValueHandler());  // 前置插入
requestMappingHandlerAdapter.setReturnValueHandlers(handlers);
```

将 `ResponseReturnValueHandler` 插入到处理器链的**最前面**（索引 0），确保 `Response` 类型返回值优先被本框架处理，而非被默认的 `@ResponseBody` 处理器接管。

### 与 SpringBootResponseMVCResolver 的关系

两者协同工作，覆盖两种 Controller 写法：

| Controller 风格 | 生效的处理器 | 说明 |
| --- | --- | --- |
| `@RequestMapping` + 返回 `Response` | `ResponseReturnValueHandler` | 由本装配注入 |
| `@RestController` / `@ResponseBody` + 返回 `Response` | `SpringBootResponseMVCResolver` | `@ControllerAdvice` 全局拦截 |

---

## 7. SpringBootRequestMVCResolver —— 请求参数解析器

`com.weacsoft.jaravel.vendor.springboot.SpringBootRequestMVCResolver`

Spring MVC `HandlerMethodArgumentResolver` 实现，使 Controller 方法可直接声明 `Request` 类型参数并自动注入。标注 `@Component`。

### 方法文档

| 方法签名 | 说明 |
| --- | --- |
| `boolean supportsParameter(MethodParameter parameter)` | 参数类型为 `Request` 时返回 true |
| `Object resolveArgument(MethodParameter, ModelAndViewContainer, NativeWebRequest, WebDataBinderFactory)` | 通过 `RequestFactory.buildFromHttpServletRequest` 构建并返回 `Request` |

### 使用示例

无需任何注解，直接在 Controller 方法签名中声明 `Request` 参数：

```java
@RestController
@RequestMapping("/api")
public class UserController {

    @PostMapping("/users")
    public Response create(Request request) {   // 自动注入
        String name = request.input("name");
        MultipartFile avatar = request.file("avatar");
        return ResponseBuilder.json(userService.create(name, avatar));
    }

    @GetMapping("/users/{id}")
    public Response show(Request request) {
        Long id = request.routeParam("id", Long.class);
        return ResponseBuilder.json(userService.find(id));
    }
}
```

> 注意：此解析器用于传统 `@RequestMapping` 风格的 Controller。`RouterFunction` 风格的路由由 `SpringBootRouteAutoConfiguration` 内部直接构建 `Request`，不经过此解析器。

---

## 8. SpringBootResponseMVCResolver —— 响应体处理器

`com.weacsoft.jaravel.vendor.springboot.SpringBootResponseMVCResolver`

Spring MVC `ResponseBodyAdvice<Object>` 实现，标注 `@ControllerAdvice`。当 Controller 方法返回 `Response` 类型时，应用其状态码、响应头、Cookie 与内容；对其它返回值补充安全响应头。

### 方法文档

| 方法签名 | 说明 |
| --- | --- |
| `boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType)` | 始终返回 true（拦截所有响应） |
| `Object beforeBodyWrite(...)` | 响应体写入前的处理 |

### 处理逻辑

```
body 是 Response 类型？
├── 是：应用 Response 的响应头、Cookie、状态码，返回 Response.getContent()
│
└── 否：
    ├── body == null：状态码设为 200，返回 ""
    └── body 非 null：
        ├── Content-Type 为 null 时设为 text/html
        └── 补充安全响应头：
            ├── X-Content-Type-Options: nosniff
            ├── X-Frame-Options: SAMEORIGIN
            └── X-XSS-Protection: 1; mode=block
```

### 安全响应头说明

对非 `Response` 类型的返回值，自动补充以下安全头：

| 响应头 | 值 | 作用 |
| --- | --- | --- |
| `X-Content-Type-Options` | `nosniff` | 禁止浏览器 MIME 嗅探 |
| `X-Frame-Options` | `SAMEORIGIN` | 防止点击劫持（仅同源可嵌套） |
| `X-XSS-Protection` | `1; mode=block` | 启用浏览器 XSS 过滤器 |

---

## 9. ResponseReturnValueHandler —— 返回值处理器

`com.weacsoft.jaravel.vendor.springboot.ResponseReturnValueHandler`

Spring MVC `HandlerMethodReturnValueHandler` 实现，处理 Controller 方法直接返回 `Response` 类型的返回值，将状态码、响应头、Cookie 与响应体写入 Servlet 响应。适配 Spring Boot 3.2.12 / Jakarta Servlet。

### 方法文档

| 方法签名 | 说明 |
| --- | --- |
| `boolean supportsReturnType(MethodParameter returnType)` | 返回值类型为 `Response` 或其子类时返回 true |
| `void handleReturnValue(Object returnValue, MethodParameter, ModelAndViewContainer, NativeWebRequest)` | 处理返回值 |

### 处理逻辑

```
returnValue == null？
├── 是：标记请求已处理（setRequestHandled(true)），返回
└── 否：
    ├── 设置 HTTP 状态码
    ├── 写入所有响应头
    ├── 写入所有 Cookie（复制 path/domain/maxAge/secure/httpOnly/SameSite 属性）
    ├── 写入响应体：
    │   ├── bytes 非 null：写入 OutputStream
    │   └── content 非 null：写入 Writer
    └── 标记请求已处理
```

### Cookie 属性复制

处理 Cookie 时完整复制以下属性到 Servlet Cookie：

- `path`、`domain`、`maxAge`、`secure`、`httpOnly`
- `SameSite` 属性（通过 `setAttribute("SameSite", ...)`）

---

## 10. 自动装配清单

引入 `springboot` 模块后，Spring Boot 自动装配以下组件：

| 组件 | 类型 | 来源 | 作用 |
| --- | --- | --- | --- |
| `SpringBootRouteAutoConfiguration` | `@AutoConfiguration` | imports 文件 | 路由桥接 + 中间件执行 + `@MiddlewareAlias` 别名扫描注册 |
| `ResponseAutoConfiguration` | `@AutoConfiguration` | imports 文件 | 注入返回值处理器 |
| `BladeIntegrationConfiguration` | `@AutoConfiguration`（`@ConditionalOnClass(BladeFunctions)`，无 jblade 不加载） | imports 文件 | jblade 集成：`BladeDirectiveRegistrar` Bean + 内置模板函数 `csrf_token()/route()/url()` 注册（自检硬保证） |
| `jblade.ViewAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.jblade`） | imports 文件 | 视图装配：三层优先级收集 `@RegisterView` 声明 → Blade 运行时回退 → `ViewFacade` 绑定；`View::preheat` 模板函数 |
| `jblade.JbladeArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.jblade`，artisan 在场时） | imports 文件 | 注册 `view:cache` / `view:clear` 命令 |
| `SpringBootRequestMVCResolver` | `@Component` | 组件扫描 | Request 参数注入 |
| `SpringBootResponseMVCResolver` | `@ControllerAdvice` | 组件扫描 | Response 响应处理 + 安全头 |
| `@MiddlewareAlias` 标注的中间件类 | 纯注解（非 Spring Bean） | classpath 扫描 | 用户中间件类，启动时由 `SpringBootRouteAutoConfiguration.scanMiddlewareAliases()` 通过 classpath 扫描发现，反射实例化后注册到 `MiddlewareAliasRegistry.getGlobal()` |
| `Controllers` 实现类（控制器） | Spring Bean 或纯类 | `scanControllers()` | 启动时由 `SpringBootRouteAutoConfiguration.scanControllers()` 扫描注册到 `ControllerRegistry.getGlobal()`；手动指定扫描包模式下通过 classpath 扫描 + `AutowireCapableBeanFactory` 实例化（无需 `@Component`），自动扫描模式下通过 `getBeansOfType` 获取（需 `@Component`） |
| `baseRouter` (Router) | `@Bean` | `SpringBootRouteAutoConfiguration` | 基础路由器（可覆盖） |
| `jaravelRouterFunction` (RouterFunction) | `@Bean` | `SpringBootRouteAutoConfiguration` | Spring 路由函数 |
| `CacheAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.cache`） | imports 文件 | 缓存装配：驱动工厂 + `CacheManager` + `@RegisterCacheStore` 扫描 + vendor:publish 注册 |
| `CacheArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.cache`） | imports 文件 | 注册 `cache:table` artisan 命令（artisan + cache-database 在 classpath 时） |
| `cacheStoreRegistrar` (CacheStoreRegistrar) | `@Bean` | `CacheAutoConfiguration` | 扫描 `@RegisterCacheStore` 注解方法并注册 store |
| `databaseCacheDriverFactory` (DatabaseCacheDriverFactory) | `@Bean`（条件装配） | `CacheAutoConfiguration.DatabaseCacheConfiguration` | 数据库缓存驱动工厂；仅当 `cache-database` 在 classpath **且** 配置声明了 `driver: database` 的 store 时装配 |
| `StorageAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.storage`） | imports 文件 | 存储装配：`StorageManager` + local 驱动 + `@RegisterDisk` 扫描 + vendor:publish 注册 |
| `databaseStorageConfiguration.databaseFilesystemDriver` | `@Bean`（条件装配） | `StorageAutoConfiguration.DatabaseStorageConfiguration` | database 磁盘驱动；仅当 `storage-database` 在 classpath **且** 配置声明了 `driver: database` 的磁盘时装配 |
| `storageRegistrar` (StorageRegistrar) | `@Bean` | `StorageAutoConfiguration` | 扫描 `@RegisterDisk` 注解方法并注册磁盘 |
| `StorageArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.storage`） | imports 文件 | 注册 `storage:table` artisan 命令（artisan + storage-database 在 classpath 时） |
| `StoragePublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.storage`） | imports 文件 | 注册 `storage` 发布 tag（发布 `StorageConfig.java`，与运行开关解耦） |
| `RedisAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.redis`） | imports 文件 | Redis 装配：`RedisManager` bean（`RedisProperties.toRedisConfig()` 映射）+ `@RegisterLockProvider` 分布式锁 |
| `RedisPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.redis`） | imports 文件 | 注册 `redis` 发布 tag（静态，与 `jaravel.redis.connections` 条件解耦） |
| `RedisCacheAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.rediscache`） | imports 文件 | `driver: redis` 缓存 store 声明 + `RedisManager` 存在时注册 `RedisCacheDriverFactory` |
| `RedisCachePublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.rediscache`） | imports 文件 | 注册 `redis-cache` 发布 tag（静态，与运行条件解耦） |
| `SessionRedisAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.sessionredis`） | imports 文件 | `jaravel.session.driver=redis` 显式选用 + `RedisManager` 存在 + Web 应用：`@RegisterSessionStore` 注册 `RedisSessionStore` |
| `SessionRedisPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.sessionredis`） | imports 文件 | 注册 `session-redis` 发布 tag（静态，与运行条件解耦） |
| `AuthAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.auth`） | imports 文件 | 认证装配：`AuthManager` + `AuthLifecycleFilter` + `SessionGuardDriver`（声明/缺省 session 时）+ `AuthRegistrar`（所有单例就绪后统一注册驱动/配置/注解声明） |
| `AuthPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.auth`，无 Web 条件） | imports 文件 | 注册 `auth` 发布 tag（静态，命令行模式同样可用） |
| `database.DatabaseAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.database`，自 database 模块迁入） | imports 文件 | 数据库核心装配：`ConnectionRegistrar`（纯类）+ SmartInitializingSingleton 扫描触发 + `@Primary` `JaravelDataSource`（`@ConditionalOnMissingBean(DataSource)`）+ `ModelShadowPatcher`（`@ConditionalOnClass(ModelShadowProvider)`）+ `BaseModelDataSourceBindingPostProcessor`（为所有 BaseModel Bean 绑定 `GaarasonDataSource`，承接改造前字段 `@Autowired @Lazy` 注入）；静态块注册 `database` 发布 tag（模板类留 database 模块 `DatabasePublishableConfig`） |
| `database\EloquentUserProviderAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.database`，自 database 模块迁入；`@ConditionalOnClass(UserProviderDriver)`） | imports 文件 | auth 在场时注册 `EloquentUserProviderDriver`（`driver: eloquent` 的配置式用户驱动） |
| `EventAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.event`） | imports 文件 | 事件装配：`QueueManager`（`EventProperties.toEventConfig()`）+ `EventDispatcher` + `EventListenerRegistrar`（`@ListensTo` 扫描）；静态块注册 `queue` 发布 tag |
| `JwtAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.jwt`，SERVLET Web 必需） | imports 文件 | JWT 装配：`JwtConfig`（`JwtProperties` 映射 + `jaravel.key` 密钥回退）+ `JwtService`（可选黑名单 store）+ `JwtGuardDriver`（显式 `driver: jwt` 或 `@RegisterGuard` 声明时）+ `JwtTokenResponseFilter`（响应头写回新 token） |
| `MigrationAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.migration`，`jaravel.migration.enabled` 默认开） | imports 文件 | 迁移装配：`MigrationProperties`（@Bean 绑定）+ `MigrationExecutor`（`ConnectionAliasResolver` 注册表 + Spring `DataSource` 双源解析）+ `MigrationRunner`（`CommandLineRunner`） |
| `MigrationArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.migration`，artisan + executor 在场时） | imports 文件 | Artisan 集成：migrate / migrate:rollback / migrate:reset / migrate:refresh / migrate:status / make:model-from-table / make:model-from-migration |
| `MigrationPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.migration`，无运行条件） | imports 文件 | 注册 `migration` 发布 tag（静态，`enabled=false` 时也可 `vendor:publish`） |
| `ModelCacheAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.modelcache`，cache + model-cache 在场时） | imports 文件 | 模型缓存装配：`ModelCacheProperties`（@Bean 绑定）+ `ModelCacheService`（按 store 解析，`@AutoConfigureAfter(CacheAutoConfiguration)`） |
| `CaptchaAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.captcha`，`jaravel.captcha.enabled` 默认开） | imports 文件 | 验证码装配：`CaptchaManager`（五种类型 + AppKey 密钥回退 + Store 自动选择）/ `CaptchaSceneRegistry`（场景白名单）；注册 publish tag（captcha + captcha-static） |
| `AetherUploadAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.aetherupload`，`jaravel.aether-upload.enabled` 默认开） | imports 文件 | 大文件上传装配：`AetherUploadProperties`（@Bean 绑定）/ `AetherUploadManager` / `AetherUploadController`（MultipartFile，注册全局控制器） |
| `AetherUploadPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.aetherupload`，无运行条件） | imports 文件 | 注册 `aether-upload` 发布 tag（配置模板 + 静态前端资源，`enabled=false` 时也可发布） |
| `ScheduleAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.schedule`，`jaravel.schedule.enabled` 默认开 + `@EnableScheduling`） | imports 文件 | 定时任务装配：`Schedule` / `ScheduleRegistrar`（扫 `@RegisterSchedule`）/ `ScheduleRunner`（Spring `@Scheduled` 每分钟扫描）/ 分布式锁管理器 |
| `SchedulePublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.schedule`，无运行条件） | imports 文件 | 注册 `schedule` 发布 tag（`enabled=false` 时也可 `vendor:publish`） |
| `WireAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.wire`，`jaravel.wire.enabled` 默认开） | imports 文件 | Wire 响应式 UI 装配：构造器应用 `WireProperties`（auto-inject-js/js-path/排除节/组件模板映射）到 `WireManager`；注册 wire.js 静态发布 |
| `QueueConnectionAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.queueconnection`） | imports 文件 | 队列多连接装配（0.1.4）：`QueueProperties`（@Bean 绑定 `jaravel.queue.*`）/ `QueueConnectionManager`（默认连接 + 队列名→connection 映射）/ `QueueConnectionRegistrar`（扫 `@RegisterQueueConnection`，多连接共存）/ `ConnectionQueueDispatcher` / `QueueWorker`（event 桥接，内部类 `@ConditionalOnClass` 守卫，`jaravel.queue.auto-start` 控制启动） |
| `QueueDatabaseAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.queuedatabase`） | imports 文件 | 队列 database 驱动装配：`QueueDatabaseProperties`（@Bean 绑定）/ `DatabaseQueueDriver`（@Conditional(OnDatabaseQueueDriverCondition)+DataSource，去全局唯一限制）/ 连接注册器（以连接名 `database` 注册进 `QueueConnectionManager`） |
| `RedisQueueAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.queuedatabase`，redis 在场+显式选用 redis） | imports 文件 | redis 队列驱动装配：`QueueRedisProperties`（@Bean 绑定 `jaravel.queue.redis.*`）/ `RedisQueueDriver`（queue-redis 模块，连接参数 `connection` 空回退 deprecated `jaravel.queue.redis-connection`）/ 连接注册器（以连接名 `redis` 注册进 `QueueConnectionManager`） |
| `QueueArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.queuedatabase`，artisan 在场时） | imports 文件 | 注册 `queue:table` artisan 命令（纯 `QueueTableCommand`，位于 queue-database 模块） |
| `BladeIntegrationConfiguration` | `@AutoConfiguration`（`@ConditionalOnClass(BladeFunctions)`） | imports 文件 | Blade/jblade 专属装配：注册 `BladeDirectiveRegistrar` + 模板内置指令（csrf_token() 等）；**仅在 classpath 存在 jblade 时启用**，无 jblade 的应用不受影响 |
| `wechat.WechatAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.wechat`，`jaravel.wechat.enabled` 默认开，`@ConditionalOnClass(OkHttpClient)`） | imports 文件 | 微信 SDK 装配：`wechatHttpClient` / `accessTokenManager` / `officialAccountService` / `miniProgramService` / `wechatOAuth` / `wechatOAuthMiddleware` / 两个 `@Register*` 注册器；`WechatProperties`（纯 POJO，位于 wechat-sdk 模块）经 `@ConfigurationProperties` 绑定 |
| `wechat.WechatPublishAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.wechat`） | imports 文件 | 静态注册 wechat-sdk 的 publish 配置（`WechatPublishableConfig`，纯，位于 wechat-sdk 模块；从主装配拆出，不受 `enabled`/okhttp 条件约束） |
| `jblade.ViewAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.jblade`） | imports 文件 | 视图装配：三层优先级（`@RegisterView` 声明 → `jaravel.view.default` → Blade 回退），绑定 `ViewFacade`；注册 `View::preheat` 模板函数 |
| `jblade.JbladeArtisanAutoConfiguration` | `@AutoConfiguration`（`vendor.springboot.jblade`，artisan 在场时） | imports 文件 | 注册 `view:cache` / `view:clear` 命令（纯命令类，位于 jblade 模块） |

> 注意：`@Component` / `@ControllerAdvice` 标注的类需要应用的主类包路径能扫描到 `com.weacsoft.jaravel.vendor.springboot`。若应用包名不同，需手动 `@ComponentScan` 或通过 `@AutoConfiguration` 的 imports 文件确保 `@AutoConfiguration` 类被加载（`@AutoConfiguration` 类内部的 `@Bean` 不受组件扫描限制）。

---

## 11. 配置选项

`springboot` 模块通过 Spring Boot 自动装配机制工作，无需额外配置项。以下为可定制点：

| 定制点 | 方式 | 说明 |
| --- | --- | --- |
| 覆盖基础路由器 | 自定义 `Router` `@Bean` | `baseRouter()` 标注 `@ConditionalOnMissingBean`，用户定义的同类型 Bean 优先 |
| 注册全局中间件 | 在根 `Router` 上调用 `middleware()` | 全局中间件直接在根 Router 上声明，所有路由通过 `getAllMiddlewares()` 继承 |
| 注册别名中间件 | 在中间件类上标注 `@MiddlewareAlias`（value 可选） | 启动时由 `SpringBootRouteAutoConfiguration.scanMiddlewareAliases()` 扫描并注册到 `MiddlewareAliasRegistry`，路由中可通过别名 / Class / 类名引用 |
| 指定控制器扫描包 | 在 RouteServiceProvider 中调用 `ControllerRegistry.setScanBasePackages(...)` | 设置后框架通过 classpath 扫描指定包下 `Controllers` 实现类，使用 `AutowireCapableBeanFactory` 实例化（无需 `@Component`）；未设置则回退自动扫描容器中 `Controllers` Bean |
| 关闭响应自动装配 | 排除 `ResponseAutoConfiguration` | `@SpringBootApplication(exclude = ResponseAutoConfiguration.class)` |
| 关闭路由自动装配 | 排除 `SpringBootRouteAutoConfiguration` | 同上 |
| URL 自动解码开关 | `application.yml` 配置 `jaravel.http.url-decode-auto` | 控制是否对请求 URL 自动解码，默认 `true`（开启自动解码），设为 `false` 可关闭。由 `http` 模块读取，`springboot` 模块桥接时生效 |
| 对外基础地址 | `application.yml` 配置 `jaravel.http.base-url` | 固定框架生成绝对地址所依据的协议与主机（如 `https://example.com`），默认空（按请求自身推算）。由 `http` 模块读取，`springboot` 模块在 `baseRouter()` 创建时同步生效 |

### 排除自动装配示例

```java
@SpringBootApplication(exclude = {
    SpringBootRouteAutoConfiguration.class,
    ResponseAutoConfiguration.class
})
public class MyApp { ... }
```

---

## 12. 缓存自动装配 —— CacheAutoConfiguration

`com.weacsoft.jaravel.vendor.springboot.cache.*`

缓存的 **Spring 装配统一集中在本模块**（cache 核心模块零 Spring 依赖）：

| 类 | 职责 |
| --- | --- |
| `CacheProperties` | `@ConfigurationProperties(prefix="jaravel.cache")` 绑定（映射为 cache 模块的纯 Java `CacheConfig` 后交给 `CacheManager`） |
| `CacheAutoConfiguration` | 注册 array/file 驱动工厂、装配 `CacheManager`（收集所有 `CacheDriverFactory` + 按 stores 配置创建）、`vendor:publish` 注册（`CachePublishableConfig`） |
| `CacheAutoConfiguration.DatabaseCacheConfiguration` | database 驱动工厂条件装配：`@ConditionalOnClass(DatabaseCacheDriverFactory.class)` + `OnDatabaseCacheStoreCondition`（声明了 `driver: database` 才装配）；数据源解析顺序「`ConnectionManager` 注册表 → Spring 容器 `DataSource` Bean」 |
| `CacheStoreRegistrar` | 扫描 `@RegisterCacheStore` 注解方法，反射调用后注册 store（继承 core `AnnotationDrivenRegistrar`） |
| `OnDatabaseCacheStoreCondition` | 「声明了 `driver: database` 才装配」判定（继承本模块 `condition.OnDriverInUseCondition`，自 core 迁入） |
| `CacheArtisanAutoConfiguration` | artisan + cache-database 在 classpath 时注册 `cache:table` 命令 |

```java
@EnableConfigurationProperties(CacheProperties.class)
@Bean
public CacheManager cacheManager(CacheProperties properties, List<CacheDriverFactory> factories) {
    CacheManager manager = new CacheManager();
    factories.forEach(manager::registerDriverFactory);
    manager.initFromConfig(properties.toCacheConfig());  // Spring 属性 → cache 模块纯 Java 配置
    return manager;
}
```

> 详细行为（stores 配置、TTL、upsert 方言、artisan 命令、第三方驱动扩展）见 [cache/README.md](../cache/README.md) 第 12–13 节与 [cache-database/README.md](../cache-database/README.md)。

---

## 13. 存储自动装配 —— StorageAutoConfiguration

`com.weacsoft.jaravel.vendor.springboot.storage.*`

存储的 **Spring 装配统一集中在本模块**（storage 核心模块零 Spring 依赖，database 驱动在 `storage-database` 模块）：

| 类 | 职责 |
| --- | --- |
| `StorageProperties` | `@ConfigurationProperties(prefix="jaravel.storage")` 绑定（`enabled` / `defaultDisk` / `disks`） |
| `StorageAutoConfiguration` | `@AutoConfiguration` 主装配：注册 `StorageManager`、`LocalFilesystemDriver`、`StorageRegistrar`（`@RegisterDisk` 注解扫描） |
| `StorageAutoConfiguration.DatabaseStorageConfiguration` | database 驱动条件装配：`@ConditionalOnClass(DatabaseFilesystemDriver.class)` + `@Conditional(OnDatabaseDiskDriverCondition)`；数据源解析顺序「`ConnectionManager` 注册表 → Spring 容器 `DataSource` Bean」 |
| `StorageRegistrar` | 扫描 `@RegisterDisk` 注解方法，反射调用后注册磁盘（继承 core `AnnotationDrivenRegistrar`） |
| `OnLocalDiskDriverCondition` | local 磁盘「显式选用或缺省」判定（继承本模块 `condition.OnDriverInUseCondition`（自 core 迁入），`matchIfAbsent`） |
| `OnDatabaseDiskDriverCondition` | 「声明了 `driver: database` 才装配」判定（继承本模块 `condition.OnDriverInUseCondition`（自 core 迁入）） |
| `StorageArtisanAutoConfiguration` | artisan + storage-database 在 classpath 时注册 `storage:table` 命令 |
| `StoragePublishAutoConfiguration` | 注册 `storage` 发布 tag（发布 `StorageConfig.java`） |

```java
@EnableConfigurationProperties(StorageProperties.class)
@Bean
public StorageManager storageManager(StorageProperties properties) {
    StorageManager manager = new StorageManager();
    manager.initFromConfig(properties);  // Spring 属性 → storage 模块纯 Java 配置
    return manager;
}
```

配置示例：

```yaml
jaravel:
  storage:
    default-disk: local
    disks:
      local:
        driver: local
        root: storage/app
      files:
        driver: database        # storage-database 模块
        connection: primary     # @RegisterConnection 别名（可选）
```

> 详细行为（磁盘契约、可见性、URL 生成、database 分片、artisan 命令、第三方驱动扩展）见 [storage/README.md](../storage/README.md) 与 [storage-database/README.md](../storage-database/README.md)。

---

## 14. 自动装配 —— Redis 系（RedisAutoConfiguration / RedisCacheAutoConfiguration / SessionRedisAutoConfiguration）

`com.weacsoft.jaravel.vendor.springboot.redis.*`、`com.weacsoft.jaravel.vendor.springboot.rediscache.*`、`com.weacsoft.jaravel.vendor.springboot.sessionredis.*`

Redis 连接、Redis 缓存与 Redis Session 的 Spring 装配统一集中在本模块（redis / redis-cache / session-redis 核心模块零 Spring 依赖，三者均为本模块的 **optional** 依赖——"jar 在 classpath = 装配可用"）：

| 类 | 职责 |
| --- | --- |
| `RedisProperties` | `@ConfigurationProperties(prefix="jaravel.redis")` 绑定（client/options/connections）；`toRedisConfig()` 映射为 redis 模块纯 Java `RedisConfig` |
| `RedisAutoConfiguration` | 注册 `RedisManager` bean + `@RegisterLockProvider(value="redis", defaultProvider=true)` 分布式锁（注解驱动，不进容器） |
| `RedisPublishAutoConfiguration` | 注册 `redis` 发布 tag（静态，不受 `jaravel.redis.connections` 条件牵连） |
| `RedisCacheProperties` | `@ConfigurationProperties(prefix="jaravel.cache.redis")` 绑定（connection/auto-register 覆盖开关） |
| `RedisCacheAutoConfiguration` | `@Conditional(OnRedisCacheStoreCondition)` + `@ConditionalOnBean(RedisManager)` + `@ConditionalOnClass`：声明了 `driver: redis` 的缓存 store 才注册 `RedisCacheDriverFactory` |
| `OnRedisCacheStoreCondition` | 「声明了 `driver: redis` 才装配」判定（继承本模块 `condition.OnDriverInUseCondition`（自 core 迁入），`jaravel.cache.redis.auto-register` 为最高优先级覆盖开关） |
| `RedisCachePublishAutoConfiguration` | 注册 `redis-cache` 发布 tag（静态，与运行条件解耦） |
| `SessionRedisProperties` | `@ConfigurationProperties(prefix="jaravel.session.redis")` 绑定（connection/prefix/lifetime/cookie/auto-register 覆盖开关） |
| `SessionRedisAutoConfiguration` | `@Conditional(OnRedisSessionDriverCondition)` + `@ConditionalOnBean(RedisManager)` + `@ConditionalOnWebApplication(SERVLET)`：显式 `driver: redis` 时 `@RegisterSessionStore` 注册 `RedisSessionStore`（多机 Session 同步） |
| `OnRedisSessionDriverCondition` | 「session driver=redis」判定（继承本模块 `condition.OnDriverInUseCondition`（自 core 迁入），`jaravel.session.redis.auto-register` 覆盖开关） |
| `SessionRedisPublishAutoConfiguration` | 注册 `session-redis` 发布 tag（静态，与运行条件解耦） |

装配顺序：`RedisCacheAutoConfiguration` `@AutoConfigureAfter(RedisAutoConfiguration)`（类引用，两者同在本包）。

```yaml
jaravel:
  redis:
    client: lettuce
    connections:
      default: { host: 127.0.0.1, port: 6379, database: 0 }
      cache:   { host: 127.0.0.1, port: 6379, database: 1 }
  cache:
    stores:
      redis: { driver: redis, connection: cache }   # 显式声明才装配 redis-cache

jaravel:
  session:
    driver: redis                # 显式选用才装配 session-redis
    redis: { connection: session, prefix: laravel_session, lifetime: 30 }
```

> 详细行为（连接模式、锁 API、驱动工厂语义、TTL、Session 生命周期）见 [redis/README.md](../redis/README.md)、[redis-cache/README.md](../redis-cache/README.md) 与 [session-redis/README.md](../session-redis/README.md)。
