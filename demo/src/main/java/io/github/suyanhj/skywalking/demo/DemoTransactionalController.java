// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** An isolated synchronous event context with synthetic transaction synchronization, not a database. */
@RestController
public class DemoTransactionalController {
    public static final class TxEvent extends ApplicationEvent {
        TxEvent(Object source) {
            super(source);
        }
    }

    public static class Probe {
        int calls;

        @TransactionalEventListener
        public void afterCommit(TxEvent event) {
            calls++;
        }
    }

    @PostMapping("/demo/events/transactional")
    public Map<String, Object> transactional(@RequestParam(defaultValue = "true") boolean commit) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traceId", TraceContext.traceId());
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(Probe.class);
            context.refresh();
            Probe probe = context.getBean(Probe.class);
            context.publishEvent(new TxEvent(this));
            result.put("withoutTransaction", probe.calls);
            TransactionSynchronizationManager.setActualTransactionActive(true);
            TransactionSynchronizationManager.initSynchronization();
            try {
                context.publishEvent(new TxEvent(this));
                result.put("beforeCompletion", probe.calls);
                TransactionSynchronizationUtils.invokeAfterCompletion(
                    TransactionSynchronizationManager.getSynchronizations(),
                    commit ? TransactionSynchronization.STATUS_COMMITTED : TransactionSynchronization.STATUS_ROLLED_BACK);
                result.put("afterCompletion", probe.calls);
                result.put("committed", commit);
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        }
        return result;
    }
}
