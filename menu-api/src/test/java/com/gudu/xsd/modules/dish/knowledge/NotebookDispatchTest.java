package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.agent.recipe.TaskMeter;
import com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.math.BigDecimal;
import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.gudu.xsd.modules.dish.knowledge.NotebookGenerationTest.*;
import static com.gudu.xsd.modules.dish.knowledge.RouteTrial.*;

class NotebookDispatchTest {
    enum Change { REOPEN, DAILY, MONTHLY, FROZEN, NEXT_DAY, REVOKED, STOPPED, READ_ERROR }

    @BeforeEach void enter() { TenantContextHolder.set(ACTOR); }
    @AfterEach void leave() { TenantContextHolder.clear(); }

    @ParameterizedTest @EnumSource(Change.class)
    void committedHoldDoesNotAuthorizeLateSend(Change change) throws Exception {
        try (var env = new RouteTrial(memory(), ignored -> {throw new AssertionError();}, () -> {})) {
            var cfg = settings("synthetic");
            var db = env.db;
            var clock = mock(Clock.class);
            var start = TIME.instant();
            when(clock.withZone(any())).thenReturn(clock);
            when(clock.getZone()).thenReturn(RecipeBudget.ZONE);
            when(clock.instant()).thenReturn(start);
            when(clock.millis()).thenReturn(start.toEpochMilli());
            var limits = mock(AiGuardConfigRepository.class);
            var budget = new RecipeBudget(db,cfg,clock,limits,t -> BigDecimal.ZERO,null);
            var sends = new AtomicInteger();
            var model = new NotebookGeneration(db,budget,clock,cfg,body -> {
                sends.incrementAndGet();
                return new RouteModel.Response(503,null);
            });
            var task = env.meter.open(new TaskMeter.Key(1,2,3,"dispatch"),Recipe.hash(NotebookGeneration.body(QUESTION)),
                    "DEMAND",TaskMeter.Budget.SINGLE_ACTION);
            var checks = new AtomicInteger();
            var commits = new AtomicInteger();
            Runnable guard = () -> {
                if (db.sql.queryForObject("select count(*) from sys_switch_log where enabled=0",Integer.class)>0)
                    throw new IllegalStateException("REVOKED");
                if (checks.incrementAndGet()!=2) return;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        commits.incrementAndGet();
                        switch (change) {
                            case REOPEN -> db.fresh(() -> db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('ai.master.enabled.mp',0),('ai.master.enabled.mp',1)"));
                            case DAILY -> cfg.daily = BigDecimal.valueOf(MAX-1,9);
                            case MONTHLY -> cfg.monthly = BigDecimal.valueOf(MAX-1,9);
                            case FROZEN -> db.fresh(() -> db.sql.update("update recipe_month set blocked=1"));
                            case NEXT_DAY -> when(clock.instant()).thenReturn(start.plus(Duration.ofDays(1)));
                            case REVOKED -> db.fresh(() -> db.sql.update("update sys_switch set enabled=0"));
                            case STOPPED -> env.meter.stop(task,"OPERATOR");
                            case READ_ERROR -> when(limits.loadAll()).thenThrow(new IllegalStateException("unavailable"));
                        }
                    }
                });
            };
            assertThatThrownBy(() -> model.generate(QUESTION,guard,env.meter,task)).isInstanceOf(RuntimeException.class);
            assertThat(commits.get()).isOne();
            assertThat(sends.get()).isZero();
            assertThat(db.sql.queryForObject("select count(*) from recipe_charge where actual=0 and tokens=0 and cancelled=true",Integer.class)).isOne();
            assertThat(db.sql.queryForObject("select reserved+spent from recipe_month",Long.class)).isZero();
            assertThat(db.sql.queryForObject("select blocked from recipe_month",Integer.class)).isEqualTo(change==Change.FROZEN ? 1 : 0);
            assertThat(env.meter.stats(task).pending()).isZero();
            assertThat(env.meter.stats(task).cost()).isZero();
            assertThatThrownBy(() -> model.generate(QUESTION,guard,env.meter,task)).isInstanceOf(RuntimeException.class);
            assertThat(sends.get()).isZero();
            assertThat(db.sql.queryForObject("select reserved from recipe_month",Long.class)).isZero();
        }
    }
}
