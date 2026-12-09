package com.weacsoft.jaravel.vendor.plugin.jar.autoconfigure;

import com.weacsoft.jaravel.vendor.plugin.jar.integration.DefaultPluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.integration.PluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.manager.HotPluginManager;
import com.weacsoft.jaravel.vendor.plugin.jar.persistence.JsonMetadataPersistence;
import com.weacsoft.jaravel.vendor.plugin.jar.persistence.MetadataPersistence;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginBeanRegistrar;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginRouteRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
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
 * 插件 JAR 系统自动装配。
 * <p>
 * 在 Spring Boot 启动时创建 {@link PluginBeanRegistrar}、{@link PluginRouteRegistrar}、
 * {@link HotPluginManager} 等核心 Bean，并可选地自动恢复已启用的插件。
 * <p>
 * 所有 Bean 均使用 {@code @ConditionalOnMissingBean}，使 {@code plugin-jar-database}
 * 等扩展模块可覆盖默认实现（如提供数据库持久化、jaravel 集成）。
 * <p>
 * <h3>核心 JAR 定位</h3>
 * {@link #locateCoreJarPath()} 定位 plugin-jar-core 所在的 JAR（或 fat jar），
 * 使注解类（{@code com.weacsoft.jaravel.vendor.plugin.jar.annotation}）对插件可见。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(PluginJarProperties.class)
@ConditionalOnProperty(prefix = "jaravel.plugin-jar", name = "enabled", havingValue = "true", matchIfMissing = true)
public class PluginJarAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PluginJarAutoConfiguration.class);

    /**
     * Bean 注册器。
     *
     * @param applicationContext Spring 应用上下文
     * @return Bean 注册器
     */
    @Bean
    @ConditionalOnMissingBean
    public PluginBeanRegistrar pluginBeanRegistrar(ConfigurableApplicationContext applicationContext) {
        return new PluginBeanRegistrar(applicationContext);
    }

    /**
     * 路由注册器。
     *
     * @param handlerMapping Spring MVC 的 RequestMappingHandlerMapping
     * @param beanRegistrar  Bean 注册器
     * @param integration    jaravel 集成
     * @return 路由注册器
     */
    @Bean
    @ConditionalOnMissingBean
    public PluginRouteRegistrar pluginRouteRegistrar(RequestMappingHandlerMapping handlerMapping,
                                                     PluginBeanRegistrar beanRegistrar,
                                                     PluginIntegration integration) {
        return new PluginRouteRegistrar(handlerMapping, beanRegistrar, integration);
    }

    /**
     * 元数据持久化（默认 JSON 文件实现）。
     * <p>
     * {@code plugin-jar-database} 模块可覆盖此 Bean 提供数据库持久化。
     *
     * @param properties   配置属性
     * @return 元数据持久化
     */
    @Bean
    @ConditionalOnMissingBean
    public MetadataPersistence metadataPersistence(PluginJarProperties properties) {
        Path pluginsDir = resolvePluginsDir(properties);
        return new JsonMetadataPersistence(pluginsDir);
    }

    /**
     * Jaravel 集成（默认空操作实现）。
     * <p>
     * jaravel starter 可覆盖此 Bean 提供具体集成。
     *
     * @param environment Spring 环境
     * @return Jaravel 集成
     */
    @Bean
    @ConditionalOnMissingBean
    public PluginIntegration pluginIntegration(org.springframework.core.env.Environment environment) {
        DefaultPluginIntegration integration = new DefaultPluginIntegration();
        integration.setEnvironment(environment);
        return integration;
    }

    /**
     * 热插件管理器。
     * <p>
     * 创建后定位核心 JAR 路径，初始化共享 ClassLoader，并可选地自动恢复插件。
     *
     * @param properties     配置属性
     * @param beanRegistrar  Bean 注册器
     * @param routeRegistrar 路由注册器
     * @param persistence    元数据持久化
     * @param integration    Jaravel 集成
     * @return 热插件管理器
     */
    @Bean
    @ConditionalOnMissingBean
    public HotPluginManager hotPluginManager(PluginJarProperties properties,
                                             PluginBeanRegistrar beanRegistrar,
                                             PluginRouteRegistrar routeRegistrar,
                                             MetadataPersistence persistence,
                                             PluginIntegration integration) {
        Path pluginsDir = resolvePluginsDir(properties);
        HotPluginManager manager = new HotPluginManager(
                pluginsDir, beanRegistrar, routeRegistrar, persistence, integration,
                properties.isAutoRegister());

        // 定位核心 JAR 路径（使注解类对插件可见）
        Path coreJarPath = locateCoreJarPath();
        if (coreJarPath != null) {
            manager.setCoreJarPath(coreJarPath);
        }
        // fat jar 模式：嵌套 jar 路径无法解析为文件系统路径时，coreJarPath 为 null，
        // 但 SharedClassLoader 的 parent（LaunchedClassLoader）已能加载 BOOT-INF/lib 内
        // 全部共享类（含注解类），故仍须初始化共享 ClassLoader（传 null 即可）。
        manager.initSharedClassLoader(coreJarPath, resolveFrameworkVersion());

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
     * <p>
     * 相对路径基于工作目录解析，并确保目录存在。
     *
     * @param properties 配置属性
     * @return 插件目录路径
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
     * 通过 {@link PluginJarAutoConfiguration} 类的 {@link ProtectionDomain} 获取其所在 JAR/目录：
     * <ul>
     *   <li>fat jar 运行：返回 fat jar 路径。</li>
     *   <li>独立 JAR 运行：返回 plugin-jar-core JAR 路径。</li>
     *   <li>开发模式（exploded classes）：返回 classes 目录路径（URLClassLoader 支持目录 URL）。</li>
     * </ul>
     *
     * @return 核心 JAR/目录路径，无法定位返回 {@code null}
     */
    private Path locateCoreJarPath() {
        try {
            ProtectionDomain pd = PluginJarAutoConfiguration.class.getProtectionDomain();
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
            // Spring Boot fat jar：插件 JAR 位于嵌套 JAR 内，ProtectionDomain 的 location
            // 形如 jar:file:/path/app.jar!/BOOT-INF/lib/plugin-jar-core-0.1.4.jar!/。
            // 该 URL 不是 hierarchical URI，直接 location.toURI() 会抛 IllegalArgumentException。
            // 必须从嵌套 URL 中解析出外层可执行 JAR 的路径（该 JAR 内含全部共享类与注解类）。
            if ("jar".equals(location.getProtocol())) {
                return resolveNestedJarPath(location);
            }
            File file = new File(location.toURI());
            if (!file.exists()) {
                return null;
            }
            // JAR 文件直接返回
            if (file.isFile() && file.getName().endsWith(".jar")) {
                return file.toPath();
            }
            // 开发模式：classes 目录，URLClassLoader 支持目录 URL，直接返回
            if (file.isDirectory()) {
                log.debug("开发模式：使用 classes 目录作为核心路径 {}", file);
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
     *
     * <p>支持的形态：
     * <ul>
     *   <li>Spring Boot fat jar：{@code jar:file:/path/app.jar!/BOOT-INF/lib/xxx.jar}（或
     *       {@code jar:file:/path/app.jar!/BOOT-INF/classes/}），提取外层 {@code app.jar}；</li>
     *   <li>普通 jar：{@code jar:file:/path/xxx.jar!/}，直接返回 {@code xxx.jar}。</li>
     * </ul>
     *
     * <p>解析失败或目标文件不存在时返回 {@code null}（调用方按“无法定位核心 JAR”处理）。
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
        Package pkg = HotPluginManager.class.getPackage();
        if (pkg != null) {
            String version = pkg.getImplementationVersion();
            if (version != null && !version.isEmpty()) {
                return version;
            }
        }
        return "dev";
    }
}
