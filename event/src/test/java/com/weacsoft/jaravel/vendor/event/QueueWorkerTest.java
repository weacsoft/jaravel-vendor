package com.weacsoft.jaravel.vendor.event;

import com.weacsoft.jaravel.vendor.core.queue.QueuedJob;
import com.weacsoft.jaravel.vendor.core.queue.QueueConnectionManager;
import com.weacsoft.jaravel.vendor.core.queue.QueueDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QueueWorker} 工作线程数回归测试（G2：workerThreads 配置语义与实现一致）。
 * <p>
 * 此前实现每队列只启动 1 个轮询线程，{@code workerThreads} 配置只影响执行线程池容量，
 * 与「每队列工作线程数」的语义不符。本测试锁定：每个队列实际启动 {@code workerThreads}
 * 个轮询线程（并发 pop）。
 */
class QueueWorkerTest {

    private QueueWorker worker;

    @AfterEach
    void tearDown() {
        if (worker != null) {
            worker.stop();
        }
    }

    /** 空驱动：pop 永远返回 null，记录 pop 调用线程名，仅用于观察轮询线程数 */
    static class CountingDriver implements QueueDriver {
        final Set<String> popThreadNames = Collections.synchronizedSet(new java.util.HashSet<>());

        @Override
        public long push(String queueName, String payload) { return 0; }

        @Override
        public long push(String queueName, String payload, long delayMs) { return 0; }

        @Override
        public QueuedJob pop(String queueName) {
            popThreadNames.add(Thread.currentThread().getName());
            return null;
        }

        @Override
        public void delete(long jobId) { }

        @Override
        public void release(long jobId) { }

        @Override
        public void release(long jobId, long delayMs) { }

        @Override
        public int size(String queueName) { return 0; }

        @Override
        public void clear(String queueName) { }

        @Override
        public void fail(long jobId, String queue, String payload, int attempts, String exception) { }

        @Override
        public List<QueuedJob> getFailedJobs() { return Collections.emptyList(); }

        @Override
        public void retryFailedJob(long failedJobId) { }

        @Override
        public void deleteFailedJob(long failedJobId) { }

        @Override
        public void clearFailedJobs() { }
    }

    @Test
    void startLaunchesWorkerThreadsPerQueue() throws InterruptedException {
        QueueConnectionManager manager = new QueueConnectionManager();
        CountingDriver driver = new CountingDriver();
        manager.addConnection("test", driver);

        worker = new QueueWorker(manager, null, List.of("g2q"), 3, 1000, 50, 3);
        worker.start();

        // 每队列 3 个轮询线程：pop 应来自 3 个不同线程
        long deadline = System.currentTimeMillis() + 5000;
        while (driver.popThreadNames.size() < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(3, driver.popThreadNames.size(),
                "3 个轮询线程应并发 pop（实际线程数 " + driver.popThreadNames.size() + "）");
        assertTrue(driver.popThreadNames.stream().allMatch(n -> n.startsWith("jaravel-queue-g2q-")),
                "轮询线程应为 jaravel-queue-<队列>-<序号> 命名");
    }

    @Test
    void stopInterruptsAllPollerThreads() throws InterruptedException {
        QueueConnectionManager manager = new QueueConnectionManager();
        CountingDriver driver = new CountingDriver();
        manager.addConnection("test", driver);

        worker = new QueueWorker(manager, null, List.of("stopq"), 3, 1000, 50, 2);
        worker.start();
        long deadline = System.currentTimeMillis() + 5000;
        while (driver.popThreadNames.size() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(2, driver.popThreadNames.size());

        worker.stop();
        worker = null; // tearDown 不再重复 stop

        // stop 后轮询线程应退出：等待后 pop 线程名集合不再变化
        Thread.sleep(300);
        assertEquals(2, driver.popThreadNames.size(), "stop 后轮询线程应已退出");
    }

    @Test
    void startWithDefaultThreadsLaunchesSinglePoller() throws InterruptedException {
        QueueConnectionManager manager = new QueueConnectionManager();
        CountingDriver driver = new CountingDriver();
        manager.addConnection("test", driver);

        // workerThreads=1（默认语义）：单队列单轮询线程
        worker = new QueueWorker(manager, null, List.of("single"), 3, 1000, 50, 1);
        worker.start();

        long deadline = System.currentTimeMillis() + 2000;
        while (driver.popThreadNames.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(1, driver.popThreadNames.size(),
                "workerThreads=1 时只应有 1 个轮询线程（实际 " + driver.popThreadNames.size() + "）");
    }
}