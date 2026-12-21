package com.weacsoft.jaravel.vendor.session.redis;

import com.weacsoft.jaravel.vendor.http.controller.request.Request;
import com.weacsoft.jaravel.vendor.http.controller.request.RequestFactory;
import com.weacsoft.jaravel.vendor.http.middleware.TrustProxies;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RedisSessionStore 测试。
 * <p>
 * 仅测试构造逻辑，不测试实际 Redis 连接。
 * 实际的 get/put/remove/destroy 操作需要 AuthContext 上下文，在集成测试中验证。
 */
class RedisSessionStoreTest {

    /**
     * 构造 RedisSessionStore，RedisManager 传 null。
     * 仅测试不触发 Redis 命令的纯逻辑路径。
     */
    private RedisSessionStore createStore(String prefix, long lifetimeMinutes, String cookieName) {
        return new RedisSessionStore(null, "session", prefix, lifetimeMinutes, cookieName);
    }

    /** 构造最小 HttpServletRequest 代理，只提供 Request.setRequest/isSecure/remoteAddr 需要的几个方法 */
    private static Request request(boolean secure, String remoteAddr, String forwardedProto) {
        HttpServletRequest raw = (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getHeaderNames":
                        case "getHeaders":
                            return Collections.emptyEnumeration();
                        case "getCookies":
                        case "getSession":
                            return null;
                        case "isSecure":
                            return secure;
                        case "getRemoteAddr":
                            return remoteAddr;
                        case "toString":
                            return "mockHttpServletRequest";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return null;
                    }
                });
        Request req = new Request();
        req.setRequest(raw);
        if (forwardedProto != null) {
            req.addHeader("X-Forwarded-Proto", forwardedProto);
        }
        return req;
    }

    /** 仅在测试进程中发布受信任代理匹配器（独立子类，避免污染全局 TrustProxies.class 键） */
    private static void publishTrustedProxy(Request req) {
        new TrustProxies() {}.handle(req, r -> null);
    }

    private static Cookie issuedSessionCookie(RedisSessionStore store, Request req) {
        RequestFactory.setCurrentRequest(req);
        try {
            store.setCookie("0123456789abcdef0123456789abcdef");
            Cookie[] cookies = req.getNewCookies();
            assertEquals(1, cookies.length);
            return cookies[0];
        } finally {
            RequestFactory.clearCurrentRequest();
        }
    }

    @Test
    void testConstructionDoesNotThrow() {
        assertDoesNotThrow(() -> createStore("prefix", 60, "my_cookie"));
    }

    // ==================== Session ID 白名单（Cookie 值直接拼进 Redis 键）====================

    @Test
    void generatedStyleSessionIdIsAccepted() {
        // UUID(32 位十六进制) 是 generateSessionId() 的实际形状
        assertTrue(RedisSessionStore.isValidSessionId("0123456789abcdef0123456789abcdef"));
        assertTrue(RedisSessionStore.isValidSessionId("abc-DEF_1234567890123456"));
    }

    @Test
    void maliciousOrMalformedSessionIdIsRejected() {
        String[] rejected = {
                null, "", "   ", "short", "0123456789abcde",          // 长度不足
                "abc/../../etc/passwd1234",                            // 路径穿越字符
                "abc def ghijklmnopqrst",                              // 空白
                "0123456789abcdef\n0123456789abcdef",                  // 换行
                "会话标识会话标识会话标识会话标识会话标识",                  // 非 ASCII
                "0123456789abcdef0123456789abcdef"
                        + "0123456789abcdef0123456789abcdef"
                        + "0123456789abcdef0123456789abcdef"
                        + "0123456789abcdef0123456789abcdef"
                        + "0123456789abcdef0123456789abcdef"           // 超长（160 > 128）
        };
        for (String candidate : rejected) {
            assertFalse(RedisSessionStore.isValidSessionId(candidate),
                    "非法 Session ID 必须被拒绝: " + candidate);
        }
    }

    // ==================== Session Cookie Secure 属性（HTTPS / 受信任代理）====================

    @Test
    void directHttpsRequestSetsSecureCookie() {
        RedisSessionStore store = createStore("prefix", 30, "manage_session");
        Cookie cookie = issuedSessionCookie(store, request(true, "10.0.0.5", null));
        assertTrue(cookie.getSecure());
        assertTrue(cookie.isHttpOnly());
        assertEquals("Lax", cookie.getAttribute("SameSite"));
    }

    @Test
    void plainHttpRequestDoesNotSetSecureCookie() {
        RedisSessionStore store = createStore("prefix", 30, "manage_session");
        Cookie cookie = issuedSessionCookie(store, request(false, "10.0.0.5", null));
        assertFalse(cookie.getSecure());
    }

    @Test
    void trustedProxyForwardedHttpsSetsSecureCookie() {
        Request req = request(false, "127.0.0.1", "https, http");
        publishTrustedProxy(req);
        RedisSessionStore store = createStore("prefix", 30, "manage_session");
        assertTrue(issuedSessionCookie(store, req).getSecure());
    }

    @Test
    void untrustedForwardedHttpsIsIgnored() {
        // 伪造 X-Forwarded-Proto 不得让明文 HTTP 会话的 Cookie 变成 Secure（否则登录态丢失）
        Request req = request(false, "203.0.113.9", "https");
        assertFalse(TrustProxies.isTrustedRemote(req.remoteAddr()));
        RedisSessionStore store = createStore("prefix", 30, "manage_session");
        assertFalse(issuedSessionCookie(store, req).getSecure());
    }

    @Test
    void trustedProxyForwardedHttpDoesNotSetSecureCookie() {
        Request req = request(false, "127.0.0.1", "http");
        publishTrustedProxy(req);
        RedisSessionStore store = createStore("prefix", 30, "manage_session");
        assertFalse(issuedSessionCookie(store, req).getSecure());
    }
}
