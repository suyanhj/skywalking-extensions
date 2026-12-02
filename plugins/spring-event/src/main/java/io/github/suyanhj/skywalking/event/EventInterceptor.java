// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.context.status.StatusCheckService;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.agent.core.context.trace.NoopSpan;
import org.apache.skywalking.apm.agent.core.context.tag.AbstractTag;
import org.apache.skywalking.apm.agent.core.context.tag.Tags;
import org.apache.skywalking.apm.network.trace.component.Component;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;

public abstract class EventInterceptor implements InstanceMethodsAroundInterceptorV2 {
    private static final AbstractTag<String> EVENT_TYPE = Tags.ofKey("event.type");
    private static final AbstractTag<String> EVENT_LISTENER = Tags.ofKey("event.listener");
    private static final AbstractTag<String> TRANSACTION_PHASE = Tags.ofKey("event.transaction_phase");
    private static final AbstractTag<String> ERROR_KIND = Tags.ofKey("error.kind");
    static boolean canTrace() {
        if (!EventPluginConfig.Plugin.Springevent.ACTIVE) return false;
        if (ContextManager.isActive()) {
            return ContextManager.getSpanId() != -1;
        }
        return !EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE;
    }

    static AbstractSpan start(String operation, EventMetadata.EventType event, EventMetadata.Metadata listener,
                              Component component, MethodInvocationContext context) {
        AbstractSpan span = startSpan(operation, event, listener, component);
        context.setContext(span);
        return span instanceof NoopSpan ? null : span;
    }

    static AbstractSpan startSpan(String operation, EventMetadata.EventType event, EventMetadata.Metadata listener,
                                  Component component) {
        AbstractSpan span = ContextManager.createLocalSpan(operation);
        if (span instanceof NoopSpan) return span;
        span.setComponent(component);
        span.tag(EVENT_TYPE, event.name);
        if (listener != null) span.tag(EVENT_LISTENER, listener.listener);
        return span;
    }

    static void tagPhase(AbstractSpan span, String phase) {
        if (span != null) span.tag(TRANSACTION_PHASE, phase);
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
        if (span == null || span instanceof NoopSpan) return;
        recordException(span, error);
    }

    static void recordException(AbstractSpan span, Throwable error) {
        if (span == null || span instanceof NoopSpan) return;
        if (EventPluginConfig.Plugin.Springevent.LOG_EXCEPTION_DETAILS) {
            span.log(error);
        } else {
            span.tag(ERROR_KIND, error.getClass().getName());
            if (ServiceManager.INSTANCE.findService(StatusCheckService.class).isError(error)) {
                span.errorOccurred();
            }
        }
    }
}
