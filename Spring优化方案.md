> ⚠️ **历史方案（已失效，请勿据此执行）**：本文件基线为 `master @ 1d5604d`（版本 0.1.3，starter 10 个模块）。
> 后续架构演进已取代其约束：版本为 **0.1.3**（尚未发布），`starter` 聚合含 `session`/`auth-session`，
> `auth` 已与 `session` 解耦。**当前事实以 `MODULES.md` / `CHANGELOG.md` / `pom.xml` 为准。**

# Jaravel-Vendor Spring 解耦优化方案（执行版）

> **文档目的**：本文档是自包含的执行手册。一个**没有任何上下文的新会话窗口**应当能够：
> 只读本文档 + 仓库代码，按阶段执行改动，每阶段跑完规定的验证，交用户确认。
> **执行仓库状态基线**：`master` @ `1d5604d`（cache 去 Spring 化已完成并推送，版本 0.1.3）。
> **硬性规则（任何阶段、任何时候不得违反）**：
> 1. **全仓库版本保持 0.1.3**：pom、文档、本地 Maven 仓库产物一律不动，不升版本、不打 tag、不改 git 历史、不 force-push。
> 2. **starter 聚合集 = 10 个基础模块（不变）**：core / http / auth / database / artisan / event / schedule / migration / cache / storage（+ 集成层 springboot）。**任何阶段不得往 starter 里塞非基础模块**。
> 3. **测试不得触网**；不引入新的第三方依赖。
> 4. **wechat-sdk 198/198 测试必须保持全绿**（含 `WechatPublishableConfigTest` 发布模板契约、`easywechat.oauth_user.{account}` 会话契约、验签/解密异常消息文案）。
> 5. 每阶段完成 = `mvn -B -q -DskipTests clean install` EXIT=0 且 `mvn -B test` 全仓库 BUILD SUCCESS，才允许 commit；commit 后 push。
> 6. 执行窗口环境事实见 §10。

---

## 0. 背景与四条设计原则（用户已拍板）

**起因**：cache 模块原先直接依赖 `spring-boot-autoconfigure` + `spring-jdbc`，数据库驱动用 `JdbcTemplate`，装配类自带在模块里。已按以下模型完成改造（**本方案所有阶段都复刻这套模型**）：

| 原则 | 含义 |
|---|---|
| **P1 基础开箱** | 10 个基础能力模块进 starter，引入即自动装配；非基础模块（redis / jwt / wire / captcha / wechat-sdk / aether-upload / 各驱动扩展…）一律**不**进 starter |
| **P2 驱动零 Spring** | 能力驱动/扩展实现模块（cache-database、storage-database、queue-database、redis 系驱动…）本体 **100% 纯 Java**：不依赖任何 `spring-*`，不直连 spring-jdbc——DB 能力走 `database` 模块 |
| **P3 接线唯一收口** | 所有 Spring 装配（@AutoConfiguration / @ConfigurationProperties / @Bean / condition / artisan 注册 / vendor:publish 注册）**只允许**出现在 `springboot` 模块（包 `com.weacsoft.jaravel.vendor.springboot.*`）。功能模块自带的装配类逐个迁出 |
| **P4 core 是纯契约层** | core 定义契约与规范（publish / queue / view / config / lock / support / validation + Facade/App），各模块实现；**core 本体也不得依赖 Spring**——这是 P2/P3 真正成立的前提（现状 core 自身 import Spring 12 个文件，见 §6） |

**"开箱即用"的机械保证（关键机制，新会话必须理解）**：
- Maven `optional` 依赖**不传递**。所以 `springboot` 对每个驱动扩展模块声明 `optional` 依赖用于接线编译，但 `starter → springboot` **不会**把驱动 jar 带给用户应用 → "非基础 = 不进 starter = 用户显式引入才存在"是**依赖图形成的保证**，不是约定。
- 用户应用添加驱动 jar 的瞬间，springboot 层适配器上的 `@ConditionalOnClass(驱动工厂类)` 命中 → "jar 在场 = 驱动可用"的语义自动成立。
- `OnDriverInUseCondition`（core 已有模式：配置里声明了该驱动才装配）叠加"用上了才装配"。
- 因此 **未使用的驱动对 Spring 的开销为 0**（未引 jar）或"评估一个小适配器类的条件"（引了没配），驱动重量类不被实例化。

**参考实现（执行每个阶段前必须先读这三样，照抄结构）**：
1. `cache-database/` 模块（pom + `vendor.cache.database.DatabaseCacheDriver`（原生 JDBC + `RowMapper<T>` 允许 `throws SQLException` 的本地函数式接口）+ `DatabaseCacheDriverFactory`（`Supplier<DataSource>` 惰性解析 + `fromConnectionManager()` 纯入口 + `ConnectionManager.rawDataSource(alias)` 直连，无反射）+ `artisan/CacheTableCommand` + H2 测试 `DatabaseCacheDriverTest`）
2. `springboot/src/main/java/com/weacsoft/jaravel/vendor/springboot/cache/`（`CacheAutoConfiguration`（含内部 `DatabaseCacheConfiguration`：`@ConditionalOnClass(DatabaseCacheDriverFactory.class)` + `@Conditional(OnDatabaseCacheStoreCondition.class)` + 数据源解析"先 `ConnectionManager.defaultRawDataSource()` 再 `context.getBeanProvider(DataSource.class).getIfAvailable()`"）+ `CacheProperties`（@ConfigurationProperties + `toCacheConfig()` 映射到纯 POJO）+ `CacheStoreRegistrar` + `OnDatabaseCacheStoreCondition` + `CacheArtisanAutoConfiguration`）
3. `cache/` 模块现态（pom 已无 spring；`CacheManager.initFromConfig(CacheConfig)` 收纯 POJO；只有纯契约 `autoconfigure/CachePublishableConfig` 留在模块内做 vendor:publish 声明；`META-INF/spring/*.imports` 已删除）

---

## 1. 范围总表

### 1.1 本方案范围内（按阶段执行）

| 阶段 | 内容 | 状态 |
|---|---|---|
| **P1** | **storage**：拆出 `storage-database` 模块（DatabaseFilesystem* 去 JdbcTemplate 改原生 JDBC 走 database 模块）+ 7 个装配类迁 springboot + H2 测试 | **默认执行**（用户已拍板） |
| **P2** | 各功能模块自带装配类迁 springboot（模块本体去 spring 直连依赖） | **默认执行**：redis / redis-cache / session-redis / auth / event / jblade（特例见 P2-J）/ jwt / migration / model-cache / captcha / aether-upload / schedule / wire / queue-database（**仅迁装配**，驱动本体不加 JDBC 化）/ wechat-sdk（较敏感，默认执行但见 P2-W 检查点） |
| **P3** | **core 纯化 + 运行时回退 SPI 反转**（P4 落地）：core 12 个 import Spring 的文件处理 + `core.queue` 粘合迁出 + `Facade/App` 查找链纯化为静态注册表→`GlobalBeanProvider` SPI→空 | **默认执行**（P3 完成后"模块本体不含 Spring"才在运行时层面真正成立） |
| **P2-J** | jblade 落位：**不是基础** → springboot 对 jblade 改 `optional` + `@ConditionalOnClass` 条件接线；starter 不聚合 jblade（现状 starter 只经 springboot 传递带上它，需切断） | **默认执行**（用户已明确"jblade 不是基础"） |
| **P2-W** | wechat-sdk：装配类迁 springboot + pom 去掉 `spring-boot-starter`（该 SDK 本体 API 是纯的，只装配层重） | **默认执行，但执行前先向用户确认一次**（该模块与用户合作期较长，动之前问一句） |

### 1.2 明确不在本方案范围（不要动）

| 对象 | 原因 |
|---|---|
| **starter** 的聚合集 | 已与基础 10 模块对齐，保持不动 |
| **springboot** | 它就是接线收口层，只允许**增加**适配器类，不允许被解构 |
| **artisan** | Spring Boot CLI 薄适配层，职责就是 Spring（ArtisanAutoConfiguration 4 文件），保持原状 |
| **http** 模块的核心类型（`Request`/`RequestFactory`/`HttpSessionAutoConfiguration`/`SessionStoreRegistrar`/`HttpRouteArtisanAutoConfiguration`，pom 含 spring-webmvc） | 请求层核心类型直接引用 Spring/Servlet 类型，属核心重构级改动，**单独立项**，不在本方案。注意：http 的纯契约面（Middleware 接口、Router 等）保持可用 |
| **plugin-jar-*** / **plugin-java-***（7 个） | 插件生态，`PluginBeanRegistrar`/`HotPluginManager`/`PluginRouteHandler` 构建在 Spring 容器上，是另一套体系，保持原状；若其字符串 FQCN 指向被迁移的类，只需按 §7 的规则更新字符串 |
| **queue-database 的驱动本体 JDBC 化** | 用户明确：queue 特殊情况是"默认队列在 core"。queue-database 驱动能跑（JdbcTemplate 可用），本方案只迁它的装配类；驱动本体 JDBC 化列为**可选后续**（优先级低，若做，完全复刻 cache-database 模板） |
| **git 历史 / tag / gh-pages 分支** | 碰都不碰 |

### 1.3 需要用户确认的决策点（新会话执行前展示给用户勾选；未勾选的跳过）

| # | 决策 | 默认建议 |
|---|---|---|
| D1 | P2-W：wechat-sdk 装配迁出 + 去 `spring-boot-starter` | 执行 |
| D2 | **database** 模块的 `DatabaseAutoConfiguration` / `EloquentUserProviderAutoConfiguration`（7 个 Spring 文件）：它提供 `DataSource` Bean，是其他 Spring 回退的落点，迁到 springboot 属"搬家+改依赖方向"，风险高于普通模块 | **建议放到 P3 完成后单独评估**，本方案默认不动 |
| D3 | P3 完成后是否追加"queue-database / storage-database 驱动本体 JDBC 化"（可选后续） | 暂缓，按需 |
| D4 | 各阶段完成后是否 `git push`（还是只 commit 本地等用户验） | 默认每阶段验完 commit + push（仓库惯例） |

---

## 2. 目标架构（P3 完成后的最终形态）

```
┌─ core（纯 Java，零 spring import）───────────────────────────────
│   契约与规范：publish/ queue/(契约+默认Holder) view/ config/ lock/
│   support/ validation/ crypto/ pagination/ + App/Application/Facade
│   查找链（运行时回退，纯 SPI）：
│     Facade.resolve(X) = 静态注册表.get(X)
│                    → GlobalBeanProvider.getIfInstalled().bean(X)   // 若已安装
│                    → null（调用方自行降级）
│   GlobalBeanProvider（纯接口）：bean(name,type) / registerSingleton(name,instance) / install(...)
├─ 10 个基础模块（本体零 Spring import）──────────────────────────
│   http auth database artisan event schedule migration cache storage
│   +（各自按需的纯驱动，如 storage 的 local/ 盘）
├─ springboot（唯一 Spring 层）─────────────────────────────────
│   全部装配：各模块 *AutoConfiguration/*Properties/Registrar/Condition
│   Spring 适配器：GlobalBeanProvider 的 Spring 实现（启动时 install 一次）
│   每个驱动扩展模块一个小型适配器类（optional 依赖 + @ConditionalOnClass + OnDriverInUse）
│   MVC 桥接：RouterFunction/MVC resolver（现状保留）
├─ starter ── 仅聚合 基础10 + springboot（optional 驱动永远不在场）
└─ 驱动扩展模块（纯 Java，零 Spring，optional 进 springboot）────
    cache-database ✅(已完成) | storage-database (P1) | redis 系驱动 |
    queue-database(驱动暂留 JdbcTemplate,装配迁出) | wire(基于jblade增强) | …
```

**接线三件套模板**（每个驱动扩展模块在 springboot 层的标准形态，P1/P2 全部照此）：
```java
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(XxxDriverFactory.class)                       // jar 在场
@Conditional(OnXxxDriverInUseCondition.class)                     // 配置选了才装配
static class XxxDriverConfiguration {
    @Bean @ConditionalOnMissingBean
    public XxxDriverFactory xxxDriverFactory(ApplicationContext ctx) {
        return new XxxDriverFactory(() -> {                        // 数据源惰性解析
            DataSource ds = ConnectionManager.defaultRawDataSource();
            if (ds == null) ds = ctx.getBeanProvider(DataSource.class).getIfAvailable();
            return ds;
        });
    }
}
```
（无 DB 需求的驱动，如 redis 系，去掉 DataSource 解析，保持原有 RedisManager 注入语义即可。）

---

## 3. P1 —— storage 拆分（复刻 cache → cache-database）

### 3.1 现状（已核实的文件清单）

```
storage/
├── RegisterDisk / StorageException / StorageManager / facade/Storage / util/MimeTypeGuesser   [保留，纯]
├── contract/ {DiskDefinition, FileInfo, Filesystem, FilesystemDriver, Visibility}           [保留，纯契约]
├── local/  {LocalFilesystem, LocalFilesystemDriver}                                          [保留，默认盘]
├── database/ {DatabaseFilesystem, DatabaseFilesystemDriver}                                  [迁出 → storage-database]
│     └── DatabaseFilesystem 第 9 行 import org.springframework.jdbc.core.JdbcTemplate（main 代码直用 JdbcTemplate）
├── artisan/StorageTableCommand                                                                [迁出 → storage-database]
└── autoconfigure/ {StorageAutoConfiguration, StorageProperties, StorageRegistrar,
     StorageArtisanAutoConfiguration, OnDatabaseDiskDriverCondition, OnLocalDiskDriverCondition,
     StoragePublishAutoConfiguration, StoragePublishableConfig[纯,留]}                          [7 类迁 springboot；PublishableConfig 留]
```
`storage/pom.xml` 现状依赖：core、http、artisan(optional)、migration(optional)、**spring-boot-autoconfigure（必需）**、spring-boot-configuration-processor(optional)、**spring-web（必需）**、**spring-jdbc（必需）**、slf4j。
imports 文件（3 条）：`StorageAutoConfiguration | StoragePublishAutoConfiguration | StorageArtisanAutoConfiguration`。

### 3.2 改动步骤

1. **新建 `storage-database` 模块**（根 pom 加 `<module>` + dependencyManagement 条目，写法照抄 `cache-database` 的 pom 位置）：
   - pom 依赖：`storage`、`database`、slf4j、artisan(optional)、migration(optional)；test：junit + h2。**不含任何 spring**。
   - 包 `com.weacsoft.jaravel.vendor.storage.database`：
     - `DatabaseFilesystem`：`JdbcTemplate` → 原生 JDBC（`Connection/PreparedStatement/ResultSet`；助手方法抛未受检异常 `IllegalStateException`；行映射用本地 `@FunctionalInterface Mapper<T>{ T map(ResultSet) throws SQLException; }` —— 参考 `cache-database/.../DatabaseCacheDriver.java` 的 `executeUpdate/queryRows/executeSql/RowMapper` 四件套与受检异常处理）
     - `DatabaseFilesystemDriver`：去 JdbcTemplate 化；数据源解析语义保持"ConnectionManager 注册表 → Supplier 回退"
     - `artisan/StorageTableCommand`：从 `storage/artisan/` 平移（改包名即可）
   - H2 测试 `DatabaseFilesystemTest`：建表/写/读列/更新/删除/方言路径，参考 `DatabaseCacheDriverTest` 的模式（`jdbc:h2:mem:storage;MODE=MySQL;DB_CLOSE_DELAY=-1`）
   - `README.md`：照 `cache-database/README.md` 结构写
2. **storage 模块纯化**：
   - 删除 `database/` 包、`artisan/` 包、6 个装配类（`StoragePublishableConfig` 留）、`META-INF/spring/*.imports` 文件
   - pom 去 spring-boot-autoconfigure / spring-jdbc / configuration-processor；**spring-web 先 `git grep -n 'org\.springframework\.web' -- storage/src/main` 查明用途**：若仅装配类用 → 一并删；若 `facade/Storage` 或 `StorageManager` 依赖了 `spring-web` 类型 → 该依赖点随 P3 的 SPI 化一并处理（**记录到 P3 的工作清单**）
   - README 更新（照 cache/README 的改法：模块描述、依赖表、类总览、指向 storage-database/springboot 的章节）
3. **springboot 接管**（包 `com.weacsoft.jaravel.vendor.springboot.storage`）：
   - `StorageProperties`（@ConfigurationProperties + 映射纯 POJO 的 toXxxConfig()，照 cache 的 `toCacheConfig()` 写法）
   - `StorageAutoConfiguration`（照 `vendor.springboot.cache.CacheAutoConfiguration`，含 StorageRegistrar 注解扫描的装配；`OnLocalDiskDriverCondition`/`OnDatabaseDiskDriverCondition` 迁入，纯谓词留在 core/storage 侧的模式沿用 `OnDriverInUseCondition`）
   - `StorageDatabaseConfiguration` 内部类：`@ConditionalOnClass(DatabaseFilesystemDriver.class)` + `@Conditional(OnDatabaseDiskDriverCondition.class)` + Supplier 数据源（模板见 §2）
   - `StorageArtisanAutoConfiguration`（注册 `StorageTableCommand`，`@ConditionalOnClass({ArtisanCommand, DatabaseFilesystemDriver})`）
   - `StoragePublishAutoConfiguration`（纯类 `StoragePublishableConfig` 的 vendor:publish 静态注册，照 `vendor.springboot.cache.CacheAutoConfiguration` 的 static 块写法）
   - springboot pom：`storage`（compile）+ `storage-database`（optional）+ `database`（optional，若模板需要）
   - imports 文件追加 2~3 条（`StorageAutoConfiguration` / `StoragePublishAutoConfiguration` / `StorageArtisanAutoConfiguration` 新 FQCN）
4. **字符串 FQCN 引用更新**（已知 2 处，执行前用 §7 的 grep 再全量确认一遍）：
   - `aether-upload/.../AetherUploadAutoConfiguration.java:30`：`afterName = { ..., "com.weacsoft.jaravel.vendor.storage.autoconfigure.StorageAutoConfiguration" }` → 新 FQCN
5. **验证**：§8 全量 + 专项：`mvn -B test -pl storage,storage-database,springboot,aether-upload` 全绿；`vendor:publish --tag=storage` 模板内容与改造前逐字节一致（模板字符串不动，只动装配位置）。

**P1 验收**：`git grep -l 'org\.springframework' -- storage/src/main/java` 返回 0；storage-database 全绿；全仓库 BUILD SUCCESS；commit（信息模板见 §10）+ push。

---

## 4. P2 —— 各模块装配类搬家（统一 recipe，逐模块执行）

**统一 recipe**（每模块执行一次；`<mod>` 代入模块名，`<area>` 为其领域名）：

1. 读 `<mod>/src/main/resources/META-INF/spring/...AutoConfiguration.imports` 得到该模块装配类清单。
2. 在 `springboot/src/main/java/com/weacsoft/jaravel/vendor/springboot/<area>/` 建同名类（改包名；`@AutoConfigureAfter/Before(name=...)` 字符串指向已迁移类时按 §7 更新；`@ConditionalOnBean/@Condition` 逻辑不动）。
3. `@ConfigurationProperties` 类随装配类迁走；若该 Properties 类型被模块内的**纯**类引用（类型签名出现）→ 在模块内造一个纯 POJO（字段一致）承载 API，Properties 加 `toXxxConfig()` 映射（cache 的 `CacheProperties.toCacheConfig()` 样板）。
4. vendor:publish 静态注册块移到 springboot 侧对应 AutoConfiguration 的 static 块（参考 `vendor.springboot.cache.CacheAutoConfiguration`）；纯 `*PublishableConfig` 声明类**留在原模块**（它是纯契约载体，不迁）。
5. `<mod>/pom.xml` 去掉 spring-boot-autoconfigure / spring-boot-configuration-processor / spring-web / spring-jdbc 中已不需要的项；**去一项前必须 `git grep -n 'org\.springframework' -- <mod>/src/main` 确认真无引用**（模板字符串里的 `import org.springframework...` 不算，那是发布给用户的配置代码，合法！——`CachePublishableConfig` 里就有）。
6. 删除 `<mod>` 的 imports 文件；springboot imports 文件追加新条目。
7. springboot pom 视需要加该模块依赖（驱动扩展类模块用 `optional`）。
8. 专项验证 + 全仓库 `mvn -B test`；commit + push。

### 4.1 逐模块清单（P2 默认范围内）

| 模块 | 迁出类 | 留在模块（纯） | 备注/检查点 |
|---|---|---|---|
| **redis-cache** | `RedisCacheAutoConfiguration`、`RedisCacheProperties`、`RedisCachePublishAutoConfiguration` | `RedisCacheDriver`、`RedisCacheDriverFactory`、`RedisCachePublishableConfig`（纯） | **驱动已纯**（已核实：只有 3 个装配类沾 Spring）→ 纯搬家，无逻辑改动 |
| **redis** | `RedisAutoConfiguration`、`RedisProperties`、`RedisPublishAutoConfiguration` | `RedisManager` 等连接管理、`RedisPublishableConfig`（纯） | redis 不在 starter 基础集 → springboot 对其依赖用 `optional` |
| **session-redis** | `SessionRedisAutoConfiguration`、`SessionRedisPublishAutoConfiguration`（+ 其 Properties，若有） | 会话 store 纯实现 + PublishableConfig | 同 redis |
| **auth** | `AuthAutoConfiguration`、`AuthPublishAutoConfiguration`（+Properties 若有） | Guard/Provider 纯实现 + PublishableConfig | auth **在** starter 基础集 → springboot 对其依赖为 compile（保持开箱语义） |
| **event** | `EventAutoConfiguration` | `EventDispatcher`/队列契约消费端 + publish 声明 | event **在**基础集 |
| **jblade** | `ViewAutoConfiguration`、`JbladeArtisanAutoConfiguration` | 模板引擎实现 + PublishableConfig | **P2-J 特例**，见 4.3 |
| **jwt** | `JwtAutoConfiguration`（+Properties） | JWT 纯实现 | 去 `spring-web` 依赖（核实引用后） |
| **migration** | `MigrationAutoConfiguration`、`MigrationArtisanAutoConfiguration`、`MigrationPublishAutoConfiguration` | `JdbcExecutor`（已是纯 JDBC 先例）/`MigrationGenerator` 等 + PublishableConfig | 执行层已纯，纯搬家 |
| **model-cache** | `ModelCacheAutoConfiguration` | 注解/拦截器纯实现 | ⚠️ 其 `ModelCacheAutoConfiguration:29` 的 `@AutoConfigureAfter(name="com.weacsoft...cac...")` 字符串引用的是**旧 cache 包名**（已不存在的类）→ 更新为 `com.weacsoft.jaravel.vendor.springboot.cache.CacheAutoConfiguration`（Spring 对不存在的 name 字符串不报错但无排序意义，顺手修对） |
| **captcha** | `CaptchaAutoConfiguration`（注意现包名 `vendor.captcha.springboot`——迁入 springboot 时改包） | 生成器纯实现 | |
| **aether-upload** | `AetherUploadAutoConfiguration`、`AetherUploadPublishAutoConfiguration`（+Properties） | Manager/Controller/Store 纯实现 + PublishableConfig | 其 `afterName` 两个字符串（cache ✓已修 / storage 待 P1 后修）按 §7 全量核对 |
| **schedule** | `ScheduleAutoConfiguration`、`SchedulePublishAutoConfiguration`、`ScheduleRegistrar`、`ScheduleRunner`（+Properties） | 调度纯内核 | 去 spring-context（核实 `ScheduleRunner` 是否用了 Spring 调度 API——若用，改为纯 `ScheduledExecutorService` 语义或把 Runner 整个留在 springboot 侧） |
| **wire** | `WireAutoConfiguration`（现包名 `vendor.wire.springboot`） | wire 渲染/协议纯实现 | wire 基于 jblade 增强 → 其适配器可加 `@ConditionalOnClass(jblade 渲染类)` 使 wire 无 jblade 时不装配 |
| **queue-database** | `QueueDatabaseAutoConfiguration`、`RedisQueueAutoConfiguration`、`QueueArtisanAutoConfiguration`（+`QueueDatabaseProperties`） | `DatabaseQueueDriver/Dispatcher/Worker`、`RedisQueueDriver`、publish 声明 | **驱动本体不加 JDBC 化**（用户拍板：queue 的真正目标是 core 的默认队列粘合，归 P3）；去 spring-jdbc 依赖需**保留**给驱动用——⚠️ 驱动仍 import JdbcTemplate，故 queue-database 的 `spring-jdbc` **本阶段不删**（或降级 optional 并注释说明），P3 后视 D3 再定 |
| **wechat-sdk** | `WechatAutoConfiguration`、`WechatPublishAutoConfiguration` | 全部 SDK API（`OfficialAccountService`/`WeChatServer`/`WechatKernel`/`WeChatOAuth`/… 均纯） + `WechatPublishableConfig`（纯） | **P2-W 检查点**：执行前先问用户 D1；迁出后 pom 去 `spring-boot-starter`（保留 `spring-web`？核实 `WeChatOAuthMiddleware` 是否引用 Spring 类型——它实现的是 `http.Middleware` 纯接口，预计可全去，仅留 `jakarta.servlet-api` test 依赖）；**198/198 测试 + publish 模板字节级一致**是硬验收 |

### 4.2 不在 P2 默认范围的（已核实但暂缓）

- **database**：`DatabaseAutoConfiguration`、`EloquentUserProviderAutoConfiguration`（D2，默认不动，P3 后单独评估）。
- **http**：5 个 Spring 文件属核心类型重构，单独立项。
- **artisan / plugin-\***：保持原状（§1.2 理由）。

### 4.3 P2-J —— jblade 落位（"不是基础"的机械实现）

1. `springboot/pom.xml`：jblade 依赖 `compile` → `<optional>true</optional>`（starter 不再传递拿到 jblade；用户应用要 Blade 视图就显式引 jblade——jar 在场时 springboot 侧 `@ConditionalOnClass(jblade 渲染类)` 的 View 接线自动生效，wire 同）。
2. `springboot` 中凡硬 import jblade 类型的装配类（View/Blade 相关）包进 `@ConditionalOnClass` 的内部配置类（模板 §2），使**没有 jblade 的应用不会加载任何 Blade 类**。
3. `jblade/pom.xml` 去 spring-core/spring-boot-autoconfigure（其自带装配类照 4.1 recipe 迁出；`jblade/README` 同步）。
4. 验收：新建最小应用依赖 `starter`（不含 jblade）编译运行成功；加 jblade 后 Blade 视图正常。现有 springboot 测试（`SpringBootRouteAutoConfigurationTest` 27 例含视图相关）保持绿。

### 4.4 P2 全局验收

- 对 4.1 表内每个模块：`git grep -l 'org\.springframework' -- <mod>/src/main/java` 返回 **0**（例外只有 ① 模板字符串里的 import 行；② queue-database 驱动因 D3 暂缓保留 JdbcTemplate 引用——该模块允许，其他模块不允许）。
- wechat-sdk 198/198；全仓库 BUILD SUCCESS；starter 聚合集不变；commit + push。

---

## 5. P3 —— core 纯化 + 运行时回退 SPI 反转（P4 落地）

> **为什么这是"真正纯"的钥匙**：现状 `Facade.resolve(beanClass)` 实现 = `return SpringContext.bean(beanClass)`（core 硬编码 Spring 调用）；且 core pom 直连 spring-context + spring-boot-autoconfigure。P1/P2 只能做到各模块"自己 pom 无 spring"，**运行时调用链仍落地 Spring**。P3 把这层反转掉。

### 5.1 现状（已核实：core 中真正 import Spring 的 12 个文件）

`CoreAutoConfiguration`、`OnDriverInUseCondition`(10 处 import)、`ConfigDefinitionRegistrar`、`ConfigRepository`、`LockProviderRegistrar`、`ProviderRegistry`、`QueueDriverRegistrar`、`QueueProperties`、`AnnotationDrivenRegistrar`(4)、`AnnotationScanner`(3)、`SingletonRegistrar`、`SpringContext`(7)。
（`AppPublishableConfig` 仅模板字符串提及 Spring，合法保留。）

另外：`core.queue` 内混有 Spring 粘合——`QueueProperties`（@ConfigurationProperties）、`QueueDriverRegistrar`（ApplicationContext 扫描）；用户已拍板：**queue 的"特殊情况"就是默认队列（Holder/契约）在 core、额外驱动在 queue-database，真正要动的是 core 里这团粘合**。

### 5.2 设计（新会话按此实现；命名可微调但语义不可变）

1. **core 新增纯 SPI**（零 Spring import）：
   ```java
   package ...core.lookup;
   public interface GlobalBeanProvider {
       Object bean(String name, Class<?> type);
       Object bean(Class<?> type);
       void registerSingleton(String name, Object instance);
   }
   public final class GlobalLookup {
       private static volatile GlobalBeanProvider provider;   // 未安装 = null
       public static void install(GlobalBeanProvider p) { provider = p; }
       public static GlobalBeanProvider getIfInstalled() { return provider; }
   }
   ```
2. **`Facade.resolve` / `Application` 查找链**改为：
   `静态注册表（显式注册，现状 Application.registerSingleton 的本地表）→ GlobalLookup.getIfInstalled().bean(...) → null`；删除对 `SpringContext` 的一切引用。`SpringContext` 类整体**删除**（其能力并入 5.3 的 Spring 适配器）。
3. **registrar 泛化**：`AnnotationDrivenRegistrar`/`AnnotationScanner`/`SingletonRegistrar` 把 `ApplicationContext` 参数抽象为"Bean 取值函数"（如 `BiFunction<String,Class,Object>` 或 `Supplier<Object>` 列表）纯接口；Spring 侧适配器在 springboot 用 `ApplicationContext::getBean` 实现。各 `@RegisterXxx` 注解与产物登记逻辑不动（`QueueDriverHolder`、`PublishableRegistry`、`MiddlewareAliasRegistry` 等静态注册表保持）。
4. **`OnDriverInUseCondition` 拆分**：core 保留纯谓词（读配置文本/属性源判定驱动是否在用，`ConfigRepository` 的纯接口化）；Spring `Condition` 适配器（`implements org.springframework.context.annotation.Condition`）放 springboot，委托 core 纯谓词。P1/P2 已迁入 springboot 的各 `On*DriverCondition` 一并改为委托式。
5. **`core.queue` 粘合迁出**：`QueueProperties`、`QueueDriverRegistrar` → `springboot/vendor/springboot/queue/`（连同默认队列 + queue-database 的装配收拢在 `vendor.springboot.queue` 下）；`QueuedJob/QueueDriver/QueueDriverHolder/RegisterQueueDriver` 留在 core（契约 + 默认实现，纯）。
6. **其余 4 个文件**（`ConfigDefinitionRegistrar`/`ConfigRepository`/`LockProviderRegistrar`/`ProviderRegistry`/`CoreAutoConfiguration`）逐个判定：
   - 纯注册表/仓库逻辑（ProviderRegistry、LockProviderRegistrar 的登记语义）→ 去 Spring 类型、保留在 core；
   - 本质是 Spring 装配的（CoreAutoConfiguration、ConfigRepository 的 Spring 部分）→ 迁 `springboot/vendor/springboot/core/`；
   - 每个文件动手前在提交信息里写一句"为什么这么归类"。
7. **core 安装点**：`springboot` 新增 `vendor.springboot.core.CoreSpringConfiguration`（@AutoConfiguration，最先装配）：`GlobalLookup.install(new SpringBeanProvider(context))`；承接原 `CoreAutoConfiguration` 的 Bean。core 的 imports 文件删除。
8. **core/pom.xml**：去 spring-context、spring-boot-autoconfigure（+ 残留清理），保留 jackson/slf4j/jakarta.annotation 之类纯依赖。**验收即 P4 成立**。

### 5.3 D2（database 模块装配）——P3 完成后由用户决定

`DatabaseAutoConfiguration`/`EloquentUserProviderAutoConfiguration` 迁入 springboot 需处理与 Spring `DataSourceAutoConfiguration` 的顺序关系（现状 database 模块自带 imports 与 `@AutoConfigureAfter(name=...)` 语义），**迁移时逐条核对 `@AutoConfigureAfter(@Before)` 字符串并重放全部测试**；用户确认 D2=是 才做。

### 5.4 P3 验收（最高标准）

- `git grep -l 'import org\.springframework' -- core/src/main/java` 返回 **0**；`core/pom.xml` 无任何 Spring 工件。
- 全仓库 BUILD SUCCESS（33+ 模块）；**wechat-sdk 198/198**；`vendor:publish`（cache/storage/queue/wechat-sdk/auth…全 tag）模板内容与 P3 前**逐字节一致**（`PublishableRegistry` 快照对比脚本：P3 前 `git stash` 前后各跑一次 artisan `vendor:publish --dry-run`（若无 dry-run 则发布到临时目录 diff）留档）。
- **非 Spring 可用性冒烟**（新增一个无 Spring 上下文的测试，建议放 core 或 cache 模块）：
  ```java
  // 不启动任何 Spring；手动 install 一个 Map 版 GlobalBeanProvider；
  // Cache.put/get 通过 Facade 全链路成功；移除 provider 后 Facade 返回 null 且调用方降级不抛 Spring 类加载异常
  ```
- commit + push。P3 完成 = **本方案全部完成**，向用户输出总验收报告（对照 §8 清单逐项打勾）。

---

## 6. 全局不变量与验证清单（每阶段结束都对一遍）

| # | 不变量 | 验证命令/方法 |
|---|---|---|
| V1 | 版本 0.1.3 全仓库不动 | `git grep -n '0\.1\.3\|0\.2\.0' -- pom.xml */pom.xml` → 0 命中；提交 diff 中无版本号变更 |
| V2 | 全仓库编译 + 测试绿 | `[Net.ServicePointManager]::SecurityProtocol=[Net.ServicePointManager]::SecurityProtocol -bor 3072; mvn -B -q -DskipTests clean install` EXIT=0；`mvn -B test` BUILD SUCCESS |
| V3 | wechat-sdk 198/198（含 publish 模板、会话键、异常文案） | V2 输出中 `Tests run: 198, Failures: 0` |
| V4 | starter 聚合集 = 基础10 + springboot | `Select-String starter\pom.xml '<artifactId>'` 对照 §0 P1 行 |
| V5 | vendor:publish 各 tag 模板内容不变 | 发布到临时目录 diff（至少 cache/storage/wechat-sdk/auth 四个 tag） |
| V6 | 目标模块零 Spring import | §3 P1 验收 / §4.4 / §5.4 对应 grep |
| V7 | 不引入新第三方依赖 | diff 中新增 `<dependency>` 只允许 `io.github.lijialong1313:*` 内部件 |
| V8 | git 卫生 | 无 tag 变更、无历史改写、工作区 clean 后提交 |

**每阶段 commit 信息模板**：
```
refactor(<module>): <一句话>（Spring 解耦 P<n>）

- <变更点 1>
- <变更点 2>
- 测试：全仓库 N 模块通过；<专项测试>
- 版本保持 0.1.3；starter 聚合集不变
```

---

## 7. 执行规范与已知坑（本系列改动血泪实录，必看）

1. **字符串 FQCN 引用是隐形炸弹**：`@AutoConfigureAfter(before/afterName=...)`、`@AutoConfigureBefore(name=...)` 引用的是**字符串**，类迁走后 Spring 不报错（不存在的 name 被忽略）但排序失效且语义过期。每个阶段执行前跑：
   ```
   git grep -n 'afterName\|beforeName\|AutoConfigureAfter(name\|AutoConfigureBefore(name' -- '*.java'
   ```
   逐处核对字符串指向的 FQCN 是否仍然有效（已知存量：aether-upload→storage、model-cache→旧 cache 包名、plugin-jar-multi-tenant→某 `com.w...` 前缀——逐条看）。
2. **静态初始化陷阱**：`Class X = Y.class` 不触发静态块；注册类必须 `new` 一次或经 Spring 加载才注册。测试里要 `assertNotNull(new XxxPublishAutoConfiguration())`（wechat `WechatPublishableConfigTest` 先例）；迁 springboot 后各 publish 静态注册要补同类回归测试。
3. **受检异常**：纯 JDBC 改写时 `ResultSet.getString` 抛受检异常，lambda 接口必须声明 `throws SQLException`（`RowMapper<T>` 模式，见参考实现）；SQL 助手统一抛未受检 `IllegalStateException`，保持旧的"put 失败返回 false 不抛出 / get 失败向上抛"行为不变。
4. **`optional` 不传递**是"非开箱"的机制基础——不要图省事把 springboot 对驱动模块的依赖写成 compile，会破坏 §0 的 P1 原则（starter 会意外带上驱动 jar）。
5. **install 顺序**：改了某模块公共 API 后，`mvn -pl <m> test` 是从 `D:\maven\local` 解析兄弟模块的——必须先 `mvn -B -q -pl <依赖方> -am install -DskipTests` 再跑测试（踩过的坑：stale jar 导致 NoSuchMethod）。
6. **工具坑**：本目录 `glob` 工具在 Windows 上不稳定，用 `pwsh Get-ChildItem`/`git grep`；`edit` 工具要求先 `read`，且 old_string 必须逐字符匹配（CRLF/缩进——**从 read 输出复制锚点**）；PowerShell 管道里 `$_` 在 `For-Object` 与 `Group-Object` 混用时注意 null；`git grep -- '*/src/...'` 通配 pathspec 在本机有怪癖，**不带 pathspec 全仓 grep 后再过滤**更稳。
7. **Mockito 坑**：`HttpServletRequest` mock 必须 stub `getHeaderNames()` 为空 `Enumeration`（`Request.setRequest` 会遍历）；`WechatTransport` mock 返回 `WeChatResponse.of(Map)`。
8. **DSH 环境**：审批提示已禁用——任何情况下**不要**设置 `sandbox_permissions`；文件策略 danger-full-access。pwsh 是唯一 shell 工具。
9. **不要做**：升版本、打 tag、force-push、改 git 历史、动 gh-pages 分支、动 starter 聚合集、动 plugin-*/artisan/springboot 的既有接线、为求"更纯"而改 wechat 的异常消息文案/会话键/发布模板（V3/V5 会抓）。
10. **每阶段开干前**：`git status` 必须 clean；`git log --oneline -3` 确认基线；建 todo 清单（照本方案 §3/§4/§5 的条目）；完成后对照 §6 不变量表逐项打勾再提交。

---

## 8. 阶段执行顺序与回滚

```
P1 storage          → 全量回归 → commit+push → 用户确认
P2 逐模块(4.1 表)    → 每模块回归+commit → 全部完成 → 用户确认
   （建议顺序：redis 系三件套 → auth/event/migration/model-cache/captcha
     → jwt/schedule/aether-upload/wire → jblade(P2-J) → queue-database(仅装配)
     → wechat-sdk(P2-W, 先问 D1)）
P3 core 纯化         → 最高验收(§5.4) → commit+push → 总验收报告
（D2 database / D3 驱动 JDBC 化 = P3 后单独决策）
```

回滚：每阶段独立 commit 边界 → `git revert <commit>`；DSH 自身配置问题用 undo_* 工具（与本仓库无关，别混用）。**任何阶段发现方案描述与实际代码冲突：停下来向用户报告冲突点**（附 `git grep` 证据），不要自行扩大解释。

---

## 9. 环境事实（执行窗口用）

- 系统：Windows；shell：`pwsh`（DSH 内置工具调用）；工作目录：`D:\0code\ai\work\jaravel-vendor`
- Maven 本地仓库：`D:\maven\local`；git remote：`https://github.com/weacsoft/jaravel-vendor.git`（master 直推）
- 构建：`mvn -B -q -DskipTests clean install`（全量约 30~60s，33+ 模块）；测试：`mvn -B test`
- 关键测试存量（基线全绿，P 阶段不得回退）：wechat-sdk **198**（153 旧 + 42 内核/OAuth + 3 publish）；springboot 31（含 27 例上下文启动）；jblade 54；storage 42；captcha 51；wire 42；migration 47；queue-database 14；aether-upload 21；auth 21；jwt 15；redis-cache 14；redis 12；session-redis 7；event 6；schedule 6；model-cache 8；cache 23；cache-database 14
- 会话契约样例（勿破坏）：`easywechat.oauth_user.{account}`（value `WeChatOAuthUser`，`getId()==openid`）；`easywechat.oauth_state.{account}`
- 当前基线：`master` @ `1d5604d`（其后不应有新的未决改动；开干前 `git status` 确认）

## 10. 开工检查单（新会话第一天按序做）

- [ ] 读本文档 §0/§2/§7 三节（原则、模型、坑）；读参考实现三件套（§0 末列 3 项）
- [ ] `git status` clean、`git log --oneline -3` 基线确认、`mvn -B test` 全绿（基线留底，V2 对照用）
- [ ] 向用户展示 §1.3 决策清单（D1~D4）拿到勾选结果
- [ ] 按 §8 顺序开 P1；每个 commit 带 §6 的 commit 信息模板
- [ ] 每阶段结束输出：本阶段 diff 摘要 + §6 不变量打勾表 + 下阶段预告
- [ ] 全方案结束：总验收报告（V1~V8 全勾 + P3 冒烟测试输出 + 各模块零 Spring import grep 结果汇总）
