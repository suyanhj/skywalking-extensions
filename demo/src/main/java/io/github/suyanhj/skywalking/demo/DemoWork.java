// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import org.apache.skywalking.apm.toolkit.trace.Trace;
import org.springframework.stereotype.Component;

@Component
public class DemoWork {
    @Trace(operationName = "Demo/repeated")
    public void repeated() {
        // A deterministic local span, no Redis/SQL infrastructure required.
    }

    @Trace(operationName = "Demo/task")
    public void task(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Trace(operationName = "Demo/failure")
    public void failure() {
        throw new IllegalStateException("Synthetic failure");
    }
}
