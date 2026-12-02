// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.util.ArrayList;
import java.util.List;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatcher;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.ConstructorInterceptPoint;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.v2.InstanceMethodsInterceptV2Point;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.ClassInstanceMethodsEnhancePluginDefineV2;
import org.apache.skywalking.apm.agent.core.plugin.match.ClassMatch;
import org.apache.skywalking.apm.agent.core.plugin.match.NameMatch;

import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.named;
import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.takesArguments;
import static org.apache.skywalking.apm.agent.core.plugin.bytebuddy.ArgumentTypeNameMatch.takesArgumentWithType;

public class EventInstrumentation extends ClassInstanceMethodsEnhancePluginDefineV2 {
    @Override
    protected ClassMatch enhanceClass() {
        return NameMatch.byName("org.springframework.context.event.SimpleApplicationEventMulticaster");
    }

    @Override
    public ConstructorInterceptPoint[] getConstructorsInterceptPoints() {
        return null;
    }

    @Override
    public InstanceMethodsInterceptV2Point[] getInstanceMethodsInterceptV2Points() {
        List<InstanceMethodsInterceptV2Point> points = new ArrayList<>(3);
        if (EventPluginConfig.publishEnabled()) {
            points.add(point(named("multicastEvent").and(takesArguments(2))
                .and(takesArgumentWithType(0, "org.springframework.context.ApplicationEvent"))
                .and(takesArgumentWithType(1, "org.springframework.core.ResolvableType")), "EventPublishInterceptor"));
        }
        if (EventPluginConfig.dispatchEnabled()) {
            if (EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE) {
                // Resolve the listener collection once per event, then use lightweight wrappers.
                // This avoids one V2 MethodDelegation bridge (and MethodInvocationContext allocation)
                // for every listener when no active trace exists.
                points.add(point(named("getApplicationListeners").and(takesArguments(2))
                    .and(takesArgumentWithType(0, "org.springframework.context.ApplicationEvent"))
                    .and(takesArgumentWithType(1, "org.springframework.core.ResolvableType")), "EventListenerWrapInterceptor"));
            } else {
                // Intercept inside the error handler so listener exceptions can be observed.
                points.add(point(named("doInvokeListener").and(takesArguments(2))
                    .and(takesArgumentWithType(0, "org.springframework.context.ApplicationListener"))
                    .and(takesArgumentWithType(1, "org.springframework.context.ApplicationEvent")), "EventListenerInterceptor"));
            }
        }
        return points.toArray(new InstanceMethodsInterceptV2Point[0]);
    }

    private static InstanceMethodsInterceptV2Point point(final ElementMatcher<MethodDescription> matcher, final String interceptor) {
        return new InstanceMethodsInterceptV2Point() {
            @Override
            public ElementMatcher<MethodDescription> getMethodsMatcher() {
                return matcher;
            }

            @Override
            public String getMethodsInterceptorV2() {
                return "io.github.suyanhj.skywalking.event." + interceptor;
            }

            @Override
            public boolean isOverrideArgs() {
                return false;
            }
        };
    }
}
