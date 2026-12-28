package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

class RecipeAnswerLedgerTest {
    private final KnowledgeFixture f = new KnowledgeFixture();
    private final String run = UUID.randomUUID().toString();
    private final String hash = "a".repeat(64);
    private RecipeAnswerLedger ledger() {
        f.options.isolated = true;
        f.db.sql.update("insert into recipe_cloud_grant values('ANSWER_EVAL',0,?)", Long.MAX_VALUE);
        new ResourceDatabasePopulator(new FileSystemResource("sql/V106__recipe_answer_attempt.sql")).execute(f.ds);
        return new RecipeAnswerLedger(f.db,f.budget,f.clock);
    }
    @Test void lifecycle() {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        assertNotNull(t);
        assertNull(l.reserve(run,"DEV","D01",1,hash));
        assertNull(l.reserve(run,"DEV","D01",2,hash));
        assertEquals(281600,f.sum("reserved"));
        assertTrue(l.begin(t));
        assertFalse(l.begin(t));
        assertTrue(l.settle(t,10,3));
        assertFalse(l.settle(t,10,3));
        assertEquals(4400,f.sum("spent"));
        assertNotNull(l.reserve(run,"DEV","D01",2,hash));
    }

    @Test void rerankUsesItsOwnRateHoldAndSingleRound() {
        var l = ledger();
        assertNull(l.reserve(run,"RERANK","M00",1,hash));
        assertNull(l.reserve(run,"RERANK","M25",1,hash));
        assertNull(l.reserve(run,"RERANK","M01",2,hash));
        var t = l.reserve(run,"RERANK","M01",1,hash);
        assertNotNull(t);
        assertEquals(512000L,f.sum("reserved"));
        assertEquals("cn-beijing/qwen3-rerank",f.db.sql.queryForObject(
                "select space_id from recipe_charge where attempt=?",String.class,t.id()));
        assertEquals(500L,f.db.sql.queryForObject(
                "select rate_nano from recipe_charge where attempt=?",Long.class,t.id()));
        assertEquals(500L,f.db.sql.queryForObject(
                "select input_nano_per_token from recipe_answer_attempt where attempt=?",Long.class,t.id()));
        assertEquals(0L,f.db.sql.queryForObject(
                "select output_nano_per_token from recipe_answer_attempt where attempt=?",Long.class,t.id()));
        assertTrue(l.begin(t));
        assertTrue(l.settle(t,1024,0));
        assertEquals(512000L,f.sum("spent"));
        assertEquals(0L,f.sum("reserved"));
        assertEquals(1024,f.db.sql.queryForObject(
                "select input_tokens from recipe_answer_attempt where attempt=?",Integer.class,t.id()));
        assertEquals(0,f.db.sql.queryForObject(
                "select output_tokens from recipe_answer_attempt where attempt=?",Integer.class,t.id()));
        assertNull(l.reserve(run,"RERANK","M01",2,hash));
    }

    @Test void rerankUnknownUsageKeepsItsFullHold() {
        var l = ledger();
        var t = l.reserve(run,"RERANK","M02",1,hash);
        assertTrue(l.begin(t));
        assertFalse(l.settle(t,1025,0));
        assertEquals(512000L,f.sum("reserved"));
        assertEquals("UNKNOWN",f.db.sql.queryForObject(
                "select state from recipe_answer_attempt where attempt=?",String.class,t.id()));
        assertNull(l.reserve(run,"RERANK","M02",1,hash));
    }
    @Test void shutdownAndUnknown() {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        f.db.sql.update("delete from recipe_cloud_grant where purpose='ANSWER_EVAL'");
        assertFalse(l.begin(t));
        assertEquals(0,f.sum("reserved"));
        f.db.sql.update("insert into recipe_cloud_grant values('ANSWER_EVAL',0,?)",Long.MAX_VALUE);
        assertNull(l.reserve(run,"DEV","D01",1,hash));
        var u = l.reserve(run,"DEV","D02",1,hash);
        assertTrue(l.begin(u));
        assertFalse(l.settle(u,1025,1));
        assertEquals(281600,f.sum("reserved"));
        assertNull(l.reserve(run,"DEV","D02",2,hash));
    }
    @Test void concurrentReplay() throws Exception {
        var l = ledger();
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<RecipeAnswerLedger.Ticket>> jobs = new ArrayList<>();
            for(int i=0;i<16;i++) jobs.add(() -> l.reserve(run,"DEV","D01",1,hash));
            int n=0;
            for(var result : pool.invokeAll(jobs)) if(result.get()!=null) n++;
            assertEquals(1,n);
        } finally { pool.shutdownNow(); }
    }

    @Test void monthAndRestart() {
        ledger();
        var december = new RecipeAnswerLedger(f.db,f.budget,
                Clock.fixed(Instant.parse("2026-12-31T15:59:59Z"),ZoneOffset.UTC));
        var january = new RecipeAnswerLedger(f.db,f.budget,
                Clock.fixed(Instant.parse("2026-12-31T16:00:01Z"),ZoneOffset.UTC));
        var t = december.reserve(run,"DEV","D01",1,hash);
        assertEquals("2026-12",t.month());
        assertTrue(december.begin(t));
        assertNull(january.reserve(run,"DEV","D02",1,hash));
        assertTrue(january.settle(t,1,1));
        assertNull(january.reserve(run,"DEV","D01",1,hash));
        assertEquals("2027-01",january.reserve(run,"DEV","D02",1,hash).month());
        assertEquals(1000L,f.db.sql.queryForObject(
                "select spent from recipe_month where month_key='2026-12'",Long.class));
    }

    @Test void revokedAndDateChange() {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        f.db.sql.update("delete from recipe_cloud_grant where purpose='ANSWER_EVAL'");
        assertFalse(l.begin(t));
        assertEquals(0,f.sum("reserved"));
        f.db.sql.update("insert into recipe_cloud_grant values('ANSWER_EVAL',0,?)",Long.MAX_VALUE);
        var old = new RecipeAnswerLedger(f.db,f.budget,
                Clock.fixed(Instant.parse("2030-01-01T15:59:59Z"),ZoneOffset.UTC));
        var next = new RecipeAnswerLedger(f.db,f.budget,
                Clock.fixed(Instant.parse("2030-01-01T16:00:01Z"),ZoneOffset.UTC));
        var u = old.reserve(run,"DEV","D02",1,hash);
        assertNotNull(u);
        assertFalse(next.begin(u));
        assertEquals(0,f.sum("reserved"));
    }
    @Test void exactBatchCap() {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        assertTrue(l.begin(t));
        assertTrue(l.settle(t,1,1));
        f.db.sql.update("update recipe_charge set actual=9718401 where attempt=?",t.id());
        assertNull(l.reserve(run,"DEV","D02",1,hash));
        f.db.sql.update("update recipe_charge set actual=9718400 where attempt=?",t.id());
        assertNotNull(l.reserve(run,"DEV","D02",1,hash));
    }
    @Test void vectorAndAnswerShareLastMonthlyBalance() throws Exception {
        var l = ledger();
        f.options.monthly = java.math.BigDecimal.ONE;
        String month = YearMonth.now(f.clock.withZone(RecipeBudget.ZONE)).toString();
        f.db.sql.update("insert into recipe_month(month_key,spent) values(?,?)",
                month,RecipeBudget.YUAN - 281600);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> l.reserve(run,"DEV","D01",1,hash));
            var b = pool.submit(() -> f.budget.reserve(RecipeTrialRunner.EVAL));
            int winners = (a.get()!=null ? 1 : 0) + (b.get()!=null ? 1 : 0);
            assertEquals(1,winners);
        } finally { pool.shutdownNow(); }
    }

    @Test
    void disabledVectorConfigurationDoesNotOpenDatabaseConnections() {
        var db = org.mockito.Mockito.mock(RecipeDatabase.class);
        var options = new RecipeOptions();
        var budget = new RecipeBudget(db, options, f.clock, f.guard, ignored -> java.math.BigDecimal.ZERO, null);
        assertFalse(budget.allowed(RecipeTrialRunner.EVAL));
        org.mockito.Mockito.verifyNoInteractions(db);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"day","month","stop"})
    void rejectChangedLimitsBeforeDispatch(String change) {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        assertNotNull(t);
        switch (change) {
            case "day" -> f.options.daily = new java.math.BigDecimal("0.0001");
            case "month" -> f.options.monthly = new java.math.BigDecimal("0.0001");
            case "stop" -> f.db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('agent.chat.enabled.mp',0),('agent.chat.enabled.mp',1)");
        }
        assertFalse(l.begin(t));
        assertFalse(l.begin(t));
        assertEquals(0,f.sum("reserved"));
        assertEquals(0,f.sum("spent"));
    }
    @Test void lateAnswerIsBilledButCannotBeDeliveredAfterRestart() {
        var l = ledger();
        var t = l.reserve(run,"DEV","D01",1,hash);
        assertTrue(l.begin(t));
        f.db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('ai.master.enabled.mp',0),('ai.master.enabled.mp',1)");
        assertTrue(l.settle(t,10,3));
        assertFalse(l.deliverable(t));
        assertEquals(4400,f.sum("spent"));
        assertEquals(0,f.sum("reserved"));
        var next = l.reserve(UUID.randomUUID().toString(),"DEV","D01",1,hash);
        assertTrue(l.begin(next));
        assertTrue(l.settle(next,10,3));
        assertTrue(l.deliverable(next));
    }
}
