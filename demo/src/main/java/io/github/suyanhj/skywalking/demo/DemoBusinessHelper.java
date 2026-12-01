// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

public final class DemoBusinessHelper {
    private DemoBusinessHelper() {}
    public static int calculate(int count) { return count + 1; }
    public static int calculate(long count) { return (int) count + 2; }
    public static String format(String text) { return text.toUpperCase(java.util.Locale.ROOT); }
}
