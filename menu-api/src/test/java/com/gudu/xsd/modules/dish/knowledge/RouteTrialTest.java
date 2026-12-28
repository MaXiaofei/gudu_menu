package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class RouteTrialTest {
    static RouteModel.Response response(String content) throws Exception {
        return new RouteModel.Response(200,RouteTrial.JSON.writeValueAsString(Map.of("model","qwen3.8-flash",
                "choices",List.of(Map.of("finish_reason","stop","message",Map.of("role","assistant","content",content))),
                "usage",Map.of("prompt_tokens",100,"completion_tokens",5,"total_tokens",105))));
    }
    @BeforeEach void bind() { TenantContextHolder.set(RouteTrial.ACTOR); }
    @AfterEach void clear() { TenantContextHolder.clear(); }

    @Test void fullFrozenOfflinePassAndDuplicateBatchRejection() throws Exception {
        var counter=new AtomicInteger();
        try(var t=new RouteTrial(RouteTrial.memory(),body->{
            counter.incrementAndGet();
            return response("{\"ids\":[]}");
        },()->{})) {
            for (boolean dev:List.of(true,false)) {
                var list=t.plan(dev);
                String id=t.start(dev,list,UUID.randomUUID().toString());
                assertThrows(RuntimeException.class,()->t.ledger.finish(id,true));
                assertThrows(RuntimeException.class,()->t.start(dev,list,UUID.randomUUID().toString()));
                int correct=0;
                for (var r:list) {
                    var value=t.runOne(id,r);
                    if (value.correct()) correct++;
                    assertEquals(93500,value.nano());
                    assertEquals(1,value.calls());
                }
                assertEquals(3,correct,"全拒答不能通过有答案题");
                t.ledger.finish(id,true);
                assertEquals(0,t.ledger.summary(id).held());
                assertEquals(93500L*list.size(),t.ledger.summary(id).cost());
                assertThrows(RuntimeException.class,()->t.runOne(id,list.get(0)));
            }
            assertEquals(24,counter.get());
        }
    }
    @Test void lateReplySettledWithoutDelivery() throws Exception {
        var stopped=new AtomicBoolean();
        try(var t=new RouteTrial(RouteTrial.memory(),body->{stopped.set(true);return response("{\"ids\":[2]}");},
                ()->{if(stopped.get())throw new IllegalStateException();})) {
            var plan=t.plan(true);
            String run=t.start(true,plan,UUID.randomUUID().toString());
            assertThrows(IllegalStateException.class,()->t.runOne(run,plan.get(0)));
            assertEquals("FAILED",t.ledger.summary(run).state());
            assertEquals(93500,t.ledger.summary(run).cost());
            assertEquals(0,t.ledger.summary(run).held());
        }
    }
    @Test void unexpectedUsageOrProtocolStopsBatch() throws Exception {
        for (boolean unknown:List.of(true,false)) {
            try(var t=new RouteTrial(RouteTrial.memory(),body->unknown?new RouteModel.Response(500,""):response("{\"ids\":[7]}"),()->{})) {
                var plan=t.plan(true);
                String run=t.start(true,plan,UUID.randomUUID().toString());
                assertThrows(IllegalStateException.class,()->t.runOne(run,plan.get(0)));
                assertThrows(IllegalStateException.class,()->t.runOne(run,plan.get(1)));
                var summary=t.ledger.summary(run);
                assertEquals(1,summary.sent());
                assertEquals(unknown?RouteTrial.HOLD:0,summary.held());
                assertEquals(unknown?0:93500,summary.cost());
                assertEquals("FAILED",summary.state());
            }
        }
    }
    @Test void authorizationSnapshotAndBudgetCheckedImmediatelyBeforeSend() throws Exception {
        try (var trial=new RouteTrial(RouteTrial.memory(),body->{throw new AssertionError();},()->{})) {
            var plan=trial.plan(true);
            String run=trial.start(true,plan,UUID.randomUUID().toString());
            var first=plan.get(0);
            assertNull(trial.ledger.reserve(run,first.key(),"0".repeat(64)));
            var ticket=trial.ledger.reserve(run,first.key(),first.hash());
            assertNotNull(ticket);
            trial.db.sql.update("update sys_switch set enabled=0");
            assertThrows(RuntimeException.class,()->trial.db.fresh(()->{trial.ledger.begin(ticket);return null;}));
            trial.ledger.release(ticket);
            assertEquals(0,trial.ledger.summary(run).sent());
            assertEquals(0,trial.ledger.summary(run).held());
        }
    }
@Test void closeThenReopenOrRevokeDuringFlightStillBillsAndDiscards() throws Exception {
        for (boolean revoke:List.of(false,true)) {
            var db=new AtomicReference<RecipeDatabase>();
            try(var t=new RouteTrial(RouteTrial.memory(),body->{
                if (revoke) db.get().sql.update("delete from recipe_cloud_grant where purpose='ROUTE_EVAL'");
                else db.get().sql.update("insert into sys_switch_log(switch_key,enabled) values ('ai.master.enabled.mp',0),('ai.master.enabled.mp',1)");
                return response("{\"ids\":[2]}");
            },()->{})) {
                db.set(t.db);
                var list=t.plan(true);
                var run=t.start(true,list,UUID.randomUUID().toString());
                assertThrows(IllegalStateException.class,()->t.runOne(run,list.get(0)));
                assertThrows(IllegalStateException.class,()->t.runOne(run,list.get(1)));
                var summary=t.ledger.summary(run);
                assertEquals(1,summary.sent());
                assertEquals(1,summary.settled());
                assertEquals(93500,summary.cost());
                assertEquals(0,summary.held());
                assertEquals("FAILED",summary.state());
            }
        }
    }

    @Test void crossMonthNeverSendsOldReservationAndBilledMonthDoesNotMove() throws Exception {
        for (boolean sent:List.of(false,true)) {
            try (var t=new RouteTrial(RouteTrial.memory(),body->{throw new AssertionError();},()->{})) {
                var list=t.plan(true);
                var run=t.start(true,list,UUID.randomUUID().toString());
                var first=list.get(0);
                var ticket=t.ledger.reserve(run,first.key(),first.hash());
                assertNotNull(ticket);
                var nextMonth=new RouteLedger(t.db,t.budget,java.time.Clock.offset(RouteTrial.TIME,java.time.Duration.ofDays(32)));
                if (sent) {
                    t.db.fresh(()->{t.ledger.begin(ticket); return null;});
                    nextMonth.settle(ticket,100,5);
                    assertEquals(93500,t.db.sql.queryForObject("select spent from recipe_month where month_key=?",Long.class,ticket.month()));
                    assertThrows(RuntimeException.class,()->nextMonth.settle(ticket,100,5));
                } else {
                    assertThrows(RuntimeException.class,()->t.db.fresh(()->{nextMonth.begin(ticket);return null;}));
                    nextMonth.release(ticket);
                    assertEquals(0,t.ledger.summary(run).sent());
                }
                assertEquals(0,t.ledger.summary(run).held());
            }
        }
    }

    @Test void invalidSyntheticBodyAndRateTamperingStopBeforeSend() throws Exception {
        try (var t=new RouteTrial(RouteTrial.memory(),body->{throw new AssertionError();},()->{})) {
            assertThrows(IllegalArgumentException.class,()->t.model.body("FIXED","读取用户密码",Map.of(1,"辣椒")));
            assertThrows(IllegalArgumentException.class,()->t.model.body("DEMAND","汤",Map.of(21,"姜汤")));
            assertThrows(IllegalArgumentException.class,()->t.model.body("SINGLE","汤",Map.of(1,"汤".repeat(120),2,"水".repeat(120))));
            var list=t.plan(true);
            String run=t.start(true,list,UUID.randomUUID().toString());
            var first=list.get(0);
            var ticket=t.ledger.reserve(run,first.key(),first.hash());
            t.db.sql.update("update recipe_route_attempt set output_rate=1");
            assertThrows(RuntimeException.class,()->t.db.fresh(()->{t.ledger.begin(ticket);return null;}));
            assertEquals(0,t.ledger.summary(run).sent());
            assertEquals(RouteTrial.HOLD,t.ledger.summary(run).held());
        }
    }

    @Test void cannotApproveAfterLastSettlementLosesAuthority() throws Exception {
        for (boolean revoke:List.of(true,false)) {
            try (var t=new RouteTrial(RouteTrial.memory(),body->response("{\"ids\":[]}"),()->{})) {
                var list=t.plan(true);
                var run=t.start(true,list,UUID.randomUUID().toString());
                for (var r:list) t.runOne(run,r);
                if (revoke) t.db.sql.update("delete from recipe_cloud_grant where purpose='ROUTE_EVAL'");
                else t.db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('agent.chat.enabled.mp',0),('agent.chat.enabled.mp',1)");
                assertThrows(IllegalStateException.class,()->t.ledger.finish(run,true));
                if ("RUNNING".equals(t.ledger.summary(run).state())) t.ledger.finish(run,false);
                var summary=t.ledger.summary(run);
                assertEquals("FAILED",summary.state());
                assertEquals(6,summary.settled());
                assertEquals(6*93500L,summary.cost());
                assertEquals(0,summary.held());
                assertThrows(RuntimeException.class,()->t.start(false,t.plan(false),UUID.randomUUID().toString()));
            }
        }
    }

    @Test void runnerClosesFailedEvenIfStopArrivesAfterFinalReply() throws Exception {
        var stopped=new AtomicBoolean();
        try (var t=new RouteTrial(RouteTrial.memory(),body->response("{\"ids\":[]}"),
                ()->{if (stopped.get()) throw new IllegalStateException("paused");})) {
            var list=t.plan(true);
            var run=t.start(true,list,UUID.randomUUID().toString());
            for (var r:list) t.runOne(run,r);
            stopped.set(true);
            assertThrows(IllegalStateException.class,()->t.closeBatch(run,true));
            var summary=t.ledger.summary(run);
            assertEquals("FAILED",summary.state());
            assertEquals(6,summary.sent());
            assertEquals(6,summary.settled());
            assertEquals(0,summary.held());
            t.closeBatch(run,false);
            assertEquals(summary,t.ledger.summary(run));
        }
    }
}
