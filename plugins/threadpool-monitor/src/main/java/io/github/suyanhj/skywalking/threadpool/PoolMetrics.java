// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.ToDoubleFunction;
import org.apache.skywalking.apm.agent.core.meter.Counter;
import org.apache.skywalking.apm.agent.core.meter.CounterMode;
import org.apache.skywalking.apm.agent.core.meter.Histogram;
import org.apache.skywalking.apm.agent.core.meter.MeterFactory;

/** Bounded pool labels and weak executor references; no per-task registry. */
final class PoolMetrics {
    private static final int MAX_POOLS = 128;
    private static final Map<String, PoolMetrics> POOLS = new LinkedHashMap<>();
    private volatile WeakReference<ThreadPoolExecutor> executor = new WeakReference<>(null);
    private volatile WeakReference<Object> owner = new WeakReference<>(null);
    final Counter submitted;
    final Counter finished;
    final Counter rejected;
    final Histogram queueTime;
    final Histogram executeTime;

    static synchronized PoolMetrics claim(String name, Object pool) {
        if (name == null || name.isEmpty() || name.length() > 128) {
            return null;
        }
        PoolMetrics metrics = POOLS.get(name);
        if (metrics == null) {
            if (POOLS.size() >= MAX_POOLS) {
                return null;
            }
            metrics = new PoolMetrics(name);
            POOLS.put(name, metrics);
        }
        Object current = metrics.owner.get();
        if (current != null && current != pool) {
            return null; // Duplicate live prefix: never silently mix different pools.
        }
        metrics.owner = new WeakReference<>(pool);
        return metrics;
    }

    private PoolMetrics(String name) {
        gauge(name, "core", ThreadPoolExecutor::getCorePoolSize);
        gauge(name, "max", ThreadPoolExecutor::getMaximumPoolSize);
        gauge(name, "size", ThreadPoolExecutor::getPoolSize);
        gauge(name, "active", ThreadPoolExecutor::getActiveCount);
        gauge(name, "queue", p -> p.getQueue().size());
        gauge(name, "queue_capacity", p -> {
            int remaining = p.getQueue().remainingCapacity();
            long capacity = (long) remaining + p.getQueue().size();
            return capacity >= Integer.MAX_VALUE ? -1 : capacity;
        });
        gauge(name, "shutdown", p -> p.isShutdown() ? 1 : 0);
        submitted = counter("extension_pool_submitted", name);
        finished = counter("extension_pool_finished", name);
        rejected = counter("extension_pool_rejected", name);
        queueTime = histogram("extension_pool_queue_ms", name);
        executeTime = histogram("extension_pool_execute_ms", name);
    }

    void attach(ThreadPoolExecutor pool) {
        executor = new WeakReference<>(pool);
    }

    private void gauge(String name, String type, ToDoubleFunction<ThreadPoolExecutor> read) {
        MeterFactory.gauge("extension_pool_state", () -> {
            ThreadPoolExecutor pool = executor.get();
            return pool == null ? -1d : read.applyAsDouble(pool);
        }).tag("pool_name", name).tag("metric_type", type).build();
    }

    private static Counter counter(String metric, String name) {
        return MeterFactory.counter(metric).tag("pool_name", name).mode(CounterMode.RATE).build();
    }

    private static Histogram histogram(String metric, String name) {
        return MeterFactory.histogram(metric).tag("pool_name", name)
            .steps(Arrays.asList(1d, 5d, 10d, 25d, 50d, 100d, 250d, 500d, 1000d, 2500d, 5000d, 10000d))
            .build();
    }
}
