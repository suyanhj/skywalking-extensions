// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class DemoConfiguration {
    @Bean("demoExecutor")
    public ThreadPoolTaskExecutor demoExecutor() {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(2);
        pool.setQueueCapacity(4);
        pool.setThreadNamePrefix("DemoWorker-");
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(5);
        return pool;
    }

    @Bean("demoEventExecutor")
    public ThreadPoolTaskExecutor demoEventExecutor() {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(4);
        pool.setMaxPoolSize(4);
        pool.setQueueCapacity(256);
        pool.setThreadNamePrefix("DemoEvent-");
        // Keep framework lifecycle events deliverable even if the event pool is busy.
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTerminationSeconds(5);
        return pool;
    }

    @Bean("applicationEventMulticaster")
    public SimpleApplicationEventMulticaster applicationEventMulticaster(
            @Qualifier("demoEventExecutor") ThreadPoolTaskExecutor pool) {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        bus.setTaskExecutor(pool);
        bus.setErrorHandler(error -> LoggerFactory.getLogger(DemoConfiguration.class)
            .warn("Synthetic event listener error", error));
        return bus;
    }
}
