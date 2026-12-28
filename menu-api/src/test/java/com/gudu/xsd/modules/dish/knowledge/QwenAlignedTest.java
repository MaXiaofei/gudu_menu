package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenAlignedTest {
    @TempDir Path dir;

    private Map<String,String> env() throws Exception {
        var plan=SemanticFixture.JSON.readTree(QwenPromptComparison.invoke(
                "--aligned-plan",Map.of(),dir.resolve("prior"),b->fail("预检不得外发")));
        return Map.of("GUDU_ALIGNED_ID",UUID.randomUUID().toString(),
                "GUDU_ALIGNED_SHA256",plan.path("fingerprint").asText(),
                "GUDU_ALIGNED_MAX_NANO","4505600","DASHSCOPE_API_KEY","offline-placeholder");
    }

    private String run(Map<String,String> env,QwenAnswerTrial.Transport transport) throws Exception {
        return QwenPromptComparison.invoke("--aligned",env,dir.resolve("prior"),transport);
    }

    private static SemanticReplayCases.Sample sample(int index) {
        return index<8 ? QwenJointCases.all().get(index+4) : QwenScopeCases.all().get(index-8);
    }

    private static QwenAnswerTrial.Response labels(int index,boolean missConflict) throws IOException {
        var s=sample(index);
        var tags=new ArrayList<>(List.of("无关","无关"));
        if (s.relation().equals("conflict") && !missConflict) tags=new ArrayList<>(List.of("明示","反证"));
        for (int position:s.expected()) tags.set(position-1,s.relation().equals("direct")?"明示":"等义");
        return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(
                SemanticFixture.JSON.writeValueAsString(Map.of("labels",tags))));
    }

    @Test void wrongRawCitationStopsBeforeIndependentGroup() throws Exception {
        var auth=env();
        var sent=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(auth,body->{
            int i=sent.getAndIncrement();
            if (i != 6) return labels(i, false);
            // 故意重放 M11 的错引，其余七题（含两个冲突）完全正确。
            return new QwenAnswerTrial.Response(200, SemanticFixture.envelope(
                    "{\"labels\":[\"无关\",\"等义\"]}"));
        }));
        assertEquals("DEV_FAILED",result.path("status").asText());
        assertEquals(8,sent.get());
        assertEquals(8,result.path("rows").size());
        assertFalse(result.at("/rows/6/correct").asBoolean());
        assertEquals(2, result.at("/rows/6/selected/0").asInt());
        for (int i : List.of(3, 7)) assertTrue(result.at("/rows/" + i + "/relationMatched").asBoolean());
    }

    @Test void missedConflictBlocksIndependentGroup() throws Exception {
        var auth=env();
        var calls=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(auth,b->labels(calls.getAndIncrement(),true)));
        assertEquals("DEV_FAILED",result.path("status").asText());
        assertEquals(8,calls.get());
        assertFalse(result.at("/rows/3/relationMatched").asBoolean());
    }

    @Test void bothGroupsPassWithOneCallPerQuestion() throws Exception {
        var auth=env();
        var calls=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(auth,b->labels(calls.getAndIncrement(),false)));
        assertEquals("PASS",result.path("status").asText());
        assertEquals(16,calls.get());
        assertEquals(16*56000,result.path("nano").asInt());
        assertEquals("M13",result.at("/rows/8/id").asText());
        assertEquals("M20",result.at("/rows/15/id").asText());
        assertThrows(IllegalStateException.class,()->run(auth,b->fail("授权只能领取一次")));
    }

    @Test void independentGroupCitationFailureCannotBeMadeUpByFirstGroup() throws Exception {
        var auth=env();
        var calls=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(auth,b->{
            int i=calls.getAndIncrement();
            if (i != 8) return labels(i, false);
            return new QwenAnswerTrial.Response(200, SemanticFixture.envelope(
                    "{\"labels\":[\"无关\",\"明示\"]}"));
        }));
        assertEquals("HOLDOUT_FAILED",result.path("status").asText());
        assertEquals(16,calls.get());
        assertFalse(result.at("/rows/8/correct").asBoolean());
        assertTrue(result.at("/rows/0/correct").asBoolean());
    }

    @Test void stopFileAndOldAuthorizationAreRejected() throws Exception {
        var auth=env();
        var old=new HashMap<>(auth);
        old.put("GUDU_ALIGNED_SHA256",QwenPromptComparison.STEP_HASH);
        assertThrows(IllegalArgumentException.class,()->run(old,b->fail("旧摘要不得发送")));

        var badLimit = new HashMap<>(auth);
        badLimit.put("GUDU_ALIGNED_MAX_NANO", "4505601");
        assertThrows(IllegalArgumentException.class, () -> run(badLimit, b -> fail("不能扩大费用上限")));
        var root=Files.createDirectory(dir.resolve("qwen-aligned-check"));
        Files.createFile(root.resolve("STOP"));
        assertThrows(IllegalStateException.class,()->run(auth,b->fail("关停后不得发送")));
    }

    @Test void holdoutConflictCannotPassAsAnOrdinaryRejection() throws Exception {
        var calls = new AtomicInteger();
        var result = SemanticFixture.JSON.readTree(run(env(), body -> {
            int i = calls.getAndIncrement();
            return labels(i, i == 14);
        }));
        assertEquals("HOLDOUT_FAILED", result.path("status").asText());
        assertEquals(16, calls.get());
        assertTrue(result.at("/rows/14/correct").asBoolean());
        assertFalse(result.at("/rows/14/relationMatched").asBoolean());
    }
}
