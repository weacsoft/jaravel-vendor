package com.weacsoft.jaravel.vendor.plugin.jar.multitenant;

import com.weacsoft.jaravel.vendor.plugin.jar.autoconfigure.PluginJarProperties;
import com.weacsoft.jaravel.vendor.plugin.jar.classloader.SharedClassLoader;
import com.weacsoft.jaravel.vendor.plugin.jar.integration.PluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.manager.HotPluginManager;
import com.weacsoft.jaravel.vendor.plugin.jar.model.PluginInfo;
import com.weacsoft.jaravel.vendor.plugin.jar.persistence.MetadataPersistence;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginBeanRegistrar;
import com.weacsoft.jaravel.vendor.plugin.jar.registrar.PluginRouteRegistrar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;

import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * {@link MultiTenantAutoConfiguration} 的 B-1 修复回归测试。
 * <p>
 * 修复前的缺陷：fat jar 模式下 {@code locateCoreJarPath()} 无法解析嵌套 JAR URL 返回 null，
 * 旧代码只在 coreJarPath 非 null 时才 {@code initSharedClassLoader}，导致共享 ClassLoader
 * 完全不初始化，{@code enablePlugin} 直接抛 {@code IllegalStateException}，热插拔全挂。
 * 修复后与 plugin-jar-core 的 {@code PluginJarAutoConfiguration}（12053d3）一致：
 * coreJarPath 为 null 也无条件初始化共享 ClassLoader（宿主 ClassLoader 兜底）。
 */
@ExtendWith(MockitoExtension.class)
class MultiTenantAutoConfigurationTest {

    @Mock
    private PluginBeanRegistrar beanRegistrar;
    @Mock
    private PluginRouteRegistrar routeRegistrar;
    @Mock
    private MetadataPersistence persistence;
    @Mock
    private PluginIntegration integration;
    @Mock
    private ConfigurableApplicationContext applicationContext;

    @TempDir
    Path pluginsDir;

    private MultiTenantAutoConfiguration config;

    @BeforeEach
    void setUp() {
        config = new MultiTenantAutoConfiguration();
        // 测试不经过 Spring 容器，直接构造 Bean
    }

    /** 可注入固定 coreJarPath 的子类：模拟「fat jar 解析失败返回 null」与「正常解析」两种场景 */
    private static class TestableConfig extends MultiTenantAutoConfiguration {
        private final Path coreJarPath;

        TestableConfig(Path coreJarPath) {
            this.coreJarPath = coreJarPath;
        }

        @Override
        protected Path locateCoreJarPath() {
            return coreJarPath;
        }
    }

    private HotPluginManager buildManager(Path coreJarPath) {
        PluginJarProperties props = new PluginJarProperties();
        props.setPluginsDir(pluginsDir.toString());
        props.setAutoRestore(false);
        props.setAutoRegister(true);
        MultiTenantProperties mt = new MultiTenantProperties();
        return new TestableConfig(coreJarPath).hotPluginManager(
                props, beanRegistrar, routeRegistrar, persistence, integration, mt);
    }

    @Test
    void sharedClassLoaderInitializedEvenWhenCoreJarPathNull() {
        // B-1 核心回归：coreJarPath == null（fat jar 嵌套 URL 解析失败）也必须初始化共享 ClassLoader
        HotPluginManager manager = buildManager(null);

        SharedClassLoader shared = manager.getSharedClassLoader();
        assertNotNull(shared, "coreJarPath 为 null 时共享 ClassLoader 仍须初始化（宿主 ClassLoader 兜底）");
        assertNull(manager.getCoreJarPath(), "coreJarPath 无法定位时应保持 null");
    }

    @Test
    void coreJarPathUsableWhenLocatable() {
        // 正常场景：coreJarPath 可定位时应被记录并用于共享 ClassLoader
        HotPluginManager manager = buildManager(pluginsDir.resolve("fake-core.jar"));

        assertNotNull(manager.getSharedClassLoader());
        assertEquals(pluginsDir.resolve("fake-core.jar"), manager.getCoreJarPath());
    }

    @Test
    void enablePluginWorksWithoutCoreJarPath() {
        // 端到端：fat jar null 路径下，热插拔必须可用（修复前此处 enablePlugin 恒 false）
        // enablePlugin 内部会调用 beanRegistrar.getApplicationContext()，需 stub
        when(beanRegistrar.getApplicationContext()).thenReturn(applicationContext);
        HotPluginManager manager = buildManager(null);

        String pluginId = manager.registerPluginFromBytes(new byte[]{1, 2, 3}, "fat-jar-plugin");
        assertTrue(manager.enablePlugin(pluginId),
                "共享 ClassLoader 初始化后 enablePlugin 必须成功（不再抛 IllegalStateException）");

        PluginInfo info = manager.getPlugin(pluginId);
        assertEquals(PluginInfo.State.ENABLED, info.getState());
        assertNull(info.getErrorMessage());
    }

    @Test
    void resolveNestedJarPathExtractsOuterJarFromLegacyFatJarUrl() throws Exception {
        // jar:file:/path/app.jar!/BOOT-INF/lib/xxx.jar!/ → 外层 app.jar（旧版 Spring Boot 格式）
        Path outer = pluginsDir.resolve("app.jar");
        assertTrue(Files_create(outer), "前置：构造外层 jar 文件");

        URL url = new URL("jar:file:" + toFileUrlPath(outer) + "!/BOOT-INF/lib/xxx.jar!/");
        Path resolved = invokeResolveNestedJarPath(url);

        assertEquals(outer, resolved, "应从嵌套 jar URL 解析出外层可执行 JAR");
    }

    @Test
    void resolveNestedJarPathReturnsNullWhenOuterMissing() throws Exception {
        // 外层文件不存在 → 返回 null（调用方按「无法定位核心 JAR」处理，仍会初始化共享 ClassLoader）
        URL url = new URL("jar:file:" + toFileUrlPath(pluginsDir.resolve("no-such.jar"))
                + "!/BOOT-INF/lib/xxx.jar!/");
        Path resolved = invokeResolveNestedJarPath(url);

        assertNull(resolved);
    }

    // ==================== 辅助 ====================

    private static boolean Files_create(Path p) {
        try {
            java.nio.file.Files.createFile(p);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 把绝对路径转成 file: URL 的 path 部分（Windows 盘符前带 /） */
    private static String toFileUrlPath(Path p) {
        String s = p.toString().replace('\\', '/');
        if (s.length() > 2 && s.charAt(1) == ':') {
            s = "/" + s; // /D:/... 形式
        }
        return s;
    }

    private Path invokeResolveNestedJarPath(URL url) throws Exception {
        Method m = MultiTenantAutoConfiguration.class.getDeclaredMethod("resolveNestedJarPath", URL.class);
        m.setAccessible(true);
        return (Path) m.invoke(config, url);
    }
}