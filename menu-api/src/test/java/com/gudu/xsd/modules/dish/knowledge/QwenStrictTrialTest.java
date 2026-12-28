package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenStrictTrialTest {
    @TempDir Path dir;

    // 手工标注两行的语义，模拟响应不读取评分器的期望集合。
    private static final List<String> LABELS = List.of(
            "无关 明示", "等义 无关", "无关 无关", "等义 反证",
            "明示 无关", "无关 等义", "无关 无关", "明示 反证",
            "明示 无关", "无关 明示", "等义 无关", "无关 等义",
            "无关 无关", "无关 无关", "明示 反证", "等义 反证");

    private String invoke(String action, Map<String,String> env, QwenAnswerTrial.Transport transport)
            throws Exception {
        return QwenPromptComparison.invoke(action, env, dir.resolve("prior"), transport);
    }

    private Map<String,String> grant() throws Exception {
        var plan = SemanticFixture.JSON.readTree(invoke("--strict-plan", Map.of(), b -> fail("预检外发")));
        assertEquals(16, plan.get("requests").intValue());
        assertEquals(4505600, plan.get("nano").longValue());
        assertTrue(plan.get("maxBytes").intValue() <= 896);
        return new HashMap<>(Map.of("DASHSCOPE_API_KEY", "test-placeholder",
                "GUDU_STRICT_ID", UUID.randomUUID().toString(),
                "GUDU_STRICT_SHA256", plan.get("fingerprint").textValue(),
                "GUDU_STRICT_MAX_NANO", "4505600"));
    }

    private static QwenAnswerTrial.Response response(String tags) throws java.io.IOException {
        return new QwenAnswerTrial.Response(200, SemanticFixture.envelope(
                SemanticFixture.JSON.writeValueAsString(Map.of("labels", tags.split(" ")))));
    }

    @Test void precheckIsReadOnlyAndIgnoresLegacyGrants() throws Exception {
        var auth = grant();
        for (String field : auth.keySet()) {
            var bad = new HashMap<>(auth);
            bad.put(field, switch (field) {
                case "GUDU_STRICT_SHA256" -> QwenPromptComparison.ALIGNED_HASH;
                case "GUDU_STRICT_MAX_NANO" -> "4505601";
                default -> "";
            });
            assertThrows(IllegalArgumentException.class, () -> invoke("--strict", bad, b -> fail(field)));
        }
        try (var files = Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    @Test void strictLengthMirrorsCandidates() throws Exception {
        var rows = new TreeMap<Integer,String>();
        rows.put(17, "洗净姜");
        rows.put(2, "加入姜");
        rows.put(12, "拌匀");
        var body = QwenStrictPrompt.body("拌匀", rows);
        var request = SemanticFixture.JSON.readTree(body);
        var limit = request.at("/response_format/json_schema/schema/properties/labels");
        assertEquals(3, limit.get("minItems").intValue());
        assertEquals(3, limit.get("maxItems").intValue());
        var data = SemanticFixture.JSON.readTree(request.at("/messages/1/content").textValue());
        assertEquals(2, data.at("/rows/0/id").intValue());
        rows.put(16, "姜".repeat(100));
        assertThrows(IllegalArgumentException.class, () -> QwenStrictPrompt.body("拌匀", rows));
    }

    @Test void strictSchemaAndOriginalInputsAreVerifiedOnEveryRequest() throws Exception {
        var samples = new ArrayList<>(QwenJointCases.all().subList(4, 12));
        samples.addAll(QwenScopeCases.all());
        var sent = new AtomicInteger();
        var auth = grant();
        var prompts = new HashSet<String>();
        var report = SemanticFixture.JSON.readTree(invoke("--strict", auth, body -> {
            int index = sent.getAndIncrement();
            var s = samples.get(index);
            var ids = QwenJointTrial.rows(s, false);
            var request = (ObjectNode) SemanticFixture.JSON.readTree(body);
            var baseline = (ObjectNode) SemanticFixture.JSON.readTree(QwenStepPrompt.body(s.action(), ids));
            assertTrue(Recipe.bytes(body) + 128 <= 1024);
            var format = request.remove("response_format");
            assertEquals("json_schema", format.path("type").asText());
            assertTrue(format.at("/json_schema/strict").asBoolean());
            var schema = format.at("/json_schema/schema");
            assertEquals("object", schema.path("type").asText());
            assertEquals(SemanticFixture.JSON.valueToTree(List.of("labels")), schema.path("required"));
            assertEquals(1, schema.path("properties").size());
            assertTrue(schema.get("additionalProperties").isBoolean());
            assertFalse(schema.get("additionalProperties").asBoolean());
            var labels = schema.at("/properties/labels");
            assertEquals("array", labels.get("type").asText());
            assertEquals(ids.size(), labels.get("minItems").intValue());
            assertEquals(ids.size(), labels.get("maxItems").intValue());
            var allowed = new HashSet<String>();
            labels.at("/items/enum").forEach(t -> allowed.add(t.textValue()));
            assertEquals(Set.of("无关","明示","等义","反证"), allowed);
            assertEquals("string", labels.at("/items/type").asText());
            assertEquals(0.0, request.remove("temperature").doubleValue());
            baseline.remove("response_format");
            var rules = ((ObjectNode)request.at("/messages/0")).remove("content").textValue();
            assertFalse(rules.contains(s.id()) || rules.contains(s.action()));
            prompts.add(rules);
            ((ObjectNode)baseline.at("/messages/0")).remove("content");
            assertEquals(baseline, request, s.id());
            return response(LABELS.get(index));
        }));
        assertEquals(1, prompts.size());
        assertEquals("PASS", report.get("status").asText());
        assertEquals(16, sent.get());
        assertEquals(16 * 56000, report.get("nano").longValue());
        assertThrows(IllegalStateException.class, () -> invoke("--strict", grant(), b -> fail("重复执行")));
    }

    @ParameterizedTest
    @CsvSource({
            "0,反证 明示,8,DEV_FAILED", "5,反证 等义,8,DEV_FAILED",
            "6,无关 等义,8,DEV_FAILED", "3,无关 无关,8,DEV_FAILED",
            "7,无关 反证,8,DEV_FAILED", "8,无关 明示,16,HOLDOUT_FAILED",
            "14,无关 无关,16,HOLDOUT_FAILED", "15,无关 无关,16,HOLDOUT_FAILED"
    })
    void singleWrongDecisionBlocksThatStage(int fault, String wrong, int calls, String status) throws Exception {
        var sent = new AtomicInteger();
        var report = SemanticFixture.JSON.readTree(invoke("--strict", grant(), body -> {
            int i = sent.getAndIncrement();
            return response(i == fault ? wrong : LABELS.get(i));
        }));
        assertEquals(calls, sent.get());
        assertEquals(status, report.path("status").asText());
        assertEquals(calls, report.path("rows").size());
        if (fault == 6) {
            assertEquals(2, report.at("/rows/6/selected/0").intValue());
            assertEquals("WRONG_CITATION", report.at("/rows/6/assessment/reason").asText());
        }
    }

    @ParameterizedTest
    @CsvSource({"structure,56000","usage,281600","stop,56000"})
    void interruptedReplyNeverFallsBack(String mode, long amount) throws Exception {
        var sent = new AtomicInteger();
        var report = SemanticFixture.JSON.readTree(invoke("--strict", grant(), body -> {
            sent.incrementAndGet();
            if (mode.equals("usage")) return new QwenAnswerTrial.Response(200, "{}");
            if (mode.equals("stop")) Files.createFile(dir.resolve("qwen-strict-check/STOP"));
            return response(mode.equals("structure") ? "无关 明示 多余" : "无关 明示");
        }));
        assertEquals("INTERRUPTED", report.path("status").asText());
        assertEquals(1, sent.get());
        assertEquals(amount, report.get("nano").longValue());
        assertEquals("INVALID", report.at("/rows/0/assessment/reason").asText());
        assertTrue(report.at("/rows/0/selected").isEmpty());
        if (mode.equals("structure")) assertEquals("COUNT", report.at("/rows/0/diagnostic/reason").asText());
        if (mode.equals("stop")) assertTrue(report.at("/rows/0/diagnostic").isEmpty());
    }

    @Test void previousStrictFailureKeepsTheRawScoreAndExposesBothMissedConflicts() throws Exception {
        // 本轮八次已结算响应的脱敏标签，不依赖开发机上的账本或凭据。
        var recorded = List.of("无关 明示", "等义 无关", "无关 无关", "无关 反证",
                "无关 无关", "无关 明示", "无关 反证", "反证 反证");
        var reasons = List.of("MATCH", "MATCH", "MATCH", "MISSED_CONFLICT",
                "MISSED_SUPPORT", "RELATION_ONLY", "MATCH", "MISSED_CONFLICT");
        var sent = new AtomicInteger();
        var report = SemanticFixture.JSON.readTree(invoke("--strict", grant(),
                body -> response(recorded.get(sent.getAndIncrement()))));
        assertEquals(8, sent.get());
        assertEquals("DEV_FAILED", report.path("status").asText());
        int raw = 0, relations = 0, passed = 0;
        for (int i = 0; i < 8; i++) {
            var row = report.path("rows").get(i);
            assertEquals(reasons.get(i), row.at("/assessment/reason").asText(), row.get("id").asText());
            if (row.get("correct").asBoolean()) raw++;
            if (row.get("relationMatched").asBoolean()) relations++;
            if (row.at("/assessment/passed").asBoolean()) passed++;
        }
        assertEquals(7, raw);
        assertEquals(4, relations);
        assertEquals(5, passed);
    }
}
