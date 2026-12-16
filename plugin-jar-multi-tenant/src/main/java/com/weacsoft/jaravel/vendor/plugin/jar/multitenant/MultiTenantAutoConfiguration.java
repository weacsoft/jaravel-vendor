package com.weacsoft.jaravel.vendor.plugin.jar.multitenant;

import com.weacsoft.jaravel.vendor.plugin.jar.autoconfigure.PluginJarProperties;
import com.weacsoft.jaravel.vendor.plugin.jar.integration.PluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.manager.HotPluginManager;
import com.weacsoft.jaravel.vendor.plugin.jar.persistence.MetadataPersistence;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginBeanRegistrar;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginRouteRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.File;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.security.ProtectionDomain;

/**
 * 多租户插件自动装配。
 * <p>
 * 通过 {@link AutoConfigureBefore} 在 {@code PluginJarAutoConfiguration} 之前执行，
 * 提供租户感知版本的 {@link PluginBeanRegistrar}、{@link PluginRouteRegistrar} 和
 * {@link HotPluginManager} Bean。由于原版使用 {@code @ConditionalOnMissingBean}，
 * 原版自动装配会跳过这些 Bean 的创建，仅创建 {@link MetadataPersistence} 和
 * {@link PluginIntegration} 等未被覆盖的 Bean。
 * <p>
 * <h3>激活条件</h3>
 * <ul>
 *   <li>classpath 中存在 {@code plugin-jar-multi-tenant}（引入本 Maven 依赖）</li>
 *   <li>{@code jaravel.plugin-jar.multi-tenant.enabled=true}（默认 true）</li>
 *   <li>Web Servlet 环境</li>
 * </ul>
 * <p>
 * <h3>不引入本模块时</h3>
 * 系统使用原版 {@code PluginJarAutoConfiguration}，行为完全不变（单例插件模式）。
 * <p>
 * <h3>引入本模块后</h3>
 * <ul>
 *   <li>pluginId 不含分隔符（如 {@code blog}）：行为与原版一致（无租户前缀）</li>
 *   <li>pluginId 含分隔符（如 {@code studentA@blog}）：自动按租户隔离 Bean 和路由</li>
 * </ul>
 */
@AutoConfiguration
@AutoConfigureBefore(name = "com.weacsoft.jaravel.vendor.plugin.jar.autoconfigure.PluginJarAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(HotPluginManager.class)
@ConditionalOnProperty(prefix = "jaravel.plugin-jar.multi-tenant", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(MultiTenantProperties.class)
public class MultiTenantAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantAutoConfiguration.class);

    /**
     * 租户感知的 Bean 注册器。
     * <p>
     * 覆盖原版 {@code PluginBeanRegistrar}，在注册/注销 Bean 时自动添加租户前缀。
     *
     * @param applicationContext Spring 应用上下文
     * @return 租户感知的 Bean 注册器
     */
    @Bean
    @ConditionalOnMissingBean
    public PluginBeanRegistrar pluginBeanRegistrar(ConfigurableApplicationContext applicationContext) {
        log.info("启用多租户插件 Bean 注册器");
        return new TenantAwarePluginBeanRegistrar(applicationContext);
    }

    /**
     * 租户感知的路由注册器。
     * <p>
     * 覆盖原版 {@code PluginRouteRegistrar}，在注册路由时自动添加租户前缀到路径和 Bean 名称。
     *
     * @param handlerMapping Spring MVC 的 RequestMappingHandlerMapping
     * @param beanRegistrar  Bean 注册器
     * @param integration    jaravel 集成
     * @return 租户感知的路由注册器
     */
    @Bean
    @ConditionalOnMissingBean
    public PluginRouteRegistrar pluginRouteRegistrar(RequestMappingHandlerMapping handlerMapping,
                                                     PluginBeanRegistrar beanRegistrar,
                                                     PluginIntegration integration) {
        log.info("启用多租户插件路由注册器");
        return new TenantAwarePluginRouteRegistrar(handlerMapping, beanRegistrar, integration);
    }

    /**
     * 租户感知的热插件管理器。
     * <p>
     * 覆盖原版 {@code HotPluginManager}在启用/禁用插件时注入租户上下文。
     * 初始化逻辑与原版一致：定位核心 JAR、初始化共享 ClassLoader、自动恢复插件。
     *
     * @param properties     插件配置
     * @param beanRegistrar  Bean 注册器
     * @param routeRegistrar 路由注册器
     * @param persistence    元数据持久化（由原版 PluginJarAutoConfiguration 提供）
     * @param integration    jaravel 集成（由原版 PluginJarAutoConfiguration 提供）
     * @param mtProperties   多租户配置
     * @return 租户感知的热插件管理器
     */
    @Bean
    @ConditionalOnMissingBean
    public HotPluginManager hotPluginManager(PluginJarProperties properties,
                                             PluginBeanRegistrar beanRegistrar,
                                             PluginRouteRegistrar routeRegistrar,
                                             MetadataPersistence persistence,
                                             PluginIntegration integration,
                                             MultiTenantProperties mtProperties) {
        Path pluginsDir = resolvePluginsDir(properties);
        TenantAwareHotPluginManager manager = new TenantAwareHotPluginManager(
                pluginsDir, beanRegistrar, routeRegistrar, persistence, integration,
                properties.isAutoRegister(), mtProperties.getSeparator());

        // 定位核心 JAR 路径（使注解类对插件可见）
        Path coreJarPath = locateCoreJarPath();
        if (coreJarPath != null) {
            manager.setCoreJarPath(coreJarPath);
        }
        // fat jar 模式：嵌套 jar 路径无法解析为文件系统路径时，coreJarPath 为 null，
        // 但 SharedClassLoader 的 parent（LaunchedClassLoader）已能加载 BOOT-INF/lib 内
        // 全部共享类（含注解类），故仍须初始化共享 ClassLoader（传 null 即可）。
        // 与 PluginJarAutoConfiguration 的修法保持一致（12053d3）：
        // 否则多租户模式下共享 ClassLoader 不初始化，enablePlugin 直接抛
        // IllegalStateException，热插拔完全不可用。
        manager.initSharedClassLoader(coreJarPath, resolveFrameworkVersion());
        log.info("多租户插件管理器初始化: separator={}, coreJar={}", mtProperties.getSeparator(), coreJarPath);

        // 自动恢复已启用的插件
        if (properties.isAutoRestore()) {
            try {
                manager.loadPersistedPlugins();
            } catch (Exception e) {
                log.error("自动恢复插件失败", e);
            }
        }
        return manager;
    }

    /**
     * 解析插件目录路径。
     */
    private Path resolvePluginsDir(PluginJarProperties properties) {
        Path pluginsDir = Paths.get(properties.getPluginsDir());
        try {
            Files.createDirectories(pluginsDir);
        } catch (Exception e) {
            log.warn("创建插件目录失败: {}", pluginsDir, e);
        }
        return pluginsDir;
    }

    /**
     * 定位核心 JAR 路径。
     * <p>
     * 通过 {@code PluginJarAutoConfiguration}（位于 plugin-jar-core）的
     * {@link ProtectionDomain} 获取其所在 JAR/目录：共享 JAR 需要包含
     * plugin-jar-core 中的注解与接口类，若取本类所在构件，
     * 多模块分别打包时核心类将不可见。
     */
    protected Path locateCoreJarPath() {
        try {
            ProtectionDomain pd =
                    com.weacsoft.jaravel.vendor.plugin.jar.autoconfigure.PluginJarAutoConfiguration.class
                            .getProtectionDomain();
            if (pd == null) {
                return null;
            }
            CodeSource cs = pd.getCodeSource();
            if (cs == null) {
                return null;
            }
            URL location = cs.getLocation();
            if (location == null) {
                return null;
            }
            // Spring Boot fat jar：嵌套 JAR URL 形如 jar:file:/path/app.jar!/BOOT-INF/lib/xxx.jar!/
            // 或 jar:nested:/path/app.jar/!BOOT-INF/lib/xxx.jar!/。
            // 该 URL 不是 hierarchical URI，直接 location.toURI() 会抛 IllegalArgumentException，
            // 必须解析出外层可执行 JAR 的路径（该 JAR 内含全部共享类与注解类）。
            if ("jar".equals(location.getProtocol())) {
                return resolveNestedJarPath(location);
            }
            File file = new File(location.toURI());
            if (!file.exists()) {
                return null;
            }
            if (file.isFile() && file.getName().endsWith(".jar")) {
                return file.toPath();
            }
            if (file.isDirectory()) {
                return file.toPath();
            }
            return null;
        } catch (Exception e) {
            log.warn("定位核心 JAR 路径失败", e);
            return null;
        }
    }

    /**
     * 从 jar: URL 解析出宿主可执行 JAR 的路径。
     * <p>
     * 与 {@code PluginJarAutoConfiguration.resolveNestedJarPath} 保持一致（12053d3）：
     * <ul>
     *   <li>Spring Boot fat jar：{@code jar:file:/path/app.jar!/BOOT-INF/lib/xxx.jar}
     *       （或 {@code jar:nested:/path/app.jar/!BOOT-INF/lib/xxx.jar!/}），提取外层 {@code app.jar}；</li>
     *   <li>普通 jar：{@code jar:file:/path/xxx.jar!/}，直接返回 {@code xxx.jar}。</li>
     * </ul>
     * 解析失败或目标文件不存在时返回 {@code null}（调用方按"无法定位核心 JAR"处理，
     * 仍会初始化共享 ClassLoader，见 {@link #hotPluginManager}）。
     *
     * @param location jar: 协议的 URL
     * @return 宿主 JAR 路径，无法解析返回 {@code null}
     */
    private Path resolveNestedJarPath(URL location) {
        try {
            String spec = location.toString();
            // Spring Boot 3.2+ 嵌套 jar URL 格式：jar:nested:/path/to/app.jar/!BOOT-INF/lib/xxx.jar!/
            // 旧格式：jar:file:/path/to/app.jar!/BOOT-INF/lib/xxx.jar!/
            // 统一策略：找到 "/!/" 或 "!/" 作为外层/内层分界，取外层部分
            String inner = spec.substring("jar:".length());
            // 去掉可能的 "nested:" 或 "file:" 前缀
            if (inner.startsWith("nested:")) {
                inner = inner.substring("nested:".length());
            } else if (inner.startsWith("file:")) {
                inner = inner.substring("file:".length());
            }
            // 找外层 JAR 路径：在第一个 "/!/" 或 "!/" 处截断
            int sep = inner.indexOf("/!/");
            String outerPart;
            if (sep >= 0) {
                outerPart = inner.substring(0, sep);
            } else {
                sep = inner.indexOf("!/");
                outerPart = (sep >= 0) ? inner.substring(0, sep) : inner;
            }
            // Windows 路径可能以 /D:/ 开头（URL 编码的盘符），需要还原为 D:/
            if (outerPart.length() > 2 && outerPart.charAt(0) == '/' && Character.isLetter(outerPart.charAt(1)) && outerPart.charAt(2) == ':') {
                outerPart = outerPart.substring(1);
            }
            // URL 解码（处理空格等编码字符）
            outerPart = java.net.URLDecoder.decode(outerPart, "UTF-8");
            File outer = new File(outerPart);
            if (outer.exists() && outer.isFile() && outer.getName().endsWith(".jar")) {
                log.info("fat jar 模式：使用外层可执行 JAR 作为核心路径 {}", outer);
                return outer.toPath();
            }
            log.warn("嵌套 jar 路径解析失败：外层文件不存在或非 jar: {}", outer);
            return null;
        } catch (Exception e) {
            log.warn("解析嵌套 jar URL 失败: {}", location, e);
            return null;
        }
    }

    /**
     * 动态获取框架版本号。
     * <p>
     * 从 JAR 包元数据（MANIFEST.MF 的 Implementation-Version）读取，
     * 开发模式（exploded classes）或读取失败时返回 {@code "dev"}。
     *
     * @return 框架版本号
     */
    private String resolveFrameworkVersion() {
        Package pkg = TenantAwareHotPluginManager.class.getPackage();
        if (pkg != null) {
            String version = pkg.getImplementationVersion();
            if (version != null && !version.isEmpty()) {
                return version;
            }
        }
        return "dev";
    }
}
