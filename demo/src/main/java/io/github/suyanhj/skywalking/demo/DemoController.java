// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/demo")
public class DemoController {
    private final DemoWork work;
    @org.springframework.beans.factory.annotation.Autowired
    private DemoBusinessService business;
    private final DemoEvents events;
    private final ApplicationEventPublisher publisher;
    private final ThreadPoolTaskExecutor pool;

    public DemoController(DemoWork work, DemoEvents events, ApplicationEventPublisher publisher,
                          @Qualifier("demoExecutor") ThreadPoolTaskExecutor pool) {
        this.work = work;
        this.events = events;
        this.publisher = publisher;
        this.pool = pool;
    }

    @GetMapping
    public Map<String, Object> index() {
        Map<String, Object> result = result();
        result.put("endpoints", new String[] {
            "POST /demo/events/sync", "POST /demo/events/async", "POST /demo/events/nested",
            "POST /demo/events/error", "POST /demo/events/empty",
            "POST /demo/events/transactional?commit=true",
            "POST /demo/events/payload?async=false&condition=true",
            "POST /demo/events/payload?async=true&condition=true",
            "POST /demo/threadpool/load?tasks=10&millis=500", "GET /demo/threadpool/status",
            "POST /demo/spans/repeat?count=100&error=false", "GET /demo/business?count=3",
            "GET /demo/business/stock?count=3"
        });
        return result;
    }

    @PostMapping("/events/sync")
    public Map<String, Object> sync() throws InterruptedException {
        return event("sync");
    }

    @PostMapping("/events/async")
    public Map<String, Object> async() throws InterruptedException {
        return event("async");
    }

    @PostMapping("/events/nested")
    public Map<String, Object> nested() throws InterruptedException {
        return event("nested");
    }

    @PostMapping("/events/error")
    public Map<String, Object> error() throws InterruptedException {
        return event("error");
    }

    @PostMapping("/events/empty")
    public Map<String, Object> empty() throws InterruptedException {
        return event("empty");
    }

    private Map<String, Object> event(String mode) throws InterruptedException {
        Map<String, Object> result = result();
        if ("empty".equals(mode)) {
            DemoEvents.Event empty = new DemoEvents.Event(this, mode);
            new SimpleApplicationEventMulticaster().multicastEvent(empty);
            empty.observations.appendTo(result);
            result.put("completed", true);
            return result;
        }
        DemoEvents.Event event = new DemoEvents.Event(this, mode);
        if ("sync".equals(mode)) {
            SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
            bus.addApplicationListener(events);
            bus.addApplicationListener((ApplicationListener<DemoEvents.Event>) events::handle);
            bus.multicastEvent(event);
        } else {
            publisher.publishEvent(event);
        }
        result.put("completed", event.done.await(5, TimeUnit.SECONDS));
        result.put("mode", mode);
        event.observations.appendTo(result);
        return result;
    }

    @PostMapping("/threadpool/load")
    public Map<String, Object> load(@RequestParam(defaultValue = "10") int tasks,
                                   @RequestParam(defaultValue = "500") long millis) {
        if (tasks < 1 || tasks > 100 || millis < 0 || millis > 10000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tasks 1-100, millis 0-10000");
        }
        Map<String, Object> result = result();
        int accepted = 0;
        int rejected = 0;
        for (int i = 0; i < tasks; i++) {
            try {
                CompletableFuture.runAsync(() -> work.task(millis), pool);
                accepted++;
            } catch (RejectedExecutionException e) {
                rejected++;
            }
        }
        result.put("accepted", accepted);
        result.put("rejected", rejected);
        return result;
    }

    @GetMapping("/threadpool/status")
    public Map<String, Object> status() {
        Map<String, Object> result = result();
        result.put("poolName", "spring:" + pool.getThreadNamePrefix());
        result.put("core_pool_size", pool.getCorePoolSize());
        result.put("max_pool_size", pool.getMaxPoolSize());
        result.put("largest_pool_size", pool.getThreadPoolExecutor().getLargestPoolSize());
        result.put("task_count", pool.getThreadPoolExecutor().getTaskCount());
        result.put("queue_capacity", pool.getThreadPoolExecutor().getQueue().size() + pool.getThreadPoolExecutor().getQueue().remainingCapacity());
        result.put("active_size", pool.getActiveCount());
        result.put("pool_size", pool.getPoolSize());
        result.put("queue_size", pool.getThreadPoolExecutor().getQueue().size());
        result.put("completed_task_count", pool.getThreadPoolExecutor().getCompletedTaskCount());
        result.put("active", pool.getActiveCount());
        result.put("size", pool.getPoolSize());
        result.put("queue", pool.getThreadPoolExecutor().getQueue().size());
        result.put("completed", pool.getThreadPoolExecutor().getCompletedTaskCount());
        return result;
    }

    @PostMapping("/spans/repeat")
    public Map<String, Object> repeat(@RequestParam(defaultValue = "100") int count,
                                     @RequestParam(defaultValue = "false") boolean error) {
        if (count < 1 || count > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "count 1-2000");
        }
        Map<String, Object> result = result();
        for (int i = 0; i < count; i++) {
            if (error && i == count / 2) {
                try {
                    work.failure();
                } catch (IllegalStateException ignored) {
                    // Keep the HTTP request successful; the failing child span remains visible.
                }
            }
            work.repeated();
        }
        result.put("callsExecuted", count);
        return result;
    }

    @GetMapping("/business")
    public Map<String, Object> business(@RequestParam(defaultValue = "3") int count) {
        if (count < 1 || count > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "count 1-10");
        }
        Map<String, Object> result = result();
        result.put("entrySpanId", TraceContext.spanId());
        result.putAll(business.execute(count));
        return result;
    }

    // Real loopback HTTP request from DemoBusinessFlow, not a direct Java call.
    @GetMapping("/business/stock")
    public Map<String, Object> stock(@RequestParam(defaultValue = "3") int count) throws InterruptedException {
        if (count < 1 || count > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "count 1-10");
        }
        Thread.sleep(80);
        Map<String, Object> result = result();
        result.put("available", 100 - count);
        return result;
    }

    private static Map<String, Object> result() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", TraceContext.traceId());
        return result;
    }
}
