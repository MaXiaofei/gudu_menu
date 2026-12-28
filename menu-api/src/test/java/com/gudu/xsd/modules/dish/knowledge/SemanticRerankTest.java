package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SemanticRerankTest extends SemanticFixture {
    private static final RecipeReranker.Policy POLICY = new RecipeReranker.Policy(.60, .20);

    private static String ranking(double... scores) throws Exception {
        var results = new ArrayList<Map<String,Object>>();
        for (int i = 0; i < scores.length; i++)
            results.add(Map.of("index", i, "relevance_score", scores[i]));
        results.sort(Comparator.comparingDouble(row -> -(double)row.get("relevance_score")));
        return JSON.writeValueAsString(Map.of("usage", Map.of("total_tokens", 60),
                "output", Map.of("results", results)));
    }

    private SemanticTrial ranked(RecipeReranker.Transport transport, SemanticTrial.Simulator generator) {
        return new SemanticTrial(ledger, run, inputs, generator, new RecipeReranker(POLICY, transport));
    }

    @Test void wrongCitationAndMixedCitationAreRejectedWithoutReplacement() {
        inputs.put("M02", inputs.get("M01"));
        var count = new AtomicInteger();
        var trial = ranked(request -> {
            count.incrementAndGet();
            return ranking(.09,.97,.15);
        }, body -> {
            var data = JSON.readTree(JSON.readTree(body).path("messages").get(1).path("content").textValue());
            var rows = data.path("rows");
            assertEquals(3, rows.size());
            assertEquals(1, data.path("allow").size());
            assertEquals(rows.get(1).path("id"), data.path("allow").get(0));
            return count.get() == 1 ? reply(body,"direct",3) : reply(body,"direct",2,3);
        });
        assertEquals(RecipeAnswers.Status.MISSING, ask(trial).status());
        assertTrue(citations(ask(trial,"M02",42,"哪一步切碎")).isEmpty());
        assertTrue(citations(ask(ranked(body -> fail(), body -> fail()))).isEmpty());
        assertEquals(2, count.get());
        assertEquals(2, trial.calls());
        assertEquals(172000, sum("spent"));
        assertEquals(0, sum("reserved"));
    }

    @Test void staleDuringRankingSettlesWithoutGeneration() {
        var trial = ranked(body -> {
            db.sql.update("update dish_step set text='换了步骤' where id=2");
            return ranking(.1,.9,.1);
        }, body -> fail());
        assertTrue(citations(ask(trial)).isEmpty());
        assertEquals(30000, sum("spent"));
    }

    @Test void stopThenReopenDuringRankingStillSuppressesGeneration() {
        var trial = ranked(body -> {
            db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('agent.chat.enabled.mp',0),('agent.chat.enabled.mp',1)");
            return ranking(.1,.9,.1);
        }, body -> fail("旧任务不能继续生成"));
        assertTrue(citations(ask(trial)).isEmpty());
        assertEquals(30000, sum("spent"));
        assertEquals(0, sum("reserved"));
    }

    @Test void stopDuringRankingSuppressesGeneration() {
        var trial = ranked(body -> {
            db.sql.update("update sys_switch set enabled=0");
            return ranking(.1,.9,.1);
        }, body -> fail());
        assertEquals(RecipeAnswers.Status.PAUSED, ask(trial).status());
        assertEquals(30000, sum("spent"));
    }

    @Test void noOutboundForDirectPrivateUnfundedAndUnauthorizedRequests() {
        var trial = ranked(body -> fail(), body -> fail());
        assertEquals(RecipeAnswers.Status.ANSWERED, ask(trial,"M01",42,"盐多少").status());
        for (int i=1; i<=3; i++)
            db.sql.update("insert into dish_step values(?,43,?,?,?)",90+i,i,i,STEPS.get(i-1));
        ask(trial,"M01",43,"哪一步切碎");
        options.monthly = BigDecimal.valueOf(511999,9);
        ask(trial);
        options.monthly = BigDecimal.ONE;
        db.sql.update("delete from recipe_cloud_grant where purpose='ANSWER_EVAL'");
        ask(trial);
        assertEquals(0, db.sql.queryForObject("select count(*) from recipe_answer_attempt",Integer.class));
    }

    @Test void knownMalformedUsageIsChargedUnknownIsFrozen() {
        inputs.put("M02", inputs.get("M01"));
        inputs.put("M03", inputs.get("M01"));
        var trial = ranked(body -> ranking(.1,.9), body -> fail());
        assertTrue(citations(ask(trial)).isEmpty());
        assertEquals(30000, sum("spent"));
        var count = new AtomicInteger();
        var timeout = ranked(body -> { count.incrementAndGet(); throw new java.io.IOException(); },body -> fail());
        for (String id : List.of("M02","M03"))
            assertTrue(citations(ask(timeout,id,42,"哪一步切碎")).isEmpty());
        assertEquals(1,count.get());
        assertEquals(512000, sum("reserved"));
    }

    @Test void insufficientRemainingBudgetAfterRankingCannotGenerate() {
        options.monthly = BigDecimal.valueOf(520000,9);
        var trial = ranked(body -> JSON.writeValueAsString(Map.of(
                "usage", Map.of("total_tokens", 500),
                "output", JSON.readTree(ranking(.2,.9,.1)).path("output"))), body -> fail());
        assertEquals(RecipeAnswers.Status.MISSING, ask(trial).status());
        assertEquals(250000, sum("spent"));
        assertEquals(0, sum("reserved"));
        assertEquals(0, trial.calls());
    }

    @Test void invalidatedBeforeSendingReleasesRerankReservation() {
        var trial = ranked(body -> fail(),body -> fail());
        var checks = new AtomicInteger();
        var candidates = java.util.stream.IntStream.range(0, STEPS.size())
                .mapToObj(i -> new RecipeAnswers.Candidate(i+1, STEPS.get(i))).toList();
        assertTrue(trial.choose("M01","切碎",candidates,() -> checks.incrementAndGet()==1).isEmpty());
        assertEquals("RELEASED", db.sql.queryForObject("select state from recipe_answer_attempt",String.class));
        assertEquals(0, sum("reserved"));
        assertEquals(0, sum("spent"));
    }

    @Test void singleStepSkipsRanking() {
        var single = List.of("将香菜切碎");
        load(single);
        inputs.put("M01", new SemanticTrial.Input("切碎",single));
        var trial = ranked(body -> fail(),body -> reply(body,"direct",1));
        assertEquals(List.of(1), citations(ask(trial)));
        assertEquals(56000, sum("spent"));
    }

    @Test void tiesBoundariesAndInvalidParameters() {
        assertEquals(Set.of(1,2,3), POLICY.select(List.of(1,2,3),List.of(.8,.6,.8)));
        assertThrows(IllegalArgumentException.class, () -> new RecipeReranker.Policy(Double.NaN, .1));
        assertThrows(IllegalArgumentException.class, () -> new RecipeReranker.Policy(.4, 1.1));
    }

    // 开发组仅校准策略的边界行为，不能据此推断厂商分数分布。
    private static RecipeReranker.Policy calibrate() {
        var valid = new ArrayList<RecipeReranker.Policy>();
        for (double min : List.of(.50,.60,.70)) {
            for (double gap : List.of(.10,.20,.30)) {
                var p = new RecipeReranker.Policy(min,gap);
                var ids = List.of(1,2);
                if (p.select(ids,List.of(.58,.23)).isEmpty()
                        && p.select(ids,List.of(.62,.12)).equals(Set.of(1))
                        && p.select(ids,List.of(.95,.70)).equals(Set.of(1))
                        && p.select(ids,List.of(.80,.62)).equals(Set.of(1,2))) valid.add(p);
            }
        }
        assertEquals(1, valid.size());
        return valid.get(0);
    }

    private record Script(int number, double first, double second, Integer... selected) {}
    private record Stats(int correct, int wrong, int missed, int rejected, int ranks, int generations,
                         long nanoYuan, long p95Micros) {}

    private Stats replay(List<Script> scripts, boolean rerank) {
        int correct=0, wrong=0, missed=0, rejected=0, generations=0;
        var rankCalls = new AtomicInteger();
        var latency = new ArrayList<Long>();
        long before = sum("spent");
        var batch = UUID.randomUUID();
        for (var script : scripts) {
            var sample = SemanticReplayCases.all().get(script.number()-1);
            load(sample.steps());
            var fixture = new SemanticTrial.Input(sample.action(), sample.steps());
            var scorer = rerank ? new RecipeReranker(POLICY, body -> {
                rankCalls.incrementAndGet();
                return ranking(script.first(),script.second());
            }) : null;
            var trial = new SemanticTrial(ledger, batch, Map.of(sample.id(),fixture),
                    body -> reply(body,"direct",script.selected()),scorer);
            long start = System.nanoTime();
            var result = ask(trial,sample.id(),42,"哪一步"+sample.action()+"？");
            latency.add((System.nanoTime()-start)/1000);
            assertTrue(trial.calls() <= 1);
            generations += trial.calls();
            // 原始选证与最终引用分开评分。拦截错误引用不能给生成模型加分。
            var actual = trial.selected(sample.id());
            var shown = citations(result);
            assertTrue(shown.isEmpty() || shown.equals(actual), sample.id());
            if (actual.equals(sample.expected())) assertEquals(actual, shown, sample.id());
            if (script.number() == 1 || script.number() == 3) assertTrue(shown.isEmpty(), sample.id());
            if (actual.isEmpty()) {
                if (sample.expected().isEmpty()) rejected++;
                else missed++;
            } else if (actual.equals(sample.expected())) correct++;
            else wrong++;
        }
        Collections.sort(latency);
        return new Stats(correct,wrong,missed,rejected,rankCalls.get(),generations,
                sum("spent")-before,latency.get((int)Math.ceil(latency.size()*.95)-1));
    }

    @Test void pairedReplayPreservesHighScoreFalsePositive() throws Exception {
        var report = Path.of("target","recipe-rerank-replay.txt");
        Files.deleteIfExists(report);
        assertEquals(POLICY, calibrate());
        // 预设相同的选证行为，隔离分数门槛的影响。M19 故意给冲突证据高分。
        var scripts = List.of(
                new Script(1,.96,.13,2), new Script(2,.91,.12,1),
                new Script(3,.98,.69,2), new Script(5,.13,.94,2),
                new Script(6,.90,.81,1,2), new Script(7,.86,.20,1),
                new Script(9,.55,.40,1), new Script(14,.17,.31,1),
                new Script(16,.43,.10,1), new Script(19,.98,.95,1));
        var base = replay(scripts,false);
        var ranked = replay(scripts,true);
        assertEquals(new Stats(5,5,0,0,0,10,560000,base.p95Micros()), base);
        assertEquals(new Stats(4,1,3,2,10,7,692000,ranked.p95Micros()), ranked);
        Files.writeString(report, "模拟校准 4 组，最低分 0.60，最大分差 0.20。仅本机脚本，不代表真实准确率及云端延迟。\n"
                + "顺序为正确引用、错误引用、可答未答、正确拒答、重排次数、生成次数、模拟费用纳元、耗时第95百分位微秒\n"
                + "原协议 " + base + "\n重排序 " + ranked + "\n");
    }
}
