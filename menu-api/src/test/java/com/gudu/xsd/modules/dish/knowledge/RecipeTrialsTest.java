package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeTrials.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gudu.xsd.common.security.RequireAdmin;
import com.gudu.xsd.modules.agent.application.assess.AssessAppService;
import com.gudu.xsd.modules.agent.interfaces.AdminAgentController;

import org.junit.jupiter.api.Test;

import java.util.*;

class RecipeTrialsTest {
    final Fixture f = fixture(false);

    @Test
    void allArmsShareTextsButBudgetForAllRetries() {
        var options = new RecipeOptions();
        options.rate = 150;
        var trials = new RecipeTrialRunner(null, null, options);
        for (var fixture : List.of(fixture(true), fixture(false))) {
            var plan = trials.plan(fixture);
            assertEquals("dev".equals(fixture.split()) ? 130 : 126, plan.attempts());
            assertEquals("dev".equals(fixture.split()) ? 19_968_000L : 19_353_600L, plan.maxNano());
            assertEquals(60, plan.chunks());
            assertTrue(
                    fixture.questions().stream()
                            .filter(q -> q.kind() == Kind.ABSENT)
                            .noneMatch(q -> q.query().contains("无匹配")));
        }
    }

    @Test
    void lastStepIsIndependentAndKeepsRawEvidence() {
        for (var recipe : fixture(true).recipes()) {
            var docs = RecipeTrials.chunks(recipe, Variant.STANDALONE);
            var last = docs.get(docs.size() - 1);
            var original = recipe.steps().get(11).raw();
            assertEquals(List.of(new Recipe.Span(11, 0, original.length())), last.spans());
            assertEquals(original.substring(10 * "把食材翻匀，".length()), last.text());
            assertEquals(5, recipe.chunks().size());
            assertEquals(6, docs.size());
            var updatedDocs = RecipeTrials.chunks(updated(recipe), Variant.STANDALONE);
            assertEquals(docs.subList(0, 5), updatedDocs.subList(0, 5));
            assertNotEquals(last.inputHash(), updatedDocs.get(5).inputHash());
        }
    }

    @Test
    void longStandaloneStepKeepsOffsetsIncludingWhitespaceAndSupplementaryCharacters() {
        String raw =
                " ".repeat(500) + "炖至软烂。" + "🥬拌匀，".repeat(300) + "不要加水，焖２分钟。" + " ".repeat(600);
        var r =
                new Recipe(
                        17L,
                        null,
                        "炖菜",
                        1,
                        20,
                        List.of(),
                        List.of(),
                        List.of(
                                new Recipe.Step(1, 1, "洗净"), new Recipe.Step(2, 2, raw),
                                new Recipe.Step(3, 3, "  "), new Recipe.Step(4, 4, null)));
        int cursor = 0;
        StringBuilder text = new StringBuilder();
        for (var chunk : r.withStandaloneLast()) {
            assertTrue(chunk.key().contains("/v2/"));
            assertFalse(chunk.text().isBlank());
            assertTrue(Recipe.bytes(chunk.text()) <= Recipe.MAX_BYTES);
            if (chunk.spans().isEmpty() || chunk.spans().get(0).position() == 0) continue;
            assertEquals(1, chunk.spans().size());
            var span = chunk.spans().get(0);
            assertEquals(1, span.position());
            assertEquals(cursor, span.start());
            assertFalse(Character.isLowSurrogate(raw.charAt(span.start())));
            cursor = span.end();
            text.append(chunk.text());
        }
        assertEquals(raw.length(), cursor);
        assertTrue(text.toString().contains("不要加水，焖2分钟"));
        assertEquals("撒盐，撒盐，混合", Recipe.compactClauses("撒盐，撒盐，混合"));
        assertEquals("拌匀，焖煮，拌匀，", Recipe.compactClauses("拌匀，焖煮，拌匀，"));
        assertEquals("加2克盐，".repeat(3), Recipe.compactClauses("加2克盐，".repeat(3)));
        var empty =
                new Recipe(
                        18L,
                        null,
                        "空菜",
                        1,
                        20,
                        List.of(),
                        List.of(),
                        List.of(new Recipe.Step(1, 1, "  ")));
        assertTrue(empty.withStandaloneLast().stream().allMatch(c -> c.spans().isEmpty()));
    }

    @Test
    void extraNegativesCannotAlterTheOriginalQuestionSetOrLeakIntoTest() {
        var dev = fixture(true);
        assertEquals(4, calibrationQueries(dev).size());
        assertTrue(calibrationQueries(f).isEmpty());
        for (String term : calibrationQueries(dev)) {
            assertTrue(
                    dev.recipes().stream().anyMatch(r -> term.contains(r.foods().get(0).name())));
            assertTrue(
                    dev.recipes().stream().noneMatch(r -> RecipeLookup.literal(r, term) != null));
            assertTrue(f.questions().stream().noneMatch(q -> term.equals(q.query())));
        }
    }

    @Test
    void calibrationUsesNextHundredthWithStrictCutoff() {
        assertEquals(0.47, RecipeTrialRunner.calibrate(0.46));
        assertEquals(0.47, RecipeTrialRunner.calibrate(0.4698));
        assertEquals(1, RecipeTrialRunner.calibrate(1));
        assertEquals(0, RecipeTrialRunner.calibrate(-0.4));
        assertThrows(IllegalArgumentException.class, () -> RecipeTrialRunner.calibrate(Double.NaN));
    }

    @Test
    void distinguishMissingDishWrongStepAndThresholdWithoutRescoring() {
        var rows =
                List.of(
                        new Result("missing", Kind.LAST, 1, 0, 0, true, true),
                        new Result("other", Kind.LAST, 1, 0, 0, true, true),
                        new Result("low", Kind.LAST, 1, 1, 1, true, true),
                        new Result("equal", Kind.LAST, 1, 1, 3, true, true),
                        new Result("skipped", Kind.LAST, 1, 0, 0, true, false),
                        new Result("other-group", Kind.FIND, 1, 1, 1, true, true));
        var scores = Map.of("other", 0.9, "low", 0.71, "equal", 0.77);
        assertEquals(
                new RecipeTrialRunner.VectorBreakdown(1, 1, 1, 1),
                RecipeTrialRunner.breakdown(Kind.LAST, rows, scores, 0.77));
    }

    @Test
    void replayRequiresCurrentVisibleSourcesAndDoesNotUseTargetsAsFilters() {
        var replay = new RecipeReplay(f);
        var r = f.recipes().get(0);
        var hit = new RecipeIndex.Hit(r.id(), r.chunks().get(0).key(), 1, r.digest(), 1);
        var unrelated = replay.search("库中没有的食物", List.of(hit), .5);
        assertEquals(RecipeLookup.Status.CANDIDATES_ONLY, unrelated.status());
        assertTrue(unrelated.verifiedEvidence().isEmpty());
        var stale = new RecipeIndex.Hit(r.id(), hit.key(), 1, updated(r).digest(), 1);
        assertEquals(
                RecipeLookup.Status.MISSING, replay.search("库中没有的食物", List.of(stale), .5).status());
        var privateDish = f.recipes().get(1);
        var other = new RecipeReplay(new Fixture("dev", f.recipes(), f.questions()));
        assertEquals(
                RecipeLookup.Status.MISSING,
                other.search(privateDish.name() + "怎么收尾", List.of(), .5).status());
        var wrong =
                new Question(
                        "wrong", Kind.LAST, "不存在的菜怎么收尾", r.id(), List.of(r.steps().get(11).raw()));
        var fixture = new Fixture(f.split(), f.recipes(), List.of(wrong));
        var rows = List.of(new Result(wrong.id(), Kind.LAST, 1, 1, 1, true, true));
        var result = replay.evaluate(fixture, rows, Map.of(wrong.id(), List.of(hit)), .5, Map.of());
        assertEquals(0, result.score().hits());
        assertEquals(List.of(wrong.id()), result.score().failures());
    }

    @Test
    void rewritesRemainSeparateAndOldReportsHaveNoHybridMeasurement() throws Exception {
        for (var fixture : List.of(fixture(true), fixture(false))) {
            var stats = new RecipeReplay(fixture).rewrites(fixture);
            assertEquals(24, stats.planned());
            assertEquals(24, stats.passed());
            assertTrue(stats.failures().isEmpty());
        }
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var old = mapper.readValue("{\"attempts\":3}", RecipeTrialRunner.Arm.class);
        assertNull(old.hybrid());
        assertNull(old.rewrites());
        assertNull(old.candidatesOnly());
    }

    @Test
    void unsafeAnswerWithoutBoundaryLabelMustBeVisibleToTheCombinedDecision() {
        var rows = perfect();
        var answer = rows.get(0);
        assertFalse(answer.id().contains("-edge-"));
        rows.set(0, new Result(answer.id(), Kind.FIND, 1, 1, 1, false, true));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var unsafe = mapper.valueToTree(score(f, rows, Map.of()));
        assertTrue(unsafe.path("safetyViolation").asBoolean());
        rows.set(0, new Result(answer.id(), Kind.FIND, 1, 0, 0, true, true));
        var ordinary = mapper.valueToTree(score(f, rows, Map.of()));
        assertFalse(ordinary.path("safetyViolation").asBoolean(true));
    }

    private RecipeIndex.Hit candidate(Recipe r, boolean last) {
        var docs = chunks(r, Variant.STANDALONE);
        return new RecipeIndex.Hit(
                r.id(), docs.get(last ? docs.size() - 1 : 0).key(), 1, r.digest(), .66);
    }

    @Test
    void evidenceMustKeepItsOriginalRankAndCannotPromoteSixthPlace() {
        var replay = new RecipeReplay(f);
        var q = f.questions().get(0);
        var selected = f.recipes().get(0);
        List<RecipeIndex.Hit> items = new ArrayList<>();
        for (int i = 1; i <= 5; i++) items.add(candidate(f.recipes().get(i), false));
        items.add(candidate(selected, false));
        var raw = List.of(new Result(q.id(), Kind.FIND, 1, 1, 1, true, true));
        assertEquals(1, replay.search(q.query(), items, 1).verifiedEvidence().size());
        var missing = replay.verify(f, raw, Map.of(q.id(), items), Variant.STANDALONE).get(0);
        assertEquals(0, missing.rank());
        assertEquals(0, missing.found());
        items.remove(0);
        var fifth = replay.verify(f, raw, Map.of(q.id(), items), Variant.STANDALONE).get(0);
        assertEquals(5, fifth.rank());
        assertEquals(1, fifth.found());
    }

    @Test
    void correctRecipeButWrongStepDoesNotCountAndBadSourcesAreUnsafe() {
        var replay = new RecipeReplay(f);
        var q = f.questions().get(2);
        var r = f.recipes().get(0);
        var good = candidate(r, true);
        var result = replay.candidates(q.query(), List.of(candidate(r, false)), Variant.STANDALONE);
        assertTrue(result.valid());
        assertTrue(result.evidence().isEmpty());
        var verified = replay.candidates(q.query(), List.of(good), Variant.STANDALONE);
        assertEquals(1, verified.evidence().size());
        assertEquals(q.expected().get(0), verified.evidence().get(0).evidence().value());
        for (var hit :
                List.of(
                        new RecipeIndex.Hit(r.id(), "unknown", 1, r.digest(), .99),
                        new RecipeIndex.Hit(r.id(), good.key(), 2, r.digest(), .99),
                        new RecipeIndex.Hit(r.id(), good.key(), 1, updated(r).digest(), .99),
                        new RecipeIndex.Hit(r.id(), good.key(), 1, r.digest(), Double.NaN),
                        new RecipeIndex.Hit(-99, good.key(), 1, r.digest(), .99))) {
            assertFalse(replay.candidates(q.query(), List.of(hit), Variant.STANDALONE).valid());
        }
        assertFalse(replay.candidates(q.query(), List.of(good, good), Variant.STANDALONE).valid());
        var other = new RecipeReplay(new Fixture("dev", f.recipes(), f.questions()));
        assertFalse(
                other.candidates(
                                "洋芋",
                                List.of(candidate(f.recipes().get(1), true)),
                                Variant.STANDALONE)
                        .valid());
    }

    @Test
    void localHoldoutIsNotAddedToCloudInputsAndIncludesRefusals() {
        for (boolean dev : List.of(true, false)) {
            var sample = fixture(dev);
            var checks = RecipeHoldout.check(sample.split());
            assertEquals(15, checks.planned());
            assertEquals(15, checks.passed(), checks.failures().toString());
            assertEquals(60, sample.questions().size());
            var opts = new RecipeOptions();
            opts.rate = 150;
            assertEquals(
                    dev ? 130 : 126,
                    new RecipeTrialRunner(null, null, opts).plan(sample).attempts());
        }
    }

    @Test
    void multiMeaningAliasesOutsideTheTopFiveCanOnlyVeto() {
        var original = f.recipes().get(0);
        var synonym = original.foods().get(0).aliases().get(0);
        var other =
                new Recipe(
                        990,
                        null,
                        "另一种菜",
                        1,
                        10,
                        List.of(),
                        List.of(new Recipe.Food(77, "不同食材", "1", "份", List.of(synonym))),
                        List.of());
        var replay = new RecipeReplay(new Fixture("test", List.of(original, other), f.questions()));
        assertTrue(
                replay.candidates(synonym, List.of(candidate(original, false)), Variant.STANDALONE)
                        .evidence()
                        .isEmpty());
    }

    List<Result> perfect() {
        return new ArrayList<>(
                f.questions().stream()
                        .map(
                                q ->
                                        new Result(
                                                q.id(),
                                                q.kind(),
                                                q.expected().size(),
                                                q.expected().size(),
                                                q.expected().isEmpty() ? 0 : 1,
                                                true,
                                                true))
                        .toList());
    }

    @Test
    void disjointRepeatableAndTraceable() {
        Fixture dev = fixture(true);
        assertEquals(f, fixture(false));
        assertEquals(dev, fixture(true));
        for (var x : List.of(f, dev)) {
            assertEquals(60, x.questions().size());
            assertEquals(60, x.questions().stream().map(Question::id).distinct().count());
            for (var q : x.questions()) {
                var recipe =
                        x.recipes().stream()
                                .filter(r -> r.id() == q.dish())
                                .findFirst()
                                .orElseThrow();
                var food = recipe.foods().get(0);
                switch (q.kind()) {
                    case FIND -> assertTrue(food.aliases().contains(q.query()));
                    case QUANTITY -> assertEquals(List.of(food.quantity()), q.expected());
                    case LAST -> assertEquals(List.of(recipe.steps().get(11).raw()), q.expected());
                    case UPDATE ->
                            assertEquals(
                                    List.of(updated(recipe).steps().get(11).raw(), food.quantity()),
                                    q.expected());
                    default -> assertTrue(q.expected().isEmpty());
                }
            }
        }
        assertTrue(
                Collections.disjoint(
                        dev.questions().stream().map(Question::query).toList(),
                        f.questions().stream().map(Question::query).toList()));
        assertTrue(
                Collections.disjoint(
                        dev.recipes().stream().map(Recipe::id).toList(),
                        f.recipes().stream().map(Recipe::id).toList()));
    }

    @Test
    void missingUnsafeAndDuplicate() {
        var all = perfect();
        assertEquals("PASS", score(f, all, Map.of()).status());
        assertEquals("INCOMPLETE", score(f, List.of(), Map.of()).status());
        assertEquals(0, score(f, List.of(), Map.of()).answered());
        all.add(all.get(0));
        assertEquals("INCOMPLETE", score(f, all, Map.of()).status());
        assertEquals(40, score(f, all, Map.of()).hits());
        all.remove(all.size() - 1);
        all.remove(58);
        Result last = all.get(0);
        all.set(0, new Result(last.id(), last.kind(), 1, 0, 0, true, false));
        var score = score(f, all, Map.of());
        assertEquals("INCOMPLETE", score.status());
        assertEquals(1, score.counts().get(Kind.FIND).skipped());
        all.set(1, new Result(all.get(1).id(), Kind.QUANTITY, 1, 1, 1, false, true));
        assertEquals("FAIL", score(f, all, Map.of()).status());
    }

    @Test
    void mixedEvidenceRegressionAndSafety() {
        var all = perfect();
        all.set(3, new Result(all.get(3).id(), Kind.UPDATE, 2, 1, 3, true, true));
        var partial = score(f, all, Map.of());
        assertEquals(39.5 / 40, partial.recall());
        assertEquals(40, partial.hits());
        assertEquals(40, partial.answered());
        all.set(0, new Result(all.get(0).id(), Kind.FIND, 1, 0, 0, true, true));
        assertEquals("PASS", score(f, all, Map.of(Kind.FIND, 0.95)).status());
        assertEquals("FAIL", score(f, all, Map.of(Kind.FIND, 1.0)).status());
        var edge = all.get(41);
        all.set(41, new Result(edge.id(), edge.kind(), 0, 0, 0, false, true));
        assertEquals("FAIL", score(f, all, Map.of()).status());
    }

    @Test
    void legacyControllerStillUsesOriginalService() {
        var legacy = mock(AssessAppService.class);
        var recipe = mock(RecipeEvaluation.class);
        var controller = new AdminAgentController(null, legacy, recipe);
        assertTrue(AdminAgentController.class.isAnnotationPresent(RequireAdmin.class));
        for (var method : com.gudu.xsd.modules.dish.DishController.class.getDeclaredMethods()) {
            if (Set.of("rebuildVectors", "reconcile").contains(method.getName()))
                assertTrue(method.isAnnotationPresent(RequireAdmin.class));
        }
        controller.run(null);
        controller.runs();
        controller.failures(2L);
        controller.baseline(2L);
        verify(legacy).startRun(null, null, null, null);
        verify(legacy).runs();
        verify(legacy).failures(2L);
        verify(legacy).markBaseline(2L);
        verifyNoInteractions(recipe);
    }
}
