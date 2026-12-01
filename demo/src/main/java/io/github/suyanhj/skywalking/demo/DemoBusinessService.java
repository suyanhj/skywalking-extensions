// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.stereotype.Service;

@Service
public class DemoBusinessService {
    private final DemoBusinessFlow flow;

    public DemoBusinessService(DemoBusinessFlow flow) {
        this.flow = flow;
    }

    public Map<String, Object> execute(int count) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("serviceSpanId", TraceContext.spanId());
        int[] first = DemoBusinessHelper.calculate(count);
        int[] second = DemoBusinessHelper.calculate((long) count);
        result.put("value", first[0] + second[0] + DemoBusinessHelper.format("synthetic").length());
        result.put("intSpanId", first[1]);
        result.put("longSpanId", second[1]);
        result.put("description", new DemoBusinessProbe().describe((long) count, "synthetic",
            java.util.Arrays.asList("a", "b"), true, 1, 2));
        result.put("order", flow.process(count));
        return result;
    }
}
