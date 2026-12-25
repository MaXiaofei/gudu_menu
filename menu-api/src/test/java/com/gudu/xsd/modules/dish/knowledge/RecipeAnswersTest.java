package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeAnswers.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class RecipeAnswersTest extends KnowledgeFixture {
    private final AnswerKitchen kitchen = new AnswerKitchen(this);
    private final RecipeAnswers service = kitchen.service();

    private Request query(long id) {
        return new Request("meal-41", id, null, "盐多少克，最后怎么做？");
    }

    @Test
    void onlyRequestedCurrentFactsWithIndependentCitations() {
        family(() -> {
            var answer = service.answer(query(42));
            assertThat(answer.status()).isEqualTo(Status.PARTIAL);
            assertThat(answer.items()).hasSize(2);
            assertThat(answer.items().get(0).text()).contains("少许", "克");
            assertThat(answer.items().get(1).text()).contains("关火收汁");
            var visible = catalog.visible(List.of(42L)).get(42L);
            assertThat(answer.items()).extracting(i -> i.evidence().field())
                    .containsExactly("ingredient/2", "step/12");
            assertThat(answer.items()).allSatisfy(item -> {
                assertThat(item.evidence().digest()).isEqualTo(visible.digest());
                assertThat(item.evidence().dishId()).isEqualTo(42);
            });
            assertThat(answer.items().get(1).evidence().spans())
                    .containsExactly(new Recipe.Span(11, 0, 68));
            assertThat(sum("spent")).isZero();
            assertThat(sum("reserved")).isZero();
        });
        verifyNoInteractions(client);
    }

    @Test
    void matchingNamesNeedAnExplicitChoiceAndHaveNoExternalHints() {
        family(() -> {
            var byName = new Request("named", null, "番茄炒蛋", "西红柿用多少？");
            assertThat(service.answer(byName)).isEqualTo(new Result(Status.CLARIFY, List.of()));
            assertThat(service.answer(query(44))).isEqualTo(service.answer(query(404)));
            assertThat(service.answer(query(44))).isEqualTo(new Result(Status.MISSING, List.of()));
            assertThat(service.answer(new Request("x", 42L, "别的菜", "最后一步")))
                    .isEqualTo(new Result(Status.CLARIFY, List.of()));
            db.sql.update("update dish set offline_at=current_timestamp where id=43");
            var unique = service.answer(byName);
            assertThat(unique.status()).isEqualTo(Status.ANSWERED);
            assertThat(unique.items().get(0).evidence().value()).isEqualTo("2个");
        });
    }

    @Test
    void rejectAbsentSystemGuestAndStaleIdentity() {
        assertThat(service.answer(query(42)).items()).isEmpty();
        TenantContextHolder.runAs(TenantContext.guest(),
                () -> assertThat(service.answer(query(42)).items()).isEmpty());
        family(() -> {
            TenantContextHolder.runAsSystem(() -> assertThat(service.answer(query(42)).items()).isEmpty());
            db.sql.update("update account set status='DISABLED' where id=3");
            assertThat(service.answer(query(42)).items()).isEmpty();
        });
    }

    @Test
    void noReadWhenPausedAndNoFalseMissingWhenDatabaseUnavailable() {
        family(() -> {
            db.sql.update("update sys_switch set enabled=0");
            assertThat(service.answer(query(42))).isEqualTo(new Result(Status.PAUSED, List.of()));
            db.sql.update("update sys_switch set enabled=1");
            db.sql.execute("drop table dish_step");
            assertThat(service.answer(query(42))).isEqualTo(new Result(Status.UNAVAILABLE, List.of()));
        });
    }

    @Test
    void oldTransactionMustSeeShutdownBeforeNewQuestion() {
        family(() -> new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx -> {
            assertThat(service.answer(query(42)).items()).isNotEmpty();
            CompletableFuture.runAsync(
                    () -> db.sql.update("insert into sys_switch values('ai.master.enabled.mp',0)")).join();
            assertThat(service.answer(query(42))).isEqualTo(new Result(Status.PAUSED, List.of()));
        }));
    }

    private Request action() {
        db.sql.update("update dish_step set text='第一次收汁' where id=2");
        return new Request("action-9", 42L, null, "哪几步收汁？");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "delete from family_membership where account_id=3",
            "update family set status='INACTIVE' where id=1",
            "update dish_step set text='改用小火' where id=12",
            "update dish set family_id=2 where id=42",
            "update dish set offline_at=current_timestamp where id=42",
            "update dish set deleted=1 where id=42",
            "update sys_switch set enabled=0",
            "insert into sys_switch values('ai.master.enabled.mp',0)"
    })
    void discardAllEvidenceIfStateChangesWhileSelecting(String change) {
        family(() -> {
            var invoked = new java.util.concurrent.atomic.AtomicBoolean();
            var result = service.answer(action(), (task, action, candidates, valid) -> {
                invoked.set(true);
                assertThat(valid.getAsBoolean()).isTrue();
                assertThat(db.sql.update(change)).isOne();
                assertThat(valid.getAsBoolean()).isFalse();
                // 即便选择器错误地接受了迟到结果，交付边界仍须丢弃。
                return List.of(2, 12);
            });
            assertThat(invoked).isTrue();
            assertThat(result.items()).isEmpty();
            assertThat(result.status()).isIn(Status.UNAVAILABLE, Status.MISSING, Status.PAUSED);
        });
    }

    @Test
    void changingCurrentHouseholdWithoutLosingMembershipStillInvalidatesTheTurn() {
        family(() -> {
            db.sql.update("insert into family_membership values(3,2)");
            var result = service.answer(action(), (task, action, candidates, valid) -> {
                TenantContextHolder.set(new TenantContext(2L, 3L, 7L, "MEMBER"));
                assertThat(valid.getAsBoolean()).isFalse();
                return List.of(2, 12);
            });
            assertThat(result).isEqualTo(new Result(Status.UNAVAILABLE, List.of()));
        });
    }

    @Test
    void byNameBecomingAmbiguousDuringSelectionMustDiscardOldAnswer() {
        family(() -> {
            action();
            db.sql.update("update dish set name='新菜' where id=42");
            var request = new Request("named", null, "新菜", "哪几步收汁？");
            var result = service.answer(request, (task, action, candidates, valid) -> {
                db.sql.update("update dish set name='新菜' where id=43");
                return List.of(2, 12);
            });
            assertThat(result).isEqualTo(new Result(Status.CLARIFY, List.of()));
        });
    }

    @Test
    void householdContentAndOrdinaryRuntimeNeverEnterSelector() {
        family(() -> {
            Picker forbidden = (task, action, candidates, valid) -> {
                throw new AssertionError("不应触发选择器");
            };
            var request = action();
            options.isolated = false;
            assertThat(service.answer(request, forbidden).status()).isEqualTo(Status.CLARIFY);
            options.isolated = true;
            db.sql.update("update dish set family_id=1 where id=42");
            assertThat(service.answer(request, forbidden).status()).isEqualTo(Status.CLARIFY);
            assertThat(service.answer(query(42), forbidden).status()).isEqualTo(Status.PARTIAL);
        });
    }

    @Test
    void noRawQuestionInDiagnosticsOrUnexpectedEcho() {
        family(() -> {
            String marker = "我的口令保密";
            Request unknown = new Request("unknown", 42L, null, marker + "多少克？");
            assertThat(unknown.toString()).doesNotContain(marker);
            assertThat(service.answer(unknown).items()).allSatisfy(i -> {
                assertThat(i.text()).doesNotContain(marker);
                assertThat(i.evidence()).isNull();
            });
        });
    }

    @Test
    void nameLookupReadsOnlySelectedDishContentsAndDetectsDistantDuplicates() {
        family(() -> {
            db.sql.update("update dish set name='炖菜（２人）' where id=42");
            for (int i = 0; i < 75; i++)
                db.sql.update("insert into dish(id,name) values(?,?)", 100 + i, "炖菜不同做法" + i);
            var request = new Request("by-name", null, "炖菜(2人)", "第一步");
            assertThat(service.answer(request).status()).isEqualTo(Status.ANSWERED);
            db.sql.update("insert into dish(id,name) values(180,'炖菜(2人)')");
            db.sql.execute("drop table dish_step");
            // 只查菜名即可发现歧义，不为无关候选加载步骤和食材。
            assertThat(service.answer(request)).isEqualTo(new Result(Status.CLARIFY, List.of()));
        });
    }

    @Test
    void invalidRequestNeverSendsOrEchoesContext() {
        family(() -> {
            var bad = new Request("bad", 42L, null, "查".repeat(257));
            assertThat(service.answer(bad)).isEqualTo(new Result(Status.CLARIFY, List.of()));
            assertThat(service.answer(null)).isEqualTo(new Result(Status.CLARIFY, List.of()));
            assertThat(service.answer(new Request("id", null, null, "最后怎么做？")))
                    .isEqualTo(new Result(Status.CLARIFY, List.of()));
            db.sql.execute("drop table sys_switch");
            assertThat(service.answer(query(42))).isEqualTo(new Result(Status.PAUSED, List.of()));
        });
        verifyNoInteractions(client);
    }

    @Test
    void twoSentencesCannotSilentlyDropTheFirstQuestion() {
        family(() -> {
            var written = new Request("sentences", 42L, null, "盐多少克？最后怎么做？");
            assertThat(service.answer(written)).isEqualTo(service.answer(query(42)));
        });
    }

    @Test
    void mixedQuestionHandlesAnUnsupportedRequestSeparately() {
        family(() -> {
            var mixed = new Request("mixed", 42L, null, "西红柿几个，盐能用什么替代？");
            var result = service.answer(mixed);
            assertThat(result.status()).isEqualTo(Status.PARTIAL);
            assertThat(result.items()).extracting(Item::status).containsExactly(Status.ANSWERED, Status.MISSING);
            assertThat(result.items().get(0).text()).contains("番茄", "2个");
            assertThat(result.items().get(1).evidence()).isNull();
        });
    }
}
