// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceConstructorInterceptor;

public final class ProgrammaticMetadataInterceptor implements InstanceConstructorInterceptor {
    private static final java.util.function.Function<Object, String> PHASE = ModernTransactionInterceptor::readPhase;

    @Override
    public void onConstruct(EnhancedInstance instance, Object[] arguments) {
        if (EventPluginConfig.Plugin.Springevent.ACTIVE) EventMetadata.captureProgrammatic(instance, arguments, PHASE);
    }
}
