package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 固定的百炼原生重排协议，仅供离线隔离评测装配。 */
final class QwenRerank {
    static final String MODEL = "qwen3-rerank";
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Reply(List<Double> scores, int input) {}

    private QwenRerank() {}

    static String body(String action, List<String> steps) {
        if (!QwenEvidence.safe(action, 12) || steps == null || steps.size() < 2 || steps.size() > 20)
            throw new IllegalArgumentException("合成重排输入无效");
        for (String step : steps) {
            if (!QwenEvidence.safe(step, 120)) throw new IllegalArgumentException("合成候选无效");
        }
        var input = new java.util.LinkedHashMap<String, Object>();
        input.put("query", action);
        input.put("documents", List.copyOf(steps));
        var parameters = new java.util.LinkedHashMap<String, Object>();
        parameters.put("top_n", steps.size());
        parameters.put("return_documents", false);
        var request = new java.util.LinkedHashMap<String, Object>();
        request.put("model", MODEL);
        request.put("input", input);
        request.put("parameters", parameters);
        String encoded = encode(request);
        int queryBytes = action.getBytes(StandardCharsets.UTF_8).length;
        int documentBytes = steps.stream().mapToInt(step -> step.getBytes(StandardCharsets.UTF_8).length).sum();
        if ((long) queryBytes * steps.size() + documentBytes + 128 > 1024
                || encoded.getBytes(StandardCharsets.UTF_8).length + 128 > 1024)
            throw new IllegalArgumentException("合成重排请求超长");
        return encoded;
    }

    static Reply parse(int status, String response, int count) {
        Reply unknown = new Reply(null, -1);
        if (status != 200 || response == null || response.length() > 65536 || count < 2 || count > 20)
            return unknown;
        try {
            JsonNode root = JSON.readTree(response);
            if (root == null || !root.isObject()) return unknown;
            JsonNode usage = root.path("usage");
            int tokens = integer(usage.path("total_tokens"));
            if (!usage.isObject() || tokens <= 0 || tokens > 1024) return unknown;
            Reply invalid = new Reply(null, tokens);
            if (!keysOnly(root, Set.of("output", "usage", "request_id"))
                    || !root.path("output").isObject() || !keysOnly(root.path("output"), Set.of("results"))
                    || !root.path("output").path("results").isArray()
                    || root.path("output").path("results").size() != count) return invalid;

            var scores = new ArrayList<Double>(java.util.Collections.nCopies(count, null));
            JsonNode results = root.path("output").path("results");
            for (JsonNode result : results) {
                if (!result.isObject() || !keysOnly(result, Set.of("index", "relevance_score"))) return invalid;
                int index = integer(result.path("index"));
                JsonNode value = result.path("relevance_score");
                if (index < 0 || index >= count || scores.get(index) != null || !value.isNumber()) return invalid;
                double score = value.doubleValue();
                if (!Double.isFinite(score) || score < 0.0 || score > 1.0) return invalid;
                scores.set(index, score);
            }
            if (scores.stream().anyMatch(java.util.Objects::isNull)) return invalid;
            return new Reply(List.copyOf(scores), tokens);
        } catch (Exception e) {
            return unknown;
        }
    }

    private static boolean keysOnly(JsonNode node, Set<String> allowed) {
        var fields = node.fieldNames();
        while (fields.hasNext()) if (!allowed.contains(fields.next())) return false;
        return true;
    }

    private static int integer(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() ? node.intValue() : -1;
    }

    private static String encode(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalArgumentException("请求编码失败"); }
    }
}
