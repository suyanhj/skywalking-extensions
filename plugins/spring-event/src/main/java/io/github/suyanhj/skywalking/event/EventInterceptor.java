// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;

public class EventInterceptor implements InstanceMethodsAroundInterceptorV2 {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        boolean dispatch = "multicastEvent".equals(method.getName());
        String event = EventMetadata.eventType(args[dispatch ? 0 : 1]);
        String listener = dispatch ? null : EventMetadata.listener(args[0]);
        String operation = dispatch ? "SpringEvent/publish/" + event : "SpringEvent/listener/" + listener;
        AbstractSpan span = ContextManager.createLocalSpan(operation);
        // Per-invocation state: nested and concurrent callbacks cannot overwrite each other.
        context.setContext(span);
        span.tag("event.type", event);
        if (listener != null) {
            span.tag("event.listener", listener);
        }
    }

    @Override
    public Object afterMethod(EnhancedInstance instance, Method method, Object[] args,
                              Class<?>[] types, Object ret, MethodInvocationContext context) {
        AbstractSpan span = (AbstractSpan) context.getContext();
        if (span != null) {
            ContextManager.stopSpan(span);
        }
        return ret;
    }

    @Override
    public void handleMethodException(EnhancedInstance instance, Method method, Object[] args,
                                      Class<?>[] types, Throwable error, MethodInvocationContext context) {
        AbstractSpan span = (AbstractSpan) context.getContext();
        if (span != null) {
            span.errorOccurred();
            span.log(error);
        }
    }
}
