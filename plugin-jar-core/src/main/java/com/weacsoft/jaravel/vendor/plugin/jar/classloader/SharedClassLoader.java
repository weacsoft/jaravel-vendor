package com.weacsoft.jaravel.vendor.plugin.jar.classloader;

import java.io.Closeable;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 共享 ClassLoader。
 * <p>
 * 三级 ClassLoader 隔离架构中的第二级：
 * <ul>
 *   <li>父 ClassLoader：JDK 平台 ClassLoader（{@code SharedClassLoader.class.getClassLoader().getParent()}），
 *       避免插件意外访问主程序的类。</li>
 *   <li>自身：加载共享 JAR（如 plugin-jar-core 自身、共享 API JAR、jaravel vendor JAR），
 *       以及插件中标注 {@code @SharedService} 的类。</li>
 *   <li>子 ClassLoader：{@link PluginClassLoader}，每个插件一个，加载插件私有类。</li>
 * </ul>
 * <p>
 * 共享 ClassLoader 可在运行时被替换（热更新共享 JAR 时），各插件 ClassLoader 通过
 * {@link PluginClassLoader#updateSharedClassLoader(SharedClassLoader)} 切换到新的共享 ClassLoader。
 *
 * <p><b>0.1.4 新增：宿主委托白名单（host-delegate）</b>
 * <p>
 * 通过 {@link #createWithHostDelegate(List, String, ClassLoader, Set)} 创建的实例，
 * 对 {@code hostDelegates} 白名单中前缀匹配的类，委托给宿主应用程序 ClassLoader
 * （通常是 Spring Boot 的 AppClassLoader），而非从共享 JAR 自行加载。
 * <p>
 * 这解决了「契约 jar 被共享 ClassLoader 重复加载导致 instanceof 失败」的经典问题：
 * 当基座把 {@code gcu.chaoxing.contract.*} 加入白名单后，模块中引用的契约类
 * 始终由宿主加载，与基座侧 {@code instanceof GwService} 判断使用同一份 Class 对象。
 * <p>
 * 向后兼容：原有 {@link #create(List, String)} 行为不变（白名单为空 = 无宿主委托）。
 */
public class SharedClassLoader extends URLClassLoader implements Closeable {

    private final String version;

    /**
     * 宿主应用程序 ClassLoader（可为 null，null 表示不启用宿主委托）。
     * 当非 null 时，{@link #loadClass(String, boolean)} 会优先检查白名单前缀，
     * 命中则委托宿主加载。
     */
    private final ClassLoader hostClassLoader;

    /**
     * 宿主委托白名单前缀集合（不可变）。
     * 例：{"gcu.chaoxing.contract.", "gcu.chaoxing.gateway.mcp."}
     * 空集合表示不启用宿主委托（向后兼容）。
     */
    private final Set<String> hostDelegates;

    /**
     * 创建共享 ClassLoader，加载单个 JAR（无宿主委托，向后兼容）。
     *
     * @param jarPath JAR 路径
     * @param version 版本号
     * @return 共享 ClassLoader 实例
     */
    public static SharedClassLoader create(Path jarPath, String version) {
        List<Path> paths = new ArrayList<>();
        paths.add(jarPath);
        return create(paths, version);
    }

    /**
     * 创建共享 ClassLoader，加载多个 JAR（无宿主委托，向后兼容）。
     *
     * @param jarPaths JAR 路径列表
     * @param version  版本号
     * @return 共享 ClassLoader 实例
     */
    public static SharedClassLoader create(List<Path> jarPaths, String version) {
        return create(jarPaths, version, null, Collections.emptySet(), Collections.emptyList());
    }

    /**
     * 创建共享 ClassLoader，带宿主委托白名单（0.1.4 新增）。
     * <p>
     * 对 {@code hostDelegates} 中前缀匹配的类，委托给 {@code hostClassLoader} 加载；
     * 其余类仍从共享 JAR 加载。若 {@code hostClassLoader} 为 null 或 {@code hostDelegates}
     * 为空，行为等同于 {@link #create(List, String)}（向后兼容）。
     *
     * @param jarPaths       共享 JAR 路径列表
     * @param version        版本号
     * @param hostClassLoader 宿主应用程序 ClassLoader（null = 不启用宿主委托）
     * @param hostDelegates  宿主委托白名单前缀集合（null/空 = 不启用宿主委托）
     * @return 共享 ClassLoader 实例
     */
    public static SharedClassLoader createWithHostDelegate(List<Path> jarPaths, String version,
                                                            ClassLoader hostClassLoader,
                                                            Set<String> hostDelegates) {
        return create(jarPaths, version, hostClassLoader, hostDelegates, java.util.Collections.emptyList());
    }

    /**
     * 创建共享 ClassLoader（带额外 classpath URL，0.1.5 新增）。
     *
     * @param jarPaths        共享 JAR 路径列表
     * @param version         版本号
     * @param hostClassLoader 宿主 ClassLoader
     * @param hostDelegates   宿主委托白名单
     * @param extraUrls       额外 classpath URL（Spring Boot fat jar 场景）
     * @return SharedClassLoader 实例
     * @since 0.1.5
     */
    public static SharedClassLoader createWithHostDelegate(List<Path> jarPaths, String version,
                                                            ClassLoader hostClassLoader,
                                                            Set<String> hostDelegates,
                                                            List<java.net.URL> extraUrls) {
        return create(jarPaths, version, hostClassLoader, hostDelegates, extraUrls);
    }

    private static SharedClassLoader create(List<Path> jarPaths, String version,
                                             ClassLoader hostClassLoader,
                                             Set<String> hostDelegates,
                                             List<java.net.URL> extraUrls) {
        List<URL> urlList = new ArrayList<>();
        try {
            for (Path jarPath : jarPaths) {
                urlList.add(jarPath.toUri().toURL());
            }
            if (extraUrls != null) {
                urlList.addAll(extraUrls);
            }
        } catch (Exception e) {
            throw new RuntimeException("构造共享 ClassLoader URL 失败", e);
        }
        URL[] urls = urlList.toArray(new URL[0]);
        // 父 ClassLoader 选择：需让共享 CL 能看到宿主框架类（如 Spring），
        // 同时避免插件直接访问主程序类。策略：
        // 1. 若当前 CL 的 parent 能加载 ApplicationContextAware（exploded/dev 模式），用 parent；
        // 2. 否则（Spring Boot fat jar：parent=AppClassLoader 看不到 BOOT-INF/lib），用当前 CL（LaunchedClassLoader）；
        // 3. host-delegate 白名单保证契约类仍委托宿主，不会重复加载。
        ClassLoader candidate = SharedClassLoader.class.getClassLoader().getParent();
        ClassLoader parent;
        if (canLoadFrameworkClass(candidate)) {
            parent = candidate;
        } else {
            ClassLoader self = SharedClassLoader.class.getClassLoader();
            parent = canLoadFrameworkClass(self) ? self : candidate;
        }
        return new SharedClassLoader(urls, parent, version, hostClassLoader, hostDelegates);
    }

    /**
     * 探测 ClassLoader 是否能加载 Spring 框架核心接口（ApplicationContextAware）。
     * 用于决定共享 ClassLoader 的 parent：fat jar 模式下 LaunchedClassLoader 能加载，
     * 而其 parent（AppClassLoader）不能。
     */
    private static boolean canLoadFrameworkClass(ClassLoader cl) {
        if (cl == null) return false;
        try {
            cl.loadClass("org.springframework.context.ApplicationContextAware");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private SharedClassLoader(URL[] urls, ClassLoader parent, String version,
                               ClassLoader hostClassLoader, Set<String> hostDelegates) {
        super(urls, parent);
        this.version = version;
        this.hostClassLoader = hostClassLoader;
        this.hostDelegates = (hostDelegates == null || hostDelegates.isEmpty())
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new HashSet<>(hostDelegates));
    }

    /**
     * 返回共享 ClassLoader 的版本号。
     *
     * @return 版本号
     */
    public String getVersion() {
        return version;
    }

    /**
     * 返回宿主委托白名单（不可变集合）。
     *
     * @return 白名单前缀集合；空集合表示未启用宿主委托
     */
    public Set<String> getHostDelegates() {
        return hostDelegates;
    }

    /**
     * 返回宿主应用程序 ClassLoader。
     *
     * @return 宿主 ClassLoader；null 表示未启用宿主委托
     */
    public ClassLoader getHostClassLoader() {
        return hostClassLoader;
    }

    /**
     * 判断类名是否匹配宿主委托白名单。
     *
     * @param className 全限定类名（点分隔）
     * @return true 表示该类应委托宿主加载
     */
    public boolean isHostDelegate(String className) {
        if (hostClassLoader == null || hostDelegates.isEmpty() || className == null) {
            return false;
        }
        for (String prefix : hostDelegates) {
            if (prefix != null && className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 重写类加载：白名单前缀命中时委托宿主 ClassLoader。
     * <p>
     * 加载顺序：
     * <ol>
     *   <li>已加载的类直接返回（findLoadedClass）。</li>
     *   <li>白名单命中且 hostClassLoader 非 null → 委托宿主加载。</li>
     *   <li>自身 URL 加载（共享 JAR 中的类）。</li>
     *   <li>父委托（JDK 平台 ClassLoader）。</li>
     * </ol>
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            // 1. 已加载
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                if (resolve) resolveClass(loaded);
                return loaded;
            }

            // 2. 宿主委托白名单（0.1.4 新增）
            if (hostClassLoader != null && isHostDelegate(name)) {
                try {
                    Class<?> cls = hostClassLoader.loadClass(name);
                    if (resolve) resolveClass(cls);
                    return cls;
                } catch (ClassNotFoundException e) {
                    // 宿主未找到则继续尝试自身加载
                }
            }

            // 3. 自身加载（共享 JAR）
            try {
                Class<?> cls = findClass(name);
                if (resolve) resolveClass(cls);
                return cls;
            } catch (ClassNotFoundException e) {
                // 自身未找到则回退到父
            }

            // 4. 父委托
            return super.loadClass(name, resolve);
        }
    }

    /**
     * 关闭 ClassLoader，忽略 IO 异常。
     * <p>
     * 共享 ClassLoader 在热更新时会被关闭，但关闭失败不应影响主流程。
     */
    @Override
    public void close() {
        try {
            super.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }
}