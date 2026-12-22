package com.gudu.xsd.modules.dish.knowledge;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

class RecipeBatchBudgetTest extends KnowledgeFixture {
    private static final long MAX = 153600L;

    private void plan(int attempts, long max) {
        db.sql.execute(
                "create table if not exists recipe_migration(id varchar(36) primary key, family_id"
                    + " bigint, consent_version bigint,status varchar(24),max_nano"
                    + " bigint,max_attempts int,rate_nano bigint, space_id varchar(128))");
        db.sql.execute(
                "create table recipe_migration_item(batch_id varchar(36), dish_id bigint,"
                    + " target_rev bigint,status varchar(24))");
        db.sql.update("insert into recipe_migration_item values('m',42,7,'PENDING')");
        db.sql.update(
                "insert into"
                    + " recipe_migration(id,consent_version,status,max_nano,max_attempts,rate_nano,space_id)"
                    + " values('m',0,'RUNNING',?,?,150,?)",
                max,
                attempts,
                Recipe.spaceV2());
    }

    private CloudVectors.Usage use() {
        return new CloudVectors.Usage(20 * MAX, 42L, "m", 7, 0);
    }

    @Test
    void reservesAtomicallyWithinBatchAndSettlesOnce() throws Exception {
        plan(2, MAX);
        var pool = Executors.newFixedThreadPool(3);
        try {
            List<Callable<RecipeBudget.Ticket>> tasks =
                    Collections.nCopies(3, () -> budget.reserve(permit, use(), "test"));
            var got = new ArrayList<RecipeBudget.Ticket>();
            for (var f : pool.invokeAll(tasks)) if (f.get() != null) got.add(f.get());
            assertThat(got).hasSize(1);
            assertThat(sum("reserved")).isEqualTo(MAX);
            budget.settle(got.get(0), 4);
            budget.settle(got.get(0), 4);
            assertThat(sum("spent")).isEqualTo(600);
            assertThat(sum("reserved")).isZero();
            assertThat(budget.reserve(permit, use(), "next")).isNull();
            assertThat(
                            db.sql.queryForObject(
                                    "select count(*) from recipe_charge where batch_id='m' and"
                                        + " target_rev=7 and consent_version=0 and sync_id=42 and"
                                        + " length(input_hash)=64",
                                    Integer.class))
                    .isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void unknownChargeAndMonthChangeCannotResetBatch() {
        plan(2, 3 * MAX);
        var old =
                new RecipeBudget(
                        db,
                        options,
                        Clock.fixed(Instant.parse("2025-12-31T15:59:59Z"), ZoneOffset.UTC),
                        guard,
                        t -> BigDecimal.ZERO,
                        consentService);
        var first = old.reserve(permit, use(), "x");
        assertThat(first).isNotNull();
        assertThat(budget.reserve(permit, use(), "x")).isNull();
        budget.settle(first, 1);
        var next = budget.reserve(permit, use(), "y");
        assertThat(next).isNotNull();
        budget.settle(next, 0);
        assertThat(budget.reserve(permit, use(), "z")).isNull();
        assertThat(sum("spent")).isEqualTo(150);
    }

    @Test
    void rejectedScopePriceAndReleaseDoNotDebit() {
        plan(1, MAX);
        db.sql.update("update recipe_migration set family_id=1");
        assertThat(budget.reserve(permit, use(), "x")).isNull();
        db.sql.update("update recipe_migration set family_id=null, rate_nano=151");
        assertThat(budget.reserve(permit, use(), "x")).isNull();
        db.sql.update("update recipe_migration set rate_nano=150,status='PAUSED'");
        assertThat(budget.reserve(permit, use(), "x")).isNull();
        db.sql.update("update recipe_migration set status='RUNNING'");
        assertThat(budget.reserve(permit, new CloudVectors.Usage(MAX, 43L, "m", 7, 0), "x"))
                .isNull();
        assertThat(budget.reserve(permit, new CloudVectors.Usage(MAX, 42L, "m", 8, 0), "x"))
                .isNull();
        var unused = budget.reserve(permit, use(), "x");
        budget.releaseUnsent(unused);
        budget.releaseUnsent(unused);
        assertThat(
                        db.sql.queryForObject(
                                "select count(*) from recipe_charge where batch_id='m' and"
                                    + " cancelled=true",
                                Integer.class))
                .isEqualTo(1);
        assertThat(budget.reserve(permit, use(), "x")).isNotNull();
        assertThat(sum("reserved")).isEqualTo(MAX);
    }

    @Test
    void retryUsesAnotherAttempt() throws Exception {
        plan(1, MAX * 2);
        when(client.send(any())).thenReturn(new BailianClient.Reply(429, -1, null));
        assertThatThrownBy(() -> gateway.embed("x", permit, () -> true, use()))
                .isInstanceOf(CloudVectors.Failure.class);
        verify(client, times(1)).send(any());
        assertThat(sum("reserved")).isZero();
    }
}
