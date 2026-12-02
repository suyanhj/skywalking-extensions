// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;
import org.apache.skywalking.apm.agent.core.boot.ServiceManager;
import org.apache.skywalking.apm.agent.core.context.status.StatusCheckService;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.agent.core.context.trace.NoopSpan;
import org.apache.skywalking.apm.agent.core.context.tag.AbstractTag;
import org.apache.skywalking.apm.agent.core.context.tag.Tags;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.InstanceMethodsAroundInterceptorV2;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;

public class EventInterceptor implements InstanceMethodsAroundInterceptorV2 {
    private static final AbstractTag<String> EVENT_TYPE = Tags.ofKey("event.type");
    private static final AbstractTag<String> EVENT_LISTENER = Tags.ofKey("event.listener");
    private static final AbstractTag<String> TRANSACTION_PHASE = Tags.ofKey("event.transaction_phase");
    private static final AbstractTag<String> ERROR_KIND = Tags.ofKey("error.kind");
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        if (!EventPluginConfig.Plugin.Springevent.ACTIVE) return;
        if (ContextManager.isActive()) {
            // IgnoredTracerContext reports -1; do not confuse a real span ID of 0
            // (or the span-limit NoopSpan ID) with an unsampled context.
            if (ContextManager.getSpanId() == -1) return;
        } else if (EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE) {
            return;
        }
        boolean dispatch = "multicastEvent".equals(method.getName());
        if (dispatch && !EventPluginConfig.Plugin.Springevent.TRACE_PUBLISH) return;
        boolean transactionCallback = "processEvent".equals(method.getName());
        Object listenerObject = transactionCallback ? instance : dispatch ? null : args[0];
        boolean transactional = EventMetadata.transactional(listenerObject);
        if (transactionCallback && !transactional) return;
        if (transactional && !EventPluginConfig.Plugin.Springevent.TRACE_TRANSACTIONAL) return;
        if (transactional && !transactionCallback && !EventPluginConfig.Plugin.Springevent.TRACE_TRANSACTIONAL_DISPATCH) return;
        if (!dispatch && !transactional && !EventPluginConfig.Plugin.Springevent.TRACE_LISTENER) return;
        EventMetadata.Metadata listener = listenerObject == null ? null : EventMetadata.listenerMetadata(listenerObject);
        if (listener != null && !listener.accepted) return;
        EventMetadata.EventType event = EventMetadata.event(args[dispatch || transactionCallback ? 0 : 1]);
        if (!event.accepted) return;
        String operation = dispatch ? event.operation
            : transactionCallback ? listener.transactionProcessOperation
            : transactional ? listener.transactionDispatchOperation
            : listener.listenerOperation;
        AbstractSpan span = ContextManager.createLocalSpan(operation);
        // Per-invocation state: nested and concurrent callbacks cannot overwrite each other.
        context.setContext(span);
        // A newly ignored trace or span-limit NoopSpan still needs a matching stop.
        if (span instanceof NoopSpan) return;
        span.setComponent(transactional ? ComponentsDefine.SPRING_TX : ComponentsDefine.SPRING_ANNOTATION);
        span.tag(EVENT_TYPE, event.name);
        if (listener != null) {
            span.tag(EVENT_LISTENER, listener.listener);
        }
        if (transactional) {
            span.tag(TRANSACTION_PHASE, EventMetadata.transactionPhase(listenerObject));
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
