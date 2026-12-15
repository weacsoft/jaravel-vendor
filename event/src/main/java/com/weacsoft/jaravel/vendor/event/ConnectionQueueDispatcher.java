package com.weacsoft.jaravel.vendor.event;

import com.weacsoft.jaravel.vendor.core.lookup.BeanLookup;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import com.weacsoft.jaravel.vendor.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多连接持久化队列分发器，对齐 Laravel {@code Illuminate\Queue\Queue::push}。
 * <p>
 * 实现 {@link QueueDispatcher} 接口，把队列化监听器分发到持久化后端。与旧的
 * {@code DatabaseQueueDispatcher}（绑定单一驱动）不同，本类经
 * {@link QueueConnectionManager} <b>按队列名解析 connection</b>：
 * 队列名 → connection 映射（{@code "log" -> "database"}）决定任务落到哪个连接，
 * 未命中映射的队列回落默认 connection，对齐 Laravel {@code config/queue.php}
 * 的多连接 + 队列路由设计。
 *
 * <h3>负载格式</h3>
 * 任务负载（payload）为 JSON，由 {@link QueueWorker} 反序列化执行：
 * <ul>
 *   <li>{@code listenerClass}：监听器全限定类名</li>
 *   <li>{@code listenerBeanName}：监听器宿主 bean 名（可选，优先用于获取 bean）</li>
 *   <li>{@code eventClass}：事件全限定类名（用于反序列化）</li>
 *   <li>{@code eventData}：事件数据（序列化为 JSON 对象）</li>
 * </ul>
 *
 * <h3>Spring 解耦</h3>
 * 监听器 bean 名解析经 {@link BeanLookup} SPI（core 纯接口），本类不依赖 Spring。
 */
public class ConnectionQueueDispatcher implements QueueDispatcher {

    private static final Logger logger = LoggerFactory.getLogger(ConnectionQueueDispatcher.class);

    /** 多连接管理器：队列名 → connection → 驱动 */
    private final QueueConnectionManager manager;

    /** Bean 查找 SPI，用于解析监听器 bean 名 */
    private final BeanLookup beanLookup;

    /**
     * 构造多连接持久化队列分发器。
     *
     * @param manager    队列连接管理器（提供队列名 → connection 解析）
     * @param beanLookup Bean 查找 SPI（Spring 宿主传 {@code ContextBeanProvider}，非 Spring 宿主传 Map 版适配器或 {@code null}）
     */
    public ConnectionQueueDispatcher(QueueConnectionManager manager, BeanLookup beanLookup) {
        this.manager = manager;
        this.beanLookup = beanLookup;
    }

    @Override
    public void dispatch(String queueName, Object listener, Event event, long delayMs) {
        // 按队列名解析目标连接的驱动；解析不到（无映射且无默认连接）则抛异常，
        // 由 EventDispatcher 捕获后降级为内存队列，保证事件至少一次投递的语义不变。
        QueueDriver driver = manager.driverForQueue(queueName);
        if (driver == null) {
            throw new IllegalStateException("队列 [" + queueName + "] 未解析到任何队列连接，"
                    + "请注册 connection 或配置 jaravel.queue.default-connection / queue-connections");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>(4);
            payload.put("listenerClass", listener.getClass().getName());

            // 解析宿主 bean 名，便于 worker 通过 bean 名获取监听器（SPI 不可用则跳过，worker 按类名回退）
            if (beanLookup != null) {
                Map<String, ?> byType = beanLookup.beansOfType(listener.getClass());
                if (!byType.isEmpty()) {
                    payload.put("listenerBeanName", byType.keySet().iterator().next());
                }
            }

            payload.put("eventClass", event.getClass().getName());
            payload.put("eventData", event);

            String json = Json.stringify(payload);
            long jobId = driver.push(queueName, json, delayMs);
            logger.debug("[queue-dispatcher] 分发任务: queue={}, connection={}, jobId={}, listener={}, event={}, delayMs={}",
                    queueName, manager.resolveConnection(queueName), jobId,
                    listener.getClass().getName(), event.getClass().getName(), delayMs);
        } catch (Exception e) {
            logger.error("[queue-dispatcher] 分发任务失败: queue={}, listener={}, event={} - {}",
                    queueName, listener.getClass().getName(), event.getClass().getName(), e.getMessage(), e);
            throw new RuntimeException("队列分发失败: " + e.getMessage(), e);
        }
    }

    /**
     * 队列分发器是否可用。
     * <p>
     * 只要 {@link QueueConnectionManager} 注册了任意连接即视为可用。
     *
     * @return true 表示可用
     */
    @Override
    public boolean isAvailable() {
        return manager != null && manager.hasAnyConnection();
    }

    /**
     * 便捷方法：直接推送事件到队列（无延迟）。
     *
     * @param queueName 队列名
     * @param listener  监听器
     * @param event     事件
     */
    public void push(String queueName, Listener<?> listener, Event event) {
        dispatch(queueName, listener, event, 0);
    }
}
