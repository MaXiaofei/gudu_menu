package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenScopeTrialTest {
    @TempDir Path dir;

    private Map<String,String> env() {
        return Map.of("GUDU_SCOPE_ID",UUID.randomUUID().toString(),
                "GUDU_SCOPE_SHA256",QwenPromptComparison.SCOPE_HASH,"GUDU_SCOPE_MAX_NANO","4505600",
                "DASHSCOPE_API_KEY","offline-placeholder");
    }

    private String run(QwenAnswerTrial.Transport transport) throws Exception {
        return QwenPromptComparison.invoke("--scope",env(),dir.resolve("prior"),transport);
    }

    private static SemanticReplayCases.Sample sample(int index) {
        return index<8 ? QwenJointCases.all().get(index+4) : QwenScopeCases.all().get(index-8);
    }

    private static QwenAnswerTrial.Response simulate(String body,int index,boolean falseConflict) throws IOException {
        var s=sample(index);
        assertEquals(QwenScopedPrompt.body(s.action(),QwenJointTrial.rows(s,false)),body);
        String response=falseConflict ? SemanticFixture.reply(body,"conflict")
                : SemanticFixture.reply(body,s.relation(),s.expected().toArray(Integer[]::new));
        return new QwenAnswerTrial.Response(200,response);
    }

    @Test void freezeIsIndependentAndOnlyInstructionChanges() throws Exception {
        var plan=SemanticFixture.JSON.readTree(QwenPromptComparison.invoke(
                "--scope-plan",Map.of(),dir.resolve("prior"),b->fail()));
        assertEquals(16,plan.path("requests").intValue());
        assertEquals(4505600,plan.path("nano").longValue());
        assertTrue(plan.path("maxBytes").intValue()+128<=1024);
        assertEquals(QwenPromptComparison.SCOPE_HASH,plan.path("fingerprint").asText());
        assertFalse(Files.exists(dir.resolve("qwen-scope-check")));
        for (int i=0;i<16;i++) {
            var s=sample(i);
            var steps=QwenJointTrial.rows(s,false);
            var old=SemanticFixture.JSON.readTree(QwenSelectionCandidate.body(s.action(),steps,null));
            var next=SemanticFixture.JSON.readTree(QwenScopedPrompt.body(s.action(),steps));
            var rule=((ObjectNode)next.at("/messages/0")).remove("content").asText();
            assertNotEquals(((ObjectNode)old.at("/messages/0")).remove("content").asText(),rule);
            assertEquals(old,next);
            assertTrue(rule.contains("同一对象") && rule.contains("时段") && rule.contains("互斥"));
        }
    }

    @Test void regressionFailureBlocksNewQuestionsAndRestart() throws Exception {
        var sent=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(b->{
            int i=sent.getAndIncrement();
            return simulate(b,i,i==0 || i==4);
        }));
        assertEquals("DEV_FAILED",result.path("status").textValue());
        assertEquals(8,sent.get());
        assertThrows(IllegalStateException.class,()->run(b->fail()));
    }

    @Test void neitherLabelsNorDevelopmentScoresOverrideCitationErrors() throws Exception {
        var sent=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(b->{
            int i=sent.getAndIncrement();
            return simulate(b,i,i>=8 && !sample(i).expected().isEmpty());
        }));
        assertEquals("HOLDOUT_FAILED",result.path("status").textValue());
        assertEquals(16,sent.get());
        assertEquals(16*56000,result.path("nano").intValue());
    }

    @Test void completeRunChargesOncePerQuestion() throws Exception {
        var sent=new AtomicInteger();
        var result=SemanticFixture.JSON.readTree(run(b->simulate(b,sent.getAndIncrement(),false)));
        assertEquals(16,sent.get());
        assertEquals("PASS",result.path("status").textValue());
        assertEquals("M13",result.at("/rows/8/id").asText());
        assertEquals("M20",result.at("/rows/15/id").asText());
        assertEquals(16*56000,result.path("nano").intValue());
    }

    @Test void wrongAuthorizationStopAndUnknownUsageBlockFurtherSends() throws Exception {
        for (var field:env().keySet()) {
            var denied=new HashMap<>(env());
            denied.remove(field);
            assertThrows(IllegalArgumentException.class,()->QwenPromptComparison.invoke(
                    "--scope",denied,dir.resolve("prior"),b->fail()));
        }
        var root=Files.createDirectory(dir.resolve("qwen-scope-check"));
        var stop=Files.createFile(root.resolve("STOP"));
        assertThrows(IllegalStateException.class,()->run(b->fail()));
        Files.delete(stop);
        var result=SemanticFixture.JSON.readTree(run(b->{throw new IOException("secret-test");}));
        assertEquals("INTERRUPTED",result.path("status").textValue());
        assertEquals(1,result.path("rows").size());
        assertEquals(281600,result.path("nano").intValue());
        assertFalse(result.toString().contains("secret-test"));
        assertThrows(IllegalStateException.class,()->run(b->fail()));
    }

    @Test void falsePositiveOnNoEvidenceIsNeverAValidRejection() throws Exception {
        var sent=new AtomicInteger();
        var report=SemanticFixture.JSON.readTree(run(body->{
            int i=sent.getAndIncrement();
            if (i==2) return new QwenAnswerTrial.Response(200,SemanticFixture.reply(body,"direct",1));
            return simulate(body,i,false);
        }));
        assertEquals("DEV_FAILED",report.path("status").asText());
        assertEquals("OK",report.at("/rows/2/issue").asText());
        assertEquals("M07",report.at("/rows/2/id").asText());
        assertFalse(report.at("/rows/2/correct").asBoolean());
        assertEquals(8,sent.get());
    }

    private Map<String,String> stepEnv() {
        return Map.of("GUDU_STEPS_ID",UUID.randomUUID().toString(),
                "GUDU_STEPS_SHA256",QwenPromptComparison.STEP_HASH,"GUDU_STEPS_MAX_NANO","4505600",
                "DASHSCOPE_API_KEY","offline-placeholder");
    }

    private static QwenAnswerTrial.Response labels(int index,boolean missConflict) throws IOException {
        var s=sample(index);
        var tags=new ArrayList<>(List.of("无关","无关"));
        if (s.relation().equals("conflict") && !missConflict) tags=new ArrayList<>(List.of("明示","反证"));
        for (int position:s.expected()) tags.set(position-1,s.relation().equals("direct")?"明示":"等义");
        return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(
                SemanticFixture.JSON.writeValueAsString(Map.of("labels",tags))));
    }

    @Test void stepwiseHasSeparateGrantOneCallAndUnchangedRows() throws Exception {
        var root=dir.resolve("prior");
        assertThrows(IllegalArgumentException.class,()->QwenPromptComparison.invoke("--steps",env(),root,b->fail()));
        var calls=new AtomicInteger();
        var summary=QwenPromptComparison.invoke("--steps",stepEnv(),root,body->{
            int i=calls.getAndIncrement();
            var s=sample(i);
            var before=SemanticFixture.JSON.readTree(QwenScopedPrompt.body(s.action(),QwenJointTrial.rows(s,false)));
            var after=SemanticFixture.JSON.readTree(body);
            ((ObjectNode)before.at("/messages/0")).remove("content");
            ((ObjectNode)after.at("/messages/0")).remove("content");
            assertEquals(before,after);
            return labels(i,false);
        });
        var result=SemanticFixture.JSON.readTree(summary);
        assertEquals("PASS",result.path("status").asText());
        assertEquals(16,calls.get());
        assertEquals(16*56000,result.path("nano").intValue());
        assertEquals("conflict",result.at("/rows/3/relation").asText());
        assertTrue(result.at("/rows/3/selected").isEmpty());
        assertThrows(IllegalStateException.class,()->QwenPromptComparison.invoke("--steps",stepEnv(),root,b->fail()));
    }

    @Test void missingConflictBlocksIndependentSetEvenWithEmptySelection() throws Exception {
        var calls=new AtomicInteger();
        var summary=QwenPromptComparison.invoke("--steps",stepEnv(),dir.resolve("prior"),
                b->labels(calls.getAndIncrement(),true));
        assertEquals("DEV_FAILED",SemanticFixture.JSON.readTree(summary).path("status").asText());
        assertEquals(8,calls.get());
    }

    @Test void replayWrongIngredientStopsDespiteResolvingBothConflicts() throws Exception {
        var sent=new AtomicInteger();
        var report=SemanticFixture.JSON.readTree(QwenPromptComparison.invoke("--steps",stepEnv(),
                dir.resolve("prior"),body->{
            var tags=switch(sent.getAndIncrement()) {
                case 0,5 -> List.of("无关","明示");
                case 1,4 -> List.of("明示","无关");
                case 2 -> List.of("无关","无关");
                case 3,7 -> List.of("明示","反证");
                case 6 -> List.of("无关","等义");
                default -> throw new AssertionError("误引后不得进入独立组");
            };
            return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(
                    SemanticFixture.JSON.writeValueAsString(Map.of("labels",tags))));
        }));
        assertEquals(8,sent.get());
        assertEquals("DEV_FAILED",report.path("status").asText());
        assertEquals("M11",report.at("/rows/6/id").asText());
        assertEquals("OK",report.at("/rows/6/issue").asText());
        assertEquals(2,report.at("/rows/6/selected/0").asInt());
        assertFalse(report.at("/rows/6/correct").asBoolean());
        for (int i:List.of(3,7)) assertEquals("conflict",report.at("/rows/"+i+"/relation").asText());
    }
}
