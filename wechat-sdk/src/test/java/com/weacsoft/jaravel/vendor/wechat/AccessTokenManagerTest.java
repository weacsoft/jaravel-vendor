package com.weacsoft.jaravel.vendor.wechat;

import com.weacsoft.jaravel.vendor.cache.driver.ArrayCacheDriver;
import com.weacsoft.jaravel.vendor.cache.CacheManager;
import com.weacsoft.jaravel.vendor.cache.CacheStore;
import com.weacsoft.jaravel.vendor.cache.store.DefaultCacheStore;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * AccessTokenManager 缓存与 HTTP 请求逻辑测试。
 * 使用 Mockito mock OkHttpClient 模拟微信 API 响应，不测试实际网络连接。
 * 使用 Mockito spy 包装 DefaultCacheStore 以验证 TTL 计算逻辑。
 */
class AccessTokenManagerTest {

    private OkHttpClient mockHttpClient;
    private CacheManager cacheManager;
    private CacheStore spyStore;
    private AccessTokenManager manager;

    @BeforeEach
    void setUp() {
        mockHttpClient = mock(OkHttpClient.class);
        cacheManager = new CacheManager();
        spyStore = spy(new DefaultCacheStore(new ArrayCacheDriver(), ""));
        cacheManager.addStore("array", spyStore);
        manager = new AccessTokenManager(mockHttpClient, cacheManager, "array");
    }

    @Test
    void testGetTokenFromCacheNoHttpCall() {
        // 预填充缓存
        spyStore.put("wechat:access_token:wx123", "cached_token", 3600);
        String token = manager.getToken("wx123", "secret");
        assertEquals("cached_token", token, "缓存命中时应直接返回缓存 token");
        verify(mockHttpClient, never()).newCall(any(Request.class));
    }

    @Test
    void testRefreshTokenFetchesFromWechatApi() {
        mockWechatResponse(200, "{\"access_token\":\"new_token_123\",\"expires_in\":7200}");
        String token = manager.getToken("wx123", "secret");
        assertEquals("new_token_123", token, "缓存未命中时应从微信 API 获取 token");
        // 验证 token 已被缓存
        assertEquals("new_token_123", spyStore.get("wechat:access_token:wx123", String.class),
                "获取的 token 应被缓存");
    }

    @Test
    void testTtlCalculationExpiresIn7200() {
        mockWechatResponse(200, "{\"access_token\":\"token\",\"expires_in\":7200}");
        manager.getToken("wx123", "secret");
        // TTL = 7200 - 300 = 6900
        verify(spyStore).put(eq("wechat:access_token:wx123"), eq("token"), eq(6900L));
    }

    @Test
    void testTtlMinGuardWhenExpiresInTooSmall() {
        mockWechatResponse(200, "{\"access_token\":\"token\",\"expires_in\":100}");
        manager.getToken("wx123", "secret");
        // TTL = max(100 - 300, 60) = 60
        verify(spyStore).put(eq("wechat:access_token:wx123"), eq("token"), eq(60L));
    }

    @Test
    void testInvalidateTokenClearsCache() {
        spyStore.put("wechat:access_token:wx123", "cached_token", 3600);
        manager.invalidateToken("wx123");
        assertNull(spyStore.get("wechat:access_token:wx123", String.class),
                "invalidateToken 后缓存应被清除");
    }

    @Test
    void testInvalidateAllTokensRemovesOnlyWechatKeys() {
        // wechat token 键 ×2 + 同 store 的会话/验证码/业务键
        spyStore.put("wechat:access_token:wx123", "t1", 3600);
        spyStore.put("wechat:access_token:wx456", "t2", 3600);
        spyStore.put("session:abc", "session_value", 3600);
        spyStore.put("captcha:123", "captcha_value", 3600);
        spyStore.put("business:metric", 42, 3600);

        manager.invalidateAllTokens();

        // wechat token 键全部清除
        assertNull(spyStore.get("wechat:access_token:wx123", String.class),
                "invalidateAllTokens 应清除 wx123 的 token");
        assertNull(spyStore.get("wechat:access_token:wx456", String.class),
                "invalidateAllTokens 应清除 wx456 的 token");
        // 其他模块的键必须保留（修复前 flush() 会整库清空）
        assertEquals("session_value", spyStore.get("session:abc"),
                "会话键不得被 invalidateAllTokens 误删");
        assertEquals("captcha_value", spyStore.get("captcha:123"),
                "验证码键不得被 invalidateAllTokens 误删");
        assertEquals(42, spyStore.get("business:metric"),
                "业务键不得被 invalidateAllTokens 误删");
        // 不得再走整库 flush
        verify(spyStore, never()).flush();
    }

    @Test
    void testInvalidateAllTokensOnEmptyStoreIsNoop() {
        assertDoesNotThrow(() -> manager.invalidateAllTokens(),
                "空 store 上 invalidateAllTokens 不得抛异常");
        verify(spyStore, never()).flush();
    }

    @Test
    void testRefreshTokenSerializesWithGetToken() throws Exception {
        // 强制刷新必须与 getToken 的缓存未命中刷新共用同一把 per-appId 锁：
        // 第一个 HTTP 调用阻塞期间，第二个调用必须等待，不得并发打微信接口
        // （否则后写入的 token 覆盖先写入的、先发出的请求拿到的 token 已被作废）。
        java.util.concurrent.CountDownLatch firstCallEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseFirstCall = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger concurrentHttpCalls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxConcurrentHttpCalls = new java.util.concurrent.atomic.AtomicInteger();

        okhttp3.Call blockingCall = mock(okhttp3.Call.class);
        when(blockingCall.execute()).thenAnswer(invocation -> {
            int now = concurrentHttpCalls.incrementAndGet();
            maxConcurrentHttpCalls.accumulateAndGet(now, Math::max);
            if (now == 1) {
                // 第一个调用（refreshToken）：占住锁，直到测试放行
                firstCallEntered.countDown();
                assertTrue(releaseFirstCall.await(5, java.util.concurrent.TimeUnit.SECONDS),
                        "测试应在 5 秒内放行第一个调用");
            }
            concurrentHttpCalls.decrementAndGet();
            return wechatResponse(200, "{\"access_token\":\"tok\",\"expires_in\":7200}");
        });
        when(mockHttpClient.newCall(any(Request.class))).thenReturn(blockingCall);

        java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<String> refreshFuture =
                    executor.submit(() -> manager.refreshToken("wx123", "secret"));
            // 等第一个调用真正进入 HTTP（此刻 refreshToken 持有 per-appId 锁）
            assertTrue(firstCallEntered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "refreshToken 应发起第一个 HTTP 调用");

            // 第二个调用（getToken，缓存未命中）：必须阻塞等待，直到第一个调用完成
            java.util.concurrent.Future<String> getFuture =
                    executor.submit(() -> manager.getToken("wx123", "secret"));
            // 给第二个调用并发执行的机会：若它没被锁挡住，此刻就会进入 HTTP
            java.util.concurrent.TimeUnit.MILLISECONDS.sleep(200);
            assertEquals(1, maxConcurrentHttpCalls.get(),
                    "getToken 必须等待 refreshToken 释放锁，不得并发请求微信接口");

            // 放行第一个调用，两个调用都应正常完成
            releaseFirstCall.countDown();
            assertEquals("tok", refreshFuture.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("tok", getFuture.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, maxConcurrentHttpCalls.get(),
                    "整个过程中任意时刻最多 1 个 HTTP 调用在飞行");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testRefreshTokenSerializesConcurrentRefreshes() throws Exception {
        // 两个 refreshToken 并发：同一 appId 必须串行化（共用同一把锁）
        java.util.concurrent.CountDownLatch firstCallEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseFirstCall = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger concurrentHttpCalls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxConcurrentHttpCalls = new java.util.concurrent.atomic.AtomicInteger();

        okhttp3.Call blockingCall = mock(okhttp3.Call.class);
        when(blockingCall.execute()).thenAnswer(invocation -> {
            int now = concurrentHttpCalls.incrementAndGet();
            maxConcurrentHttpCalls.accumulateAndGet(now, Math::max);
            if (now == 1) {
                firstCallEntered.countDown();
                assertTrue(releaseFirstCall.await(5, java.util.concurrent.TimeUnit.SECONDS),
                        "测试应在 5 秒内放行第一个调用");
            }
            concurrentHttpCalls.decrementAndGet();
            return wechatResponse(200, "{\"access_token\":\"tok\",\"expires_in\":7200}");
        });
        when(mockHttpClient.newCall(any(Request.class))).thenReturn(blockingCall);

        java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<String> first =
                    executor.submit(() -> manager.refreshToken("wx123", "secret"));
            assertTrue(firstCallEntered.await(5, java.util.concurrent.TimeUnit.SECONDS));

            java.util.concurrent.Future<String> second =
                    executor.submit(() -> manager.refreshToken("wx123", "secret"));
            java.util.concurrent.TimeUnit.MILLISECONDS.sleep(200);
            assertEquals(1, maxConcurrentHttpCalls.get(),
                    "并发 refreshToken 必须被 per-appId 锁串行化");

            releaseFirstCall.countDown();
            assertEquals("tok", first.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("tok", second.get(5, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testApiErrorThrowsException() {
        mockWechatResponse(500, "{}");
        assertThrows(RuntimeException.class, () -> manager.getToken("wx123", "secret"),
                "微信 API 返回错误码时应抛出 RuntimeException");
    }

    @Test
    void testEmptyAccessTokenThrowsException() {
        mockWechatResponse(200, "{\"access_token\":\"\",\"expires_in\":7200}");
        assertThrows(RuntimeException.class, () -> manager.getToken("wx123", "secret"),
                "access_token 为空时应抛出 RuntimeException");
    }

    @Test
    void testNullCacheManagerFallsBackToMemoryStore() {
        manager = new AccessTokenManager(mockHttpClient, null, "");
        mockWechatResponse(200, "{\"access_token\":\"fallback_token\",\"expires_in\":7200}");
        String token = manager.getToken("wx123", "secret");
        assertEquals("fallback_token", token, "CacheManager 为 null 时应回退到内存存储");
    }

    @Test
    void testEmptyStoreUsesDefaultStore() {
        // preferredStore 为空时，应使用 cache 模块的默认 store（此处为 "array"）
        manager = new AccessTokenManager(mockHttpClient, cacheManager, "");
        mockWechatResponse(200, "{\"access_token\":\"default_token\",\"expires_in\":7200}");
        String token = manager.getToken("wx123", "secret");
        assertEquals("default_token", token, "preferredStore 为空时应使用默认 store");
        assertEquals("default_token", spyStore.get("wechat:access_token:wx123", String.class));
    }

    @Test
    void testPreferredStoreNotRegisteredFallsBackToDefault() {
        // preferredStore 为 "redis" 但未注册，应回退到默认 store（此处为 "array"）
        manager = new AccessTokenManager(mockHttpClient, cacheManager, "redis");
        mockWechatResponse(200, "{\"access_token\":\"fb_token\",\"expires_in\":7200}");
        String token = manager.getToken("wx123", "secret");
        assertEquals("fb_token", token, "preferredStore 未注册时应回退到默认 store");
        // 验证 token 被缓存在默认 store（array）中
        assertEquals("fb_token", spyStore.get("wechat:access_token:wx123", String.class));
    }

    /**
     * 模拟微信 API HTTP 响应。
     */
    private void mockWechatResponse(int code, String jsonBody) {
        try {
            Call mockCall = mock(Call.class);
            Response response = wechatResponse(code, jsonBody);
            when(mockHttpClient.newCall(any(Request.class))).thenReturn(mockCall);
            when(mockCall.execute()).thenReturn(response);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** 构造一个微信 API 风格的成功响应（access_token + expires_in） */
    private static Response wechatResponse(int code, String jsonBody) {
        return new Response.Builder()
                .request(new Request.Builder().url("https://api.weixin.qq.com/test").build())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("OK")
                .body(ResponseBody.create(jsonBody, MediaType.parse("application/json")))
                .build();
    }
}
