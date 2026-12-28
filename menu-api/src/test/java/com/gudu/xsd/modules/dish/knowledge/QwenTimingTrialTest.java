package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenTimingTrialTest {
    @TempDir Path dir;

    private String invoke(String name,Map<String,String> auth,QwenAnswerTrial.Transport transport) throws Exception {
        return QwenPromptComparison.invoke(name,auth,dir.resolve("prior"),transport);
    }
    private Map<String,String> grant() throws Exception {
        var plan=JSON.readTree(invoke("--timing-plan",Map.of(),b -> fail("预检发送")));
        assertEquals(6,plan.get("requests").intValue());
        assertEquals(1689600,plan.get("nano").longValue());
        assertTrue(plan.get("maxBytes").intValue()<=896);
        return new HashMap<>(Map.of("GUDU_TIMING_ID",UUID.randomUUID().toString(),
                "GUDU_TIMING_SHA256",plan.get("fingerprint").textValue(),
                "GUDU_TIMING_MAX_NANO","1689600","DASHSCOPE_API_KEY","test-placeholder"));
    }

    @Test void priorBatchRequired() throws Exception {
        var auth=grant();
        assertThrows(IllegalStateException.class,() -> invoke("--timing",auth,b -> fail("缺少前批账本")));
        assertFalse(Files.exists(dir.resolve("qwen-timing-check")));
    }

    private void settled() throws Exception {
        var prior=new QwenVesselTrialTest();
        prior.dir=dir;
        var script=List.of("无关 明示","明示 无关","无关 无关","明示 反证",
                "明示 无关","无关 明示","无关 反证","明示 反证",
                "明示 无关","无关 明示","明示 无关","无关 明示",
                "明示 无关","无关 无关","明示 反证","明示 反证");
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke("--vessel",prior.grant(),body -> {
            int i=sent.getAndIncrement();
            return QwenThreeGroupContract.reply(samples.get(i),script.get(i));
        }));
        assertEquals(16,sent.get());
        assertEquals("REGRESSION_FAILED",report.path("status").asText());
        assertEquals("WRONG_CITATION",report.at("/rows/12/assessment/reason").asText());
        assertEquals("SEQUENCE",report.at("/rows/12/protection/reason").asText());
    }

    @ParameterizedTest
    @ValueSource(strings={"old","cap","stop","inflight","unknown","pass","raw","conflict","tamper"})
    void diagnosticIsSeparateAndNeverReopensPreviousBatch(String type) throws Exception {
        settled();
        var first=dir.resolve("qwen-vessel-check");
        var snapshot=Files.readString(first.resolve("result.json"));
        var auth=grant();
        if (type.equals("old") || type.equals("cap")) {
            if (type.equals("old")) auth.put("GUDU_TIMING_SHA256",QwenPromptComparison.VESSEL_HASH);
            else auth.put("GUDU_TIMING_MAX_NANO","1689601");
            assertThrows(IllegalArgumentException.class,() -> invoke("--timing",auth,b -> fail("授权不符")));
            return;
        }
        if (type.equals("stop") || type.equals("tamper")) {
            if (type.equals("stop")) Files.createFile(first.resolve("STOP"));
            else Files.writeString(first.resolve("result.json"),snapshot+" ");
            assertThrows(IllegalStateException.class,() -> invoke("--timing",auth,b -> fail("前置不符")));
            return;
        }
        var sent=new AtomicInteger();
        var script=List.of("无关 无关","明示 反证","明示 无关","无关 明示","无关 无关","反证 明示");
        var result=JSON.readTree(invoke("--timing",auth,b -> {
            int i=sent.getAndIncrement();
            if (type.equals("inflight")) Files.createFile(first.resolve("STOP"));
            if (type.equals("unknown")) return new QwenAnswerTrial.Response(200,"{}");
            var tags=(i==0 && type.equals("raw"))?"明示 无关":
                    (i==1 && type.equals("conflict"))?"无关 无关":script.get(i);
            return QwenThreeGroupContract.reply(QwenTimingEvidence.samples().get(i),tags);
        }));
        boolean abort=type.equals("inflight") || type.equals("unknown");
        assertEquals(abort?1:6,sent.get());
        assertEquals(abort?"INTERRUPTED":type.equals("pass")?"PASS":"DIAGNOSTIC_FAILED",result.get("status").asText());
        assertEquals(type.equals("unknown")?281600:56000L*sent.get(),result.get("nano").asLong());
        if (type.equals("raw")) {
            assertEquals("WRONG_CITATION",result.at("/rows/0/assessment/reason").asText());
            assertTrue(result.at("/rows/0/protection/selected").isEmpty());
        }
        assertEquals(snapshot,Files.readString(first.resolve("result.json")));
        assertThrows(IllegalStateException.class,() -> invoke("--timing",grant(),b -> fail("重复诊断")));
    }

    @Test void replayNeverDeliversTheMissedProhibition() throws Exception {
        settled();
        var recorded=List.of("无关 无关","明示 反证","明示 无关","无关 明示","无关 无关","无关 明示");
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke("--timing",grant(),body -> {
            int i=sent.getAndIncrement();
            return QwenThreeGroupContract.reply(QwenTimingEvidence.samples().get(i),recorded.get(i));
        }));
        assertEquals(6,sent.get());
        assertEquals("DIAGNOSTIC_FAILED",report.get("status").asText());
        var row=report.at("/rows/5");
        assertEquals("WRONG_CITATION",row.at("/assessment/reason").asText());
        assertEquals("[2]",row.get("selected").toString());
        assertFalse(row.at("/assessment/passed").asBoolean());
        assertEquals("PROHIBITION",row.at("/protection/reason").asText());
        assertEquals("[]",row.at("/protection/selected").toString());
        for (var item:report.get("rows")) assertTrue(item.at("/protection/correct").asBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings={"update recipe_month set reserved=1",
            "update recipe_month set blocked=1",
            "update recipe_answer_attempt set state='UNKNOWN' where question_id='M17'"})
    void incompletePreviousLedgerBlocksBeforeClaim(String change) throws Exception {
        settled();
        var file=dir.resolve("qwen-vessel-check/trials").toAbsolutePath();
        try (var db=java.sql.DriverManager.getConnection("jdbc:h2:file:"+file+
                ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE;TRACE_LEVEL_FILE=0","","");
             var stmt=db.createStatement()) {
            assertEquals(1,stmt.executeUpdate(change));
        }
        assertThrows(IllegalStateException.class,() -> invoke("--timing",grant(),b -> fail("不应外发")));
        assertFalse(Files.exists(dir.resolve("qwen-timing-check")));
    }
}
