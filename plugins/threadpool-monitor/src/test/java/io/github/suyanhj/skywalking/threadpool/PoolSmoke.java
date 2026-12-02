// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.meter.BaseMeter;
import org.apache.skywalking.apm.agent.core.meter.Gauge;
import org.apache.skywalking.apm.agent.core.meter.MeterService;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.core.task.TaskDecorator;

public final class PoolSmoke {
    private static final String NAME = "spring:SmokePool-";
    public static void main(String[] args) throws Exception {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("SmokePool-");
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
        pool.setQueueCapacity(7);
        pool.initialize();
        ThreadPoolExecutor first = pool.getThreadPoolExecutor();
        check(gauge("core_pool_size") == 1, "initial core size");
        check(gauge("queue_capacity") == 7, "initial capacity");
        pool.setQueueCapacity(1);
        pool.setMaxPoolSize(2);
        pool.setCorePoolSize(2);
        AtomicInteger decorated = new AtomicInteger();
        TaskDecorator decorator = task -> () -> { decorated.incrementAndGet(); task.run(); };
        ThreadPoolExecutor.CallerRunsPolicy policy = new ThreadPoolExecutor.CallerRunsPolicy();
        pool.setTaskDecorator(decorator);
        pool.setRejectedExecutionHandler(policy);
        pool.initialize();
        first.shutdownNow();
        ThreadPoolExecutor second = pool.getThreadPoolExecutor();
        check(second != first, "reinitialization did not create new pool");
        check(second.getRejectedExecutionHandler() == policy, "rejection policy changed");
        check(gauge("core_pool_size") == 2, "gauge not following reinitialized pool");
        check(gauge("max_pool_size") == 2, "max size");
        check(gauge("queue_capacity") == 1, "queue capacity");
        check(meterCount() == 9, "duplicate registration");
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> workerTrace = new AtomicReference<>();
        try {
            ContextManager.createLocalSpan("pool/parent");
            try {
                String trace = ContextManager.getGlobalTraceId();
                Runnable blocker = () -> {
                    workerTrace.set(ContextManager.getGlobalTraceId());
                    started.countDown();
                    try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                };
                pool.execute(blocker);
                pool.execute(blocker);
                check(started.await(5, TimeUnit.SECONDS), "workers failed to start");
                check(trace.equals(workerTrace.get()), "official async context lost");
                pool.execute(done::countDown);
                check(gauge("active_size") == 2, "active count");
                check(gauge("queue_size") == 1, "queue depth");
                AtomicReference<Thread> caller = new AtomicReference<>();
                pool.execute(() -> caller.set(Thread.currentThread()));
                check(caller.get() == Thread.currentThread(), "CallerRuns behavior changed");
                check(trace.equals(ContextManager.getGlobalTraceId()), "caller trace changed");
            } finally {
                ContextManager.stopSpan();
            }
            release.countDown();
            check(done.await(5, TimeUnit.SECONDS), "queued task missing");
            second.shutdown();
            check(second.awaitTermination(5, TimeUnit.SECONDS), "shutdown timed out");
            check(decorated.get() == 4, "business decorator lost or duplicated");
            check(gauge("completed_task_count") == 3, "completed count");
            check(gauge("task_count") == 3, "task count");
            check(gauge("largest_pool_size") == 2, "largest pool");
            check(!ContextManager.isActive(), "caller context leaked");
            System.out.println("Read-only Spring pool smoke test passed");
        } finally {
            release.countDown();
            pool.shutdown();
        }
        checkQueueCapacities();
        System.exit(0);
    }

    private static void checkQueueCapacities() throws Exception {
        ThreadPoolTaskExecutor standard = new ThreadPoolTaskExecutor();
        standard.setThreadNamePrefix("SmokePool-");
        standard.initialize();
        try {
            check(gauge("queue_capacity") == -1, "unbounded capacity");
        } finally {
            standard.shutdown();
        }
        standard.setQueueCapacity(0);
        standard.initialize();
        try {
            check(gauge("queue_capacity") == 0, "handoff queue capacity");
        } finally {
            standard.shutdown();
        }
        ThreadPoolTaskExecutor custom = new ThreadPoolTaskExecutor() {
            @Override protected java.util.concurrent.BlockingQueue<Runnable> createQueue(int capacity) {
                super.createQueue(capacity);
                return new java.util.concurrent.ArrayBlockingQueue<>(5);
            }
        };
        custom.setThreadNamePrefix("SmokePool-");
        custom.setQueueCapacity(19);
        custom.initialize();
        try {
            check(gauge("queue_capacity") == -1, "unknown replacement queue capacity");
        } finally {
            custom.shutdown();
        }
    }

    private static Map<?, ?> meters() throws Exception {
        MeterService service = ServiceManager.INSTANCE.findService(MeterService.class);
        Field field = MeterService.class.getDeclaredField("meterMap");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(service);
    }
    private static int meterCount() throws Exception {
        int count = 0;
        for (Object item : meters().values()) {
            if (item instanceof BaseMeter && NAME.equals(((BaseMeter) item).getTag("pool_name"))) count++;
        }
        return count;
    }
    private static double gauge(String type) throws Exception {
        for (Object item : meters().values()) {
            if (item instanceof Gauge) {
                Gauge gauge = (Gauge) item;
                if ("thread_pool".equals(gauge.getName()) && NAME.equals(gauge.getTag("pool_name"))
                        && type.equals(gauge.getTag("metric_type"))) return gauge.get();
            }
        }
        throw new AssertionError("missing gauge " + type);
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
