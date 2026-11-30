// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.meter.BaseMeter;
import org.apache.skywalking.apm.agent.core.meter.Counter;
import org.apache.skywalking.apm.agent.core.meter.MeterService;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

public final class PoolSmoke {
    public static void main(String[] args) throws Exception {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("SmokePool-");
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
        pool.setQueueCapacity(1);
        AtomicInteger decorated = new AtomicInteger();
        pool.setTaskDecorator(task -> () -> { decorated.incrementAndGet(); task.run(); });
        pool.initialize();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            check(started.await(5, TimeUnit.SECONDS), "worker failed to start");
            pool.execute(done::countDown);
            try {
                pool.execute(() -> {});
                throw new AssertionError("expected rejection");
            } catch (RejectedExecutionException expected) {
                // expected
            }
            release.countDown();
            check(done.await(5, TimeUnit.SECONDS), "queued task missing");
            pool.getThreadPoolExecutor().shutdown();
            check(pool.getThreadPoolExecutor().awaitTermination(5, TimeUnit.SECONDS), "shutdown timed out");
            check(decorated.get() == 2, "existing decorator lost or duplicated");
            check(counter("extension_pool_submitted") == 3, "submitted count");
            check(counter("extension_pool_finished") == 2, "finished count");
            check(counter("extension_pool_rejected") == 1, "rejected count");
            System.out.println("ThreadPool Monitor smoke test passed");
        } finally {
            release.countDown();
            pool.shutdown();
        }
        System.exit(0);
    }

    private static double counter(String name) throws Exception {
        MeterService service = ServiceManager.INSTANCE.findService(MeterService.class);
        Field field = MeterService.class.getDeclaredField("meterMap");
        field.setAccessible(true);
        for (Object item : ((Map<?, ?>) field.get(service)).values()) {
            if (item instanceof Counter && ((BaseMeter) item).getName().equals(name)) {
                return ((Counter) item).get();
            }
        }
        throw new AssertionError("missing meter " + name);
    }

    private static void check(boolean ok, String message) {
        if (!ok) { throw new AssertionError(message); }
    }
}
