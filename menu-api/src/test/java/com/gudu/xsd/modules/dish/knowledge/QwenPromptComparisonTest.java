package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenPromptComparisonTest {
    private static final String CAP = "6758400";
    @TempDir Path root;

    private Map<String, String> approved() {
        return Map.of("GUDU_COMPARE_ID", UUID.randomUUID().toString(),
                "GUDU_COMPARE_SHA256", QwenPromptComparison.FROZEN,
                "GUDU_COMPARE_MAX_NANO", CAP, "DASHSCOPE_API_KEY", "local-placeholder");
    }

    @Test void planIsFrozenAndDoesNotWrite() throws Exception {
        var plan = SemanticFixture.JSON.readTree(QwenPromptComparison.invoke("--plan", Map.of(), root,
                body -> fail("plan must not send")));
        assertEquals(24, plan.path("requests").asInt());
        assertEquals(6_758_400, plan.path("nano").asLong());
        assertEquals(QwenPromptComparison.FROZEN, plan.path("fingerprint").asText());
        try (var files = Files.list(root)) { assertEquals(0, files.count()); }
    }

    private static String correct(String body) throws IOException {
        var sample = sample(body);
        return SemanticFixture.reply(body, sample.relation(), sample.expected().toArray(Integer[]::new));
    }

    private static SemanticReplayCases.Sample sample(String body) throws IOException {
        JsonNode rows = SemanticFixture.JSON.readTree(body).path("messages").get(1).path("content");
        JsonNode parsed = SemanticFixture.JSON.readTree(rows.textValue()).path("rows");
        int number = parsed.get(0).path("id").asInt() / 10 % 1000;
        return QwenJointCases.all().get(number - 1);
    }

    private static String wrong(String body) throws IOException {
        var sample = sample(body);
        int position = sample.expected().contains(1) ? 2 : 1;
        return SemanticFixture.reply(body, sample.relation(), position);
    }

    @Test void completeCandidateAndBaselinePassesAllTwentyFourRows() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", approved(), root, body -> {
            sent.incrementAndGet();
            return new QwenAnswerTrial.Response(200, correct(body));
        });
        JsonNode result = SemanticFixture.JSON.readTree(report);
        assertEquals("PASS", result.path("status").asText());
        assertEquals(24, result.path("rows").size());
        assertEquals(24 * 56000L, result.path("nano").asLong());
        assertEquals(24, sent.get());
        assertEquals("candidate", result.path("rows").get(0).path("version").asText());
        assertEquals("baseline", result.path("rows").get(4).path("version").asText());
        assertEquals("candidate", result.path("rows").get(8).path("version").asText());
    }

    @Test void candidateFalseNegativeStopsAfterEightDevelopmentRows() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", approved(), root, body -> {
            int n = sent.incrementAndGet();
            return new QwenAnswerTrial.Response(200, n == 1 ? SemanticFixture.reply(body,"unknown") : correct(body));
        });
        JsonNode result = SemanticFixture.JSON.readTree(report);
        assertEquals("DEV_FAILED", result.path("status").asText());
        assertEquals(8, result.path("rows").size());
        assertEquals(8, sent.get());
    }

    @Test void baselineFalseNegativeDoesNotBlockCandidateOrHoldout() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", approved(), root, body -> {
            int n = sent.incrementAndGet();
            return new QwenAnswerTrial.Response(200, n == 5 ? SemanticFixture.reply(body,"unknown") : correct(body));
        });
        JsonNode result = SemanticFixture.JSON.readTree(report);
        assertEquals("PASS", result.path("status").asText());
        assertEquals(24, sent.get());
        assertFalse(result.path("rows").get(4).path("correct").asBoolean());
    }

    @Test void legalWrongReferenceOnHoldoutFailsWithoutRetry() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", approved(), root, body ->
                new QwenAnswerTrial.Response(200, sent.incrementAndGet()==9 ? wrong(body) : correct(body)));
        var result = SemanticFixture.JSON.readTree(report);
        assertEquals("HOLDOUT_FAILED", result.path("status").asText());
        assertEquals(24, sent.get());
        assertEquals("OK", result.at("/rows/8/issue").asText());
        assertFalse(result.at("/rows/8/correct").asBoolean());
    }

    @Test void unknownUsageIsInterruptedAndCannotBeRetried() throws Exception {
        var env = approved();
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", env, root, body -> {
            sent.incrementAndGet();
            String content = correct(body);
            JsonNode parsed = SemanticFixture.JSON.readTree(content);
            String answer = parsed.path("choices").get(0).path("message").path("content").asText();
            return new QwenAnswerTrial.Response(200, SemanticFixture.JSON.writeValueAsString(Map.of(
                    "model", QwenEvidence.MODEL, "choices", List.of(Map.of("finish_reason", "stop",
                            "message", Map.of("role", "assistant", "content", answer))))));
        });
        assertEquals("INTERRUPTED", SemanticFixture.JSON.readTree(report).path("status").asText());
        assertEquals(1, sent.get());
        assertEquals(281600, SemanticFixture.JSON.readTree(report).path("nano").asLong());
        assertThrows(IllegalStateException.class,
                () -> QwenPromptComparison.invoke("--once", env, root, body -> fail("retry sent")));
    }

    @Test void stopMarkerAndExistingApprovalPreventFurtherRequests() throws Exception {
        var env = approved();
        AtomicInteger sent = new AtomicInteger();
        String report = QwenPromptComparison.invoke("--once", env, root, body -> {
            sent.incrementAndGet();
            Files.createFile(root.resolve("STOP"));
            return new QwenAnswerTrial.Response(200, correct(body));
        });
        assertEquals("INTERRUPTED", SemanticFixture.JSON.readTree(report).path("status").asText());
        assertEquals(1, sent.get());
        assertThrows(IllegalStateException.class,
                () -> QwenPromptComparison.invoke("--once", env, root, body -> fail("repeat sent")));
    }

    @Test void baselineObjectIdsWithoutRelationInterruptBeforeHoldout() throws Exception {
        var sent = new AtomicInteger();
        var env = approved();
        String report = QwenPromptComparison.invoke("--once", env, root, body -> {
            int attempt = sent.incrementAndGet();
            assertTrue(attempt <= 8, "协议失败后不得发出验收请求");
            String content = switch (attempt) {
                case 5, 6 -> SemanticFixture.reply(body, "unknown");
                case 8 -> SemanticFixture.envelope("{\"ids\":[{\"synthetic\":\"never-record-this\"}]}");
                default -> correct(body);
            };
            return new QwenAnswerTrial.Response(200, content);
        });
        JsonNode result = SemanticFixture.JSON.readTree(report);
        assertEquals(8, sent.get());
        assertEquals("INTERRUPTED", result.path("status").asText());
        assertEquals(8 * 56000L, result.path("nano").asLong());
        for (int i=0; i<4; i++) assertTrue(result.path("rows").get(i).path("correct").asBoolean());
        var last = result.at("/rows/7");
        assertEquals("M04", last.path("id").asText());
        assertEquals("baseline", last.path("version").asText());
        assertEquals("STRUCTURE", last.path("issue").asText());
        assertEquals("MISSING", last.at("/diagnostic/relationType").asText());
        assertEquals("OBJECT", last.at("/diagnostic/firstType").asText());
        assertFalse(last.path("correct").asBoolean());
        assertTrue(last.path("selected").isEmpty());
        assertFalse(report.contains("never-record-this"));
        assertThrows(IllegalStateException.class, () ->
                QwenPromptComparison.invoke("--once", env, root, b -> fail("不得重试")));
    }

    private Map<String,String> holdoutEnv() {
        return Map.of("GUDU_HOLDOUT_ID",UUID.randomUUID().toString(),
                "GUDU_HOLDOUT_SHA256",QwenPromptComparison.HOLDOUT_HASH,
                "GUDU_HOLDOUT_MAX_NANO","2252800","DASHSCOPE_API_KEY","test-placeholder");
    }

    private Path prior() throws Exception {
        Path old = root.resolve("old");
        var n = new AtomicInteger();
        var report = QwenPromptComparison.invoke("--once",approved(),old,body ->
                new QwenAnswerTrial.Response(200, n.incrementAndGet()==8 ?
                        SemanticFixture.envelope("{\"ids\":[{}]}") : correct(body)));
        assertEquals("INTERRUPTED",SemanticFixture.JSON.readTree(report).path("status").asText());
        return old;
    }

    @Test void standaloneUsesExactEightUnsentPromptsAndNewBudget() throws Exception {
        var plan=SemanticFixture.JSON.readTree(QwenPromptComparison.invoke("--holdout-plan",Map.of(),root,b->fail()));
        assertEquals(8,plan.path("requests").asInt());
        assertEquals(2252800,plan.path("nano").asLong());
        assertEquals(QwenPromptComparison.HOLDOUT_HASH,plan.path("fingerprint").asText());
        Path old=prior();
        var snapshot=Files.readString(old.resolve("result.json"));
        assertThrows(IllegalArgumentException.class,()->QwenPromptComparison.invoke("--holdout",approved(),old,b->fail()));
        var calls=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(QwenPromptComparison.invoke("--holdout",holdoutEnv(),old,body->{
            var s=QwenJointCases.all().get(4+calls.getAndIncrement());
            assertEquals(QwenSelectionCandidate.body(s.action(),QwenJointTrial.rows(s,false),null),body);
            return new QwenAnswerTrial.Response(200,correct(body));
        }));
        assertEquals("PASS",result.path("status").asText());
        assertEquals(8,calls.get());
        assertEquals(448000,result.path("nano").asLong());
        assertEquals(snapshot,Files.readString(old.resolve("result.json")));
        assertThrows(IllegalStateException.class,()->QwenPromptComparison.invoke("--holdout",holdoutEnv(),old,b->fail()));
    }

    @Test void priorHoldoutOrStopBlocksBeforeAttempt() throws Exception {
        Path old=prior();
        Path file=old.resolve("result.json");
        String before=Files.readString(file);
        Files.writeString(file,before.replace("M04","M05"));
        assertThrows(IllegalStateException.class,()->QwenPromptComparison.invoke("--holdout",holdoutEnv(),old,b->fail()));
        Files.writeString(file,before);
        Path target=Files.createDirectory(root.resolve("qwen-candidate-holdout"));
        Files.createFile(target.resolve("STOP"));
        assertThrows(IllegalStateException.class,()->QwenPromptComparison.invoke("--holdout",holdoutEnv(),old,b->fail()));
        assertFalse(Files.exists(target.resolve("approval")));
    }

    @Test void oneWrongStandaloneAnswerFailsTheWholeBatch() throws Exception {
        var calls=new AtomicInteger();
        String report=QwenPromptComparison.invoke("--holdout",holdoutEnv(),prior(),body ->
                new QwenAnswerTrial.Response(200,calls.incrementAndGet()==1?wrong(body):correct(body)));
        assertEquals("HOLDOUT_FAILED",SemanticFixture.JSON.readTree(report).path("status").asText());
        assertEquals(8,calls.get());
    }

    @Test void replayFalseConflictsFailDespiteValidStructureAndZeroWrongCitations() throws Exception {
        // 仅模拟实测的类别和步号，不保存响应正文或把结果传给请求生成器。
        String report = QwenPromptComparison.invoke("--holdout",holdoutEnv(),prior(),body -> {
            String content = switch (sample(body).id()) {
                case "M06" -> SemanticFixture.reply(body,"direct",1);
                case "M10" -> SemanticFixture.reply(body,"direct",2);
                case "M07" -> SemanticFixture.reply(body,"unknown");
                default -> SemanticFixture.reply(body,"conflict");
            };
            return new QwenAnswerTrial.Response(200,content);
        });
        var result = SemanticFixture.JSON.readTree(report);
        assertEquals("HOLDOUT_FAILED",result.path("status").asText());
        assertEquals(8,result.path("rows").size());
        var missed = new java.util.ArrayList<String>();
        int relations=0;
        for (var row : result.path("rows")) {
            assertEquals("OK",row.path("issue").asText());
            if (row.path("relationMatched").asBoolean()) relations++;
            if (!row.path("correct").asBoolean()) {
                assertTrue(row.path("selected").isEmpty());
                assertEquals("conflict",row.path("relation").asText());
                missed.add(row.path("id").asText());
            }
        }
        assertEquals(List.of("M05","M09"),missed);
        assertEquals(3,relations);
    }
}
