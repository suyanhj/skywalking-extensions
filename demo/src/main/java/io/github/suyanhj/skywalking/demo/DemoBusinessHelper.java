// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;

public final class DemoBusinessHelper {
    private DemoBusinessHelper() {}
    public static int[] calculate(int count) { return new int[] {count + 1, TraceContext.spanId()}; }
    public static int[] calculate(long count) { return new int[] {(int) count + 2, TraceContext.spanId()}; }
    public static String format(String text) { return text.toUpperCase(java.util.Locale.ROOT); }
}
