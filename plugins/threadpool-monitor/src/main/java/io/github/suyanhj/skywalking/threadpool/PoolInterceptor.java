// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Uses Spring's own task-decoration hook, not a second JDK context propagation wrapper. */
public class PoolInterceptor implements InstanceMethodsAroundInterceptorV2 {
    private static final Map<Object, PoolMetrics> REGISTRY = new WeakHashMap<>();

    private static synchronized PoolMetrics lookup(Object executor) {
        return REGISTRY.get(executor);
    }

    private static synchronized void register(Object executor, PoolMetrics metrics) {
        REGISTRY.put(executor, metrics);
    }

    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        if (!"initializeExecutor".equals(method.getName())) {
            context.setContext(lookup(instance));
            return;
        }
        try {
            ThreadPoolTaskExecutor pool = (ThreadPoolTaskExecutor) instance;
            if (lookup(pool) != null) {
                context.setContext(lookup(pool));
                return;
            }
            Field field = ThreadPoolTaskExecutor.class.getDeclaredField("taskDecorator");
            field.setAccessible(true);
            TaskDecorator existing = (TaskDecorator) field.get(pool);
            PoolMetrics metrics = PoolMetrics.claim(pool.getThreadNamePrefix(), pool);
            if (metrics == null) {
                return;
            }
            pool.setTaskDecorator(task -> {
                // Preserve the user decorator's behavior, including its exceptions.
                Runnable delegate = existing == null ? task : existing.decorate(task);
                if (delegate == null) {
                    return null;
                }
                try {
                    metrics.submitted.increment(1);
                    long enqueued = System.nanoTime();
                    return () -> {
                        long started = System.nanoTime();
                        try {
                            metrics.queueTime.addValue((started - enqueued) / 1_000_000d);
                        } catch (RuntimeException | LinkageError ignored) {
                            // Monitoring must not prevent execution.
                        }
                        try {
                            delegate.run();
                        } finally {
                            try {
                                metrics.executeTime.addValue((System.nanoTime() - started) / 1_000_000d);
                                metrics.finished.increment(1);
                            } catch (RuntimeException | LinkageError ignored) {
                                // Preserve application exceptions.
                            }
                        }
                    };
                } catch (RuntimeException | LinkageError ignored) {
                    return delegate;
                }
            });
            register(pool, metrics);
            context.setContext(metrics);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Unsupported framework/Agent versions must not break pool initialization.
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance instance, Method method, Object[] args,
                              Class<?>[] types, Object ret, MethodInvocationContext context) {
        if ("initializeExecutor".equals(method.getName()) && ret instanceof ThreadPoolExecutor
                && context.getContext() instanceof PoolMetrics) {
            ((PoolMetrics) context.getContext()).attach((ThreadPoolExecutor) ret);
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance instance, Method method, Object[] args,
                                      Class<?>[] types, Throwable error, MethodInvocationContext context) {
        if (error instanceof RejectedExecutionException && context.getContext() instanceof PoolMetrics) {
            ((PoolMetrics) context.getContext()).rejected.increment(1);
        }
    }
}
