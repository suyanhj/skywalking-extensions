// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.junit.Test;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.ApplicationListenerMethodAdapter;
import org.springframework.context.event.EventListener;

import static org.junit.Assert.assertEquals;

public class EventMetadataTest {
    public static class Payload {
        @Override
        public String toString() {
            throw new AssertionError("Payload content must not be read");
        }
    }

    public static class Handler {
        @EventListener
        public void receive(Payload payload) {
        }
    }

    public static class DirectListener implements ApplicationListener<ApplicationEvent> {
        @Override
        public void onApplicationEvent(ApplicationEvent event) {
        }
    }

    @Test
    public void resolvesPayloadTypeWithoutSerializingPayload() {
        assertEquals(Payload.class.getName(), EventMetadata.eventType(
            new PayloadApplicationEvent<>(this, new Payload())));
        String array = EventMetadata.eventType(new PayloadApplicationEvent<>(this, new Payload[0][0]));
        assertEquals(Payload.class.getName() + "[][]", array);
        org.junit.Assert.assertFalse(EventPluginConfig.accepts(EventMetadata.eventType(
            new PayloadApplicationEvent<>(this, new ApplicationEvent[0]))));
        assertEquals("int[]", EventMetadata.eventType(new PayloadApplicationEvent<>(this, new int[1])));
    }

    public static class EnhancedAdapter extends ApplicationListenerMethodAdapter implements EnhancedInstance {
        private Object metadata;
        EnhancedAdapter() throws Exception {
            super("handler", Handler.class, Handler.class.getMethod("receive", Payload.class));
        }
        @Override public Object getSkyWalkingDynamicField() { return metadata; }
        @Override public void setSkyWalkingDynamicField(Object metadata) { this.metadata = metadata; }
    }

    @Test
    public void resolvesAnnotatedAndDirectListeners() throws Exception {
        EnhancedAdapter adapter = new EnhancedAdapter();
        new ListenerMetadataInterceptor().onConstruct(adapter, new Object[]{
            "handler", Handler.class, Handler.class.getMethod("receive", Payload.class)});
        assertEquals(Handler.class.getName() + "#receive", EventMetadata.listener(adapter));
        Object otherPlugin = new Object();
        adapter.setSkyWalkingDynamicField(otherPlugin);
        new ListenerMetadataInterceptor().onConstruct(adapter, new Object[]{
            "handler", Handler.class, Handler.class.getMethod("receive", Payload.class)});
        org.junit.Assert.assertSame(otherPlugin, adapter.getSkyWalkingDynamicField());
        assertEquals(DirectListener.class.getName() + "#onApplicationEvent",
            EventMetadata.listener(new DirectListener()));
    }
}
