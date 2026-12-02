// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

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

public class PoolInstrumentation extends ClassInstanceMethodsEnhancePluginDefineV2 {
    @Override
    protected ClassMatch enhanceClass() {
        return NameMatch.byName("org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor");
    }

    @Override
    public ConstructorInterceptPoint[] getConstructorsInterceptPoints() {
        return null;
    }

    @Override
    public InstanceMethodsInterceptV2Point[] getInstanceMethodsInterceptV2Points() {
        return new InstanceMethodsInterceptV2Point[] {
            point(named("createQueue").and(takesArguments(int.class))),
            point(named("initializeExecutor").and(takesArguments(2))
                .and(takesArgumentWithType(0, "java.util.concurrent.ThreadFactory"))
                .and(takesArgumentWithType(1, "java.util.concurrent.RejectedExecutionHandler")))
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
                return "io.github.suyanhj.skywalking.threadpool.PoolInterceptor";
            }

            @Override
            public boolean isOverrideArgs() {
                return false;
            }
        };
    }
}
