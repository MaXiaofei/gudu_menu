package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenQuoteTrialTest {
    @TempDir Path dir;
    private Path root() { return dir.resolve("qwen-quotes-check"); }

    private String invoke(String action, Map<String,String> auth, QwenAnswerTrial.Transport sender)
            throws Exception {
        return QwenPromptComparison.invoke(action, auth, dir.resolve("prior"), sender);
    }

    private Map<String,String> grant() throws Exception {
        var plan = JSON.readTree(invoke("--quotes-plan", Map.of(), b -> fail("预检外发")));
        assertEquals(24, plan.path("requests").intValue());
        assertEquals(6758400, plan.path("nano").longValue());
        assertTrue(plan.path("maxBytes").intValue() <= 896);
        assertNotEquals(plan.get("fingerprint"), plan.get("alternate"));
        return new HashMap<>(Map.of("DASHSCOPE_API_KEY","test-placeholder",
                "GUDU_QUOTES_ID",UUID.randomUUID().toString(),
                "GUDU_CONTRAST_ID",UUID.randomUUID().toString(),
                "GUDU_QUOTES_MAX_NANO","6758400",
                "GUDU_QUOTES_SHA256",plan.get("fingerprint").textValue(),
                "GUDU_CONTRAST_SHA256",plan.get("alternate").textValue()));
    }

    @Test void frozenPlansAreReadOnly() throws Exception {
        var auth = grant();
        for (var field : auth.keySet()) {
            var bad = new HashMap<>(auth);
            bad.put(field, field.endsWith("_SHA256") ? QwenPromptComparison.STRICT_HASH :
                    field.endsWith("_NANO") ? "6758401" : "");
            assertThrows(IllegalArgumentException.class, () -> invoke("--quotes",bad,b -> fail(field)));
        }
        auth.put("GUDU_QUOTES_ID",auth.get("GUDU_CONTRAST_ID"));
        assertThrows(IllegalArgumentException.class, () -> invoke("--quotes",auth,b -> fail("重复标记")));
        assertThrows(IllegalArgumentException.class, () -> invoke("--contrast",auth,b -> fail("单独执行")));
        try (var files = Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    // 用手工标注的原文位置构造响应，不从判分器取期望编号。
    private static final List<String> SCRIPT = List.of(
            "-明", "等-", "--", "等反", "明-", "-等", "--", "明反",
            "明-", "-明", "等-", "-等", "--", "--", "明反", "等反");
    private static final List<SemanticReplayCases.Sample> SAMPLES = new ArrayList<>(QwenJointCases.all().subList(4,12));
    static { SAMPLES.addAll(QwenScopeCases.all()); }

    private static QwenAnswerTrial.Response reply(int index, String script) throws IOException {
        var content = JSON.createObjectNode();
        for (String field : List.of("明示","等义","反证")) {
            var quotes = content.putArray(field);
            for (int i=0; i<2; i++)
                if (field.charAt(0)==script.charAt(i)) quotes.add(SAMPLES.get(index).steps().get(i));
        }
        return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(content.toString()));
    }

    private static void checkRequest(String body,int index,boolean alternate) throws IOException {
        var sample = SAMPLES.get(index);
        var request = (ObjectNode) JSON.readTree(body);
        var baseline = (ObjectNode) JSON.readTree(QwenEvidence.semanticBody(sample.action(),
                QwenJointTrial.rows(sample,false)));
        assertTrue(Recipe.bytes(body)<=896);
        assertEquals(0,request.remove("temperature").doubleValue());
        var format = request.remove("response_format");
        assertEquals("json_schema",format.get("type").textValue());
        assertTrue(format.at("/json_schema/strict").asBoolean());
        var schema = format.at("/json_schema/schema");
        assertTrue(schema.get("additionalProperties").isBoolean());
        assertFalse(schema.get("additionalProperties").asBoolean());
        var fields = alternate ? List.of("反证","明示","等义") : List.of("明示","等义","反证");
        assertEquals(JSON.valueToTree(fields),schema.get("required"));
        assertEquals(3,schema.get("properties").size());
        for (var name : fields) {
            var field = schema.path("properties").path(name);
            assertEquals("array",field.get("type").asText());
            assertEquals("string",field.at("/items/type").asText());
        }
        baseline.remove("response_format");
        ((ObjectNode)baseline.at("/messages/0")).remove("content");
        var rule = ((ObjectNode)request.at("/messages/0")).remove("content").textValue();
        assertFalse(rule.contains(sample.id()) || rule.contains(sample.action()));
        assertEquals(baseline,request);
    }

    @ParameterizedTest
    @CsvSource({"-1,-1,16,PASS","3,-1,24,PASS","4,6,16,DEV_FAILED","7,15,24,HOLDOUT_FAILED",
            "14,-1,16,HOLDOUT_FAILED","6,3,16,DEV_FAILED"})
    void semanticFailureOnlyOpensOneIndependentGroup(int first,int second,int calls,String status) throws Exception {
        var sent = new AtomicInteger();
        var auth = grant();
        var report = JSON.readTree(invoke("--quotes",auth,b -> {
            int n=sent.getAndIncrement();
            boolean alternate = first>=0 && first<8 && n>=8;
            int i=alternate?n-8:n;
            checkRequest(b,i,alternate);
            int fault=alternate?second:first;
            return reply(i,i==fault ? (i==6?"-明":"--") : SCRIPT.get(i));
        }));
        assertEquals(calls,sent.get());
        assertEquals(status,report.path("status").asText());
        var primary = JSON.readTree(Files.readString(root().resolve("result.json")));
        assertEquals(auth.get("GUDU_QUOTES_SHA256"),primary.get("fingerprint").asText());
        boolean used = first>=0 && first<8;
        assertEquals(used,Files.exists(root().resolve("alternate")));
        long total=primary.get("nano").longValue();
        if (used) {
            assertEquals(8,primary.get("rows").size());
            assertEquals("DEV_FAILED",primary.get("status").asText());
            assertEquals(auth.get("GUDU_CONTRAST_SHA256"),report.get("fingerprint").asText());
            assertEquals(report,JSON.readTree(Files.readString(root().resolve("alternate/result.json"))));
            total+=report.get("nano").longValue();
        } else assertEquals(primary,report);
        assertEquals(calls*56000L,total);
        if (first>=0) assertEquals(first==6?"WRONG_CITATION":first==4?"MISSED_SUPPORT":"MISSED_CONFLICT",
                primary.at("/rows/"+first+"/assessment/reason").asText());
        assertThrows(IllegalStateException.class, () -> invoke("--quotes",grant(),b -> fail("重复执行")));
    }

    @ParameterizedTest
    @CsvSource({"invalid,1,56000","unknown,1,281600","stop,8,448000","stop,9,56000","invalid,9,56000"})
    void interruptedBatchIsNeverRetried(String cause,int stop,long nano) throws Exception {
        var sent=new AtomicInteger();
        var result=invoke("--quotes",grant(),b -> {
            int n=sent.incrementAndGet();
            if (n==stop) {
                if (cause.equals("stop")) Files.createFile(root().resolve("STOP"));
                if (cause.equals("unknown")) return new QwenAnswerTrial.Response(200,"{}");
                if (cause.equals("invalid")) return new QwenAnswerTrial.Response(200,
                        SemanticFixture.envelope("{\"明示\":[\"伪造的步骤\"],\"等义\":[],\"反证\":[]}"));
            }
            int i=(n-1)%8;
            return reply(i,i==3?"--":SCRIPT.get(i));
        });
        var report=JSON.readTree(result);
        assertEquals("INTERRUPTED",report.path("status").asText());
        assertEquals(stop,sent.get());
        assertEquals(nano,report.get("nano").longValue());
        assertTrue(report.get("rows").get((stop-1)%8).get("selected").isEmpty());
        assertFalse(result.contains("伪造的步骤"));
        assertEquals(stop>8,Files.exists(root().resolve("alternate")));
    }

    @Test void stoppedBeforeClaimNeverCreatesALedger() throws Exception {
        Files.createDirectories(root());
        Files.createFile(root().resolve("STOP"));
        assertThrows(IllegalStateException.class,() -> invoke("--quotes",grant(),b -> fail("关停后外发")));
        assertFalse(Files.exists(root().resolve("approval")));
        assertFalse(Files.exists(root().resolve("trials.mv.db")));
        assertFalse(Files.exists(root().resolve("alternate")));
    }

    @Test void lateProtocolFailureOverridesEarlierSemanticFailure() throws Exception {
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke("--quotes",grant(),b -> {
            int i=sent.getAndIncrement();
            if (i==7) throw new IOException("不应写入报告的传输信息");
            return reply(i,i==4?"--":SCRIPT.get(i));
        }));
        assertEquals("INTERRUPTED",report.get("status").asText());
        assertEquals(8,sent.get());
        assertEquals(7*56000+281600,report.get("nano").longValue());
        assertFalse(report.toString().contains("传输信息"));
        assertFalse(Files.exists(root().resolve("alternate")));
    }
}
