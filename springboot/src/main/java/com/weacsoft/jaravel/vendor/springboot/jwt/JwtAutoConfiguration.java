package com.weacsoft.jaravel.vendor.springboot.jwt;

import com.weacsoft.jaravel.vendor.auth.AuthManager;
import com.weacsoft.jaravel.vendor.cache.CacheManager;
import com.weacsoft.jaravel.vendor.cache.CacheStore;
import com.weacsoft.jaravel.vendor.core.crypto.AppKey;
import com.weacsoft.jaravel.vendor.core.crypto.DefaultAppKey;
import com.weacsoft.jaravel.vendor.jwt.JwtConfig;
import com.weacsoft.jaravel.vendor.jwt.JwtGuardDriver;
import com.weacsoft.jaravel.vendor.jwt.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;

/**
 * JWT 自动装配：注册 JwtConfig、JwtService、JwtGuardDriver、JwtTokenResponseFilter Bean。
 * <p>
 * <b>工厂模式</b>：{@link JwtGuardDriver} 实现 {@code com.weacsoft.jaravel.vendor.auth.contract.AuthGuardDriver}，
 * 注册为 Spring Bean 后由 {@code vendor.springboot.auth.AuthAutoConfiguration} 自动收集并注册到 {@link AuthManager}，
 * 无需手动调用 {@code registerGuardDriver}。
 * <p>
 * 引入 {@code jwt} 模块即自动启用 JWT 认证能力；未引入时 AuthManager 不会识别 "jwt" 驱动。
 * <p>
 * <b>黑名单开关</b>：当 {@code jaravel.jwt.blacklist-enabled=false}（默认）时，JwtService 表现为
 * 标准 JWT，不依赖缓存模块。开启后从 {@link CacheManager} 获取指定 store 做 token 黑名单。
 * <p>
 * <b>宽限期</b>：当 {@code jaravel.jwt.grace-period-seconds > 0} 且黑名单开启时，
 * 过期 token 在宽限期内仍可请求一次，{@code JwtTokenResponseFilter} 会自动将新 token
 * 写入响应 header。
 * <p>
 * Spring 装配集中于 springboot 模块（jwt 核心模块零 Spring 依赖）。
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({AuthManager.class, JwtService.class})
@EnableConfigurationProperties(JwtProperties.class)
public class JwtAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JwtAutoConfiguration.class);

    /** 出厂默认密钥告警只输出一次，避免启动期重复日志 */
    private static final java.util.concurrent.atomic.AtomicBoolean DEFAULT_SECRET_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 视为「开发/测试环境」的 Spring profile 名。
     * <p>
     * 生产部署必须显式激活非 dev 的 profile；未激活任何 profile 时按 Spring Boot
     * 默认 profile 惯例同样视为开发环境，保持本地开发零配置的现有语义。
     */
    private static final java.util.Set<String> DEV_PROFILES =
            java.util.Set.of("dev", "development", "local", "test", "testing");

    /**
     * 创建 JwtConfig。
     * <p>
     * <b>密钥回退</b>：若用户没有显式配置 {@code jaravel.jwt.secret}（值仍等于
     * {@link JwtConfig#DEFAULT_SECRET}），则回退到 core 模块的全局应用密钥
     * {@code jaravel.key}，遵循「模块自身配置优先 → core 全局密钥回退」。
     * <p>
     * <b>生产 fail-fast</b>：非开发环境下，若两级配置都缺省（仍用出厂默认密钥），
     * 或全局应用密钥只是 {@link DefaultAppKey} 的随机临时密钥（重启即失效、值可被任何
     * 持有本库源码的人推知），直接抛异常拒绝启动——这两种情况下令牌签名密钥实质上不
     * 安全，继续运行等于允许任何人伪造令牌。开发/测试环境（激活 dev/development/
     * local/test/testing profile）保留原有放行 + 告警语义；未激活任何 profile 时按
     * Spring Boot 惯例（默认 profile）同样视为开发环境。
     *
     * @param properties     JWT 配置属性
     * @param appKeyProvider 全局应用密钥（core 模块提供，缺失时保持模块默认值）
     * @param environment    Spring 环境（用于判定开发/生产 profile）
     * @return JWT 配置
     * @throws IllegalStateException 非开发环境且无法获得安全签名密钥时
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtConfig jwtConfig(JwtProperties properties, ObjectProvider<AppKey> appKeyProvider,
                               Environment environment) {
        String secret = properties.getSecret();
        AppKey appKey = appKeyProvider.getIfAvailable();
        boolean dev = isDevEnvironment(environment);
        if (appKey != null) {
            String resolved = appKey.resolve(secret, JwtConfig.DEFAULT_SECRET);
            if (!resolved.equals(secret)) {
                log.info("[JWT] 未配置 jaravel.jwt.secret，签名密钥回退到全局应用密钥 jaravel.key");
            }
            // 显式配置了 jaravel.jwt.secret 时优先，不受 appKey 是否临时影响
            boolean secretExplicitlyConfigured = !JwtConfig.DEFAULT_SECRET.equals(secret);
            if (!dev && !secretExplicitlyConfigured
                    && appKey instanceof DefaultAppKey defaultAppKey && defaultAppKey.isEphemeral()) {
                throw new IllegalStateException(
                        "[JWT] 非开发环境下缺少安全的签名密钥：jaravel.jwt.secret 未配置，且全局应用密钥 "
                                + "jaravel.key 为进程级随机临时密钥（重启即失效）。"
                                + "生产环境请执行 `artisan key:generate` 生成密钥并写入 jaravel.key，"
                                + "或显式配置 jaravel.jwt.secret。");
            }
            secret = resolved;
        } else if (JwtConfig.DEFAULT_SECRET.equals(secret)) {
            // 两级配置都缺省时仍在使用出厂默认密钥：该值是公开的常量，
            // 任何持有本库的一方都能伪造令牌，生产环境必须显式配置
            if (!dev) {
                throw new IllegalStateException(
                        "[JWT] 非开发环境下缺少安全的签名密钥：jaravel.jwt.secret 未配置，"
                                + "且不存在全局应用密钥 jaravel.key，签名密钥仍为出厂默认值（公开常量，可伪造令牌）。"
                                + "生产环境请显式配置 jaravel.key（`artisan key:generate`）或 jaravel.jwt.secret。");
            }
            if (DEFAULT_SECRET_WARNED.compareAndSet(false, true)) {
                log.warn("[JWT] 未配置 jaravel.jwt.secret，且不存在全局应用密钥 jaravel.key，"
                        + "签名密钥仍为出厂默认值——生产环境必须显式配置其一");
            }
        }
        return new JwtConfig()
                .setSecret(secret)
                .setTtl(properties.getTtl())
                .setRefreshTtl(properties.getRefreshTtl())
                .setHeader(properties.getHeader())
                .setPrefix(properties.getPrefix())
                .setRefreshEnabled(properties.isRefreshEnabled())
                .setBlacklistEnabled(properties.isBlacklistEnabled())
                .setBlacklistStore(properties.getBlacklistStore())
                .setBlacklistPrefix(properties.getBlacklistPrefix())
                .setGracePeriodSeconds(properties.getGracePeriodSeconds())
                .setGraceHeader(properties.getGraceHeader());
    }

    /**
     * 创建 JwtService。
     * <p>
     * 当 {@code blacklistEnabled=true} 时，从 {@link CacheManager} 获取指定 store 注入黑名单。
     * 当 {@code blacklistEnabled=false} 时，blacklistStore 传 null，JwtService 表现为标准 JWT。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtService jwtService(JwtConfig jwtConfig, CacheManager cacheManager) {
        CacheStore blacklistStore = null;
        if (jwtConfig.isBlacklistEnabled()) {
            String storeName = jwtConfig.getBlacklistStore();
            if (storeName == null || storeName.isEmpty()) {
                blacklistStore = cacheManager.store();
            } else {
                try {
                    blacklistStore = cacheManager.store(storeName);
                } catch (IllegalStateException e) {
                    blacklistStore = cacheManager.store();
                }
            }
        }
        return new JwtService(jwtConfig, blacklistStore);
    }

    /**
     * JWT 守卫驱动（工厂模式）。
     * <p>
     * 实现 {@code com.weacsoft.jaravel.vendor.auth.contract.AuthGuardDriver}，支持 "jwt" 驱动。
     * 由 {@code vendor.springboot.auth.AuthAutoConfiguration} 自动收集并注册到 {@link AuthManager}。
     */
    @Bean
    @ConditionalOnMissingBean
    @Conditional(OnJwtGuardDriverCondition.class)
    public JwtGuardDriver jwtGuardDriver(JwtService jwtService, JwtConfig jwtConfig) {
        return new JwtGuardDriver(jwtService, jwtConfig);
    }

    /**
     * JWT token 响应过滤器：当请求中签发了新 token（自动续期或宽限期续期）时，
     * 自动将新 token 写入响应 header。
     */
    @Bean
    @ConditionalOnMissingBean
    public JwtTokenResponseFilter jwtTokenResponseFilter(JwtConfig jwtConfig, AuthManager authManager) {
        return new JwtTokenResponseFilter(jwtConfig, authManager);
    }

    /**
     * 判定当前是否「开发/测试环境」：激活的 profile 中含 {@link #DEV_PROFILES} 任一名称；
     * 未激活任何 profile 时按 Spring Boot 默认 profile 惯例同样视为开发环境。
     *
     * @param environment Spring 环境（可为 null，视为开发环境）
     * @return {@code true} 表示开发/测试环境
     */
    private static boolean isDevEnvironment(Environment environment) {
        if (environment == null) {
            return true;
        }
        String[] profiles = environment.getActiveProfiles();
        if (profiles.length == 0) {
            return true;
        }
        for (String profile : profiles) {
            if (DEV_PROFILES.contains(profile.toLowerCase())) {
                return true;
            }
        }
        return false;
    }
}
