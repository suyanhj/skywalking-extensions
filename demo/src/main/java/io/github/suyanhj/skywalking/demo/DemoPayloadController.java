// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.*;

@RestController
public class DemoPayloadController {
    public static class Payload {
        final TraceObservations observations;
        final CountDownLatch done = new CountDownLatch(1);
        private final boolean allowed;
        Payload(TraceObservations observations, boolean allowed) {
            this.observations = observations;
            this.allowed = allowed;
        }
        public boolean isAllowed() { return allowed; }
    }

    public static class SyncProbe {
        @EventListener(condition = "#root.args[0].allowed")
        public void receive(Payload event) {
            event.observations.record(event.getClass().getName(), "SyncProbe#receive");
            event.done.countDown();
        }
    }

    public static class AsyncProbe {
        @Async("payloadExecutor")
        @EventListener(condition = "#root.args[0].allowed")
        public void receive(Payload event) {
            event.observations.record(event.getClass().getName(), "AsyncProbe#receive");
            event.done.countDown();
        }
    }

    // Registered explicitly only in the isolated test context.
    @EnableAsync
    public static class AsyncSetup {
        @Bean("payloadExecutor")
        public ThreadPoolTaskExecutor payloadExecutor() {
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setThreadNamePrefix("DemoPayload-");
            executor.setCorePoolSize(1);
            executor.setMaxPoolSize(1);
            executor.setWaitForTasksToCompleteOnShutdown(true);
            executor.setAwaitTerminationSeconds(5);
            return executor;
        }
    }

    @PostMapping("/demo/events/payload")
    public Map<String, Object> payload(@RequestParam(defaultValue = "false") boolean async,
                                      @RequestParam(defaultValue = "true") boolean condition) throws InterruptedException {
        TraceObservations observations = new TraceObservations();
        Payload payload = new Payload(observations, condition);
        Map<String, Object> result = new LinkedHashMap<>();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            if (async) {
                context.register(AsyncSetup.class, AsyncProbe.class);
            } else {
                context.register(SyncProbe.class);
            }
            context.refresh();
            context.publishEvent(payload);
            boolean invoked = condition ? payload.done.await(5, TimeUnit.SECONDS) : payload.done.getCount() == 0;
            result.put("completed", condition == invoked);
            result.put("condition", condition);
            result.put("async", async);
            result.put("invoked", invoked);
        }
        observations.appendTo(result);
        return result;
    }
}
