// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/demo/traces")
public class TraceQueryController {
    private final URI oap;
    private final RestTemplate client;
    static final String QUERY = "query Trace($id: ID!) { queryTrace(traceId: $id) { spans { "
        + "traceId segmentId spanId parentSpanId refs { traceId parentSegmentId parentSpanId type } "
        + "serviceCode serviceInstanceName startTime endTime endpointName type peer component isError layer "
        + "tags { key value } logs { time data { key value } } } } }";

    public TraceQueryController(@Value("${DEMO_OAP_QUERY_URL:http://127.0.0.1:12800/graphql}") String url) {
        oap = URI.create(url);
        if (!"http".equals(oap.getScheme()) && !"https".equals(oap.getScheme())) {
            throw new IllegalArgumentException("OAP query URL must be HTTP(S)");
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(15000);
        client = new RestTemplate(factory);
    }

    @GetMapping("/{traceId}")
    public Map<?, ?> trace(@PathVariable("traceId") String id) {
        if (!id.matches("[A-Za-z0-9_.:-]{1,256}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid trace ID");
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("query", QUERY);
        request.put("variables", Collections.singletonMap("id", id));
        try {
            Map<?, ?> response = client.postForObject(oap, request, Map.class);
            if (response == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty OAP response");
            }
            return response;
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "OAP query failed", ex);
        }
    }
}
