// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.ToDoubleFunction;
import org.apache.skywalking.apm.agent.core.meter.MeterFactory;
import org.apache.skywalking.apm.agent.core.logging.api.ILog;
import org.apache.skywalking.apm.agent.core.logging.api.LogManager;

/** Only reads native pool state when the Agent reports meters. */
final class PoolMetrics {
    private static final ILog LOG = LogManager.getLogger(PoolMetrics.class);
    private static final int MAX_POOLS = 32; // 9 gauges/pool; leave room for official meters.
    private static final Map<String, PoolMetrics> POOLS = new LinkedHashMap<>();
    private static boolean limitWarned;
    private volatile WeakReference<ThreadPoolExecutor> executor = new WeakReference<>(null);
    private WeakReference<Object> owner = new WeakReference<>(null);

    static synchronized void observe(String prefix, Object pool, ThreadPoolExecutor actual) {
        if (prefix == null || prefix.trim().isEmpty() || prefix.length() > 120) {
            return;
        }
        // Avoid collisions with Tomcat/Dubbo and other upstream pool names.
        String name = "spring:" + prefix;
        PoolMetrics metrics = POOLS.get(name);
        if (metrics == null) {
            if (POOLS.size() >= MAX_POOLS) {
                if (!limitWarned) {
                    LOG.warn("Spring pool meter label limit reached; further pools are not registered.");
                    limitWarned = true;
                }
                return;
            }
            metrics = new PoolMetrics();
            metrics.owner = new WeakReference<>(pool);
            metrics.executor = new WeakReference<>(actual);
            POOLS.put(name, metrics);
            metrics.register(name);
            return;
        }
        Object current = metrics.owner.get();
        ThreadPoolExecutor previous = metrics.executor.get();
        if (current != null && current != pool && previous != null && !previous.isShutdown()) {
            LOG.warn("Duplicate live Spring thread pool prefix, skipping metrics for {}", name);
            return;
        }
        // Spring may initialize the same owner repeatedly; keep the same meter suppliers.
        metrics.owner = new WeakReference<>(pool);
        metrics.executor = new WeakReference<>(actual);
    }

    private void register(String name) {
        gauge(name, "active_size", ThreadPoolExecutor::getActiveCount);
        gauge(name, "core_pool_size", ThreadPoolExecutor::getCorePoolSize);
        gauge(name, "max_pool_size", ThreadPoolExecutor::getMaximumPoolSize);
        gauge(name, "pool_size", ThreadPoolExecutor::getPoolSize);
        gauge(name, "largest_pool_size", ThreadPoolExecutor::getLargestPoolSize);
        gauge(name, "queue_size", p -> p.getQueue().size());
        gauge(name, "task_count", ThreadPoolExecutor::getTaskCount);
        gauge(name, "completed_task_count", ThreadPoolExecutor::getCompletedTaskCount);
        gauge(name, "queue_capacity", p -> {
            int remaining = p.getQueue().remainingCapacity();
            long capacity = (long) remaining + p.getQueue().size();
            return capacity >= Integer.MAX_VALUE ? -1 : capacity;
        });
    }

    private void gauge(String name, String type, ToDoubleFunction<ThreadPoolExecutor> read) {
        MeterFactory.gauge("thread_pool", () -> {
            ThreadPoolExecutor pool = executor.get();
            return pool == null ? -1d : read.applyAsDouble(pool);
        }).tag("pool_name", name).tag("metric_type", type).build();
    }
}
