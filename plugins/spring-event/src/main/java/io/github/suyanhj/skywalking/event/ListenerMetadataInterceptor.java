// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.InstanceConstructorInterceptor;

/** Agent 9.6 V2 instrumentation uses the native constructor interceptor API. */
public class ListenerMetadataInterceptor implements InstanceConstructorInterceptor {
    @Override
    public void onConstruct(EnhancedInstance instance, Object[] arguments) {
        if (!EventPluginConfig.Plugin.Springevent.ACTIVE) return;
        EventMetadata.capture(instance, arguments);
    }
}
