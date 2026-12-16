package com.weacsoft.jaravel.vendor.springboot.jwt;

import com.weacsoft.jaravel.vendor.core.crypto.AppKey;
import com.weacsoft.jaravel.vendor.core.crypto.DefaultAppKey;
import com.weacsoft.jaravel.vendor.jwt.JwtConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.StandardEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JwtAutoConfiguration} 的密钥安全策略测试。
 * <p>
 * 核心不变量：非开发环境下，签名密钥绝不能是「出厂默认值」或「进程级随机临时密钥」
 * —— 两者都等价于密钥公开，任何持有本库源码的人都能伪造令牌。开发/测试环境
 * （未激活 profile 或激活 dev/development/local/test/testing）保留原有放行语义。
 * <p>
 * 风格对齐本模块既有测试：直接调用配置类方法 + BeanFactory 构造 {@code ObjectProvider}，
 * 不起完整 Spring Boot 上下文。
 */
class JwtAutoConfigurationTest {

    private final JwtAutoConfiguration configuration = new JwtAutoConfiguration();

    // ==================== 生产 fail-fast ====================

    @Test
    void prodWithoutAnyKeyConfiguredThrows() {
        // 无 AppKey（jaravel.key 缺失）+ 无 jaravel.jwt.secret + 非 dev profile
        JwtProperties properties = new JwtProperties();
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> configuration.jwtConfig(properties, emptyAppKeyProvider(), environment),
                "非开发环境且两级密钥配置都缺省时必须 fail-fast");
        assertTrue(error.getMessage().contains("jaravel.jwt.secret"),
                "异常信息必须指引用户配置密钥：" + error.getMessage());
    }

    @Test
    void prodWithEphemeralAppKeyThrows() {
        // 无 jaravel.jwt.secret + jaravel.key 未配置（DefaultAppKey 随机临时密钥）+ 非 dev profile
        JwtProperties properties = new JwtProperties();
        DefaultAppKey ephemeralKey = new DefaultAppKey("");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod");

        assertThrows(IllegalStateException.class,
                () -> configuration.jwtConfig(properties, providerOf(ephemeralKey), environment),
                "非开发环境下随机临时密钥（重启即失效）必须 fail-fast");
    }

    @Test
    void prodWithPersistentAppKeyPasses() {
        // 无 jaravel.jwt.secret + jaravel.key 已配置（持久密钥）+ prod → 放行，回退到全局密钥
        JwtProperties properties = new JwtProperties();
        DefaultAppKey persistentKey = new DefaultAppKey("test-persistent-app-key-32-bytes-long!!!");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod");

        JwtConfig config = configuration.jwtConfig(properties, providerOf(persistentKey), environment);
        assertEquals("test-persistent-app-key-32-bytes-long!!!", config.getSecret(),
                "prod 下配置了持久 jaravel.key 时应正常回退");
        assertNotEquals(JwtConfig.DEFAULT_SECRET, config.getSecret());
    }

    @Test
    void prodWithExplicitSecretPassesEvenWithoutAppKey() {
        // 显式配置 jaravel.jwt.secret + 无 AppKey + prod → 放行
        JwtProperties properties = new JwtProperties();
        properties.setSecret("explicit-jwt-secret-32-bytes-long!!!!!");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod");

        JwtConfig config = configuration.jwtConfig(properties, emptyAppKeyProvider(), environment);
        assertEquals("explicit-jwt-secret-32-bytes-long!!!!!", config.getSecret());
    }

    @Test
    void prodWithExplicitSecretPassesEvenWithEphemeralAppKey() {
        // 显式 jaravel.jwt.secret 优先于全局密钥，不受临时密钥影响 + prod → 放行
        JwtProperties properties = new JwtProperties();
        properties.setSecret("explicit-jwt-secret-32-bytes-long!!!!!");
        DefaultAppKey ephemeralKey = new DefaultAppKey("");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod");

        JwtConfig config = configuration.jwtConfig(properties, providerOf(ephemeralKey), environment);
        assertEquals("explicit-jwt-secret-32-bytes-long!!!!!", config.getSecret(),
                "显式 jaravel.jwt.secret 存在时不得被临时全局密钥拒绝");
    }

    // ==================== 开发/测试环境保留原语义 ====================

    @Test
    void devWithoutProfilePassesWithDefaultSecret() {
        // 未激活任何 profile（Spring Boot 默认）→ dev 语义：放行（保留原 WARN 行为）
        JwtProperties properties = new JwtProperties();
        StandardEnvironment environment = new StandardEnvironment();

        JwtConfig config = configuration.jwtConfig(properties, emptyAppKeyProvider(), environment);
        assertEquals(JwtConfig.DEFAULT_SECRET, config.getSecret(),
                "开发环境（未激活 profile）必须保留出厂默认密钥放行语义");
    }

    @Test
    void devProfilePassesWithEphemeralAppKey() {
        // 激活 dev profile + 临时密钥 → 放行
        JwtProperties properties = new JwtProperties();
        DefaultAppKey ephemeralKey = new DefaultAppKey("");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("dev");

        JwtConfig config = configuration.jwtConfig(properties, providerOf(ephemeralKey), environment);
        assertEquals(ephemeralKey.getKey(), config.getSecret(),
                "dev profile 下临时密钥必须放行（本地开发零配置语义）");
    }

    @Test
    void testProfilePasses() {
        // 激活 test profile → 放行（单元测试场景）
        JwtProperties properties = new JwtProperties();
        DefaultAppKey ephemeralKey = new DefaultAppKey("");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("test");

        JwtConfig config = configuration.jwtConfig(properties, providerOf(ephemeralKey), environment);
        assertEquals(ephemeralKey.getKey(), config.getSecret());
    }

    @Test
    void prodMixedProfilesWithDevPasses() {
        // prod + dev 同时激活（覆盖式配置）→ 含 dev 即放行
        JwtProperties properties = new JwtProperties();
        DefaultAppKey ephemeralKey = new DefaultAppKey("");
        StandardEnvironment environment = new StandardEnvironment();
        environment.setActiveProfiles("prod", "dev");

        JwtConfig config = configuration.jwtConfig(properties, providerOf(ephemeralKey), environment);
        assertEquals(ephemeralKey.getKey(), config.getSecret());
    }

    // ==================== DefaultAppKey.isEphemeral 契约 ====================

    @Test
    void defaultAppKeyEphemeralFlag() {
        assertEquals(false, new DefaultAppKey("persistent-key-32-bytes-long!!!!!!").isEphemeral(),
                "配置了 jaravel.key 时 isEphemeral 必须为 false");
        assertEquals(true, new DefaultAppKey("").isEphemeral(),
                "未配置 jaravel.key 时随机临时密钥 isEphemeral 必须为 true");
        assertEquals(true, new DefaultAppKey(null).isEphemeral());
        assertEquals(true, new DefaultAppKey("   ").isEphemeral(), "空白视为未配置");
    }

    // ==================== 辅助 ====================

    /** 空 AppKey 提供者（模拟 jaravel.key 与 AppKey Bean 都缺席） */
    private static ObjectProvider<AppKey> emptyAppKeyProvider() {
        return new SingleObjectAppKeyProvider(null);
    }

    /** 含单个 AppKey 的提供者 */
    private static ObjectProvider<AppKey> providerOf(AppKey appKey) {
        return new SingleObjectAppKeyProvider(appKey);
    }

    /** 最小 ObjectProvider 实现：{@link #getIfAvailable()} 返回给定对象或 null */
    private record SingleObjectAppKeyProvider(AppKey appKey) implements ObjectProvider<AppKey> {
        @Override public AppKey getObject() throws org.springframework.beans.factory.NoSuchBeanDefinitionException {
            if (appKey == null) throw new org.springframework.beans.factory.NoSuchBeanDefinitionException(AppKey.class);
            return appKey;
        }
        @Override public AppKey getObject(Object... args) throws org.springframework.beans.factory.NoSuchBeanDefinitionException {
            return getObject();
        }
        @Override public AppKey getIfAvailable() { return appKey; }
        @Override public AppKey getIfAvailable(java.util.function.Supplier<AppKey> defaultSupplier) {
            AppKey v = getIfAvailable();
            return v != null ? v : defaultSupplier.get();
        }
        @Override public AppKey getIfUnique() { return appKey; }
        @Override public AppKey getIfUnique(java.util.function.Supplier<AppKey> defaultSupplier) {
            AppKey v = getIfUnique();
            return v != null ? v : defaultSupplier.get();
        }
        @Override public java.util.stream.Stream<AppKey> stream() {
            return appKey == null ? java.util.stream.Stream.empty() : java.util.stream.Stream.of(appKey);
        }
        @Override public java.util.stream.Stream<AppKey> orderedStream() { return stream(); }
    }
}