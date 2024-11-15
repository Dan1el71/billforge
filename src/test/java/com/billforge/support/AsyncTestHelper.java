package com.billforge.support;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Waits for the application executors before a test drops a tenant schema.
 *
 * <p>{@code @Async} work (audit listeners, notifications, PDF generation) can
 * still hold a JDBC connection and a transaction on the tenant schema after the
 * test method returns. Dropping that schema while such a task is running makes
 * PostgreSQL choose a deadlock victim and the teardown fails with SQLState
 * 40P01. The fix is to let the executors drain; the timeout ensures a genuinely
 * stuck task still fails the test with context instead of being hidden.</p>
 */
@Component
public class AsyncTestHelper {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    private static final long POLL_MILLIS = 25;

    private final ThreadPoolTaskExecutor taskExecutor;
    private final ThreadPoolTaskExecutor auditEventExecutor;

    public AsyncTestHelper(@Qualifier("taskExecutor") ThreadPoolTaskExecutor taskExecutor,
                           @Qualifier("auditEventExecutor") ThreadPoolTaskExecutor auditEventExecutor) {
        this.taskExecutor = taskExecutor;
        this.auditEventExecutor = auditEventExecutor;
    }

    public void awaitIdle() {
        awaitIdle(DEFAULT_TIMEOUT);
    }

    public void awaitIdle(Duration timeout) {
        awaitExecutor(taskExecutor, "taskExecutor", timeout);
        awaitExecutor(auditEventExecutor, "auditEventExecutor", timeout);
    }

    private void awaitExecutor(ThreadPoolTaskExecutor executor, String name, Duration timeout) {
        ThreadPoolExecutor pool = executor.getThreadPoolExecutor();
        long deadline = System.nanoTime() + timeout.toNanos();

        while (pool.getActiveCount() > 0 || !pool.getQueue().isEmpty()) {
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException(String.format(
                        "Async executor '%s' still busy after %s: active=%d, queued=%d",
                        name, timeout, pool.getActiveCount(), pool.getQueue().size()));
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                        "Interrupted while waiting for async executor '" + name + "'", e);
            }
        }
    }
}
