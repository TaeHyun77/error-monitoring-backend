package com.errormonitor.server.loki;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// 스트림별로 나뉘어 오는 query_range 결과를 하나로 합쳐 시간순으로 돌려준다
@Component
public class LokiClient {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final RestClient restClient;

    public LokiClient(LokiProperties properties, RestClient.Builder builder) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(TIMEOUT);
        requestFactory.setReadTimeout(TIMEOUT);
        this.restClient = builder
                .baseUrl(properties.getUrl())
                .requestFactory(requestFactory)
                .build();
    }

    // start 포함, end 제외 (나노초). 오래된 로그부터 최대 limit건
    public List<LokiLogEntry> query(String logQl, long startNanos, long endNanos, int limit) {
        JsonNode body = restClient.get()
                // LogQL의 중괄호가 URI 템플릿으로 해석되지 않도록 변수로 넘겨 인코딩한다
                .uri(uri -> uri.path("/loki/api/v1/query_range")
                        .queryParam("query", "{query}")
                        .queryParam("start", startNanos)
                        .queryParam("end", endNanos)
                        .queryParam("limit", limit)
                        .queryParam("direction", "forward")
                        .build(logQl))
                .retrieve()
                .body(JsonNode.class);

        List<LokiLogEntry> entries = new ArrayList<>();
        if (body == null) {
            return entries;
        }
        for (JsonNode stream : body.path("data").path("result")) {
            String service = stream.path("stream").path("service").asText(null);
            for (JsonNode value : stream.path("values")) {
                entries.add(new LokiLogEntry(Long.parseLong(value.get(0).asText()), service, value.get(1).asText()));
            }
        }
        entries.sort(Comparator.comparingLong(LokiLogEntry::getTimestampNanos));
        return entries;
    }
}
