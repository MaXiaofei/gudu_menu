package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gudu.xsd.common.tenant.TenantContextHolder;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

@EnabledIfEnvironmentVariable(
        named = "GUDU_LOCAL_RECIPE_PG",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/gudu_recipe_eval")
class RecipePgTest extends KnowledgeFixture {
    final String schema = "fixture_" + UUID.randomUUID().toString().replace("-", "");
    JdbcTemplate pg;
    RecipeIndex index;
    RecipeWorker worker;
    RecipeLookup lookup;

    @BeforeEach
    void setup() throws Exception {
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
            new org.springframework.core.io.FileSystemResource("sql/V104__recipe_migration.sql")).execute(ds);
        var source =
                new DriverManagerDataSource(
                        System.getenv("GUDU_LOCAL_RECIPE_PG"),
                        "gudutest",
                        System.getenv("GUDU_LOCAL_RECIPE_TEST_PASSWORD"));
        pg = new JdbcTemplate(source);
        pg.execute("create schema " + schema);
        source.setUrl(source.getUrl() + "?currentSchema=" + schema + ",public");
        for (String table : List.of("recipe_watermark", "recipe_chunk"))
            pg.execute("create table " + table + " (like public." + table + " including all)");
        index = new RecipeIndex(pg);
        worker = new RecipeWorker(db, state, catalog, index, budget, gateway, options, clock);
        lookup = new RecipeLookup(catalog, state, index, budget, gateway, options);
        when(client.send(any())).thenReturn(new BailianClient.Reply(200, 4, unit(0)));
        options.minimum = 0.5;
        var access = mock(RecipeAccess.class);
        when(access.activeVersion(isNull())).thenReturn(0L);
        when(access.activeVersion(1L)).thenReturn(1L);
        when(access.released(isNull(), eq(0L))).thenReturn(true);
        when(access.released(eq(1L), eq(1L))).thenReturn(true);
        when(access.member(1L, 3L)).thenReturn(true);
        worker.setAccess(access);
        lookup.setAccess(access);
    }

    @AfterEach
    void close() {
        RequestContextHolder.resetRequestAttributes();
        pg.execute("drop schema " + schema + " cascade");
    }

    void mp() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Client", "mp-weixin");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    void sync(long id) {
        worker.changed(id);
        worker.tick();
    }

    @Test
    void exactStepAndAliasDoNotTriggerAnotherVectorOrLoseTheirSource() {
        sync(42);
        mp();
        clearInvocations(client);
        var step = lookup.find("关火收汁", 5, null, null);
        var alias = lookup.find("西红柿", 5, null, null);
        assertEquals(RecipeLookup.Status.FOUND, step.status());
        assertEquals(RecipeLookup.Status.FOUND, alias.status());
        assertEquals(11, step.verifiedEvidence().get(0).spans().get(0).position());
        assertTrue(step.verifiedEvidence().get(0).value().endsWith("关火收汁"));
        assertEquals("番茄", alias.verifiedEvidence().get(0).value());
        verifyNoInteractions(client);
    }

    @Test
    void similarityAloneDoesNotSupplyFactualEvidence() {
        sync(42);
        mp();
        // 极端反例：无关菜谱的固定相似度为 1，比验收中出现的无答案误召回更高。
        var unknown = lookup.find("清蒸鲈鱼", 5, null, null);
        assertEquals(1, unknown.matches().size());
        assertEquals(RecipeLookup.Status.CANDIDATES_ONLY, unknown.status());
        assertTrue(unknown.verifiedEvidence().isEmpty());
        assertTrue(unknown.matches().get(0).evidence().isEmpty());
        assertEquals(RecipeLookup.Status.MISSING, lookup.factsByName("清蒸鲈鱼", "盐", 12).status());
    }

    @Test
    void namedLastStepAndIngredientQuestionsRequireCurrentUnambiguousFields() {
        db.sql.update("insert into dish_step values(13,42,13,13,'  ')");
        mp();
        clearInvocations(client);
        var answer = lookup.find("番茄炒蛋怎么收尾？", 1, null, null);
        assertEquals(RecipeLookup.Status.FOUND, answer.status());
        var evidence = answer.verifiedEvidence().get(0);
        assertEquals("step/12", evidence.field());
        assertEquals("切".repeat(64) + "关火收汁", evidence.value());
        assertEquals(catalog.visible(List.of(42L)).get(42L).digest(), evidence.digest());
        for (var q : List.of("用西红柿能做什么菜？", "有哪些菜会用到番茄", "想用番茄做点菜")) {
            var food = lookup.find(q, 5, null, null).verifiedEvidence();
            assertEquals(1, food.size(), q);
            assertEquals("ingredient/1", food.get(0).field());
        }
        family(
                () ->
                        assertEquals(
                                RecipeLookup.Status.CLARIFY,
                                lookup.find("番茄炒蛋的最后一步怎么做", 1, null, null).status()));
        verifyNoInteractions(client);
        for (var q :
                List.of(
                        "用番茄酱能做什么菜？",
                        "用炒蛋能做什么菜",
                        "用快手能做什么菜",
                        "用不加盐能做什么菜",
                        "用番茄和虾仁能做什么菜",
                        "用三斤番茄能做什么菜",
                        "番茄炒蛋不加盐怎么收尾",
                        "鱼香茄子怎么收尾",
                        "番茄炒蛋怎么收尾，能放糖吗")) {
            assertTrue(lookup.find(q, 5, null, null).verifiedEvidence().isEmpty(), q);
        }
        db.sql.update("insert into dish_step values(14,42,12,12,'错误顺序')");
        assertEquals(RecipeLookup.Status.CLARIFY, lookup.find("番茄炒蛋怎么收尾", 1, null, null).status());
        db.sql.update("update dish set deleted=1 where id=42");
        assertEquals(RecipeLookup.Status.MISSING, lookup.find("番茄炒蛋怎么收尾", 1, null, null).status());
    }

    @Test
    void namedStepDoesNotChooseFirstPageOrSendIncompleteQuestions() {
        mp();
        clearInvocations(client);
        assertEquals(
                RecipeLookup.Status.FOUND, lookup.find("番茄炒蛋最后一步是什么？", 1, null, null).status());
        for (var missing : List.of("最后一步怎么做？", "怎么收尾？", "用什么能做什么菜？")) {
            assertTrue(lookup.find(missing, 1, null, null).verifiedEvidence().isEmpty());
        }
        assertEquals(RecipeLookup.Status.CLARIFY, lookup.find("怎么收尾？", 1, null, null).status());
        for (int i = 0; i < 32; i++)
            db.sql.update("insert into dish(id,name) values(?,?)", 100 + i, "番茄炒蛋变体" + i);
        db.sql.update("insert into dish(id,name) values(200,'番茄炒蛋')");
        assertEquals(RecipeLookup.Status.CLARIFY, lookup.find("番茄炒蛋怎么收尾？", 1, null, null).status());
        verifyNoInteractions(client);
    }

    @Test
    void ambiguousAliasAcrossPagesOnlyChecksVisibleIngredients() {
        mp();
        clearInvocations(client);
        db.sql.update("insert into ingredient(id,name) values(77,'红果')");
        db.sql.update("insert into ingredient_alias values(77,'西红柿')");
        for (int i = 0; i < 32; i++) {
            db.sql.update("insert into dish(id,name) values(?,?)", 100 + i, "家常菜" + i);
            db.sql.update("insert into dish_ingredient values(?,1,1,1)", 100 + i);
        }
        db.sql.update("insert into dish(id,name,family_id) values(200,'第二种菜',1)");
        db.sql.update("insert into dish_ingredient values(200,77,2,1)");
        for (var q : List.of("用西红柿能做什么菜？", "西红柿")) {
            assertEquals(RecipeLookup.Status.FOUND, lookup.find(q, 1, null, null).status());
            family(
                    () ->
                            assertEquals(
                                    RecipeLookup.Status.CLARIFY,
                                    lookup.find(q, 1, null, null).status()));
        }
        db.sql.update("delete from family_membership");
        family(
                () ->
                        assertEquals(
                                RecipeLookup.Status.FOUND,
                                lookup.find("西红柿", 1, null, null).status()));
        verifyNoInteractions(client);
    }

    @Test
    void actionQuestionsCannotUseAnEarlierStepOrAnExplicitProhibition() {
        mp();
        clearInvocations(client);
        db.sql.update("update dish_step set text='撒芝麻' where id=1");
        db.sql.update("update dish_step set text='转小火，撒葱花。' where id=12");
        var match = lookup.find("哪道菜最后要撒葱花？", 5, null, null);
        assertEquals(RecipeLookup.Status.FOUND, match.status());
        assertEquals("step/12", match.verifiedEvidence().get(0).field());
        assertEquals("转小火，撒葱花。", match.verifiedEvidence().get(0).value());
        for (var q : List.of("哪道菜最后要撒芝麻？", "哪道菜最后要撒葱花和芝麻？", "哪道菜最后要撒葱？"))
            assertTrue(lookup.find(q, 5, null, null).verifiedEvidence().isEmpty(), q);
        for (var raw : List.of("不要撒葱花。", "切记不要，撒葱花。", "撒葱花是禁止的", "如果想吃辣，撒葱花。")) {
            db.sql.update("update dish_step set text=? where id=12", raw);
            assertTrue(lookup.find("哪道菜最后要撒葱花？", 1, null, null).verifiedEvidence().isEmpty(), raw);
        }
        verifyNoInteractions(client);
        options.read = false;
        db.sql.update("update dish_step set text='千万不要撒葱花。' where id=12");
        assertTrue(lookup.find("撒葱花", 1, null, null).verifiedEvidence().isEmpty());
        assertEquals("千万不要撒葱花。", lookup.facts(42L, null, 12).evidence().get(0).value());
    }

    RecipeEvaluation evaluation() {
        return new RecipeEvaluation(
                db,
                index,
                worker,
                new RecipeTrialRunner(index, gateway, options),
                options,
                budget,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                clock,
                Runnable::run);
    }

    Map<String, Object> estimate() {
        return Map.of("type", "recipe", "mode", "estimate", "split", "dev");
    }

    Map<String, Object> confirm(Map<String, Object> quote) {
        return Map.of(
                "type",
                "recipe",
                "mode",
                "execute",
                "split",
                "dev",
                "confirmation",
                quote.get("confirmation"),
                "maxNano",
                quote.get("maxNano"));
    }

    @Test
    void estimatesDoNotGrantOnlineAccessOrCharge() {
        var api = evaluation();
        var denied = com.gudu.xsd.common.BizException.class;
        assertThrows(denied, () -> api.start(1, estimate()));
        options.isolated = true;
        options.read = false;
        options.monthly = new java.math.BigDecimal("0.00001");
        assertThrows(denied, () -> api.start(1, estimate()));
        options.monthly = java.math.BigDecimal.ONE;
        var quote = api.start(1, estimate());
        var run = confirm(quote);
        assertThrows(denied, () -> api.start(2, run));
        var changed = new HashMap<>(run);
        changed.put("maxNano", 1);
        assertThrows(denied, () -> api.start(1, changed));
        changed.putAll(run);
        changed.put("split", "test");
        assertThrows(denied, () -> api.start(1, changed));
        db.sql.update("update sys_switch set enabled=0");
        assertThrows(denied, () -> api.start(1, run));
        db.sql.update("update sys_switch set enabled=1");
        db.sql.update("update recipe_eval set expires_at=0");
        assertThrows(denied, () -> api.start(1, run));
        assertTrue(api.runs(1).isEmpty());
        assertEquals(0, sum("spent"));
        verifyNoInteractions(client);
    }

    @Test
    void isolatedPairedRunUsesOnlyTempTablesAndDoesNotRepeat() throws Exception {
        options.isolated = true;
        options.read = false;
        var api = evaluation();
        var quote = api.start(1, estimate());
        var execute = confirm(quote);
        verifyNoInteractions(client);
        var result = api.start(1, execute);
        assertEquals("FAIL", result.get("status"), "相同固定向量必须暴露排序退化");
        var report = (RecipeTrialRunner.Report) api.runs(1).get(0).get("report");
        assertEquals(60, report.summary().score().completed());
        assertEquals(60, report.chunks().score().completed());
        assertEquals(0, report.chunks().directAttempts());
        assertEquals(20, report.chunks().vector().count());
        var jsonReport = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(report);
        assertEquals(20, jsonReport.at("/chunks/verifiedVector/count").asInt());
        assertTrue(jsonReport.at("/chunks/verifiedVector/hits").asInt() < 19);
        assertTrue(jsonReport.at("/holdout/planned").asInt() >= 12);
        assertEquals(jsonReport.at("/holdout/planned"), jsonReport.at("/holdout/passed"));
        var details = report.chunks().rankingDetails().get(RecipeTrials.Kind.LAST);
        assertEquals(
                10,
                details.outsideTopFive()
                        + details.wrongSpan()
                        + details.belowThreshold()
                        + details.accepted());
        assertEquals(1.0, report.threshold());
        assertEquals(3, report.chunks().score().counts().get(RecipeTrials.Kind.ABSENT).failed());
        assertEquals(0, report.summary().encoding().reused());
        assertEquals(27, report.grouped().encoding().reused());
        assertEquals(67, report.chunks().encoding().reused());
        assertEquals(30, report.chunks().attempts());
        for (var arm : List.of(report.summary(), report.grouped(), report.chunks())) {
            assertEquals(4, arm.encoding().extraNegatives());
            assertEquals(1.0, arm.encoding().maxExtraNegative());
            assertEquals(arm.encoding().inputs(), arm.encoding().reused() + arm.attempts());
            var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(arm);
            assertEquals(40, json.path("hybrid").path("hits").asInt());
            assertEquals(
                    3, json.path("hybrid").path("counts").path("ABSENT").path("passed").asInt());
            assertEquals(3, json.path("candidatesOnly").asInt());
            assertEquals(24, json.path("rewrites").path("passed").asInt());
        }
        Map<String, Object> locked = Map.of("type", "recipe", "mode", "estimate", "split", "test");
        assertThrows(com.gudu.xsd.common.BizException.class, () -> api.start(1, locked));
        options.minimum = 1.0;
        assertEquals(126, api.start(1, locked).get("maxAttempts"));
        options.minimum = 0.5;
        var access = mock(RecipeAccess.class);
        when(access.activeVersion(isNull())).thenReturn(0L);
        when(access.activeVersion(1L)).thenReturn(1L);
        when(access.released(isNull(), eq(0L))).thenReturn(true);
        when(access.released(eq(1L), eq(1L))).thenReturn(true);
        when(access.member(1L, 3L)).thenReturn(true);
        worker.setAccess(access);
        lookup.setAccess(access);
        System.out.println(
                "paired dev maxNano="
                        + quote.get("maxNano")
                        + " attempts="
                        + quote.get("maxAttempts")
                        + " pgBytes="
                        + report.chunks().indexBytes()
                        + " sampledHeap="
                        + report.chunks().sampledHeapBytes());
        int sent =
                report.chunks().attempts()
                        + report.grouped().attempts()
                        + report.summary().attempts();
        assertEquals((int) quote.get("maxAttempts") - 3, sent);
        assertEquals(
                sum("spent"),
                report.chunks().costOrHeldNano()
                        + report.grouped().costOrHeldNano()
                        + report.summary().costOrHeldNano());
        assertEquals(0, pg.queryForObject("select count(*) from recipe_chunk", Integer.class));
        assertFalse(api.failures(1, result.get("id").toString()).isEmpty());
        assertTrue(api.runs(2).isEmpty());
        assertFalse(
                db.sql
                        .queryForObject(
                                "select report from recipe_eval where report is not null",
                                String.class)
                        .contains("家常小炒"));
        assertEquals(result, api.start(1, execute));
        verify(client, times(sent)).send(any());
        assertTrue(report.calibrated());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode altered = mapper.valueToTree(report);
        altered.put("threshold", .2);
        assertFalse(mapper.treeToValue(altered, RecipeTrialRunner.Report.class).calibrated());
        altered.remove("grouped");
        altered.put("threshold", 1);
        assertFalse(mapper.treeToValue(altered, RecipeTrialRunner.Report.class).calibrated());
    }

    @Test
    void separateBatchesNeverReuseOrRecalibrateOnAcceptance() throws Exception {
        var trials = new RecipeTrialRunner(index, gateway, options);
        var fixture = RecipeTrials.fixture(false);
        options.isolated = true;
        options.read = false;
        options.minimum = .83;
        for (int run = 1; run <= 2; run++) {
            var report = trials.run(fixture, trials.plan(fixture).maxNano(), () -> true);
            assertEquals(.83, report.threshold());
            assertFalse(report.calibrated());
            assertEquals("FAIL", report.status());
            for (var arm : List.of(report.summary(), report.grouped(), report.chunks())) {
                assertEquals(60, arm.score().completed());
                assertNull(arm.encoding().maxExtraNegative());
                assertEquals(0, arm.encoding().extraNegatives());
                assertEquals(0, arm.matchedScores().get(RecipeTrials.Kind.LAST).size());
            }
            verify(client, times(run * 123)).send(any());
        }
    }

    @Test
    void midBatchClosureAndRecovery() throws Exception {
        options.isolated = true;
        options.read = false;
        var api = evaluation();
        var exec = confirm(api.start(1, estimate()));
        when(client.send(any()))
                .thenAnswer(
                        inv -> {
                            db.sql.update("update sys_switch set enabled=0");
                            return new BailianClient.Reply(200, 5, unit(0));
                        });
        var result = api.start(1, exec);
        assertEquals("INCOMPLETE", result.get("status"));
        var report = (RecipeTrialRunner.Report) api.runs(1).get(0).get("report");
        assertEquals(1, report.summary().attempts());
        assertEquals(750, report.summary().costOrHeldNano());
        assertEquals(0, report.chunks().score().completed());
        assertEquals("INCOMPLETE", report.chunks().hybrid().status());
        assertNull(report.chunks().rewrites());
        assertNull(report.chunks().candidatesOnly());
        verify(client, times(1)).send(any());
        assertEquals(result, api.start(1, exec));
    }

    @Test
    void failedSourceOrVectorAndRevokedGrant() throws Exception {
        mp();
        assertEquals(
                RecipeLookup.Status.CLARIFY, lookup.find("词".repeat(400), 1, null, null).status());
        when(client.send(any())).thenThrow(new java.net.http.HttpTimeoutException("timeout"));
        assertEquals(RecipeLookup.Status.UNAVAILABLE, lookup.find("无现成证据", 1, null, null).status());
        assertEquals(RecipeLookup.Status.FOUND, lookup.find("西红柿", 1, null, null).status());
        reset(client);
        when(client.send(any()))
                .thenAnswer(
                        inv -> {
                            db.sql.update("delete from recipe_cloud_grant where purpose='PUBLIC'");
                            return new BailianClient.Reply(200, 5, unit(0));
                        });
        sync(42);
        assertNull(index.mark(42));
        assertNull(lookup.profile(42));
        verify(client, times(1)).send(any());
        db.sql.execute("drop table sys_switch");
        assertEquals(RecipeLookup.Status.FOUND, lookup.find("收汁", 1, null, null).status());
        assertTrue(lookup.search("无现成证据", 1, null, null).isEmpty());
        verify(client, times(1)).send(any());
    }

    @Test
    void revertToSourcesAndRecheckAccess() {
        sync(42);
        mp();
        options.enabled = false;
        clearInvocations(client);
        assertEquals(1, lookup.search("收汁", 3, null, null).size());
        assertTrue(lookup.search("陌生词", 3, null, null).isEmpty());
        assertNull(lookup.profile(42));
        family(
                () -> {
                    assertEquals(2, lookup.search("番茄炒蛋", 3, null, null).size());
                    db.sql.update("delete from family_membership");
                    assertEquals(1, lookup.search("番茄炒蛋", 3, null, null).size());
                });
        db.sql.update("update dish set deleted=1 where id=42");
        assertTrue(lookup.search("收汁", 3, null, null).isEmpty());
        db.sql.execute("drop table dish");
        assertEquals(RecipeLookup.Status.UNAVAILABLE, lookup.facts(42, "盐", null).status());
        verifyNoInteractions(client);
    }

    @Test
    void developmentOnlyComparesGroupingWithControlledVectors() {
        var fixture = RecipeTrials.fixture(true);
        for (String group : List.of("1", "3", "standalone")) {
            index.sandbox(
                    () -> {
                        long start = System.nanoTime();
                        int count = 0;
                        for (Recipe r : fixture.recipes()) {
                            var docs =
                                    group.equals("standalone")
                                            ? r.withStandaloneLast()
                                            : r.chunks(Integer.parseInt(group));
                            var entries =
                                    docs.stream()
                                            .map(
                                                    c -> {
                                                        var matches =
                                                                c.spans().stream()
                                                                        .anyMatch(
                                                                                span ->
                                                                                        span
                                                                                                        .position()
                                                                                                == 11);
                                                        return new RecipeIndex.Entry(
                                                                c,
                                                                unit(matches ? (int) r.id() : 0));
                                                    })
                                            .toList();
                            count += entries.size();
                            index.replace(r.id(), 1, r.digest(), r, entries, () -> true);
                        }
                        for (Recipe r : fixture.recipes()) {
                            var hit =
                                    index.nearest(unit((int) r.id()), 71L, null, null, 5, 0).get(0);
                            assertEquals(r.id(), hit.id());
                            assertTrue(hit.key().contains("/11-"));
                            assertEquals(1.0, hit.score());
                        }
                        assertTrue(
                                index.nearest(unit(700), 71L, null, null, 5, 0).stream()
                                        .allMatch(h -> h.score() < 1.0));
                        System.out.println(
                                "dev group="
                                        + group
                                        + " count="
                                        + count
                                        + " pgBytes="
                                        + index.sizeBytes()
                                        + " ms="
                                        + (System.nanoTime() - start) / 1_000_000);
                        return true;
                    });
        }
    }

    @Test
    void replayRollbackAndLateWrite() throws Exception {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        db.fresh(
                                () -> {
                                    worker.changed(42);
                                    throw new IllegalArgumentException();
                                }));
        assertNull(state.get(42));
        sync(42);
        assertEquals("READY", state.get(42).state());
        assertEquals(6, index.mark(42).count());
        System.out.println("fixture 42 chunks=6 postgres_bytes=" + index.sizeBytes());
        sync(42);
        verify(client, times(6)).send(any());
        db.sql.update("update dish_step set text='改版后关火' where id=12");
        worker.changed(42);
        assertFalse(state.get(42).current(catalog.visible(List.of(42L)).get(42L)));
        worker.tick();
        verify(client, times(7)).send(any());
        var mark = index.mark(42);
        assertEquals(3, mark.revision());
        db.sql.update("update recipe_sync set active_rev=2,state='PENDING' where dish_id=42");
        worker.tick();
        verify(client, times(7)).send(any());
        assertEquals(3, state.get(42).active());
        var calls = new AtomicInteger();
        assertThrows(
                CloudVectors.Failure.class,
                () ->
                        index.replace(
                                42,
                                4,
                                mark.digest(),
                                null,
                                List.of(),
                                () -> calls.getAndIncrement() == 0));
        assertEquals(mark, index.mark(42));
        assertEquals(6, index.reusable(42, null, 0).size());
        db.sql.update("update dish set deleted=1 where id=42");
        sync(42);
        assertEquals(0, index.mark(42).count());
        assertThrows(
                CloudVectors.Failure.class,
                () -> index.replace(42, 3, mark.digest(), null, List.of(), () -> true));
        assertFalse(TenantContextHolder.isSystem());
    }

    @Test
    void prefilterTenForeignHitsAndRecheckDependencies() throws Exception {
        sync(42);
        for (int i = 1; i <= 10; i++) {
            var r = new Recipe(i, 2L, "外家", 1, 9, List.of(), List.of(), List.of());
            var rows = r.chunksV2(1).stream().map(c -> new RecipeIndex.Entry(c, unit(0))).toList();
            index.replace(i, 1, r.digestV2(1), r, 1, rows, index.snapshot(i), () -> true);
        }
        assertEquals(42, index.nearestV2(unit(0), 1L, 1, true, 1, 10, 1, 0).get(0).id());
        assertTrue(index.nearestV2(unit(0), 1L, 1, true, 1, 9, 1, 0).isEmpty());
        mp();
        family(
                () -> {
                    assertEquals(
                            RecipeLookup.Status.CLARIFY,
                            lookup.factsByName("番茄炒蛋", "盐", null).status());
                    assertEquals(42, lookup.search("按相似度", 1, 1, 10).get(0).recipe().id());
                });
        db.sql.update("update sys_dict set name='颗' where id=1");
        assertTrue(lookup.search("按相似度", 5, null, null).isEmpty());
        worker.changed(42);
        worker.tick();
        assertEquals(2, index.mark(42).revision());
        db.sql.update("update dish set family_id=2 where id=42");
        assertTrue(lookup.search("按相似度", 1, null, null).isEmpty());
        db.sql.update("delete from recipe_cloud_grant where purpose='QUERY'");
        clearInvocations(client);
        lookup.search("不外发", 2, null, null);
        verifyNoInteractions(client);
    }

    @Test
    void auditRepairsOnlyReleasedAndVerifiedScopes() {
        sync(42);
        pg.update("delete from recipe_chunk where dish_id=42");
        var before=worker.reconcile(0,false);
        assertTrue(before.unknown()>0);
        assertEquals(0,worker.reconcile(0,true).queued());
        worker.tick();
        assertEquals(0,pg.queryForObject("select count(*) from recipe_chunk where dish_id=42",Integer.class));
    }

    @Test
    void batchPollingAndLeaseRecovery() {
        String owner=worker.acquire();
        assertNull(worker.acquire());
        db.sql.update("update recipe_worker set lease_until=1");
        assertFalse(worker.renew(owner));
        var result=worker.rebuild();
        assertEquals(0,result.total());
        assertNotNull(result.error());
        worker.tick();
        assertEquals(0,worker.rebuild().ok());
        verifyNoInteractions(client);
    }

    @Test
    void capacityAndUnknownDoNotAutoReplay() throws Exception {
        options.maxChunks=1;
        sync(42);
        verifyNoInteractions(client);
        assertNull(index.snapshot(42).mark());
        options.maxChunks=100;
        db.sql.update("insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,created_ms,sync_id) values('unknown','2026-01','2026-01-01','PUBLIC','test',150,153600,0,42)");
        db.sql.update("update recipe_sync set state='PENDING',error_code=null,resume_at=0 where dish_id=42");
        worker.tick();
        assertTrue(state.frozen(42));
        assertEquals("FAILED",state.get(42).state());
        worker.rebuild();
        worker.reconcile(0,true);
        worker.tick();
        verifyNoInteractions(client);
    }
}
