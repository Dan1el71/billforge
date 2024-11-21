package com.billforge.app.config;

import com.billforge.shared.multitenancy.TenantAwareTaskDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;


/**
 * Async executor configuration.
 *
 * Registers a {@link ThreadPoolTaskExecutor} wired with
 * {@link TenantAwareTaskDecorator} so all {@code @Async} methods automatically
 * inherit the TenantContext (tenantId + schemaName) from the calling thread.
 *
 * Also registers a {@link TransactionTemplate} for programmatic transaction
 * management, used by OutboxEventProcessor to avoid AOP self-invocation issues.
 *
 * THREAD POOL SIZING (defaults - tune via application.yaml):
 *   core-pool-size:  5   - always-alive threads for steady-state load
 *   max-pool-size:   20  - burst capacity (e.g. mass email sends)
 *   queue-capacity:  100 - tasks queued before new threads are created
 *
 * OVERRIDE IN YAML:
 *   app.async.core-pool-size: 5
 *   app.async.max-pool-size: 20
 *   app.async.queue-capacity: 100
 *
 * THREAD NAMING:
 *   Threads are named "billforge-async-{N}" - visible in thread dumps and MDC logs.
 *
 * IMPLEMENTS AsyncConfigurer:
 *   Makes this executor the default for all @Async methods that don't specify
 *   a named executor. The PDF generators and the usage-tracking aspect use
 *   @Async without a qualifier, so they use this executor automatically.
 */
@Configuration
public class AsyncConfig implements AsyncConfigurer {

    @Bean(name = "taskExecutor")
    @Override
    public ThreadPoolTaskExecutor getAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        executor.setCorePoolSize(5);
        executor.setMaxPoolSize(20);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("billforge-async-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);

        executor.setTaskDecorator(new TenantAwareTaskDecorator());

        executor.initialize();
        return executor;
    }

    @Bean(name = "auditEventExecutor")
    public ThreadPoolTaskExecutor getAuditEventExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();

        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(5);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("billforge-audit-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);

        executor.setTaskDecorator(new TenantAwareTaskDecorator());

        executor.initialize();
        return executor;
    }

    @Bean
    public TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }
}
