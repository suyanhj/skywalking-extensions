// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.v2.InstanceMethodsInterceptV2Point;
import org.junit.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.event.AbstractApplicationEventMulticaster;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.core.ResolvableType;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EventInstrumentationTest {
    @Test
    public void defaultModeInterceptsEachListener() throws Exception {
        boolean previous = EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE;
        try {
            EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE = false;
            InstanceMethodsInterceptV2Point[] points = new EventInstrumentation().getInstanceMethodsInterceptV2Points();
            assertEquals(2, points.length);
            int dispatch = 0;
            int listener = 0;
            for (Method method : SimpleApplicationEventMulticaster.class.getDeclaredMethods()) {
                MethodDescription description = new MethodDescription.ForLoadedMethod(method);
                if (points[0].getMethodsMatcher().matches(description)) {
                    dispatch++;
                    assertEquals(2, method.getParameterCount());
                }
                if (points[1].getMethodsMatcher().matches(description)) {
                    listener++;
                    assertEquals("doInvokeListener", method.getName());
                }
            }
            assertEquals(1, dispatch);
            assertEquals(1, listener);
        } finally {
            EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE = previous;
        }
    }

    @Test
    public void activeOnlyInterceptsResolvedListenerCollectionOnce() throws Exception {
        boolean previous = EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE;
        try {
            EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE = true;
            InstanceMethodsInterceptV2Point[] points = new EventInstrumentation().getInstanceMethodsInterceptV2Points();
            assertEquals(2, points.length);
            Method method = AbstractApplicationEventMulticaster.class.getDeclaredMethod(
                "getApplicationListeners", ApplicationEvent.class, ResolvableType.class);
            MethodDescription description = new MethodDescription.ForLoadedMethod(method);
            assertTrue(points[1].getMethodsMatcher().matches(description));
            Method perListener = SimpleApplicationEventMulticaster.class.getDeclaredMethod(
                "doInvokeListener", org.springframework.context.ApplicationListener.class, ApplicationEvent.class);
            assertFalse(points[1].getMethodsMatcher().matches(new MethodDescription.ForLoadedMethod(perListener)));
        } finally {
            EventPluginConfig.Plugin.Springevent.TRACE_ONLY_ACTIVE = previous;
        }
    }
}
