package com.weacsoft.jaravel.vendor.plugin.jar.remote.server;

import com.weacsoft.jaravel.vendor.plugin.jar.remote.spi.BeanResolver;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteRequest;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ExecuteResponse;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.ProtocolCodec;
import com.weacsoft.jaravel.vendor.plugin.jar.remote.protocol.RemoteProtocol;
import com.weacsoft.jaravel.vendor.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 远程插件执行服务端。
 * <p>
 * 监听 TCP 端口，接收来自客户端的方法执行请求，在本地通过 {@link BeanResolver#getBean}
 * 获取 Bean 并反射调用目标方法，返回执行结果。
 * <p>
 * <h3>树形中继转发</h3>
 * 当 {@code relayEnabled=true} 时，服务端不仅能在本地执行，还能将请求转发给子节点：
 * <ol>
 *   <li>优先本地执行（插件已加载）</li>
 *   <li>本地无此插件时，轮询转发给已注册的子节点</li>
 *   <li>子节点执行失败时，返回错误</li>
 * </ol>
 * 通过 {@link #registerChildNode} 注册子节点，通过 {@link #setRelayEnabled} 控制中继开关。
 * 防环机制：转发时携带 visitedNodes 和 maxHops，子节点收到后检查是否已访问。
 * <p>
 * <h3>线程模型</h3>
 * 使用独立线程池处理每个客户端连接，支持并发请求。
 * <p>
 * <h3>安全设计</h3>
 * <ul>
 *   <li>不暴露 HTTP 接口，仅通过 TCP 通信</li>
 *   <li>支持 authToken 握手认证（可选）</li>
 *   <li>请求体大小限制 50MB</li>
 * </ul>
 * <p>
 * <h3>方法级隔离</h3>
 * 每次方法调用都是独立的：获取 Bean → 反射调用 → 返回结果。
 * 不保留调用间状态，隔离度由插件 ClassLoader 保证。
 */
public class RemotePluginServer {

    private static final Logger log = LoggerFactory.getLogger(RemotePluginServer.class);

    /** 连接处理线程池核心线程数 */
    private static final int CONNECTION_POOL_CORE_SIZE = 4;

    /** 连接处理线程池最大线程数 */
    private static final int CONNECTION_POOL_MAX_SIZE = 64;

    /**
     * 客户端连接读超时（秒）：避免半开连接长期占用工作线程。
     * <p>
     * 取值需大于客户端两次请求之间的正常空闲间隔；客户端在同一连接上连续调用，
     * 超时后按「连接断开」处理并重连。
     */
    private static final int SOCKET_READ_TIMEOUT_SECONDS = 300;

    private final int port;
    private final String authToken;
    private final BeanResolver beanResolver;

    /** 远程调用的方法访问控制（默认为不限制，仅拒绝线程控制类方法） */
    private volatile RpcMethodGuard methodGuard = RpcMethodGuard.unrestricted();

    /** 服务端监听 socket；volatile 保证 start/stop 跨线程可见（B-3 修复） */
    private volatile ServerSocket serverSocket;
    private final AtomicBoolean running = new AtomicBoolean(false);
    /** start/stop/bind 互斥锁：消除「stop 先于 bind 完成 → acceptLoop 绑定后无人关闭 socket → 端口永久占用」竞态 */
    private final Object lifecycleLock = new Object();
    /** 当前 acceptLoop 线程所绑定的 socket 引用：acceptLoop 退出时只关闭自己绑定的那一个 */
    private volatile ServerSocket boundSocket;
    private volatile ExecutorService executor;
    private final ConcurrentHashMap<String, Socket> activeConnections = new ConcurrentHashMap<>();

    // ==================== 树形中继字段 ====================

    /** 本节点 ID（树形拓扑中唯一标识） */
    private String nodeId = "server-" + UUID.randomUUID().toString().substring(0, 8);

    /** 是否启用中继转发（默认 false，保持向后兼容） */
    private volatile boolean relayEnabled = false;

    /** 最大跳数限制 */
    private volatile int maxHops = 5;

    /** 子节点注册表（id → ChildNodeInfo） */
    private final Map<String, ChildNodeInfo> childNodes = new ConcurrentHashMap<>();

    /** 轮询计数器（子节点负载均衡） */
    private volatile int roundRobinIndex = 0;

    /**
     * 子节点信息（轻量级，不依赖 client 模块的 SubServerInfo）。
     */
    public static class ChildNodeInfo {
        public final String id;
        public final String host;
        public final int port;
        public final String authToken;
        public volatile boolean online = true;

        public ChildNodeInfo(String id, String host, int port, String authToken) {
            this.id = id;
            this.host = host;
            this.port = port;
            this.authToken = authToken;
        }
    }

    /**
     * 构造远程插件执行服务端。
     *
     * @param port      监听端口
     * @param authToken 认证令牌（null 表示不认证）
     * @param beanResolver Bean 解析器（从插件或 Spring 容器获取 Bean）
     */
    public RemotePluginServer(int port, String authToken, BeanResolver beanResolver) {
        this.port = port;
        this.authToken = authToken;
        this.beanResolver = beanResolver;
    }

    /**
     * 构造远程插件执行服务端（树形模式）。
     *
     * @param port         监听端口
     * @param authToken    认证令牌
     * @param beanResolver Bean 解析器
     * @param nodeId       本节点 ID
     * @param relayEnabled 是否启用中继转发
     */
    public RemotePluginServer(int port, String authToken, BeanResolver beanResolver,
                               String nodeId, boolean relayEnabled) {
        this.port = port;
        this.authToken = authToken;
        this.beanResolver = beanResolver;
        this.nodeId = nodeId != null ? nodeId : this.nodeId;
        this.relayEnabled = relayEnabled;
    }

    // ==================== 树形中继 API ====================

    /**
     * 注册子节点（中继转发目标）。
     *
     * @param id        子节点 ID
     * @param host      子节点主机地址
     * @param port      子节点端口
     * @param authToken 子节点认证令牌（可选）
     */
    public void registerChildNode(String id, String host, int port, String authToken) {
        childNodes.put(id, new ChildNodeInfo(id, host, port, authToken));
        log.info("[relay] 注册子节点: id={}, host={}, port={}", id, host, port);
    }

    /**
     * 注册子节点（无认证）。
     */
    public void registerChildNode(String id, String host, int port) {
        registerChildNode(id, host, port, null);
    }

    /**
     * 注销子节点。
     */
    public boolean unregisterChildNode(String id) {
        ChildNodeInfo removed = childNodes.remove(id);
        if (removed != null) {
            log.info("[relay] 注销子节点: id={}", id);
            return true;
        }
        return false;
    }

    /**
     * 获取所有已注册的子节点。
     */
    public List<ChildNodeInfo> getChildNodes() {
        return new ArrayList<>(childNodes.values());
    }

    /**
     * 获取所有在线的子节点。
     */
    public List<ChildNodeInfo> getOnlineChildNodes() {
        List<ChildNodeInfo> online = new ArrayList<>();
        for (ChildNodeInfo child : childNodes.values()) {
            if (child.online) {
                online.add(child);
            }
        }
        return online;
    }

    /**
     * 设置是否启用中继转发。
     */
    public void setRelayEnabled(boolean relayEnabled) {
        this.relayEnabled = relayEnabled;
        log.info("[relay] 中继转发: {}", relayEnabled ? "已启用" : "已禁用");
    }

    /**
     * 返回是否启用中继转发。
     */
    public boolean isRelayEnabled() {
        return relayEnabled;
    }

    /**
     * 设置最大跳数。
     */
    public void setMaxHops(int maxHops) {
        this.maxHops = maxHops;
    }

    /**
     * 设置远程调用的访问控制。
     *
     * @param allowedBeanNames 允许调用的 Bean 名（为空表示不限制）
     * @param allowedMethods  允许调用的方法名（为空表示不限制）
     */
    public void setAllowedMethods(List<String> allowedBeanNames, List<String> allowedMethods) {
        this.methodGuard = RpcMethodGuard.of(allowedBeanNames, allowedMethods);
    }

    /**
     * 设置远程调用的访问控制。
     *
     * @param guard 访问控制实例
     */
    public void setMethodGuard(RpcMethodGuard guard) {
        this.methodGuard = guard == null ? RpcMethodGuard.unrestricted() : guard;
    }

    /**
     * 返回本节点 ID。
     */
    public String getNodeId() {
        return nodeId;
    }

    /**
     * 设置本节点 ID。
     */
    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    // ==================== 生命周期管理 ====================

    /**
     * 启动 TCP 服务端。
     * <p>
     * 同步绑定监听端口：绑定失败时抛出 {@link IOException}，不谎报已启动
     * （B-3 修复）。绑定与 {@link #stop()} 通过 {@code lifecycleLock} 互斥，
     * 消除「stop 先于 bind → acceptLoop 绑定后无人关闭 → 端口泄漏」竞态。
     *
     * @throws IOException 端口绑定失败时抛出（调用方不得继续假定服务已启动）
     */
    public void start() throws IOException {
        synchronized (lifecycleLock) {
            if (running.get()) {
                log.warn("远程服务端已在运行");
                return;
            }
            // 连接处理线程池设有上限：避免大量连接耗尽操作系统线程
            executor = new ThreadPoolExecutor(
                    CONNECTION_POOL_CORE_SIZE,
                    CONNECTION_POOL_MAX_SIZE,
                    60L, TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    r -> {
                        Thread t = new Thread(r, "remote-plugin-server-worker");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
            // 绑定在调用线程内同步完成：绑定失败直接抛出，状态不置为运行中
            ServerSocket socket = new ServerSocket(port);
            serverSocket = socket;
            boundSocket = socket;
            running.set(true);
            // 接收循环独占一个线程，不占用连接池配额
            Thread acceptor = new Thread(this::acceptLoop, "remote-plugin-server-acceptor");
            acceptor.setDaemon(true);
            acceptor.start();
            log.info("远程插件服务端已启动: port={}, auth={}, nodeId={}, relay={}",
                    port, authToken != null, nodeId, relayEnabled);
        }
    }

    /**
     * 停止 TCP 服务端。
     * <p>
     * 与 {@link #start()} 通过 {@code lifecycleLock} 互斥：
     * 若 start 正在绑定，stop 会等待绑定完成后再关闭 socket，不会泄漏监听端口。
     */
    public void stop() {
        synchronized (lifecycleLock) {
            if (!running.compareAndSet(true, false)) {
                return;
            }
            try {
                if (serverSocket != null && !serverSocket.isClosed()) {
                    serverSocket.close();
                }
            } catch (IOException e) {
                log.warn("关闭 ServerSocket 失败", e);
            }
            serverSocket = null;
            // boundSocket 保留：acceptLoop 退出时据此关闭自己绑定的 socket（若 stop 已关则幂等）
            for (Socket socket : activeConnections.values()) {
                try { socket.close(); } catch (IOException ignored) { }
            }
            activeConnections.clear();
            // executor 不置 null：stop 后再 start 会在 start() 内重建，避免 acceptLoop 竞态 NPE
            ExecutorService es = executor;
            if (es != null) {
                es.shutdownNow();
            }
            log.info("远程插件服务端已停止");
        }
    }

    /**
     * 返回是否正在运行。
     */
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 返回监听端口。
     */
    public int getPort() {
        return port;
    }

    /**
     * 返回当前活跃连接数。
     */
    public int getActiveConnectionCount() {
        return activeConnections.size();
    }

    // ==================== 内部处理逻辑 ====================

    private void acceptLoop() {
        try {
            while (running.get()) {
                ServerSocket ss = serverSocket;
                if (ss == null || ss.isClosed()) {
                    break;
                }
                Socket socket = ss.accept();
                if (!running.get()) {
                    // stop 与 accept 竞态：关闭后无人接管的连接直接丢弃，不进入线程池
                    closeQuietly(socket);
                    break;
                }
                String connId = UUID.randomUUID().toString();
                activeConnections.put(connId, socket);
                try {
                    executor.execute(() -> handleConnection(socket, connId));
                } catch (RejectedExecutionException e) {
                    // 连接数超过上限：拒绝新连接，避免无限创建线程
                    activeConnections.remove(connId);
                    closeQuietly(socket);
                    log.warn("连接数超过上限，拒绝新连接: {}", connId);
                }
            }
        } catch (IOException e) {
            if (running.get()) {
                log.error("远程插件服务端异常", e);
            }
        } finally {
            // 兜底：无论以何种方式退出循环，只关闭「本次启动所绑定的」socket，
            // 不关闭已被 stop() 替换的新 socket（stop→start 循环下不误杀）
            ServerSocket mySocket = boundSocket;
            if (mySocket != null && !mySocket.isClosed()) {
                try { mySocket.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }

    private void handleConnection(Socket socket, String connId) {
        log.debug("客户端连接: {} from {}", connId, socket.getRemoteSocketAddress());
        try (Socket s = socket;
             InputStream in = s.getInputStream();
             OutputStream out = s.getOutputStream()) {
            // 读超时：半开连接不应长期占用工作线程
            s.setSoTimeout(SOCKET_READ_TIMEOUT_SECONDS * 1000);
            // 握手
            if (!handshake(in, out)) {
                log.warn("握手失败: {}", connId);
                return;
            }
            // 消息循环
            while (running.get() && !s.isClosed()) {
                Object[] frame = ProtocolCodec.readFrameWithType(in);
                int msgType = (int) frame[0];
                String body = (String) frame[1];
                switch (msgType) {
                    case RemoteProtocol.MSG_HEARTBEAT -> {
                        out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_HEARTBEAT, "{}"));
                        out.flush();
                    }
                    case RemoteProtocol.MSG_EXECUTE_REQUEST -> {
                        String response = handleExecuteRequest(body);
                        out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_EXECUTE_RESPONSE, response));
                        out.flush();
                    }
                    case RemoteProtocol.MSG_RELAY_REQUEST -> {
                        String response = handleRelayRequest(body);
                        out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_RELAY_RESPONSE, response));
                        out.flush();
                    }
                    default -> {
                        log.warn("未知消息类型: {} from {}", msgType, connId);
                    }
                }
            }
        } catch (IOException e) {
            if (running.get()) {
                log.debug("连接断开: {} - {}", connId, e.getMessage());
            }
        } finally {
            activeConnections.remove(connId);
            log.debug("客户端断开: {}", connId);
        }
    }

    private boolean handshake(InputStream in, OutputStream out) throws IOException {
        Object[] frame = ProtocolCodec.readFrameWithType(in);
        int msgType = (int) frame[0];
        if (msgType != RemoteProtocol.MSG_HANDSHAKE) {
            return false;
        }
        String body = (String) frame[1];
        if (authToken != null && !authToken.isEmpty()) {
            try {
                Map<String, Object> node = Json.parseToMap(body);
                String token = node.containsKey("authToken") ? String.valueOf(node.get("authToken")) : null;
                if (!tokenMatches(authToken, token)) {
                    out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_ERROR,
                            "{\"error\":\"认证失败\"}"));
                    out.flush();
                    return false;
                }
            } catch (Exception e) {
                return false;
            }
        }
        out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_HANDSHAKE_ACK,
                "{\"success\":true}"));
        out.flush();
        return true;
    }

    /**
     * 处理普通执行请求（不携带路由元数据，向后兼容）。
     */
    private String handleExecuteRequest(String body) {
        try {
            ExecuteRequest request = Json.parse(body, ExecuteRequest.class);
            ExecuteResponse response = executeWithRelay(request);
            return Json.stringify(response);
        } catch (Exception e) {
            log.error("处理执行请求失败", e);
            try {
                ExecuteResponse errorResp = ExecuteResponse.error(null, "服务端内部错误: " + e.getMessage());
                return Json.stringify(errorResp);
            } catch (Exception e2) {
                return "{\"success\":false,\"error\":\"序列化错误\"}";
            }
        }
    }

    /**
     * 处理中继执行请求（携带路由元数据，树形转发）。
     */
    private String handleRelayRequest(String body) {
        try {
            ExecuteRequest request = Json.parse(body, ExecuteRequest.class);
            ExecuteResponse response = executeWithRelay(request);
            return Json.stringify(response);
        } catch (Exception e) {
            log.error("处理中继请求失败", e);
            try {
                ExecuteResponse errorResp = ExecuteResponse.error(null, "中继内部错误: " + e.getMessage());
                return Json.stringify(errorResp);
            } catch (Exception e2) {
                return "{\"success\":false,\"error\":\"序列化错误\"}";
            }
        }
    }

    /**
     * 执行请求（带中继转发）。
     * <p>
     * 执行策略：
     * <ol>
     *   <li>尝试本地执行（插件已加载）</li>
     *   <li>本地无此插件且 relayEnabled=true 时，转发给子节点</li>
     *   <li>防环检查：检查 visitedNodes 是否包含本节点</li>
     * </ol>
     *
     * @param request 执行请求（可能携带路由元数据）
     * @return 执行响应
     */
    private ExecuteResponse executeWithRelay(ExecuteRequest request) {
        // 防环检查：如果本节点已在已访问列表中，拒绝执行
        if (request.getVisitedNodes() != null && request.getVisitedNodes().contains(nodeId)) {
            log.warn("[relay] 检测到环路，拒绝请求: requestId={}, nodeId={}", request.getRequestId(), nodeId);
            return ExecuteResponse.error(request.getRequestId(), "检测到环路: 节点 " + nodeId + " 已被访问");
        }

        // 跳数检查
        if (request.getCurrentHop() > request.getMaxHops()) {
            log.warn("[relay] 超过最大跳数: hop={}, maxHops={}", request.getCurrentHop(), request.getMaxHops());
            return ExecuteResponse.error(request.getRequestId(), "超过最大跳数: " + request.getCurrentHop());
        }

        // 1. 尝试本地执行
        ExecuteResponse localResult = tryLocalExecute(request);
        if (localResult != null) {
            return localResult;
        }

        // 2. 本地无此插件，尝试中继转发
        if (relayEnabled && !childNodes.isEmpty()) {
            return relayToChildren(request);
        }

        // 3. 无中继能力，返回错误
        return ExecuteResponse.error(request.getRequestId(),
                "Bean 未找到且无中继能力: pluginId=" + request.getPluginId() +
                ", beanName=" + request.getBeanName());
    }

    /**
     * 尝试本地执行。返回 null 表示本地无此插件（可继续转发）。
     */
    private ExecuteResponse tryLocalExecute(ExecuteRequest request) {
        try {
            Object bean = beanResolver.getBean(request.getPluginId(), request.getBeanName());
            if (bean == null) {
                return null; // 本地无此插件，可继续转发
            }
            RpcMethodGuard guard = this.methodGuard;
            if (!guard.isAllowed(request.getPluginId(), request.getBeanName(), request.getMethodName())) {
                String reason = guard.rejectReason(request.getPluginId(), request.getBeanName(),
                        request.getMethodName());
                log.warn("[relay] 拒绝未授权的远程调用: pluginId={}, beanName={}, method={}, reason={}",
                        request.getPluginId(), request.getBeanName(), request.getMethodName(), reason);
                return ExecuteResponse.error(request.getRequestId(), reason);
            }
            Method targetMethod = findMethod(bean.getClass(), request.getMethodName(), request.getArgTypes());
            if (targetMethod == null) {
                return ExecuteResponse.error(request.getRequestId(),
                        "方法未找到: " + request.getMethodName());
            }
            Object[] args = resolveArguments(request.getArgs(), request.getArgTypes(), targetMethod);
            Object result = targetMethod.invoke(bean, args);
            String resultJson = result != null ? Json.stringify(result) : null;
            String resultType = result != null ? result.getClass().getName() : null;
            return ExecuteResponse.ok(request.getRequestId(), resultJson, resultType);
        } catch (java.lang.reflect.InvocationTargetException e) {
            // 目标方法确实执行了但抛出异常：这是真实的执行失败，不应再中继转发
            //（子节点持有同一 Bean，会得到同样的失败），直接返回真实错误
            Throwable cause = e.getTargetException() != null ? e.getTargetException() : e;
            log.warn("[relay] 本地执行失败: pluginId={}, method={}, error={}",
                    request.getPluginId(), request.getMethodName(), cause.getMessage());
            return ExecuteResponse.error(request.getRequestId(),
                    "本地执行失败: " + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName()));
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            log.debug("[relay] 本地执行失败，尝试转发: pluginId={}, method={}, error={}",
                    request.getPluginId(), request.getMethodName(), cause.getMessage());
            return null; // 本地执行失败，尝试转发
        }
    }

    /**
     * 中继转发到子节点（轮询负载均衡）。
     * <p>
     * 不加方法级锁（B-4 修复）：{@link #forwardToChild} 内含最长 30s 的阻塞转发，
     * 若用 synchronized 包住整个方法，所有中继请求将串行排队。
     * 对照 {@code RequestCoordinator} 的无锁设计：并发请求各自独立转发。
     * <p>
     * 轮询计数 {@code roundRobinIndex} 为 volatile 弱一致读，
     * 竞态下多个请求可能选中同一子节点，仅影响负载分布，无正确性问题。
     *
     * @param request 原始请求
     * @return 子节点的执行响应
     */
    private ExecuteResponse relayToChildren(ExecuteRequest request) {
        List<ChildNodeInfo> online = getOnlineChildNodes();
        if (online.isEmpty()) {
            online = getChildNodes(); // 回退到所有子节点
        }
        if (online.isEmpty()) {
            return ExecuteResponse.error(request.getRequestId(), "无可用子节点");
        }

        // 标记本节点已访问，创建转发请求副本
        ExecuteRequest relayRequest = request.markVisited(nodeId);
        log.debug("[relay] 转发请求: requestId={}, from={}, hop={}/{}",
                request.getRequestId(), nodeId, relayRequest.getCurrentHop(), relayRequest.getMaxHops());

        // 轮询选择子节点（弱一致，允许并发重叠）
        int idx = roundRobinIndex % online.size();
        roundRobinIndex = idx + 1;

        // 尝试每个子节点（最多尝试 3 个）
        int maxAttempts = Math.min(3, online.size());
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            ChildNodeInfo target = online.get((idx + attempt) % online.size());
            try {
                ExecuteResponse response = forwardToChild(target, relayRequest);
                if (response.isSuccess()) {
                    target.online = true;
                    return response;
                }
                // 子节点返回错误（不是连接错误），直接返回
                if (response.getError() != null &&
                    !response.getError().contains("连接失败") &&
                    !response.getError().contains("重连")) {
                    return response;
                }
                // 连接错误，标记离线，尝试下一个
                target.online = false;
                log.warn("[relay] 子节点不可用: id={}, 尝试下一个", target.id);
            } catch (Exception e) {
                target.online = false;
                log.warn("[relay] 转发到子节点失败: id={}, error={}", target.id, e.getMessage());
            }
        }

        return ExecuteResponse.error(request.getRequestId(), "所有子节点均不可用");
    }

    /**
     * 通过 TCP 转发请求到子节点。
     */
    private ExecuteResponse forwardToChild(ChildNodeInfo child, ExecuteRequest request) throws IOException {
        String body = Json.stringify(request);
        try (Socket socket = new Socket(child.host, child.port)) {
            socket.setSoTimeout(30000);
            socket.setKeepAlive(true);
            OutputStream out = socket.getOutputStream();

            // 握手
            String handshakeBody = buildHandshakeBody(child.authToken);
            out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_HANDSHAKE, handshakeBody));
            out.flush();

            InputStream in = socket.getInputStream();
            Object[] hsFrame = ProtocolCodec.readFrameWithType(in);
            int hsType = (int) hsFrame[0];
            if (hsType == RemoteProtocol.MSG_ERROR) {
                throw new IOException("子节点握手失败: 认证失败");
            }
            if (hsType != RemoteProtocol.MSG_HANDSHAKE_ACK) {
                throw new IOException("子节点握手失败: 未知响应 " + hsType);
            }

            // 发送中继请求
            out.write(ProtocolCodec.encodeFrame(RemoteProtocol.MSG_RELAY_REQUEST, body));
            out.flush();

            // 读取响应
            Object[] frame = ProtocolCodec.readFrameWithType(in);
            int msgType = (int) frame[0];
            String respBody = (String) frame[1];

            if (msgType == RemoteProtocol.MSG_RELAY_RESPONSE || msgType == RemoteProtocol.MSG_EXECUTE_RESPONSE) {
                return Json.parse(respBody, ExecuteResponse.class);
            } else if (msgType == RemoteProtocol.MSG_ERROR) {
                Map<String, Object> node = Json.parseToMap(respBody);
                String error = node.containsKey("error") ? String.valueOf(node.get("error")) : "未知错误";
                return ExecuteResponse.error(request.getRequestId(), error);
            }
            return ExecuteResponse.error(request.getRequestId(), "未知响应类型: " + msgType);
        }
    }

    /** 构造转发握手 JSON；用 JSON 序列化而非字符串拼接，避免 token 含引号/反斜杠时破坏报文。 */
    static String buildHandshakeBody(String authToken) {
        return authToken != null && !authToken.isEmpty()
                ? Json.stringify(Collections.singletonMap("authToken", authToken))
                : "{}";
    }

    /** 已就「方法名存在多个重载且未提供参数类型」告警过的方法（避免重复刷日志） */
    private final Set<String> warnedAmbiguousMethods = ConcurrentHashMap.newKeySet();

    private Method findMethod(Class<?> beanClass, String methodName, List<String> argTypes) {
        for (Method method : beanClass.getMethods()) {
            if (!method.getName().equals(methodName)) {
                continue;
            }
            if (argTypes == null || argTypes.isEmpty()) {
                warnIfOverloaded(beanClass, methodName);
                return method;
            }
            Class<?>[] paramTypes = method.getParameterTypes();
            if (paramTypes.length != argTypes.size()) {
                continue;
            }
            boolean match = true;
            for (int i = 0; i < paramTypes.length; i++) {
                if (!paramTypes[i].getName().equals(argTypes.get(i))
                        && !paramTypes[i].getSimpleName().equals(argTypes.get(i))) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return method;
            }
        }
        // 回退：按方法名匹配（忽略参数类型）
        for (Method method : beanClass.getMethods()) {
            if (method.getName().equals(methodName)) {
                warnIfOverloaded(beanClass, methodName);
                return method;
            }
        }
        return null;
    }

    /**
     * 方法名对应多个重载且请求未提供参数类型时，按声明顺序取第一个，
     * 可能选错重载——就方法名告警一次，提示调用方补全 argTypes。
     */
    private void warnIfOverloaded(Class<?> beanClass, String methodName) {
        long count = 0;
        for (Method m : beanClass.getMethods()) {
            if (m.getName().equals(methodName)) {
                count++;
            }
            if (count > 1) {
                break;
            }
        }
        if (count > 1) {
            if (warnedAmbiguousMethods.add(beanClass.getName() + "#" + methodName)) {
                log.warn("方法 {}#{} 存在多个重载且请求未提供参数类型，按声明顺序匹配，可能选错重载；建议调用方补全 argTypes",
                        beanClass.getName(), methodName);
            }
        }
    }

    private Object[] resolveArguments(List<String> args, List<String> argTypes, Method method) {
        if (args == null || args.isEmpty()) {
            return new Object[0];
        }
        Class<?>[] paramTypes = method.getParameterTypes();
        Object[] result = new Object[Math.min(args.size(), paramTypes.length)];
        for (int i = 0; i < result.length; i++) {
            String argJson = args.get(i);
            Class<?> targetType = paramTypes[i];
            try {
                result[i] = Json.parse(argJson, targetType);
            } catch (Exception e) {
                // 回退：直接使用字符串
                result[i] = argJson;
            }
        }
        return result;
    }

    /**
     * 令牌比较：常量时间，避免逐字节短路比较泄露时序信息。
     *
     * @param expected 期望令牌
     * @param actual   请求携带的令牌（可为 null）
     * @return 是否一致
     */
    private static boolean tokenMatches(String expected, String actual) {
        if (actual == null) {
            return false;
        }
        byte[] expectedBytes = expected.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] actualBytes = actual.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return java.security.MessageDigest.isEqual(expectedBytes, actualBytes);
    }
}
