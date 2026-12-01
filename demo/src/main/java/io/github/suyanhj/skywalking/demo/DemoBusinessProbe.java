// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.List;

/** Synthetic instance method for native Customize Enhance and scalar Tag verification. */
public final class DemoBusinessProbe {
    public String describe(Long count, String label, List<String> items, boolean active, int... values) {
        return label + ":" + count + ":" + items.size() + ":" + active + ":" + values.length;
    }
}
