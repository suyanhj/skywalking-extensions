// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.junit.Test;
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
    }

    @Test
    public void resolvesAnnotatedAndDirectListeners() throws Exception {
        ApplicationListenerMethodAdapter adapter = new ApplicationListenerMethodAdapter(
            "handler", Handler.class, Handler.class.getMethod("receive", Payload.class));
        assertEquals(Handler.class.getName() + "#receive", EventMetadata.listener(adapter));
        assertEquals(DirectListener.class.getName() + "#onApplicationEvent",
            EventMetadata.listener(new DirectListener()));
    }
}
