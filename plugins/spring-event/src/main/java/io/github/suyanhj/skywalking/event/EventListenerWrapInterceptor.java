// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import java.util.Collection;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

/**
 * Active-only fast path: wrap the resolved listener collection once per event.
 * With no active trace, return the original collection and avoid per-listener
 * MethodDelegation interceptors entirely.
 */
public final class EventListenerWrapInterceptor extends EventInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        // The original listener collection must be resolved by Spring first.
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object afterMethod(EnhancedInstance instance, Method method, Object[] args,
                              Class<?>[] types, Object ret, MethodInvocationContext context) {
        if (!(instance instanceof SimpleApplicationEventMulticaster)
                || !(ret instanceof Collection)
                || !EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE
                || !canTrace()) {
            return ret;
        }
        if (args == null || args.length == 0 || !(args[0] instanceof ApplicationEvent)
                || !EventMetadata.event(args[0]).accepted) {
            return ret;
        }
        return EventListenerWrapper.wrap((SimpleApplicationEventMulticaster) instance,
            (Collection<?>) ret);
    }
}
