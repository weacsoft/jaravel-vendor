package com.weacsoft.jaravel.vendor.plugin.jar.manager;

import com.weacsoft.jaravel.vendor.plugin.jar.annotation.Application;
import com.weacsoft.jaravel.vendor.plugin.jar.annotation.HttpMethod;
import com.weacsoft.jaravel.vendor.plugin.jar.classloader.PluginClassLoader;
import com.weacsoft.jaravel.vendor.plugin.jar.classloader.SharedClassLoader;
import com.weacsoft.jaravel.vendor.plugin.jar.integration.PluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.model.PluginInfo;
import com.weacsoft.jaravel.vendor.plugin.jar.model.RouteInfo;
import com.weacsoft.jaravel.vendor.plugin.jar.model.SharedInterfaceDescriptor;
import com.weacsoft.jaravel.vendor.plugin.jar.persistence.MetadataPersistence;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginBeanRegistrar;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginRouteRegistrar;
import com.weacsoft.jaravel.vendor.plugin.jar.scanner.SharedDependencyScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 热插件管理器（核心）。
 * <p>
 * 负责插件的完整生命周期管理：注册、启用、禁用、卸载、共享 JAR 热更新、
 * 路由动态注册/注销、跨插件服务获取、持久化恢复。
 * <p>
 * <h3>三级 ClassLoader 隔离</h3>
 * <ul>
 *   <li><b>主程序 ClassLoader</b>：加载 plugin-jar-core 自身（含 Application 代理类）。</li>
 *   <li><b>共享 ClassLoader</b>（{@link SharedClassLoader}）：加载共享 JAR（共享 API、
 *       jaravel vendor JAR、core JAR）与插件中的 {@code @SharedService} 类。</li>
 *   <li><b>插件 ClassLoader</b>（{@link PluginClassLoader}）：每插件一个，加载插件私有类。</li>
 * </ul>
 * <p>
 * <h3>线程安全</h3>
 * 使用 {@link ReadWriteLock} 串行化插件状态变更（注册/启用/禁用/卸载），
 * 读操作（getPlugin/getAllPlugins/getServiceFromPlugin）使用读锁并发。
 * 插件注册表使用 {@link ConcurrentHashMap}。
 * <p>
 * <h3>持久化</h3>
 * 通过 {@link MetadataPersistence} 抽象持久化，默认 JSON 文件实现。
 * 仅磁盘持久化的插件（{@code persisted=true}）会被持久化与自动恢复；
 * 内存插件（{@code persisted=false}）不参与持久化，重启后丢失。
 * <p>
 * <h3>Jaravel 集成</h3>
 * 通过 {@link PluginIntegration} 抽象 jaravel 集成，默认空操作实现。
 * jaravel starter 可提供具体实现，向插件注入 jaravel 服务。
 * <p>
 * 实现 {@link Application.HotPluginManagerRef}，通过 {@link Application#setManagerRef}
 * 注入自身，使插件可通过 {@link Application#getService} 跨插件获取服务。
 */
public class HotPluginManager implements Application.HotPluginManagerRef {

    private static final Logger log = LoggerFactory.getLogger(HotPluginManager.class);

    /** 默认共享包前缀：插件注解包必须由共享 ClassLoader 加载 */
    private static final Set<String> DEFAULT_SHARED_PREFIXES = Collections.singleton(
            "com.weacsoft.jaravel.vendor.plugin.jar.annotation."
    );

    private final Path pluginsDir;
    private final PluginBeanRegistrar beanRegistrar;
    private final PluginRouteRegistrar routeRegistrar;
    private final MetadataPersistence persistence;
    private final PluginIntegration integration;
    private final boolean autoRegister;

    /** 插件注册表：pluginId -> PluginInfo */
    private final Map<String, PluginInfo> plugins = new ConcurrentHashMap<>();
    /** 插件 ClassLoader 注册表：pluginId -> PluginClassLoader */
    private final Map<String, PluginClassLoader> pluginClassLoaders = new ConcurrentHashMap<>();
    /** 共享接口注册表: interfaceName -> SharedInterfaceDescriptor */
    private final Map<String, SharedInterfaceDescriptor> sharedInterfaceRegistry = new ConcurrentHashMap<>();

    /** 共享 ClassLoader，volatile 保证可见性 */
    private volatile SharedClassLoader sharedClassLoader;
    /** 共享包前缀（含默认 + integration 提供） */
    private final Set<String> sharedPackagePrefixes;

    /** 宿主委托白名单前缀（0.1.4，来自 PluginIntegration.getHostDelegatePrefixes()） */
    private final Set<String> hostDelegatePrefixes;

    /** 宿主应用程序 ClassLoader（0.1.4，Spring Boot AppClassLoader；null=不启用宿主委托） */
    private volatile ClassLoader hostClassLoader;
    /** 核心 JAR 路径（用于使注解类对插件可见） */
    private volatile Path coreJarPath;

    /** 读写锁：写操作串行化插件状态变更，读操作并发 */
    private final ReadWriteLock lock = new ReentrantReadWriteLock();

    /**
     * 构造热插件管理器。
     *
     * @param pluginsDir     插件目录
     * @param beanRegistrar  Bean 注册器
     * @param routeRegistrar 路由注册器
     * @param persistence    元数据持久化
     * @param integration    jaravel 集成
     * @param autoRegister   是否自动注册插件路由（true=自动注册@PluginMapping，false=手动注册）
     */
    public HotPluginManager(Path pluginsDir, PluginBeanRegistrar beanRegistrar,
                            PluginRouteRegistrar routeRegistrar,
                            MetadataPersistence persistence, PluginIntegration integration,
                            boolean autoRegister) {
        this.pluginsDir = pluginsDir;
        this.beanRegistrar = beanRegistrar;
        this.routeRegistrar = routeRegistrar;
        this.persistence = persistence;
        this.integration = integration;
        this.autoRegister = autoRegister;
        // 合并默认共享包前缀与 integration 提供的前缀
        Set<String> prefixes = new HashSet<>(DEFAULT_SHARED_PREFIXES);
        Set<String> integrationPrefixes = integration.getSharedPackagePrefixes();
        if (integrationPrefixes != null) {
            prefixes.addAll(integrationPrefixes);
        }
        // 0.1.4: 宿主委托白名单（integration 可选提供）
        Set<String> hostPrefixes = integration.getHostDelegatePrefixes();
        this.hostDelegatePrefixes = (hostPrefixes == null || hostPrefixes.isEmpty())
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new HashSet<>(hostPrefixes));
        // 宿主 ClassLoader：plugin-jar-core 自身所在的应用 ClassLoader
        this.hostClassLoader = HotPluginManager.class.getClassLoader();
        this.sharedPackagePrefixes = prefixes;
        // 注入自身到 Application 代理
        Application.setManagerRef(this);
        // 确保插件目录存在
        try {
            Files.createDirectories(pluginsDir);
        } catch (IOException e) {
            log.warn("创建插件目录失败: {}", pluginsDir, e);
        }
    }

    /**
     * 初始化共享 ClassLoader。
     *
     * @param sharedJar 共享 JAR 路径
     * @param version   版本号
     */
    public void initSharedClassLoader(Path sharedJar, String version) {
        lock.writeLock().lock();
        try {
            List<Path> jars = new ArrayList<>();
            if (sharedJar != null) {
                jars.add(sharedJar);
            }
            // 加入 core JAR（使注解类对插件可见）
            if (coreJarPath != null) {
                jars.add(coreJarPath);
            }
            // 加入 integration 提供的额外共享 JAR
            List<Path> additional = integration.getAdditionalSharedJars();
            if (additional != null) {
                jars.addAll(additional);
            }
            // fat jar 模式：jars 可能为空（嵌套 jar 路径无法解析），但 hostClassLoader
            // （LaunchedClassLoader）已能加载 BOOT-INF/lib 内全部共享类（含注解类），
            // SharedClassLoader 的 parent 链可兜底。
            if (jars.isEmpty() && hostClassLoader == null) {
                throw new IllegalStateException("共享 ClassLoader 无法初始化：无共享 JAR 且无宿主 ClassLoader");
            }
            // 收集 integration 提供的额外 classpath URL（Spring Boot fat jar 场景）
            List<java.net.URL> extraUrls = integration.getSharedClasspathUrls();
            SharedClassLoader old = this.sharedClassLoader;
            this.sharedClassLoader = SharedClassLoader.createWithHostDelegate(
                    jars, version, hostClassLoader, resolveHostDelegates(), extraUrls);
            log.info("初始化共享 ClassLoader: version={}, jars={}, extraUrls={}, hostDelegates={}, hostClassLoader={}",
                    version, jars, extraUrls.size(), resolveHostDelegates(), hostClassLoader);
            if (old != null) {
                old.close();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 设置核心 JAR 路径（用于使注解类对插件可见）。
     *
     * @param coreJarPath 核心 JAR 路径
     */
    public void setCoreJarPath(Path coreJarPath) {
        this.coreJarPath = coreJarPath;
    }

    /**
     * 返回插件目录。
     *
     * @return 插件目录
     */
    public Path getPluginsDir() {
        return pluginsDir;
    }

    /**
     * 返回共享 ClassLoader（供测试与诊断使用）。
     * <p>
     * 未调用 {@link #initSharedClassLoader} 时返回 {@code null}。
     *
     * @return 共享 ClassLoader，未初始化返回 {@code null}
     */
    public SharedClassLoader getSharedClassLoader() {
        return sharedClassLoader;
    }

    /**
     * 返回核心 JAR 路径（用于使注解类对插件可见）。
     *
     * @return 核心 JAR 路径，未设置返回 {@code null}
     */
    public Path getCoreJarPath() {
        return coreJarPath;
    }

    /**
     * 返回路由注册器。
     *
     * @return 路由注册器
     */
    public PluginRouteRegistrar getRouteRegistrar() {
        return routeRegistrar;
    }

    /**
     * 从磁盘路径注册插件。
     *
     * @param jarFile  JAR 文件路径
     * @param pluginId 插件 ID（为空时使用文件名）
     * @param persist  是否磁盘持久化：true 复制 JAR 到插件目录，可自动恢复；false 仅记录路径
     * @return 插件 ID
     */
    public String registerPluginFromPath(Path jarFile, String pluginId, boolean persist) {
        lock.writeLock().lock();
        try {
            if (pluginId == null || pluginId.isEmpty()) {
                pluginId = derivePluginId(jarFile);
            }
            Path targetJar = jarFile;
            if (persist) {
                // 复制 JAR 到插件目录
                Path pluginDir = pluginsDir.resolve(pluginId);
                Files.createDirectories(pluginDir);
                targetJar = pluginDir.resolve(jarFile.getFileName());
                Files.copy(jarFile, targetJar, StandardCopyOption.REPLACE_EXISTING);
            }
            PluginInfo info = new PluginInfo(pluginId, "unknown", targetJar.toString());
            info.setPersisted(persist);
            info.setState(PluginInfo.State.UPLOADED);
            plugins.put(pluginId, info);
            log.info("注册插件: id={}, jar={}, persist={}", pluginId, targetJar, persist);
            return pluginId;
        } catch (IOException e) {
            log.error("注册插件失败: {}", jarFile, e);
            throw new RuntimeException("注册插件失败: " + jarFile, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 从字节数组注册插件（内存插件，不持久化）。
     * <p>
     * 将字节数组写入临时文件后加载，{@code persisted=false}，重启后丢失。
     * 适合从数据库、网络等获取 JAR 二进制数据后直接热加载，无需写入到插件目录。
     *
     * @param jarBytes JAR 字节数组
     * @param pluginId 插件 ID（为空时自动生成）
     * @return 插件 ID
     */
    public String registerPluginFromBytes(byte[] jarBytes, String pluginId) {
        lock.writeLock().lock();
        try {
            if (pluginId == null || pluginId.isEmpty()) {
                pluginId = "memory-" + System.currentTimeMillis();
            }
            // 写入临时文件
            Path tempFile = Files.createTempFile("plugin-" + pluginId + "-", ".jar");
            Files.write(tempFile, jarBytes);
            tempFile.toFile().deleteOnExit();
            PluginInfo info = new PluginInfo(pluginId, "unknown", tempFile.toString());
            info.setPersisted(false);
            info.setState(PluginInfo.State.UPLOADED);
            plugins.put(pluginId, info);
            log.info("注册内存插件: id={}, tempJar={}", pluginId, tempFile);
            return pluginId;
        } catch (IOException e) {
            log.error("注册内存插件失败: {}", pluginId, e);
            throw new RuntimeException("注册内存插件失败: " + pluginId, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 从字节数组热重载插件（内存模式）。
     * <p>
     * 先禁用旧版本（若已启用），然后用新字节数组重新加载并启用。
     * 适合从数据库/网络获取新版本 JAR 二进制后热更新。
     * <p>
     * 与 {@link #registerPluginFromBytes} 不同，此方法要求插件已注册。
     *
     * @param pluginId  插件 ID
     * @param jarBytes  新 JAR 字节数组
     * @return 重载成功返回 true
     */
    public boolean reloadPluginFromBytes(String pluginId, byte[] jarBytes) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null) {
                log.warn("插件不存在: {}", pluginId);
                return false;
            }

            log.info("热重载内存插件: {}", pluginId);

            boolean wasEnabled = info.getState() == PluginInfo.State.ENABLED;
            if (wasEnabled) {
                disablePlugin(pluginId);
            }

            try {
                // 写入新临时文件
                Path tempFile = Files.createTempFile("plugin-" + pluginId + "-", ".jar");
                Files.write(tempFile, jarBytes);
                tempFile.toFile().deleteOnExit();

                // 更新插件信息
                info.setJarPath(tempFile.toString());
                info.setVersion("unknown");
                info.setPersisted(false);
                info.setState(PluginInfo.State.UPLOADED);
                info.setErrorMessage(null);

                log.info("内存插件 {} 已更新: tempJar={}", pluginId, tempFile);

            } catch (IOException e) {
                log.error("内存插件 {} 重载失败", pluginId, e);
                info.setErrorMessage(e.getMessage());
                info.setState(PluginInfo.State.DISABLED);
                return false;
            }

            if (wasEnabled) {
                return enablePlugin(pluginId);
            }
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 启用插件。
     * <p>
     * 流程：扫描 JAR -> 创建插件 ClassLoader -> 注册 Bean -> 注册路由 -> 持久化。
     *
     * @param pluginId 插件 ID
     * @return 启用成功返回 true
     */
    public boolean enablePlugin(String pluginId) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null) {
                log.warn("插件不存在: {}", pluginId);
                return false;
            }
            if (info.getState() == PluginInfo.State.ENABLED) {
                return true;
            }
            try {
                Path jarPath = Paths.get(info.getJarPath());
                // 扫描 JAR
                SharedDependencyScanner.ScanResult scanResult =
                        SharedDependencyScanner.scan(jarPath, sharedPackagePrefixes);
                info.setComponentClasses(scanResult.getComponentClasses());
                info.setSharedClassDependencies(scanResult.getSharedClassDependencies());
                Set<RouteInfo> autoRoutes = scanResult.toRouteInfos();  // from @PluginMapping
                Set<RouteInfo> availableRoutes = scanResult.toAvailableRouteInfos();  // from @PluginRoute

                // 创建插件 ClassLoader
                SharedClassLoader shared = this.sharedClassLoader;
                if (shared == null) {
                    throw new IllegalStateException("共享 ClassLoader 未初始化，请先调用 initSharedClassLoader");
                }
                PluginClassLoader pluginClassLoader = new PluginClassLoader(
                        pluginId, jarPath, shared, sharedPackagePrefixes);
                pluginClassLoaders.put(pluginId, pluginClassLoader);

                // 注册组件 Bean
                Set<String> registeredBeans = new HashSet<>();
                for (String className : scanResult.getComponentClasses()) {
                    try {
                        Class<?> beanClass = pluginClassLoader.loadClass(className);
                        String beanName = deriveBeanName(beanClass, className);
                        if (beanRegistrar.registerBean(beanName, beanClass)) {
                            registeredBeans.add(beanName);
                        }
                    } catch (Exception e) {
                        log.error("加载插件组件类失败: {}", className, e);
                    }
                }
                info.setRegisteredBeanNames(registeredBeans);

                // 根据自动注册模式处理路由
                if (autoRegister) {
                    // Auto-register 模式：自动注册 @PluginMapping 路由
                    info.setRouteMappings(autoRoutes);
                    routeRegistrar.registerRoutes(pluginId, autoRoutes);
                    // @PluginRoute 路由可供手动注册
                    info.setAvailableRoutes(availableRoutes);
                } else {
                    // Manual 模式：不自动注册任何路由
                    info.setRouteMappings(new HashSet<>());
                    // @PluginMapping 与 @PluginRoute 均放入 availableRoutes
                    Set<RouteInfo> all = new HashSet<>(autoRoutes);
                    all.addAll(availableRoutes);
                    info.setAvailableRoutes(all);
                }

                // 调用 integration 回调
                ConfigurableApplicationContext context = beanRegistrar.getApplicationContext();
                integration.onPluginEnabled(pluginId, context);

                info.setState(PluginInfo.State.ENABLED);
                info.setErrorMessage(null);
                // 持久化（仅磁盘插件）
                persistence.save(info);
                log.info("启用插件成功: {}, beans={}, routes={}, available={}",
                        pluginId, registeredBeans.size(),
                        info.getRouteMappings().size(), info.getAvailableRoutes().size());
                return true;
            } catch (Exception e) {
                log.error("启用插件失败: {}", pluginId, e);
                // 回滚：注销已注册的路由与 Bean、关闭插件 ClassLoader，
                // 否则失败插件会残留 Bean 与路由引用，并持有 ClassLoader 导致内存泄漏
                rollbackEnable(pluginId, info);
                info.setErrorMessage(e.getMessage());
                info.setState(PluginInfo.State.DISABLED);
                return false;
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 禁用插件。
     * <p>
     * 流程：注销路由 -> 注销 Bean -> 关闭 ClassLoader -> 持久化。
     *
     * @param pluginId 插件 ID
     * @return 禁用成功返回 true
     */
    public boolean disablePlugin(String pluginId) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null) {
                return false;
            }
            if (info.getState() == PluginInfo.State.DISABLED) {
                return true;
            }
            try {
                // 注销路由
                routeRegistrar.unregisterRoutes(pluginId);
                // 注销 Bean
                beanRegistrar.unregisterBeans(info.getRegisteredBeanNames());
                info.getRegisteredBeanNames().clear();
                // 关闭 ClassLoader
                PluginClassLoader cl = pluginClassLoaders.remove(pluginId);
                if (cl != null) {
                    cl.close();
                }
                // 调用 integration 回调
                integration.onPluginDisabled(pluginId);
                info.setState(PluginInfo.State.DISABLED);
                // 持久化（仅磁盘插件）
                persistence.save(info);
                log.info("禁用插件成功: {}", pluginId);
                return true;
            } catch (Exception e) {
                log.error("禁用插件失败: {}", pluginId, e);
                info.setErrorMessage(e.getMessage());
                return false;
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 卸载插件（禁用 + 删除元数据）。
     *
     * @param pluginId 插件 ID
     * @return 卸载成功返回 true
     */
    public boolean uninstallPlugin(String pluginId) {
        lock.writeLock().lock();
        try {
            // 仅对已加载插件执行禁用；禁用失败时必须中止卸载，
            // 否则会留下未关闭的 ClassLoader / 未注销的 Bean，却把元数据删掉（重启后状态不一致）
            if (plugins.containsKey(pluginId) && !disablePlugin(pluginId)) {
                log.warn("卸载中止：禁用插件失败: {}", pluginId);
                return false;
            }
            plugins.remove(pluginId);
            persistence.delete(pluginId);
            log.info("卸载插件: {}", pluginId);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 热更新共享 JAR。
     * <p>
     * 创建新的共享 ClassLoader，并切换所有已启用插件的 ClassLoader 到新的共享 ClassLoader。
     *
     * @param newSharedJar 新的共享 JAR 路径
     * @param version      新版本号
     * @return 受影响的插件 ID 列表
     */
    public List<String> updateSharedJar(Path newSharedJar, String version) {
        lock.writeLock().lock();
        try {
            List<Path> jars = new ArrayList<>();
            if (newSharedJar != null) {
                jars.add(newSharedJar);
            }
            if (coreJarPath != null) {
                jars.add(coreJarPath);
            }
            List<Path> additional = integration.getAdditionalSharedJars();
            if (additional != null) {
                jars.addAll(additional);
            }
            List<java.net.URL> extraUrls = integration.getSharedClasspathUrls();
            SharedClassLoader old = this.sharedClassLoader;
            SharedClassLoader newShared = SharedClassLoader.createWithHostDelegate(
                    jars, version, hostClassLoader, resolveHostDelegates(), extraUrls);
            this.sharedClassLoader = newShared;
            // 切换所有插件 ClassLoader
            List<String> affected = new ArrayList<>();
            for (Map.Entry<String, PluginClassLoader> entry : pluginClassLoaders.entrySet()) {
                entry.getValue().updateSharedClassLoader(newShared);
                affected.add(entry.getKey());
            }
            log.info("热更新共享 JAR: version={}, affected={}", version, affected);
            if (old != null) {
                old.close();
            }
            return affected;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 注册单条路由。
     *
     * @param pluginId 插件 ID
     * @param route    路由信息
     * @return 注册成功返回 true
     */
    public boolean registerRoute(String pluginId, RouteInfo route) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null) {
                return false;
            }
            boolean ok = routeRegistrar.registerRoute(pluginId, route);
            if (ok) {
                info.getRouteMappings().add(route);
                persistence.save(info);
            }
            return ok;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 注销单条路由。
     *
     * @param pluginId   插件 ID
     * @param path       路径
     * @param httpMethod HTTP 方法名
     * @return 注销成功返回 true
     */
    public boolean unregisterRoute(String pluginId, String path, String httpMethod) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null) {
                return false;
            }
            routeRegistrar.getRouteHandler().unregisterRouteInfo(httpMethod, path);
            info.getRouteMappings().removeIf(r ->
                    r.getPath() != null && r.getPath().equals(path)
                            && r.getMethod() != null && r.getMethod().name().equalsIgnoreCase(httpMethod));
            persistence.save(info);
            return true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 为已注册的路由注册别名路径。
     * <p>
     * 查找已有路由（通过 existingPath + httpMethod），复制其 beanName/methodName，
     * 以 aliasPath 创建新的路由并注册。实现"一方法多路由"的手动注册。
     * <p>
     * 使用示例：
     * <pre>
     * // 已注册: GET /blog/list -> blogController.list()
     * manager.registerRouteAlias(pluginId, "/blog/list", "/a/list", "GET");
     * // 结果: GET /a/list -> blogController.list()（别名路由）
     * </pre>
     *
     * @param pluginId     插件 ID
     * @param existingPath 已注册的路由路径
     * @param aliasPath    别名路由路径
     * @param httpMethod   HTTP 方法名（如 "GET"、"POST"）
     * @return 注册成功返回 true，原路由不存在返回 false
     */
    public boolean registerRouteAlias(String pluginId, String existingPath,
                                       String aliasPath, String httpMethod) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                return false;
            }
            boolean ok = routeRegistrar.registerRouteAlias(pluginId, existingPath, aliasPath, httpMethod);
            if (ok) {
                // 记录别名路由到 routeMappings
                HttpMethod method;
                try {
                    method = HttpMethod.valueOf(httpMethod.toUpperCase());
                } catch (IllegalArgumentException e) {
                    method = HttpMethod.GET;
                }
                RouteInfo aliasRoute = new RouteInfo(aliasPath, method, null, null, null);
                info.getRouteMappings().add(aliasRoute);
                persistence.save(info);
            }
            return ok;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 为已注册的路由注册别名路径（自动检测原路由的 HTTP 方法）。
     *
     * @param pluginId     插件 ID
     * @param existingPath 已注册的路由路径
     * @param aliasPath    别名路由路径
     * @return 注册成功返回 true
     */
    public boolean registerRouteAlias(String pluginId, String existingPath, String aliasPath) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                return false;
            }
            boolean ok = routeRegistrar.registerRouteAlias(pluginId, existingPath, aliasPath);
            if (ok) {
                persistence.save(info);
            }
            return ok;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 返回指定插件的可注册路由（未自动注册的路由）。
     *
     * @param pluginId 插件 ID
     * @return 可注册路由集合的副本
     */
    public Set<RouteInfo> getAvailableRoutes(String pluginId) {
        lock.readLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            return info != null ? new HashSet<>(info.getAvailableRoutes()) : new HashSet<>();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * 注册指定的可注册路由（manual-register 模式下使用）。
     * <p>
     * 从插件的 availableRoutes 中查找匹配的路由并注册，注册成功后从 availableRoutes 移除
     * 并加入 routeMappings。
     *
     * @param pluginId   插件 ID
     * @param path       路由路径
     * @param httpMethod HTTP 方法名
     * @return 注册成功返回 true，未找到匹配路由或插件未启用返回 false
     */
    public boolean registerAvailableRoute(String pluginId, String path, String httpMethod) {
        lock.writeLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                return false;
            }

            RouteInfo matched = null;
            for (RouteInfo route : info.getAvailableRoutes()) {
                if (route.getPath() != null && route.getPath().equals(path)
                        && route.getMethod() != null
                        && route.getMethod().name().equalsIgnoreCase(httpMethod)) {
                    matched = route;
                    break;
                }
            }
            if (matched == null) {
                return false;
            }

            boolean ok = routeRegistrar.registerRoute(pluginId, matched);
            if (ok) {
                info.getAvailableRoutes().remove(matched);
                info.getRouteMappings().add(matched);
                persistence.save(info);
            }
            return ok;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 从插件获取 Bean（实现 {@link Application.HotPluginManagerRef}）。
     *
     * @param pluginId 插件 ID
     * @param beanName Bean 名称
     * @return Bean 实例，不存在返回 {@code null}
     */
    @Override
    public Object getServiceFromPlugin(String pluginId, String beanName) {
        lock.readLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                return null;
            }
            if (!info.getRegisteredBeanNames().contains(beanName)) {
                return null;
            }
            try {
                return beanRegistrar.getApplicationContext().getBean(beanName);
            } catch (Exception e) {
                return null;
            }
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * 注册共享接口。
     * <p>
     * 全手动指定：用字符串指定插件中的哪个 Bean 的哪个方法作为共享接口。
     * 开发时无需包含目标类，运行时通过反射调用。
     *
     * @param interfaceName 共享接口名称（全局唯一，如 "admin.service.list"）
     * @param pluginId      提供方插件 ID
     * @param beanName      Bean 名称
     * @param methodName    方法名
     * @return true=注册成功，false=插件不存在/未启用/Bean未注册
     */
    public boolean registerSharedInterface(String interfaceName, String pluginId,
                                            String beanName, String methodName) {
        return registerSharedInterface(interfaceName, pluginId, beanName, methodName, null);
    }

    /**
     * 注册共享接口（带描述）。
     *
     * @param interfaceName 共享接口名称（全局唯一）
     * @param pluginId      提供方插件 ID
     * @param beanName      Bean 名称
     * @param methodName    方法名
     * @param description   可选描述
     * @return true=注册成功
     */
    public boolean registerSharedInterface(String interfaceName, String pluginId,
                                            String beanName, String methodName, String description) {
        lock.readLock().lock();
        try {
            PluginInfo info = plugins.get(pluginId);
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                log.warn("注册共享接口失败，插件不存在或未启用: pluginId={}", pluginId);
                return false;
            }
            if (!info.getRegisteredBeanNames().contains(beanName)) {
                log.warn("注册共享接口失败，Bean未注册: pluginId={}, beanName={}", pluginId, beanName);
                return false;
            }
        } finally {
            lock.readLock().unlock();
        }

        SharedInterfaceDescriptor descriptor = new SharedInterfaceDescriptor(
                interfaceName, pluginId, beanName, methodName, description);
        sharedInterfaceRegistry.put(interfaceName, descriptor);
        log.info("注册共享接口: name={}, pluginId={}, bean={}, method={}",
                interfaceName, pluginId, beanName, methodName);
        return true;
    }

    /**
     * 注销共享接口。
     *
     * @param interfaceName 共享接口名称
     * @return true=注销成功（接口存在），false=接口不存在
     */
    public boolean unregisterSharedInterface(String interfaceName) {
        SharedInterfaceDescriptor removed = sharedInterfaceRegistry.remove(interfaceName);
        if (removed != null) {
            log.info("注销共享接口: name={}", interfaceName);
            return true;
        }
        return false;
    }

    /**
     * 获取所有已注册的共享接口。
     *
     * @return 共享接口描述列表
     */
    public List<SharedInterfaceDescriptor> getSharedInterfaces() {
        return new ArrayList<>(sharedInterfaceRegistry.values());
    }

    /**
     * 获取指定共享接口描述。
     *
     * @param interfaceName 共享接口名称
     * @return 描述符，不存在返回 null
     */
    public SharedInterfaceDescriptor getSharedInterface(String interfaceName) {
        return sharedInterfaceRegistry.get(interfaceName);
    }

    /**
     * 通过共享接口名称反射调用方法。
     * <p>
     * 参数通过 Map 传递，返回值也转为 Map。
     * <ul>
     *   <li>方法参数为0：直接调用</li>
     *   <li>方法有1个 Map 类型参数：传入整个 args Map</li>
     *   <li>方法有1个其他类型参数：尝试从 args 中取 "data" 或第一个值</li>
     *   <li>方法有多个参数：按参数名匹配（用 {@link Parameter#getName()}）</li>
     * </ul>
     * 返回值转换规则：
     * <ul>
     *   <li>返回 null 或 void：返回空 Map</li>
     *   <li>返回 Map：直接返回</li>
     *   <li>其他：包装为 {@code {"data": result}}</li>
     * </ul>
     * 异常时返回 {@code {"error": message}}，不抛出异常。
     *
     * @param interfaceName 共享接口名称
     * @param args          请求参数 Map
     * @return 返回参数 Map
     */
    public Map<String, Object> invokeSharedInterface(String interfaceName, Map<String, Object> args) {
        // 1. 获取 descriptor
        SharedInterfaceDescriptor descriptor = sharedInterfaceRegistry.get(interfaceName);
        if (descriptor == null) {
            throw new IllegalStateException("共享接口未注册: " + interfaceName);
        }

        Map<String, Object> safeArgs = args != null ? args : new HashMap<>();

        // 2-4. 检查插件状态并获取 Bean
        Object bean;
        lock.readLock().lock();
        try {
            PluginInfo info = plugins.get(descriptor.getPluginId());
            if (info == null || info.getState() != PluginInfo.State.ENABLED) {
                throw new IllegalStateException("插件未启用: " + descriptor.getPluginId());
            }
            try {
                bean = lookupSharedInterfaceBean(descriptor);
            } catch (Exception e) {
                log.error("获取Bean失败: beanName={}", descriptor.getBeanName(), e);
                Map<String, Object> error = new HashMap<>();
                error.put("error", "获取Bean失败: " + e.getMessage());
                return error;
            }
        } finally {
            lock.readLock().unlock();
        }

        // 5. 反射查找方法
        Method targetMethod = null;
        for (Method m : bean.getClass().getMethods()) {
            if (m.getName().equals(descriptor.getMethodName())) {
                targetMethod = m;
                break;
            }
        }
        if (targetMethod == null) {
            log.error("方法不存在: {}.{}", descriptor.getBeanName(), descriptor.getMethodName());
            Map<String, Object> error = new HashMap<>();
            error.put("error", "方法不存在: " + descriptor.getBeanName() + "." + descriptor.getMethodName());
            return error;
        }

        // 6. 解析参数
        Object[] params;
        try {
            params = resolveMethodParameters(targetMethod, safeArgs);
        } catch (Exception e) {
            log.error("解析参数失败: method={}", targetMethod.getName(), e);
            Map<String, Object> error = new HashMap<>();
            error.put("error", "解析参数失败: " + e.getMessage());
            return error;
        }

        // 7. 调用方法
        Object result;
        try {
            result = targetMethod.invoke(bean, params);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.error("调用共享接口失败: {}", interfaceName, cause);
            Map<String, Object> error = new HashMap<>();
            error.put("error", "调用失败: " + cause.getMessage());
            return error;
        }

        // 8. 转换返回值为 Map
        return convertResultToMap(result);
    }

    /**
     * 解析方法参数。
     *
     * @param method 目标方法
     * @param args   请求参数 Map
     * @return 参数数组
     */
    private Object[] resolveMethodParameters(Method method, Map<String, Object> args) {
        int paramCount = method.getParameterCount();
        if (paramCount == 0) {
            return new Object[0];
        }

        Parameter[] parameters = method.getParameters();
        Object[] params = new Object[paramCount];

        if (paramCount == 1) {
            Class<?> paramType = parameters[0].getType();
            if (Map.class.isAssignableFrom(paramType)) {
                // 方法接受 Map 参数，传入整个 args
                params[0] = args;
            } else {
                // 尝试从 args 中取 "data" 或第一个值
                Object value = args.get("data");
                if (value == null && !args.isEmpty()) {
                    value = args.values().iterator().next();
                }
                params[0] = convertValue(value, paramType);
            }
            return params;
        }

        // 多参数：按参数名匹配
        for (int i = 0; i < paramCount; i++) {
            String paramName = parameters[i].getName();
            Object value = args.get(paramName);
            params[i] = convertValue(value, parameters[i].getType());
        }
        return params;
    }

    /**
     * 将值转换为目标类型（支持基本类型转换）。
     *
     * @param value      原始值
     * @param targetType 目标类型
     * @return 转换后的值
     */
    private Object convertValue(Object value, Class<?> targetType) {
        if (value == null) {
            return null;
        }
        if (targetType.isInstance(value)) {
            return value;
        }
        String str = value.toString();
        if (targetType == String.class) {
            return str;
        }
        if (targetType == Integer.class || targetType == int.class) {
            return Integer.valueOf(str);
        }
        if (targetType == Long.class || targetType == long.class) {
            return Long.valueOf(str);
        }
        if (targetType == Boolean.class || targetType == boolean.class) {
            return Boolean.valueOf(str);
        }
        if (targetType == Double.class || targetType == double.class) {
            return Double.valueOf(str);
        }
        if (targetType == Float.class || targetType == float.class) {
            return Float.valueOf(str);
        }
        return value;
    }

    /**
     * 将方法返回值转换为 Map。
     *
     * @param result 方法返回值
     * @return Map 形式的返回值
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> convertResultToMap(Object result) {
        if (result == null) {
            return new HashMap<>();
        }
        if (result instanceof Map) {
            return new HashMap<>((Map<String, Object>) result);
        }
        Map<String, Object> map = new HashMap<>();
        map.put("data", result);
        return map;
    }

    /**
     * 获取共享接口对应的 Bean 实例。
     * <p>
     * 子类可重写以自定义 Bean 查找逻辑（如多租户前缀化 Bean 名称）。
     *
     * @param descriptor 共享接口描述符
     * @return Bean 实例
     * @throws Exception 获取失败时抛出
     */
    protected Object lookupSharedInterfaceBean(SharedInterfaceDescriptor descriptor) throws Exception {
        return beanRegistrar.getApplicationContext().getBean(descriptor.getBeanName());
    }

    /**
     * 返回所有插件信息。
     *
     * @return 插件信息列表
     */
    public List<PluginInfo> getAllPlugins() {
        lock.readLock().lock();
        try {
            return new ArrayList<>(plugins.values());
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * 返回指定插件信息。
     *
     * @param pluginId 插件 ID
     * @return 插件信息，不存在返回 {@code null}
     */
    public PluginInfo getPlugin(String pluginId) {
        lock.readLock().lock();
        try {
            return plugins.get(pluginId);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * 加载已持久化的插件，并自动启用之前处于 ENABLED 状态的插件。
     * <p>
     * 由自动装配在启动时调用（若 {@code autoRestore=true}）。
     */
    public void loadPersistedPlugins() {
        lock.writeLock().lock();
        try {
            List<PluginInfo> persisted = persistence.loadAll();
            log.info("加载已持久化插件: {} 个", persisted.size());
            for (PluginInfo info : persisted) {
                plugins.put(info.getPluginId(), info);
                // 自动启用之前处于 ENABLED 状态的插件
                if (info.getState() == PluginInfo.State.ENABLED) {
                    // 先重置为 UPLOADED，再调用 enablePlugin
                    info.setState(PluginInfo.State.UPLOADED);
                    boolean ok = enablePlugin(info.getPluginId());
                    if (!ok) {
                        log.warn("自动恢复插件失败: {}", info.getPluginId());
                    }
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 从 JAR 文件名推导插件 ID。
     */
    private String derivePluginId(Path jarFile) {
        String fileName = jarFile.getFileName().toString();
        if (fileName.endsWith(".jar")) {
            fileName = fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }

    /**
     * 回滚插件启用过程中已产生的副作用。
     * <p>
     * 启用失败时按与 {@link #disablePlugin(String)} 相反的顺序撤销：注销路由、注销 Bean、
     * 关闭并移除插件 ClassLoader。任一步骤的异常仅记录日志，不影响其余清理步骤，
     * 避免单项失败导致残留 Bean 与 ClassLoader 泄漏。
     *
     * @param pluginId 插件 ID
     * @param info     插件元数据
     */
    private void rollbackEnable(String pluginId, PluginInfo info) {
        try {
            routeRegistrar.unregisterRoutes(pluginId);
        } catch (Exception e) {
            log.error("回滚插件路由失败: {}", pluginId, e);
        }
        try {
            Set<String> beanNames = info.getRegisteredBeanNames();
            if (beanNames != null && !beanNames.isEmpty()) {
                beanRegistrar.unregisterBeans(beanNames);
                beanNames.clear();
            }
        } catch (Exception e) {
            log.error("回滚插件 Bean 失败: {}", pluginId, e);
        }
        try {
            PluginClassLoader cl = pluginClassLoaders.remove(pluginId);
            if (cl != null) {
                cl.close();
            }
        } catch (Exception e) {
            log.error("回滚插件 ClassLoader 失败: {}", pluginId, e);
        }
    }

    /**
     * 推导 Bean 名称。
     * <p>
     * 优先从 {@code @PluginComponent} 注解的 value 取，为空时使用类名首字母小写。
     * 由于此处已加载类，可直接通过反射读取注解。
     */
    private String deriveBeanName(Class<?> beanClass, String className) {
        try {
            com.weacsoft.jaravel.vendor.plugin.jar.annotation.PluginComponent annotation =
                    beanClass.getAnnotation(com.weacsoft.jaravel.vendor.plugin.jar.annotation.PluginComponent.class);
            if (annotation != null && !annotation.value().isEmpty()) {
                return annotation.value();
            }
        } catch (Exception e) {
            // 忽略，回退到类名
        }
        String simpleName = className;
        int idx = className.lastIndexOf('.');
        if (idx >= 0) {
            simpleName = className.substring(idx + 1);
        }
        return Character.toLowerCase(simpleName.charAt(0)) + simpleName.substring(1);
    }

    /**
     * 解析宿主委托白名单（0.1.4）。
     * <p>
     * 当 integration 提供了 getHostDelegatePrefixes() 时返回其结果；
     * 否则返回空集合（不启用宿主委托，向后兼容）。
     *
     * @return 白名单前缀集合（不可变）
     */
    private Set<String> resolveHostDelegates() {
        return hostDelegatePrefixes;
    }
}
