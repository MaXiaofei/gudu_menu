package com.gudu.xsd.modules.dish.knowledge;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

class RecipeBudgetTest extends KnowledgeFixture {
    @Test
    void masterStopsReservationsAndRetriesWhileStandaloneSwitchIsOn() throws Exception {
        db.sql.update("insert into sys_switch values('ai.master.enabled.mp',0)");
        assertThat(budget.reserve(permit)).isNull();
        assertThat(budget.allowed(new RecipeBudget.Permit(RecipeBudget.Purpose.QUERY,0))).isFalse();
        assertThat(sum("reserved")).isZero();
        db.sql.update("update sys_switch set enabled=1 where switch_key='ai.master.enabled.mp'");
        when(client.send(any())).thenAnswer(call -> {
            db.sql.update("update sys_switch set enabled=0 where switch_key='ai.master.enabled.mp'");
            return new BailianClient.Reply(429,-1,null);
        });
        assertThatThrownBy(()->gateway.embed("合成菜名",permit,()->true,new CloudVectors.Usage(Long.MAX_VALUE)))
                .isInstanceOf(CloudVectors.Failure.class);
        verify(client,times(1)).send(any());
        assertThat(sum("reserved")).isZero();
    }

    @Test
    void concurrentReservationAndDuplicateCallback() throws Exception {
        options.monthly = new BigDecimal("0.0001536");
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<RecipeBudget.Ticket>> tasks =
                    Collections.nCopies(4, () -> budget.reserve(permit));
            var tickets = new ArrayList<RecipeBudget.Ticket>();
            for (var future : pool.invokeAll(tasks))
                if (future.get() != null) tickets.add(future.get());
            assertThat(tickets).hasSize(1);
            assertThat(sum("reserved")).isEqualTo(153600);
            budget.settle(tickets.get(0), 1);
            budget.settle(tickets.get(0), 1);
            assertThat(sum("spent")).isEqualTo(150);
            assertThat(sum("reserved")).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectUnknownLimitAndDailyOverdraft() {
        options.rate = 0;
        assertThat(budget.reserve(permit)).isNull();
        options.rate = 150;
        when(guard.loadAll()).thenReturn(Map.of("budget.daily_yuan", "0.0001"));
        assertThat(budget.reserve(permit)).isNull();
        assertThat(sum("reserved")).isZero();
        when(guard.loadAll()).thenThrow(new IllegalStateException("数据库不可用"));
        assertThatThrownBy(() -> budget.reserve(permit)).isInstanceOf(IllegalStateException.class);
        assertThat(sum("reserved")).isZero();
    }

    @Test
    void warningAndDelayedSettlement() {
        var old =
                new RecipeBudget(
                        db,
                        options,
                        Clock.fixed(Instant.parse("2025-12-31T15:59:59Z"), ZoneOffset.UTC),
                        guard,
                        t -> BigDecimal.ZERO,
                        consentService);
        var t = old.reserve(permit);
        assertThat(t.month()).isEqualTo("2025-12");
        db.sql.update("update recipe_month set spent=15999999999");
        budget.settle(t, 1);
        assertThat(sum("warned")).isEqualTo(1);
        db.sql.update("update recipe_month set spent=20000000000");
        assertThat(old.reserve(permit)).isNull();
        assertThat(budget.reserve(permit)).isNotNull();
    }

    @Test
    void invalidReplyAndRequestShape() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var c = new BailianClient(mapper);
        var req = c.request("番茄", "mock");
        assertThat(req.uri().getHost()).isEqualTo("dashscope.aliyuncs.com");
        for (var data : List.of(new float[1], new float[768], unit(0))) {
            var body =
                    mapper.writeValueAsString(
                            Map.of(
                                    "output",
                                    Map.of(
                                            "embeddings",
                                            List.of(Map.of("index", 0, "embedding", data))),
                                    "usage",
                                    Map.of("input_tokens", 4)));
            assertThat(c.parse(200, body).vector() != null).isEqualTo(data[0] == 1);
            assertThat(c.parse(200, body.replace("1.0", "1e1000")).vector()).isNull();
        }
        assertThat(c.parse(200, "{}").vector()).isNull();
    }

    @Test
    void boundedRetryAndUnknownCharge() throws Exception {
        when(client.send(any()))
                .thenReturn(
                        new BailianClient.Reply(429, -1, null),
                        new BailianClient.Reply(200, 4, unit(0)));
        var usage = new CloudVectors.Usage(500000);
        assertThat(gateway.embed("番茄", permit, () -> true, usage)).hasSize(768);
        assertThat(usage.attempts).isEqualTo(2);
        assertThat(usage.cost()).isEqualTo(600);
        when(client.send(any())).thenThrow(new java.net.http.HttpTimeoutException("private"));
        assertThatThrownBy(() -> gateway.embed("番茄", permit, () -> true, usage))
                .hasMessage("UNKNOWN");
        assertThat(sum("reserved")).isEqualTo(153600);
        verify(client, times(3)).send(any());
    }

    @Test
    void closureLateReplyNoCredentialsOrGrant() throws Exception {
        var usage = new CloudVectors.Usage(Long.MAX_VALUE);
        options.key = "";
        assertThatThrownBy(() -> gateway.embed("番茄", permit, () -> true, usage))
                .hasMessage("PAUSED");
        options.key = "mock";
        var other = new RecipeBudget.Permit(RecipeBudget.Purpose.FAMILY, 9);
        assertThatThrownBy(() -> gateway.embed("番茄", other, () -> true, usage))
                .hasMessage("PAUSED");
        assertThatThrownBy(() -> gateway.embed("番".repeat(350), permit, () -> true, usage))
                .hasMessage("INPUT");
        when(client.send(any()))
                .thenAnswer(
                        a -> {
                            db.sql.update("update sys_switch set enabled=0");
                            return new BailianClient.Reply(200, 3, unit(0));
                        });
        assertThatThrownBy(() -> gateway.embed("番茄", permit, () -> true, usage))
                .hasMessage("PAUSED");
        assertThatThrownBy(() -> gateway.embed("番茄", permit, () -> true, usage))
                .hasMessage("PAUSED");
        assertThat(sum("spent")).isEqualTo(450);
        verify(client).send(any());
    }
    @Test
    void lowerLimitAfterHoldStopsDispatch() throws Exception {
        when(client.send(any())).thenReturn(new BailianClient.Reply(200, 2, new float[]{1}));
        assertThatThrownBy(() -> gateway.embed("降额", permit, () -> {
            if (sum("reserved") > 0) options.monthly = new BigDecimal("0.0001");
            return true;
        }, new CloudVectors.Usage(Long.MAX_VALUE))).isInstanceOf(CloudVectors.Failure.class);
        verify(client, never()).send(any());
        assertThat(sum("reserved")).isZero();
        assertThat(sum("spent")).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {200, 429})
    void reopenedSwitchDoesNotReviveOldAttempt(int status) throws Exception {
        when(client.send(any())).thenAnswer(call -> {
            db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('ai.master.enabled.mp',0),('ai.master.enabled.mp',1)");
            return new BailianClient.Reply(status, 2, new float[]{1});
        });
        assertThatThrownBy(() -> gateway.embed("旧任务", permit, () -> true,
                new CloudVectors.Usage(Long.MAX_VALUE))).isInstanceOf(CloudVectors.Failure.class);
        verify(client, times(1)).send(any());
        assertThat(sum("reserved")).isZero();
        assertThat(sum("spent")).isEqualTo(status == 200 ? 300 : 0);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"frozen", "daily", "date", "log"})
    void dispatchRechecksAfterReservation(String problem) throws Exception {
        assertThatThrownBy(() -> gateway.embed("检查预占", permit, () -> {
            if (sum("reserved") > 0) {
                switch (problem) {
                    case "frozen" -> db.sql.update("update recipe_month set blocked=1");
                    case "daily" -> options.daily = new BigDecimal("0.0001");
                    case "date" -> db.sql.update("update recipe_charge set billed_on='2001-01-01'");
                    case "log" -> db.sql.execute("drop table sys_switch_log");
                }
            }
            return true;
        }, new CloudVectors.Usage(Long.MAX_VALUE))).isInstanceOf(CloudVectors.Failure.class);
        verify(client, never()).send(any());
        assertThat(sum("reserved")).isZero();
        assertThat(db.sql.queryForObject("select count(*) from recipe_charge where cancelled=true and actual=0",
                Integer.class)).isEqualTo(1);
    }
}
