// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatcher;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.ConstructorInterceptPoint;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.v2.InstanceMethodsInterceptV2Point;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.v2.ClassInstanceMethodsEnhancePluginDefineV2;
import org.apache.skywalking.apm.agent.core.plugin.match.ClassMatch;
import org.apache.skywalking.apm.agent.core.plugin.match.NameMatch;

import static org.apache.skywalking.apm.dependencies.net.bytebuddy.matcher.ElementMatchers.takesArguments;
import static org.apache.skywalking.apm.agent.core.plugin.bytebuddy.ArgumentTypeNameMatch.takesArgumentWithType;

/** Capture constructor metadata once; no additional spans or changes to dispatch. */
public class ProgrammaticMetadataInstrumentation extends ClassInstanceMethodsEnhancePluginDefineV2 {
    @Override
    protected ClassMatch enhanceClass() {
        return NameMatch.byName("org.springframework.transaction.event.TransactionalApplicationListenerAdapter");
    }

    @Override
    public ConstructorInterceptPoint[] getConstructorsInterceptPoints() {
        if (!EventPluginConfig.metadataEnabled()) return null;
        return new ConstructorInterceptPoint[] {
            new ConstructorInterceptPoint() {
                @Override
                public ElementMatcher<MethodDescription> getConstructorMatcher() {
                    return takesArguments(1)
                        .and(takesArgumentWithType(0, "org.springframework.context.ApplicationListener"));
                }

                @Override
                public String getConstructorInterceptor() {
                    return "io.github.suyanhj.skywalking.event.ProgrammaticMetadataInterceptor";
                }
            }
        };
    }

    @Override
    public InstanceMethodsInterceptV2Point[] getInstanceMethodsInterceptV2Points() {
        return null;
    }
}
