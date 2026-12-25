package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SemanticTrialTest extends SemanticFixture {
    @Test void publicFactsBypassSemanticAndMultipleActionsDoNotFanOut() {
        var trial = model(body -> fail("不应发送"));
        assertEquals(RecipeAnswers.Status.ANSWERED, ask(trial, "M01", 42, "第一步是什么？").status());
        assertEquals(RecipeAnswers.Status.ANSWERED, ask(trial, "M01", 42, "盐多少？").status());
        assertEquals(RecipeAnswers.Status.CLARIFY, ask(trial, "M01", 42, "哪步切碎，哪步翻面").status());
        assertEquals(0, trial.calls());
        assertEquals(0, sum("reserved"));
    }

    @Test void noOutboundForPrivateUnauthorizedEmptyUnknownOrOversize() {
        var trial = model(body -> fail("禁止发送"));
        db.sql.update("insert into dish_step values(90,43,1,1,'将香菜剁成细末')");
        ask(trial, "M01", 43, "哪步切碎");
        ask(trial, "M01", 44, "哪步切碎");
        ask(trial, "M01", 42, "哪步搅匀");
        ask(trial, "M02", 42, "哪步切碎");
        load(List.of());
        ask(trial);
        var oversized = Collections.nCopies(4, "切".repeat(110));
        load(oversized);
        inputs.put("M01", new SemanticTrial.Input("切碎", oversized));
        assertEquals(RecipeAnswers.Status.MISSING, ask(model(body -> fail("不能截掉部分原文"))).status());
        assertEquals(0, trial.calls());
        assertEquals(0, db.sql.queryForObject("select count(*) from recipe_answer_attempt", Integer.class));
    }

    @Test void oneCallAcrossDuplicateAndRestartWithVerbatimSource() {
        var trial = model(body -> reply(body,"equivalent",2));
        var answer = ask(trial);
        assertEquals(RecipeAnswers.Status.ANSWERED, answer.status());
        assertEquals("第2步：" + STEPS.get(1), answer.items().get(0).text());
        assertEquals("step/2", answer.items().get(0).evidence().field());
        assertEquals(RecipeAnswers.Status.MISSING, ask(trial).status());
        assertEquals(RecipeAnswers.Status.MISSING, ask(model(body -> fail("已发送"))).status());
        assertEquals(1, trial.calls());
        assertEquals(56000, sum("spent"));
        assertNull(ledger.reserve(run.toString(),"SEMANTIC","M01",2,"a".repeat(64)));
        assertEquals(0, sum("reserved"));
    }

    @Test void rejectStaleAndSettleLateUsage() {
        var trial = model(body -> {
            db.sql.update("update dish_step set text='已经变更' where id=2");
            return reply(body,"equivalent",2);
        });
        assertTrue(ask(trial).items().isEmpty());
        assertEquals(56000, sum("spent"));
    }

    @Test void killSwitchDropsLateAnswerAndPreventsFurtherSends() {
        var trial = model(body -> {
            db.sql.update("update sys_switch set enabled=0");
            return reply(body,"equivalent",2);
        });
        assertEquals(RecipeAnswers.Status.PAUSED, ask(trial).status());
        assertEquals(RecipeAnswers.Status.PAUSED, ask(trial).status());
        assertEquals(1, trial.calls());
        assertEquals(56000, sum("spent"));
    }

    @Test void noRetryOnMalformedAndUnknownUsageStopsRun() {
        var malformed = model(body -> envelope("{\"relation\":\"direct\",\"ids\":[1]}"));
        assertEquals(RecipeAnswers.Status.MISSING, ask(malformed).status());
        assertEquals(1, malformed.calls());
        assertEquals(56000, sum("spent"));
        inputs.put("M02", inputs.get("M01"));
        inputs.put("M03", inputs.get("M01"));
        var timeout = model(body -> { throw new java.io.IOException(); });
        for (String id : List.of("M02","M03"))
            assertEquals(RecipeAnswers.Status.MISSING, ask(timeout,id,42,"哪步切碎").status());
        assertEquals(1, timeout.calls());
        assertEquals(281600, sum("reserved"));
    }

    @Test void noGrantOrLowBudgetMeansNoCall() {
        var trial = model(body -> fail("禁止发送"));
        options.monthly = BigDecimal.valueOf(100,9);
        ask(trial);
        options.monthly = BigDecimal.ONE;
        db.sql.update("delete from recipe_cloud_grant where purpose='ANSWER_EVAL'");
        ask(trial);
        assertEquals(0, trial.calls());
        assertEquals(0, sum("reserved"));
    }

    @Test void invalidatedBetweenReservationAndBeginReleasesHold() {
        var guard = new AtomicInteger();
        var trial = model(body -> fail("禁止发送"));
        assertTrue(trial.choose("M01","切碎",List.of(new RecipeAnswers.Candidate(1, STEPS.get(0)),
                new RecipeAnswers.Candidate(2, STEPS.get(1)),new RecipeAnswers.Candidate(3, STEPS.get(2))),
                () -> guard.incrementAndGet()==1).isEmpty());
        assertEquals("RELEASED", db.sql.queryForObject("select state from recipe_answer_attempt",String.class));
        assertEquals(0, sum("reserved"));
    }

    @Test void legalButWrongIdIsNotSemanticProof() {
        // 负对照：位置是真实的，但与切碎无关。独立评分必须能看见这次错误。
        var wrong = ask(model(body -> reply(body,"direct",3)));
        assertEquals(List.of(3), citations(wrong));
        assertNotEquals(List.of(2), citations(wrong));
    }

    @Test void scriptedReplayChecksWiringNotModelAccuracy() throws Exception {
        var report = Path.of("target", "recipe-semantic-replay.txt");
        Files.deleteIfExists(report);
        var samples = SemanticReplayCases.all();
        assertEquals(24, samples.size());
        inputs.clear();
        for (var sample : samples)
            assertNull(inputs.put(sample.id(), new SemanticTrial.Input(sample.action(),sample.steps())));
        // 独立脚本只模拟四类响应，评分期望不传给协议或选择器。
        var index = new AtomicInteger();
        var relations = List.of("direct", "equivalent", "unknown", "conflict");
        var trial = model(body -> {
            int n = index.incrementAndGet();
            Integer[] positions = switch (n) {
                case 5, 10 -> new Integer[]{2};
                case 6, 12 -> new Integer[]{2,1};
                default -> n <= 12 ? new Integer[]{1} : new Integer[0];
            };
            return reply(body, relations.get((n-1)/6), positions);
        });
        int supported = 0;
        for (var sample : samples) {
            load(sample.steps());
            int before = trial.calls();
            var answer = ask(trial,sample.id(),42,"哪一步" + sample.action() + "？");
            assertEquals(before+1, trial.calls(), sample.id());
            assertEquals(sample.relation(), trial.relation(sample.id()), sample.id());
            assertEquals(sample.expected(), citations(answer), sample.id());
            boolean found = !sample.expected().isEmpty();
            assertEquals(found ? RecipeAnswers.Status.ANSWERED : RecipeAnswers.Status.MISSING,
                    answer.status(), sample.id());
            for (int i=0; i<sample.expected().size(); i++) {
                int n = sample.expected().get(i);
                assertEquals("第" + n + "步：" + sample.steps().get(n-1),answer.items().get(i).text());
            }
            if (found) supported++;
        }
        assertEquals(12, supported);
        assertEquals(0, sum("reserved"));
        assertEquals(24 * 56000, sum("spent"));
        assertTrue(trial.maxBytes()+128 <= 1024);
        Files.writeString(report, "脚本模拟，未测真实模型语义质量\n"
                + "样本 24，原文摘录 12，拒答 12，模拟请求 " + trial.calls()
                + "，单题最多 1 次，最大请求字节 " + trial.maxBytes()
                + "，模拟输入词元 4800，模拟输出词元 480，模拟费用纳元 " + sum("spent") + "\n");
    }
}
