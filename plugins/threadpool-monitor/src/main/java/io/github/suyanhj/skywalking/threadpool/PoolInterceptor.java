// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.lang.reflect.Method;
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
        if (ret instanceof ThreadPoolExecutor) {
            ThreadPoolTaskExecutor pool = (ThreadPoolTaskExecutor) instance;
            PoolMetrics.observe(pool.getThreadNamePrefix(), pool, (ThreadPoolExecutor) ret);
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance instance, Method method, Object[] args,
                                      Class<?>[] types, Throwable error, MethodInvocationContext context) {
    }
}
