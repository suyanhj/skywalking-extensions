// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatcher;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.ConstructorInterceptPoint;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.v2.InstanceMethodsInterceptV2Point;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.ClassInstanceMethodsEnhancePluginDefineV2;
import org.apache.skywalking.apm.agent.core.plugin.match.ClassMatch;
import org.apache.skywalking.apm.agent.core.plugin.match.MultiClassNameMatch;

import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.named;
import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.takesArguments;
import static org.apache.skywalking.apm.agent.core.plugin.bytebuddy.ArgumentTypeNameMatch.takesArgumentWithType;

public class ModernTransactionInstrumentation extends ClassInstanceMethodsEnhancePluginDefineV2 {
    @Override
    protected ClassMatch enhanceClass() {
        return MultiClassNameMatch.byMultiClassMatch("org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter", "org.springframework.transaction.event.TransactionalApplicationListenerAdapter");
    }

    @Override
    protected String[] witnessClasses() {
        return new String[] {"org.springframework.transaction.event.TransactionalApplicationListener"};
    }

    @Override
    public ConstructorInterceptPoint[] getConstructorsInterceptPoints() {
        return null;
    }

    @Override
    public InstanceMethodsInterceptV2Point[] getInstanceMethodsInterceptV2Points() {
        if (!EventPluginConfig.transactionalEnabled()) return null;
        return new InstanceMethodsInterceptV2Point[] {
            point(named("processEvent").and(takesArguments(1))
                .and(takesArgumentWithType(0, "org.springframework.context.ApplicationEvent")))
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
                return "io.github.suyanhj.skywalking.event.ModernTransactionInterceptor";
            }

            @Override
            public boolean isOverrideArgs() {
                return false;
            }
        };
    }
}
