package com.gudu.xsd.modules.dish.knowledge;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gudu.xsd.common.tenant.TenantContextHolder;

import org.junit.jupiter.api.Test;

import java.util.*;

class RecipeKnowledgeTest extends KnowledgeFixture {
    private final RecipeLookup lookup =
            new RecipeLookup(catalog, state, null, budget, gateway, options);

    @Test
    void importedZeroIsNotAQuantity() {
        db.sql.update("update dish_ingredient set amount=0 where dish_id=42");
        var r = catalog.visible(List.of(42L)).get(42L);
        assertThat(lookup.facts(42, "盐", null).evidence().get(0).value()).isEqualTo("少许");
        assertThat(lookup.facts(42, "番茄", null).evidence().get(0).value()).isEqualTo("用量未知");
        assertThat(r.chunks().get(0).text()).contains("盐 少许").doesNotContain("0少许", "0个");
        assertThat(
                        db.sql.queryForObject(
                                "select count(*) from dish_ingredient where amount=0",
                                Integer.class))
                .isEqualTo(3);
        verifyNoInteractions(client);
    }

    @Test
    void startsWithoutCredentialsAndKeepsSourceReadsAndWrites() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withPropertyValues("gudu.recipe.api-key=", "gudu.recipe.enabled=false")
                .withBean("dataSource", javax.sql.DataSource.class, () -> ds)
                .withBean(
                        "pgVectorJdbcTemplate",
                        org.springframework.jdbc.core.JdbcTemplate.class,
                        () -> db.sql)
                .withBean(java.time.Clock.class, () -> clock)
                .withBean(
                        com.fasterxml.jackson.databind.ObjectMapper.class,
                        com.fasterxml.jackson.databind.ObjectMapper::new)
                .withBean(
                        com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository
                                .class,
                        () -> guard)
                .withBean(
                        com.gudu.xsd.modules.aiguard.domain.port.AiSpendReader.class,
                        () -> t -> java.math.BigDecimal.ZERO)
                .withBean(com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi.class)
                .withBean(
                        com.gudu.xsd.modules.member.AdminChecker.class,
                        () ->
                                org.mockito.Mockito.mock(
                                        com.gudu.xsd.modules.member.AdminChecker.class))
                .withBean(RecipeAccess.class)
                .withBean(RecipeMigration.class)
                .withBean(RecipeMigrationController.class)
                .withBean("agentExecutor", java.util.concurrent.Executor.class, () -> Runnable::run)
                .withUserConfiguration(
                        RecipeOptions.class,
                        RecipeDatabase.class,
                        RecipeIndex.class,
                        RecipeWorker.class,
                        RecipeState.class,
                        RecipeCatalog.class,
                        RecipeBudget.class,
                        BailianClient.class,
                        CloudVectors.class,
                        RecipeLookup.class,
                        RecipeTrialRunner.class,
                        RecipeEvaluation.class)
                .run(
                        ctx -> {
                            assertThat(ctx).hasNotFailed();
                            assertThat(ctx.getBean(RecipeOptions.class).ready()).isFalse();
                            ctx.getBean(RecipeWorker.class).changed(42);
                            ctx.getBean(RecipeWorker.class).tick();
                            assertThat(state.get(42).state()).isEqualTo("PENDING");
                            assertThat(ctx.getBean(RecipeLookup.class).search("西红柿", 1, null, null))
                                    .hasSize(1);
                            assertThat(sum("reserved")).isZero();
                        });
    }

    @Test
    void originalQuantityAndSource() {
        var r = catalog.visible(List.of(42L)).get(42L);
        assertThat(lookup.facts(42, "西红柿", 12).evidence())
                .extracting(RecipeLookup.Evidence::value)
                .containsExactly("2个", "切".repeat(64) + "关火收汁");
        assertThat(lookup.facts(42, "盐", null).evidence().get(0).value()).isEqualTo("少许");
        assertThat(lookup.facts(42, "酱油", null).evidence().get(0).value()).isEqualTo("用量未知");
        assertThat(lookup.facts(42, "番茄酱", null).status()).isEqualTo(RecipeLookup.Status.MISSING);
        assertThat(r.chunks()).hasSize(5).anyMatch(c -> c.text().contains("关火收汁"));
        assertThat(Recipe.clean("　２ 个  不要加水 ")).isEqualTo("2 个 不要加水");
        db.sql.update("update dish_step set id=id+20");
        assertThat(catalog.visible(List.of(42L)).get(42L).chunks()).isEqualTo(r.chunks());
        db.sql.update("update sys_dict set name='颗' where id=1");
        assertThat(catalog.visible(List.of(42L)).get(42L).digest()).isNotEqualTo(r.digest());
        verifyNoInteractions(client);
    }

    @Test
    void originalPositionsAndConflicts() {
        String raw = "处理。" + "蔬菜🥬".repeat(340) + " 不要放糖";
        db.sql.update("update dish_step set text=? where id=12", raw);
        db.sql.update("update dish_step set text='' where id=1");
        Recipe r = catalog.visible(List.of(42L)).get(42L);
        StringBuilder source = new StringBuilder();
        for (var chunk : r.chunks()) {
            assertThat(Recipe.bytes(chunk.text())).isLessThanOrEqualTo(Recipe.MAX_BYTES);
            assertThat(chunk.spans()).hasSizeLessThanOrEqualTo(3);
            for (var span : chunk.spans()) {
                assertThat(span.position()).isNotZero();
                if (span.position() == 11) source.append(raw, span.start(), span.end());
            }
        }
        assertThat(source.toString()).isEqualTo(raw);
        db.sql.update("update dish_step set seq=1,sort_order=1 where id=2");
        assertThat(lookup.facts(42, null, 2).status()).isEqualTo(RecipeLookup.Status.CLARIFY);
        db.sql.update("insert into ingredient_alias values(2,'西红柿')");
        assertThat(lookup.facts(42, "西红柿", null).status()).isEqualTo(RecipeLookup.Status.CLARIFY);
    }

    @Test
    void rollbackAndDependencyChange() {
        migration.execute(ds);
        assertThatThrownBy(
                        () ->
                                db.fresh(
                                        () -> {
                                            state.invalidate(42);
                                            throw new IllegalArgumentException();
                                        }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(state.get(42)).isNull();
        state.invalidate(42);
        Recipe initial = catalog.visible(List.of(42L)).get(42L);
        state.complete(42, 1, initial.digest(), false);
        assertThat(state.get(42).current(initial)).isTrue();
        db.sql.update("update ingredient set name='番茄酱' where id=1");
        assertThat(state.get(42).current(catalog.visible(List.of(42L)).get(42L))).isFalse();
        state.invalidate(42);
        state.complete(42, 1, initial.digest(), false);
        assertThat(state.get(42).current(initial)).isFalse();
    }

    @Test
    void scopedSearchAndRevocation() {
        assertThat(lookup.search("番茄炒蛋", 2, null, null)).hasSize(1);
        family(
                () -> {
                    assertThat(lookup.search("番茄炒蛋", 3, null, null))
                            .extracting(m -> m.recipe().id())
                            .containsExactly(42L, 43L);
                    assertThat(lookup.search("西红柿", 2, 1, 5)).isEmpty();
                    assertThat(lookup.search("西红柿", 2, 1, 15)).hasSize(1);
                    assertThat(lookup.search("关火收汁", 2, null, null)).hasSize(1);
                    assertThat(lookup.search("鱼香茄子", 2, null, null)).isEmpty();
                    db.sql.update("delete from family_membership");
                    assertThat(lookup.search("番茄", 3, null, null)).isEmpty();
                    verifyNoInteractions(client);
                });
        assertThat(TenantContextHolder.current()).isEmpty();
        assertThat(lookup.search("番茄", 3, null, null))
                .extracting(m -> m.recipe().id())
                .containsExactly(42L);
        db.sql.update("update dish set offline_at=current_timestamp where id=42");
        assertThat(lookup.search("番茄", 3, null, null)).isEmpty();
        verifyNoInteractions(client);
        assertThatThrownBy(() -> catalog.maintenance(43)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(client);
    }
}
