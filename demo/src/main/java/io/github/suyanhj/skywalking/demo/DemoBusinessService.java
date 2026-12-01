// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import org.springframework.stereotype.Service;

@Service
public class DemoBusinessService {
    public int execute(int count) {
        return DemoBusinessHelper.calculate(count) + DemoBusinessHelper.calculate((long) count)
            + DemoBusinessHelper.format("synthetic").length();
    }
}
