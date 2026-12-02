// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.springframework.transaction.event.TransactionalApplicationListener;
import org.springframework.transaction.event.TransactionPhase;

public final class ModernTransactionInterceptor extends TransactionInterceptor {
    static String readPhase(Object listener) {
        try {
            TransactionPhase phase = ((TransactionalApplicationListener<?>) listener).getTransactionPhase();
            return phase == null ? "unknown" : phase.name();
        } catch (RuntimeException | LinkageError ignored) {
            return "unknown";
        }
    }

    @Override
    protected String phase(Object listener) {
        return readPhase(listener);
    }
}
