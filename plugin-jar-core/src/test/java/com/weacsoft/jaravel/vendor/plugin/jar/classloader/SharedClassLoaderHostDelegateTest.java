package com.weacsoft.jaravel.vendor.plugin.jar.classloader;

import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SharedClassLoader 宿主委托白名单（0.1.4 新增功能）测试。
 * <p>
 * 验证：
 * <ol>
 *   <li>白名单为空时行为与旧版一致（向后兼容）。</li>
 *   <li>白名单命中时委托宿主 ClassLoader。</li>
 *   <li>白名单未命中时仍从共享 JAR 加载。</li>
 *   <li>hostClassLoader 为 null 时白名单不生效。</li>
 * </ol>
 */
class SharedClassLoaderHostDelegateTest {

    @Test
    void createWithoutHostDelegate_backwardCompatible() {
        // 旧 API：无宿主委托，白名单为空
        SharedClassLoader scl = SharedClassLoader.create(Collections.<Path>emptyList(), "test");
        assertNotNull(scl);
        assertEquals("test", scl.getVersion());
        assertTrue(scl.getHostDelegates().isEmpty());
        assertNull(scl.getHostClassLoader());
        assertFalse(scl.isHostDelegate("gcu.chaoxing.contract.GwService"));
        scl.close();
    }

    @Test
    void createWithHostDelegate_whitelistPopulated() {
        Set<String> delegates = Set.of("gcu.chaoxing.contract.", "gcu.chaoxing.gateway.mcp.");
        ClassLoader host = SharedClassLoaderHostDelegateTest.class.getClassLoader();
        SharedClassLoader scl = SharedClassLoader.createWithHostDelegate(
                Collections.<Path>emptyList(), "test", host, delegates);
        assertNotNull(scl);
        assertEquals(2, scl.getHostDelegates().size());
        assertNotNull(scl.getHostClassLoader());
        assertTrue(scl.isHostDelegate("gcu.chaoxing.contract.GwService"));
        assertTrue(scl.isHostDelegate("gcu.chaoxing.gateway.mcp.tool.GwToolFunction"));
        assertFalse(scl.isHostDelegate("com.example.Other"));
        assertFalse(scl.isHostDelegate(null));
        scl.close();
    }

    @Test
    void createWithHostDelegate_nullHost_noDelegate() {
        Set<String> delegates = Set.of("gcu.chaoxing.contract.");
        SharedClassLoader scl = SharedClassLoader.createWithHostDelegate(
                Collections.<Path>emptyList(), "test", null, delegates);
        assertNotNull(scl);
        assertNull(scl.getHostClassLoader());
        // hostClassLoader 为 null 时 isHostDelegate 始终 false
        assertFalse(scl.isHostDelegate("gcu.chaoxing.contract.GwService"));
        scl.close();
    }

    @Test
    void createWithHostDelegate_emptyWhitelist_noDelegate() {
        ClassLoader host = SharedClassLoaderHostDelegateTest.class.getClassLoader();
        SharedClassLoader scl = SharedClassLoader.createWithHostDelegate(
                Collections.<Path>emptyList(), "test", host, Collections.emptySet());
        assertNotNull(scl);
        assertTrue(scl.getHostDelegates().isEmpty());
        assertFalse(scl.isHostDelegate("gcu.chaoxing.contract.GwService"));
        scl.close();
    }

    @Test
    void loadClass_hostDelegate_returnsHostClass() throws Exception {
        // 用一个已在宿主 ClassLoader 中存在的类测试委托
        // String 类由 BootstrapClassLoader 加载，不在白名单中
        // 但我们可以用一个自定义的"伪宿主"来验证委托逻辑
        ClassLoader fakeHost = new URLClassLoader(new URL[0], getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                // 模拟宿主：对特定前缀返回一个可识别的类
                if (name.startsWith("gcu.chaoxing.contract.")) {
                    // 返回一个标记类（用 Object 子类模拟）
                    return HostMarkerClass.class;
                }
                return super.loadClass(name, resolve);
            }
        };

        Set<String> delegates = Set.of("gcu.chaoxing.contract.");
        SharedClassLoader scl = SharedClassLoader.createWithHostDelegate(
                Collections.<Path>emptyList(), "test", fakeHost, delegates);

        // 白名单命中 → 委托宿主 → 返回 HostMarkerClass
        Class<?> loaded = scl.loadClass("gcu.chaoxing.contract.FakeService");
        assertSame(HostMarkerClass.class, loaded);
        scl.close();
    }

    @Test
    void loadClass_hostDelegateMiss_fallsThrough() throws Exception {
        // 白名单未命中 → 不委托宿主 → 从自身/父加载
        ClassLoader fakeHost = new URLClassLoader(new URL[0], getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("gcu.chaoxing.contract.")) {
                    return HostMarkerClass.class;
                }
                return super.loadClass(name, resolve);
            }
        };

        Set<String> delegates = Set.of("gcu.chaoxing.contract.");
        SharedClassLoader scl = SharedClassLoader.createWithHostDelegate(
                Collections.<Path>emptyList(), "test", fakeHost, delegates);

        // "java.lang.String" 不匹配白名单 → 不委托宿主 → 正常加载
        Class<?> loaded = scl.loadClass("java.lang.String");
        assertSame(String.class, loaded);
        scl.close();
    }

    /** 用于测试的标记类（模拟宿主加载的类）。 */
    public static class HostMarkerClass {
    }
}