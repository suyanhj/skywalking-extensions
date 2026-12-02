// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;

public final class EventListenerInterceptor extends EventInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        if (!EventPluginConfig.dispatchEnabled() || !canTrace()) return;
        Object target = args[0];
        if (target == null) return;
        boolean transactional = EventMetadata.transactional(target);
        if (transactional) {
            if (!EventPluginConfig.transactionalEnabled()
                    || !EventPluginConfig.Plugin.Springevent.TRACE_TRANSACTIONAL_DISPATCH) return;
        } else if (!EventPluginConfig.Plugin.Springevent.TRACE_LISTENER) return;
        EventMetadata.Metadata listener = EventMetadata.listenerMetadata(target);
        if (!listener.accepted) return;
        EventMetadata.EventType event = EventMetadata.event(args[1]);
        if (!event.accepted) return;
        AbstractSpan span = start(transactional ? listener.transactionDispatchOperation : listener.listenerOperation,
            event, listener, transactional ? ComponentsDefine.SPRING_TX : ComponentsDefine.SPRING_ANNOTATION, context);
        if (transactional && span != null) tagPhase(span, EventMetadata.transactionPhase(target));
    }
}
