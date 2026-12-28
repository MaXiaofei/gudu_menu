package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenJointTrialTest {
    @TempDir Path root;
    private final UUID run = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T01:00:00Z"),ZoneOffset.UTC);

    private QwenJointTrial open() throws Exception { return new QwenJointTrial(root,run,clock); }

    private static String simulate(boolean rank,String body) throws Exception {
        if (rank) return """
                {"output":{"results":[{"index":0,"relevance_score":0.9},{"index":1,"relevance_score":0.85}]},
                "usage":{"total_tokens":60}}
                """;
        var json = SemanticFixture.JSON;
        var content = json.readTree(json.readTree(body).path("messages").get(1).path("content").asText());
        int n = (content.path("rows").get(0).path("id").asInt()%10000)/10;
        var sample = QwenJointCases.all().get(n-1);
        return SemanticFixture.reply(body,sample.relation(),sample.expected().toArray(Integer[]::new));
    }

    @Test void frozenAndBudgeted() {
        var plan = QwenJointTrial.plan();
        assertEquals(QwenJointTrial.FROZEN,plan.fingerprint());
        assertEquals(36,plan.requests());
        assertEquals(12902400,plan.reservedNano());
        assertTrue(plan.maxBytes()+128<=1024);
    }

    @Test void onlyOnePairedRunAcrossRestart() throws Exception {
        try (var t = open()) {
            t.approve(QwenJointTrial.FROZEN);
            assertThrows(IllegalStateException.class,() -> t.execute("HOLDOUT",(r,b)->fail()));
            var dev = t.execute("DEV",QwenJointTrialTest::simulate);
            assertTrue(dev.passed());
            assertEquals(12,dev.requests());
            assertEquals(568000,dev.phaseNano());
        }
        try (var t = open()) {
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->fail()));
            var report = t.execute("HOLDOUT",QwenJointTrialTest::simulate);
            assertTrue(report.passed());
            assertEquals(24,report.requests());
            assertEquals(1704000,report.totalNano());
            assertEquals(new RecipeReranker.Policy(.6,.2),report.policy());
            assertThrows(IllegalStateException.class,() -> t.execute("HOLDOUT",(r,b)->fail()));
        }
    }

    @Test void semanticFailureStopsBeforeHoldout() throws Exception {
        try (var t = open()) {
            t.approve(QwenJointTrial.FROZEN);
            var dev = t.execute("DEV",(r,b)->r?simulate(true,b):SemanticFixture.reply(b,"unknown"));
            assertFalse(dev.passed());
            assertTrue(dev.requests()<=12);
            assertThrows(IllegalStateException.class,() -> t.execute("HOLDOUT",(r,b)->fail()));
        }
    }

    @Test void timeoutKeepsReservationAndPreventsResend() throws Exception {
        var n = new AtomicInteger();
        try (var t = open()) {
            t.approve(QwenJointTrial.FROZEN);
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->{
                n.incrementAndGet();
                throw new java.io.IOException();
            }));
        }
        try (var t = open()) {
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->fail()));
            assertThrows(IllegalStateException.class,() -> t.execute("HOLDOUT",(r,b)->fail()));
        }
        assertEquals(1,n.get());
    }

    @Test void stopDuringFirstRankPreventsNextSend() throws Exception {
        var count = new AtomicInteger();
        try (var t = open()) {
            t.approve(QwenJointTrial.FROZEN);
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->{
                count.incrementAndGet();
                Files.createFile(root.resolve("STOP"));
                return simulate(r,b);
            }));
        }
        assertEquals(1,count.get());
    }

    @Test void expiredGrantCannotStart() throws Exception {
        try (var t = open()) { t.approve(QwenJointTrial.FROZEN); }
        try (var t = new QwenJointTrial(root,run,Clock.offset(clock,Duration.ofMinutes(31)))) {
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->fail()));
        }
    }

    @Test void protocolFailurePersistsOnlySafeDiagnosticsAndBlocksRetry() throws Exception {
        try (var t = open()) {
            t.approve(QwenJointTrial.FROZEN);
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->r?simulate(true,b):
                    SemanticFixture.envelope("{\"unexpected\":\"不得存储\"}")));
        }
        try (var t = open()) {
            assertThrows(IllegalStateException.class,() -> t.execute("DEV",(r,b)->fail()));
            assertThrows(IllegalStateException.class,() -> t.execute("HOLDOUT",(r,b)->fail()));
        }
        try (var store = new QwenAnswerTrial(root,run,clock,QwenJointTrial.CAP)) {
            String report = store.database().sql.queryForObject(
                    "select report from recipe_eval where status='DEV_INTERRUPTED'",String.class);
            assertFalse(report.contains("不得存储"));
            var parsed = SemanticFixture.JSON.readTree(report);
            assertEquals("STRUCTURE",parsed.path("failure").asText());
            assertEquals("BASELINE",parsed.path("stage").asText());
            assertEquals("M01",parsed.path("id").asText());
            assertEquals(4,parsed.path("rankings").size());
            assertEquals(5,parsed.path("requests").asInt());
            assertEquals(176000,parsed.path("totalNano").asLong());
        }
    }
}
