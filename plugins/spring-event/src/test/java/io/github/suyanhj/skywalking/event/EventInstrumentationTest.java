// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.dependencies.net.bytebuddy.description.method.MethodDescription;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.v2.InstanceMethodsInterceptV2Point;
import org.junit.Test;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

import static org.junit.Assert.assertEquals;

public class EventInstrumentationTest {
    @Test
    public void matchesOneDispatchOverloadAndOneListenerExecution() {
        InstanceMethodsInterceptV2Point[] points = new EventInstrumentation().getInstanceMethodsInterceptV2Points();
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
    }
}
