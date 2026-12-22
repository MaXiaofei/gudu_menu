package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
class BailianClient {
    private static final URI ENDPOINT =
            URI.create(
                    "https://dashscope.aliyuncs.com/api/v1/services/embeddings/multimodal-embedding/multimodal-embedding");
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private final ObjectMapper json;

    BailianClient(ObjectMapper json) {
        this.json = json;
    }

    record Reply(int status, int input, float[] vector) {}

    HttpRequest request(String text, String key) throws IOException {
        String body =
                json.writeValueAsString(
                        Map.of(
                                "model",
                                Recipe.MODEL,
                                "input",
                                Map.of("contents", List.of(Map.of("text", text))),
                                "parameters",
                                Map.of("dimension", Recipe.DIM)));
        return HttpRequest.newBuilder(ENDPOINT)
                .timeout(Duration.ofSeconds(6))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    Reply send(HttpRequest request) throws IOException, InterruptedException {
        var r = http.send(request, HttpResponse.BodyHandlers.ofString());
        return parse(r.statusCode(), r.body());
    }

    Reply parse(int status, String body) throws IOException {
        if (status != 200) return new Reply(status, -1, null);
        JsonNode root = json.readTree(body);
        JsonNode input = root.path("usage").path("input_tokens");
        int tokens = input.isIntegralNumber() && input.canConvertToInt() ? input.intValue() : -1;
        var bad = new Reply(status, tokens, null);
        JsonNode rows = root.path("output").path("embeddings");
        if (!rows.isArray()
                || rows.size() != 1
                || !rows.get(0).path("index").isIntegralNumber()
                || !rows.get(0).path("index").canConvertToInt()
                || rows.get(0).path("index").asInt(-1) != 0
                || !"text".equals(rows.get(0).path("type").asText("text"))
                || !Recipe.MODEL.equals(root.path("model").asText(Recipe.MODEL))) return bad;
        JsonNode data = rows.get(0).path("embedding");
        if (!data.isArray() || data.size() != Recipe.DIM) return bad;
        float[] v = new float[Recipe.DIM];
        double norm = 0;
        for (int i = 0; i < v.length; i++) {
            if (!data.get(i).isNumber()) return bad;
            v[i] = (float) data.get(i).asDouble();
            if (!Float.isFinite(v[i])) return bad;
            norm += (double) v[i] * v[i];
        }
        return norm == 0 ? bad : new Reply(status, tokens, v);
    }
}
