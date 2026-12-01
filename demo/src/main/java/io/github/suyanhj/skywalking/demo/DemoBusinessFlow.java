// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/** Demo business methods deliberately have no @Trace; YAML selects the actual methods. */
@Component
public class DemoBusinessFlow {
    private final ThreadPoolTaskExecutor executor;
    private final ApplicationContext context;
    private final RestTemplate http;

    public DemoBusinessFlow(@Qualifier("demoExecutor") ThreadPoolTaskExecutor executor, ApplicationContext context) {
        this.executor = executor;
        this.context = context;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.http = new RestTemplate(factory);
    }

    public Map<String, Object> process(int count) {
        validate(count);
        int total = calculateTotal(count);
        Map<?, ?> stock = queryStock(count);
        CompletableFuture<Map<String, Object>> settlement =
            CompletableFuture.supplyAsync(() -> settle(total), executor);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("available", stock.get("available"));
        result.put("remoteTraceId", stock.get("traceId"));
        try {
            result.put("settlement", settlement.get(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted demo settlement", e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Demo settlement failed", e);
        }
        return result;
    }

    public void validate(int count) {
        if (count < 1 || count > 10) {
            throw new IllegalArgumentException("count 1-10");
        }
    }

    public int calculateTotal(int count) {
        int subtotal = count * 100;
        return subtotal - discount(subtotal);
    }

    public int discount(int subtotal) {
        return subtotal >= 300 ? subtotal / 10 : 0;
    }

    public Map<?, ?> queryStock(int count) {
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        return http.getForObject("http://127.0.0.1:" + port + "/demo/business/stock?count={count}", Map.class, count);
    }

    public Map<String, Object> settle(int total) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("payable", total);
        result.put("reference", receipt(total));
        result.put("thread", Thread.currentThread().getName());
        result.put("traceId", TraceContext.traceId());
        result.put("spanId", TraceContext.spanId());
        return result;
    }

    public String receipt(int total) {
        try {
            Thread.sleep(30);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted demo receipt", e);
        }
        return "DEMO-" + total;
    }
}
