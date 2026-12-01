// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.concurrent.CountDownLatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class DemoEvents implements ApplicationListener<DemoEvents.Event> {
    private static final Logger LOG = LoggerFactory.getLogger(DemoEvents.class);
    private final DemoWork work;
    private final ApplicationEventPublisher publisher;

    public DemoEvents(DemoWork work, ApplicationEventPublisher publisher) {
        this.work = work;
        this.publisher = publisher;
    }

    public static class Event extends ApplicationEvent {
        final String mode;
        final TraceObservations observations = new TraceObservations();
        final CountDownLatch done;

        Event(Object source, String mode) {
            super(source);
            this.mode = mode;
            this.done = new CountDownLatch("nested".equals(mode) ? 3 : 2);
        }
    }

    public static class Child extends ApplicationEvent {
        final CountDownLatch done;
        final TraceObservations observations;

        Child(Object source, CountDownLatch done, TraceObservations observations) {
            super(source);
            this.done = done;
            this.observations = observations;
        }
    }

    @Override
    public void onApplicationEvent(Event event) {
        try {
            event.observations.record(event.getClass().getName(), "DemoEvents#onApplicationEvent");
            work.repeated();
        } finally {
            event.done.countDown();
        }
    }

    @EventListener
    public void handle(Event event) {
        try {
            event.observations.record(event.getClass().getName(), "DemoEvents#handle");
            LOG.info("Synthetic event listener: {}", event.mode);
            work.task(10);
            if ("nested".equals(event.mode)) {
                publisher.publishEvent(new Child(this, event.done, event.observations));
            }
            if ("error".equals(event.mode)) {
                work.failure();
            }
        } finally {
            event.done.countDown();
        }
    }

    @EventListener
    public void handleChild(Child event) {
        try {
            event.observations.record(event.getClass().getName(), "DemoEvents#handleChild");
            work.repeated();
        } finally {
            event.done.countDown();
        }
    }
}
