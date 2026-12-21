package com.weacsoft.jaravel.vendor.plugin.jar.remote.server;

import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteRequest;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteResponse;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.spi.BeanResolver;
import com.weacsoft.jaravel.vendor.json.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RemotePluginServer} 的 B-3 / B-4 修复回归测试。
 * <p>
 * B-3：start() 与 stop() 通过 lifecycleLock 互斥，绑定在调用线程内同步完成；
 * 端口绑定失败时抛 IOException 且不谎报已启动（isRunning()==false）。
 * 修复前的缺陷：stop 先于 bind 时 serverSocket==null 跳过关闭，acceptLoop
 * 绑定后直接退出且不关 socket，端口永久占用；绑定失败只 log，bean 照常创建。
 * <p>
 * B-4：relayToChildren 不再 synchronized，并发中继请求不串行排队。
 * 本类用反射调用 private relayToChildren，验证去锁后仍能正确轮询转发
 * （无子节点时返回「无可用子节点」错误，不阻塞）。
 */
class RemotePluginServerTest {

    private RemotePluginServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void childHandshakeBodyEscapesSpecialCharactersInAuthToken() {
        String token = "a\"b\\c\n";
        Map<String, Object> parsed = Json.parseToMap(RemotePluginServer.buildHandshakeBody(token));
        assertEquals(token, parsed.get("authToken"));
    }

    @Test
    void childHandshakeBodyWithoutTokenIsEmptyObject() {
        assertEquals("{}", RemotePluginServer.buildHandshakeBody(null));
        assertEquals("{}", RemotePluginServer.buildHandshakeBody(""));
    }

    // ==================== B-3：start/stop 生命周期与绑定失败 ====================

    @Test
    void startBindsSynchronouslyAndReportsRunning() throws IOException {
        int port = freePort();
        server = newServer(port);

        server.start();

        assertTrue(server.isRunning(), "start() 后必须报告运行中");
        assertEquals(port, server.getPort());
        // 端口确实被监听（能被 connect）
        try (Socket s = new Socket("127.0.0.1", port)) {
            assertTrue(s.isConnected(), "绑定后端口必须可连接");
        }
    }

    @Test
    void stopReleasesPortSoItCanBeRebound() throws IOException {
        int port = freePort();
        server = newServer(port);

        server.start();
        assertTrue(server.isRunning());
        server.stop();
        assertFalse(server.isRunning(), "stop() 后必须报告已停止");

        // 端口已释放：能重新绑定（修复前 stop 先于 bind 的竞态会泄漏端口）
        RemotePluginServer second = newServer(port);
        try {
            second.start();
            assertTrue(second.isRunning(), "stop 后端口必须可重新绑定");
        } finally {
            second.stop();
        }
    }

    @Test
    void startThrowsWhenPortAlreadyBound() throws IOException {
        int port = freePort();
        // 先占住端口
        try (ServerSocket blocker = new ServerSocket(port)) {
            server = newServer(port);
            // 修复后：绑定失败必须抛出 IOException，不谎报已启动
            IOException ex = assertThrows(IOException.class, server::start);
            assertFalse(server.isRunning(), "绑定失败后不得报告运行中");
        }
    }

    @Test
    void startIsIdempotentWhenAlreadyRunning() throws IOException {
        int port = freePort();
        server = newServer(port);
        server.start();
        // 重复 start 不应重复绑定/抛异常（幂等）
        server.start();
        assertTrue(server.isRunning());
    }

    // ==================== B-4：relayToChildren 去锁后不阻塞 ====================

    @Test
    void relayToChildrenWithoutChildrenReturnsErrorWithoutBlocking() throws Exception {
        int port = freePort();
        server = newServer(port);
        server.start();

        // 无任何子节点：relayToChildren 应快速返回「无可用子节点」类错误，
        // 而不是 synchronized + 30s 阻塞导致串行排队
        ExecuteRequest req = new ExecuteRequest(
                "req-1", "demo", "demoBean", "m", null, null);
        long t0 = System.nanoTime();
        ExecuteResponse resp = invokeRelayToChildren(req);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertFalse(resp.isSuccess(), "无子节点时中继应返回错误");
        assertTrue(elapsedMs < 1000, "无子节点的中继必须立即返回（不阻塞），实际 " + elapsedMs + "ms");
    }

    @Test
    void relayToChildrenIsNotSynchronized() throws Exception {
        // B-4 核心：relayToChildren 方法不得带 synchronized（否则并发中继串行排队）
        Method m = RemotePluginServer.class.getDeclaredMethod("relayToChildren", ExecuteRequest.class);
        assertFalse(java.lang.reflect.Modifier.isSynchronized(m.getModifiers()),
                "relayToChildren 不得为 synchronized 方法（B-4：去锁避免串行排队）");
    }

    // ==================== 辅助 ====================

    private RemotePluginServer newServer(int port) {
        // BeanResolver：返回固定对象，供本地执行（本类测试不触发真实 bean 解析）
        BeanResolver resolver = (pluginId, beanName) -> "stub-bean";
        return new RemotePluginServer(port, null, resolver);
    }

    private ExecuteResponse invokeRelayToChildren(ExecuteRequest request) throws Exception {
        Method m = RemotePluginServer.class.getDeclaredMethod("relayToChildren", ExecuteRequest.class);
        m.setAccessible(true);
        return (ExecuteResponse) m.invoke(server, request);
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }
}
