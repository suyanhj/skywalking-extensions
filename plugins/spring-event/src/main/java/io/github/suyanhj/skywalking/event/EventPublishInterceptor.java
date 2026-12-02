// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.MethodInvocationContext;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;

public final class EventPublishInterceptor extends EventInterceptor {
    @Override
    public void beforeMethod(EnhancedInstance instance, Method method, Object[] args,
                             Class<?>[] types, MethodInvocationContext context) {
        if (!EventPluginConfig.publishEnabled() || !canTrace()) return;
        EventMetadata.EventType event = EventMetadata.event(args[0]);
        if (!event.accepted) return;
        start(event.operation, event, null, ComponentsDefine.SPRING_ANNOTATION, context);
    }
}
