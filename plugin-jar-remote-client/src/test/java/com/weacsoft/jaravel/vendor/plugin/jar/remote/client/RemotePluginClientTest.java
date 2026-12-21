package com.weacsoft.jaravel.vendor.plugin.jar.remote.client;

import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteRequest;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteResponse;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ProtocolCodec;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.RemoteProtocol;
import com.weacsoft.jaravel.vendor.json.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RemotePluginClient} 的 B-2 修复回归测试。
 * <p>
 * 修复前的缺陷：{@code executeRemotely} 对同一 host:port 的 Socket 无锁共享，
 * 并发调用时帧在连接上交错，服务端解析出乱帧、响应错配。
 * 修复后按 host:port 加 per-key 锁（对照 TcpTransport），同一连接上的
 * 「写帧 → 读帧」严格串行。
 * <p>
 * 测试方式：起一个严格按帧协议读写的假子服务器（echo methodName），
 * 多线程并发 {@code executeRemotely}，断言全部成功、echo 正确、服务端零解析错误。
 */
class RemotePluginClientTest {

    private RemotePluginClient client;
    private FakeFrameServer server;

    @AfterEach
    void tearDown() throws IOException {
        if (client != null) {
            client.stopAll();
        }
        if (server != null && server.serverSocket != null && !server.serverSocket.isClosed()) {
            server.serverSocket.close();
        }
    }

    @Test
    void handshakeBodyEscapesSpecialCharactersInAuthToken() {
        String token = "a\"b\\c\n";
        Map<String, Object> parsed = Json.parseToMap(RemotePluginClient.buildHandshakeBody(token));
        assertEquals(token, parsed.get("authToken"));
    }

    @Test
    void handshakeBodyWithoutTokenIsEmptyObject() {
        assertEquals("{}", RemotePluginClient.buildHandshakeBody(null));
    }

    @Test
    void concurrentExecuteRemotelyOnSameConnectionStaysFrameAligned() throws Exception {
        int threads = 4;
        int perThread = 25;

        server = new FakeFrameServer();
        Thread serverThread = new Thread(server::run, "fake-sub-server");
        serverThread.setDaemon(true);
        serverThread.start();

        client = new RemotePluginClient();
        String host = "127.0.0.1";
        int port = server.port();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        // 每个请求的 methodName 唯一且与线程绑定；响应错配时 echo 校验立刻失败
        Map<String, String> expectedEcho = new ConcurrentHashMap<>();
        List<Future<List<ExecuteResponse>>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                Callable<List<ExecuteResponse>> task = () -> {
                    startGate.await();
                    List<ExecuteResponse> results = new ArrayList<>();
                    for (int i = 0; i < perThread; i++) {
                        String method = "m" + tid + "_" + i;
                        // 先占位注册期望（requestId 在客户端内部生成，无法预知；
                        // 改用「结果集合」校验：所有 echo 必须恰为各线程的方法名集合）
                        results.add(client.executeRemotely(
                                host, port, "demo", "demoBean", method));
                    }
                    return results;
                };
                futures.add(pool.submit(task));
            }
            startGate.countDown();

            int total = threads * perThread;
            int success = 0;
            Set<String> echoed = Collections.newSetFromMap(new ConcurrentHashMap<>());
            for (Future<List<ExecuteResponse>> f : futures) {
                for (ExecuteResponse resp : f.get(30, TimeUnit.SECONDS)) {
                    if (resp != null && resp.isSuccess()) {
                        success++;
                        // echo 校验：result 是 Json.stringify(methodName)，解码后还原方法名
                        String decoded = Json.parse(resp.getResult(), String.class);
                        echoed.add(decoded);
                    }
                }
            }
            assertEquals(total, success, "全部并发请求必须成功");
            assertEquals(0, server.parseErrors.get(), "服务端不得出现帧解析错误（帧交错）");
            assertEquals(total, server.requestsHandled.get(), "服务端处理的请求数必须等于发出数");
            // 所有 echo 去重后必须正好是全部方法名（无错配、无丢失、无重复）
            Set<String> allMethods = new java.util.HashSet<>();
            for (int t = 0; t < threads; t++) {
                for (int i = 0; i < perThread; i++) {
                    allMethods.add("m" + t + "_" + i);
                }
            }
            assertEquals(allMethods, echoed, "响应 echo 必须与请求方法一一对应（无帧交错错配）");
        } finally {
            pool.shutdown();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void executeRemotelyReturnsErrorWhenServerRefusesConnection() throws IOException {
        client = new RemotePluginClient();
        // 未监听的端口：连接失败应返回 error 响应而不是抛异常
        ExecuteResponse resp = client.executeRemotely(
                "127.0.0.1", freePort(), "demo", "demoBean", "m");
        assertTrue(!resp.isSuccess());
        assertNull(resp.getResult());
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    /**
     * 假子服务器：严格按帧协议处理握手与执行请求，echo 回 methodName。
     * 记录解析错误数（帧交错时 readFrameWithType 会因魔数/长度错误抛异常）。
     */
    private class FakeFrameServer {
        final ServerSocket serverSocket;
        final AtomicInteger parseErrors = new AtomicInteger();
        final AtomicLong requestsHandled = new AtomicLong();

        FakeFrameServer() throws IOException {
            this.serverSocket = new ServerSocket(0); // 随机空闲端口
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        void run() {
            try {
                while (!serverSocket.isClosed()) {
                    Socket socket = serverSocket.accept();
                    Thread handler = new Thread(() -> handle(socket), "fake-sub-conn");
                    handler.setDaemon(true);
                    handler.start();
                }
            } catch (IOException e) {
                // server 关闭时正常退出
            }
        }

        private void handle(Socket socket) {
            try (Socket s = socket;
                 InputStream in = s.getInputStream();
                 OutputStream out = s.getOutputStream()) {
                // 握手
                Object[] hs = ProtocolCodec.readFrameWithType(in);
                if ((int) hs[0] != RemoteProtocol.MSG_HANDSHAKE) {
                    parseErrors.incrementAndGet();
                    return;
                }
                out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_HANDSHAKE_ACK, "{}"));
                out.flush();
                // 请求循环
                while (!s.isClosed()) {
                    Object[] frame = ProtocolCodec.readFrameWithType(in);
                    int type = (int) frame[0];
                    String body = (String) frame[1];
                    if (type != RemoteProtocol.MSG_EXECUTE_REQUEST) {
                        parseErrors.incrementAndGet();
                        continue;
                    }
                    ExecuteRequest req = Json.parse(body, ExecuteRequest.class);
                    requestsHandled.incrementAndGet();
                    // echo：把请求的 methodName 作为结果返回（JSON 字符串）
                    ExecuteResponse resp = ExecuteResponse.ok(
                            req.getRequestId(),
                            Json.stringify(req.getMethodName()),
                            "java.lang.String");
                    out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_EXECUTE_RESPONSE,
                            Json.stringify(resp)));
                    out.flush();
                }
            } catch (IOException e) {
                // 连接关闭（客户端断开或测试结束）
            } catch (Exception e) {
                parseErrors.incrementAndGet();
            }
        }
    }
}
