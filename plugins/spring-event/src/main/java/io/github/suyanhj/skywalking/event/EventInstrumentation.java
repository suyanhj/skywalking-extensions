// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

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
        return new InstanceMethodsInterceptV2Point[] {
            point(named("multicastEvent").and(takesArguments(2))
                .and(takesArgumentWithType(0, "org.springframework.context.ApplicationEvent"))
                .and(takesArgumentWithType(1, "org.springframework.core.ResolvableType"))),
            // Intercept inside the error handler so listener exceptions can be observed.
            point(named("doInvokeListener").and(takesArguments(2))
                .and(takesArgumentWithType(0, "org.springframework.context.ApplicationListener"))
                .and(takesArgumentWithType(1, "org.springframework.context.ApplicationEvent")))
        };
    }

    private static InstanceMethodsInterceptV2Point point(final ElementMatcher<MethodDescription> matcher) {
        return new InstanceMethodsInterceptV2Point() {
            @Override
            public ElementMatcher<MethodDescription> getMethodsMatcher() {
                return matcher;
            }

            @Override
            public String getMethodsInterceptorV2() {
                return "io.github.suyanhj.skywalking.event.EventInterceptor";
            }

            @Override
            public boolean isOverrideArgs() {
                return false;
            }
        };
    }
}
