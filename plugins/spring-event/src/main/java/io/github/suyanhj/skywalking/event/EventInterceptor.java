// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.context.status.StatusCheckService;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;

public class EventInterceptor implements InstanceMethodsAroundInterceptorV2 {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        if (!EventPluginConfig.Plugin.Springevent.ACTIVE) return;
        if (EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE && !ContextManager.isActive()) return;
        boolean dispatch = "multicastEvent".equals(method.getName());
        if (dispatch && !EventPluginConfig.Plugin.Springevent.TRACE_PUBLISH) return;
        boolean transactionCallback = "processEvent".equals(method.getName());
        Object listenerObject = transactionCallback ? instance : dispatch ? null : args[0];
        boolean transactional = EventMetadata.transactional(listenerObject);
        if (transactionCallback && !transactional) return;
        if (transactional && !EventPluginConfig.Plugin.Springevent.TRACE_TRANSACTIONAL) return;
        if (transactional && !transactionCallback && !EventPluginConfig.Plugin.Springevent.TRACE_TRANSACTIONAL_DISPATCH) return;
        if (!dispatch && !transactional && !EventPluginConfig.Plugin.Springevent.TRACE_LISTENER) return;
        String event = EventMetadata.eventType(args[dispatch || transactionCallback ? 0 : 1]);
        if (!EventPluginConfig.accepts(event)) return;
        String listener = listenerObject == null ? null : EventMetadata.listener(listenerObject);
        if (listener != null && !EventPluginConfig.acceptsListener(listener)) return;
        String operation = dispatch ? "SpringEvent/publish/" + event
            : transactionCallback ? "SpringEvent/transactional/process/" + listener
            : transactional ? "SpringEvent/transactional/dispatch/" + listener
            : "SpringEvent/listener/" + listener;
        AbstractSpan span = ContextManager.createLocalSpan(operation);
        // Per-invocation state: nested and concurrent callbacks cannot overwrite each other.
        context.setContext(span);
        span.setComponent(transactional ? ComponentsDefine.SPRING_TX : ComponentsDefine.SPRING_ANNOTATION);
        span.tag("event.type", event);
        if (listener != null) {
            span.tag("event.listener", listener);
        }
        if (transactional) {
            span.tag("event.transaction_phase", EventMetadata.transactionPhase(listenerObject));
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
        if (span == null) return;
        if (EventPluginConfig.Plugin.Springevent.LOG_EXCEPTION_DETAILS) {
            span.log(error);
        } else {
            span.tag("error.kind", error.getClass().getName());
            if (ServiceManager.INSTANCE.findService(StatusCheckService.class).isError(error)) {
                span.errorOccurred();
            }
        }
    }
}
