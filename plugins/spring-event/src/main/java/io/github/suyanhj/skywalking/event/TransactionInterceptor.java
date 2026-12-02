// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;

public abstract class TransactionInterceptor extends EventInterceptor {
    @Override
    public final void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                                   Class<?>[] types, MethodInvocationContext context) {
        if (!EventPluginConfig.transactionalEnabled() || !canTrace()) return;
        EventMetadata.Metadata listener = EventMetadata.listenerMetadata(instance);
        if (!listener.accepted) return;
        EventMetadata.EventType event = EventMetadata.event(args[0]);
        if (!event.accepted) return;
        AbstractSpan span = start(listener.transactionProcessOperation, event, listener, ComponentsDefine.SPRING_TX, context);
        if (span != null) tagPhase(span, phase(instance));
    }

    protected abstract String phase(Object listener);
}
