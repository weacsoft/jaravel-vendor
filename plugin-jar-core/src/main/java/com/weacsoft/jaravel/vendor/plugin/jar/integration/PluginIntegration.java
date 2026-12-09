package com.weacsoft.jaravel.vendor.plugin.jar.integration;

import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Jaravel 集成接口。
 * <p>
 * 允许插件在启用/禁用时访问 jaravel 提供的服务（Auth、Cache、Event 等），
 * 并声明插件可见的共享包前缀与额外的共享 JAR。
 * <p>
 * 默认实现 {@link DefaultPluginIntegration} 为空操作，用于 jaravel 不可用的场景。
 * jaravel 启动器（starter 模块）可提供具体实现，向插件注入 jaravel 上下文。
 */
public interface PluginIntegration {

    /**
     * 插件启用时回调，允许向插件上下文注入 jaravel 服务。
     *
     * @param pluginId 插件 ID
     * @param context  插件的 Spring 上下文
     */
    void onPluginEnabled(String pluginId, ConfigurableApplicationContext context);

    /**
     * 插件禁用时回调。
     *
     * @param pluginId 插件 ID
     */
    void onPluginDisabled(String pluginId);

    /**
     * 返回插件可见的共享包前缀。
     * <p>
     * 匹配这些前缀的类将由共享 ClassLoader 加载，对所有插件可见。
     *
     * @return 共享包前缀集合
     */
    Set<String> getSharedPackagePrefixes();

    /**
     * 返回额外的共享 JAR 路径（如 jaravel vendor JAR）。
     * <p>
     * 这些 JAR 会被加入共享 ClassLoader，使插件可访问 jaravel 服务。
     *
     * @return 共享 JAR 路径列表
     */
    List<Path> getAdditionalSharedJars();

    /**
     * 创建插件请求对象。
     * <p>
     * 当 jaravel 可用时，创建并返回 jaravel 的 {@code Request} 对象；
     * 当 jaravel 不可用时返回 {@code null}，表示使用 Servlet 原生请求。
     *
     * @param servletRequest Servlet 请求对象（运行时为 HttpServletRequest，兼容 javax/jakarta）
     * @return jaravel Request 对象，或 null
     */
    Object createPluginRequest(Object servletRequest);

    /**
     * 写入插件响应。
     * <p>
     * 当 jaravel 可用时，处理 jaravel {@code Response} 返回值（提取 status/headers/content 写入 ServletResponse）；
     * 当 jaravel 不可用时返回 {@code false}，由调用方使用默认写入逻辑。
     *
     * @param result          插件方法返回值
     * @param servletResponse Servlet 响应对象（运行时为 HttpServletResponse，兼容 javax/jakarta）
     * @param produces        Content-Type
     * @return true 表示已处理，false 表示未处理（使用默认逻辑）
     */
    boolean writePluginResponse(Object result, Object servletResponse, String produces);

    /**
     * 读取配置值。
     * <p>
     * 当 jaravel 可用时，委托给 {@code Config.get()}；
     * 当 jaravel 不可用时，从 Spring Environment 读取。
     *
     * @param key          配置键（如 "jaravel.plugin-jar.auto-register"）
     * @param defaultValue 默认值
     * @return 配置值
     */
    <T> T getConfigValue(String key, T defaultValue);

    /**
     * 返回宿主委托白名单前缀（0.1.4 新增）。
     * <p>
     * 匹配这些前缀的类由宿主应用程序 ClassLoader（Spring Boot AppClassLoader）加载，
     * 而非共享 ClassLoader 自行加载。用于解决「契约/内核类被重复加载导致 instanceof 失败」
     * 以及「插件需要访问宿主容器 Bean（如 {@code @PluginComponent} 构造注入宿主 Bean）」的问题。
     * <p>
     * 默认返回空集合（不启用宿主委托，向后兼容）。宿主集成实现可覆写此方法返回需要委托的包前缀，
     * 例如 {@code Set.of("gcu.chaoxing.contract.", "gcu.chaoxing.")}。
     *
     * @return 宿主委托白名单前缀集合；空集合表示不启用
     * @since 0.1.4
     */
    default java.util.Set<String> getHostDelegatePrefixes() {
        return java.util.Collections.emptySet();
    }

    /**
     * 返回共享 ClassLoader 额外 classpath URL（0.1.5 新增）。
     * <p>
     * 用于 Spring Boot fat jar 场景：嵌套 jar 路径无法解析为文件系统 Path，
     * 但共享 ClassLoader 的 parent（LaunchedClassLoader.getParent()）看不到
     * BOOT-INF/lib 内的框架类（如 Spring）。宿主实现可返回框架 jar 的 URL
     * （从 LaunchedClassLoader 的 classpath 提取），使共享 ClassLoader 能加载它们。
     * <p>
     * 默认返回空列表（不追加，向后兼容）。
     *
     * @return 额外 classpath URL 列表；空列表表示不追加
     * @since 0.1.5
     */
    default List<java.net.URL> getSharedClasspathUrls() {
        return java.util.Collections.emptyList();
    }
}
