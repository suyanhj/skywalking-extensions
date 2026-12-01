// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Method;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Observe successful initialization only. Never decorate tasks or change pool settings. */
public class PoolInterceptor implements InstanceMethodsAroundInterceptorV2 {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
    }

    @Override
    public Object afterMethod(EnhancedInstance instance, Method method, Object[] args,
                              Class<?>[] types, Object ret, MethodInvocationContext context) {
        if (!PoolPluginConfig.Plugin.Springthreadpool.ACTIVE) return ret;
        if (ret instanceof BlockingQueue && "createQueue".equals(method.getName())) {
            Object previous = instance.getSkyWalkingDynamicField();
            if (previous == null || previous instanceof PoolMetrics.QueueCapacity) {
                instance.setSkyWalkingDynamicField(new PoolMetrics.QueueCapacity((BlockingQueue<?>) ret, (int) args[0]));
            }
        } else if (ret instanceof ThreadPoolExecutor) {
            ThreadPoolTaskExecutor pool = (ThreadPoolTaskExecutor) instance;
            Object metadata = instance.getSkyWalkingDynamicField();
            PoolMetrics.observe(pool.getThreadNamePrefix(), pool, (ThreadPoolExecutor) ret,
                metadata instanceof PoolMetrics.QueueCapacity ? (PoolMetrics.QueueCapacity) metadata : null);
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance instance, Method method, Object[] args,
                                      Class<?>[] types, Throwable error, MethodInvocationContext context) {
    }
}
