// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

public final class LegacyTransactionInterceptor extends TransactionInterceptor {
    @Override
    protected String phase(Object listener) {
        return EventMetadata.transactionPhase(listener);
    }
}
