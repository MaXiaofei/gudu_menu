package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cn.dev33.satoken.stp.StpUtil;

import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;
import com.gudu.xsd.modules.member.AdminChecker;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;

import java.util.*;

/** 只允许隔离向量库。固定相同向量，确保不能依靠相似度掩盖家庭越权。 */
@EnabledIfEnvironmentVariable(
        named = "GUDU_LOCAL_RECIPE_PG",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/gudu_recipe_eval")
class RecipeMigrationFlowTest extends KnowledgeFixture {
    final String schema = "flow_" + UUID.randomUUID().toString().replace("-", "");
    final FamilyRecipeConsentApi consent = consentService;
    final RecipeAccess access = new RecipeAccess(db, budget, consent, options);
    final AdminChecker admins = mock(AdminChecker.class);
    JdbcTemplate pg;
    RecipeMigration flow;
    RecipeMigrationController controller;
    RecipeIndex index;
    RecipeLookup lookup;
    RecipeWorker worker;

    @BeforeEach
    void setup() throws Exception {
        var src =
                new DriverManagerDataSource(
                        System.getenv("GUDU_LOCAL_RECIPE_PG"),
                        "gudutest",
                        System.getenv("GUDU_LOCAL_RECIPE_TEST_PASSWORD"));
        pg = new JdbcTemplate(src);
        pg.execute("create schema " + schema);
        src.setUrl(src.getUrl() + "?currentSchema=" + schema + ",public");
        for (String t : List.of("recipe_watermark", "recipe_chunk"))
            pg.execute("create table " + t + " (like public." + t + " including all)");
        new ResourceDatabasePopulator(
                        new FileSystemResource("sql/V103__family_recipe_consent.sql"),
                        new FileSystemResource("sql/V104__recipe_migration.sql"))
                .execute(ds);
        db.sql.execute("alter table family_membership add role varchar(12) default 'OWNER'");
        db.sql.execute("create table family(id bigint primary key,status varchar(12))");
        db.sql.execute(
                "create table account(id bigint primary key,status varchar(12),deleted_at timestamp"
                        + " null)");
        db.sql.update("insert into family values(1,'ACTIVE'),(2,'ACTIVE'),(3,'ACTIVE')");
        db.sql.update(
                "insert into account values(3,'ACTIVE',null),(4,'ACTIVE',null),(5,'ACTIVE',null)");
        db.sql.update("insert into family_membership(account_id,family_id) values(4,2),(5,3)");
        db.sql.update(
                "insert into recipe_cloud_grant values('FAMILY',2,?),('FAMILY',3,?)",
                Long.MAX_VALUE,
                Long.MAX_VALUE);
        db.sql.update("insert into dish(id,name,family_id) values(45,'保密菜',3),(46,'素炒山药',null)");
        index = new RecipeIndex(pg);
        worker = new RecipeWorker(db, state, catalog, index, budget, gateway, options, clock);
        lookup = new RecipeLookup(catalog, state, index, budget, gateway, options);
        worker.setAccess(access);
        lookup.setAccess(access);
        when(admins.isAdmin(5L)).thenReturn(true);
        when(client.send(any())).thenReturn(new BailianClient.Reply(200, 4, unit(0)));
        options.minimum = .5;
        options.read = false;
        options.capacityIdentity = index.databaseIdentity();
        options.businessIdentity = db.identity();
        options.capacityFree = options.businessFree = 1_000_000_000;
        options.capacityExpires = Long.MAX_VALUE;
        flow =
                new RecipeMigration(
                        db, state, catalog, index, budget, options, access, consent, admins, clock,
                        worker, gateway);
        controller = new RecipeMigrationController(flow);
        var request = new MockHttpServletRequest();
        request.addHeader("X-Client", "mp-weixin");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void close() {
        RequestContextHolder.resetRequestAttributes();
        pg.execute("drop schema " + schema + " cascade");
    }

    void grant(long family) {
        db.fresh(
                () -> {
                    var n = consent.notice(family, family + 2, "session");
                    consent.grant(
                            family,
                            family + 2,
                            "session",
                            n.confirmation(),
                            n.noticeVersion(),
                            n.durationDays());
                    return null;
                });
    }

    Map<String, Object> operation(Map<String, Object> body) {
        Object result = controller.operate(body).getData();
        assertInstanceOf(Map.class, result);
        var out = new HashMap<String, Object>();
        ((Map<?, ?>) result).forEach((k, v) -> out.put((String) k, v));
        return out;
    }

    Map<String, Object> start(String id, int expected) {
        var plan = operation(Map.of("operation", "plan", "id", id));
        assertEquals(expected, plan.get("total"));
        assertNotNull(plan.get("token"), plan::toString);
        var confirm =
                Map.<String, Object>of(
                        "operation",
                        "confirm",
                        "id",
                        id,
                        "token",
                        plan.get("token"),
                        "attempts",
                        ((Number) plan.get("maxAttempts")).intValue(),
                        "nano",
                        plan.get("maxNano"));
        assertEquals("RUNNING", operation(confirm).get("status"));
        assertEquals("RUNNING", operation(confirm).get("status"));
        return plan;
    }

    void finish(String id, Long family) {
        long v = access.activeVersion(family);
        for (int n = 0; n < 15 && "RUNNING".equals(flow.status(5, id).get("status")); n++)
            flow.tick();
        var result = flow.status(5, id);
        assertEquals("COMPLETE", result.get("status"), result::toString);
        options.read = true;
        assertFalse(access.released(family, v));
        assertThrows(IllegalArgumentException.class, () -> flow.release(5, id));
        options.releaseBatch =
                (options.releaseBatch == null ? "" : options.releaseBatch + ",") + id;
        assertEquals("RELEASED", operation(Map.of("operation", "release", "id", id)).get("status"));
        assertTrue(access.released(family, v));
    }

    Set<Long> visible() {
        var found = lookup.find("下饭风味", 10, null, null);
        assertTrue(found.verifiedEvidence().isEmpty());
        var ids = new HashSet<Long>();
        found.matches().forEach(m -> ids.add(m.recipe().id()));
        return ids;
    }

    @Test
    void elevenAttemptsNoChargesUntilConfirmationAndNoRepaymentForVerifiedItems() {
        db.sql.update("insert into dish_step values(50,46,1,1,'山药切片'),(51,46,2,2,'出锅装盘')");
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(5L);
            var id = flow.scopes(5).get(0);
            var p = start(id, 2);
            assertEquals(11L, p.get("maxAttempts"));
            assertEquals(1_689_600L, p.get("maxNano"));
            assertEquals(0L, sum("reserved"));
            assertEquals(0L, sum("spent"));
            verifyNoInteractions(client);
            // 向量库已提交，模拟业务确认前中断，重启后只能补确认。
            flow.tick();
            assertNotNull(index.snapshot(42).mark());
            long cost = sum("spent");
            db.sql.update(
                    "update recipe_sync set active_rev=0,state='PENDING',digest=null where"
                            + " dish_id=42");
            db.sql.update(
                    "update recipe_migration_item set status='PENDING' where batch_id=? and"
                            + " dish_id=42",
                    id);
            clearInvocations(client);
            flow.tick();
            assertEquals(cost, sum("spent"));
            verifyNoInteractions(client);
            finish(id, null);
            assertEquals(9 * 4 * 150L, sum("spent"));
            clearInvocations(client);
            var second = flow.scopes(5).get(0);
            assertEquals(0L, start(second, 2).get("maxAttempts"));
            finish(second, null);
            verifyNoInteractions(client);
        }
    }

    @Test
    void revokeWhileSendingNeverPublishesAndCannotDebitAnotherRevision() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(5L);
            grant(1);
            String id =
                    flow.scopes(5).stream()
                            .filter(
                                    s ->
                                            Long.valueOf(1)
                                                    .equals(
                                                            db.sql.queryForObject(
                                                                    "select family_id from"
                                                                        + " recipe_migration where"
                                                                        + " id=?",
                                                                    Long.class,
                                                                    s)))
                            .findFirst()
                            .orElseThrow();
            start(id, 1);
            long v = consent.activeVersion(1);
            when(client.send(any()))
                    .thenAnswer(
                            i -> {
                                db.fresh(
                                        () -> {
                                            consent.revoke(1, 3, v);
                                            return null;
                                        });
                                return new BailianClient.Reply(200, 4, unit(0));
                            });
            flow.tick();
            flow.tick();
            verify(client, times(1)).send(any());
            assertEquals(600L, sum("spent"));
            assertEquals(0L, sum("reserved"));
            assertNull(index.snapshot(43).mark());
            assertEquals("BLOCKED", flow.status(5, id).get("status"));
            grant(1);
            var previous = new CloudVectors.Usage(Long.MAX_VALUE, 43L, null, 1L, v);
            var permit = new RecipeBudget.Permit(RecipeBudget.Purpose.FAMILY, 1);
            assertNull(budget.reserve(permit, previous, "合成菜"));
            assertEquals(0L, sum("reserved"));
        }
    }

    @Test
    void changedMembershipAndExpiredPlanCannotStart() {
        assertThrows(com.gudu.xsd.common.BizException.class, () -> flow.scopes(3));
        var id = flow.scopes(5).get(0);
        var plan = flow.plan(5, id);
        when(admins.isAdmin(4L)).thenReturn(true);
        int attempts = ((Number) plan.get("maxAttempts")).intValue();
        long cost = (long) plan.get("maxNano");
        String token = (String) plan.get("token");
        assertThrows(
                IllegalArgumentException.class, () -> flow.confirm(4, id, token, attempts, cost));
        db.sql.update("update recipe_migration set expires_at=0 where id=?", id);
        assertThrows(
                IllegalArgumentException.class, () -> flow.confirm(5, id, token, attempts, cost));
        verifyNoInteractions(client);
        assertEquals(0L, sum("spent"));
    }

    @Test
    void separateBatchesRevocationAndRecovery() {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(5L);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> controller.operate(Map.of("operation", "scopes", "familyId", 3)));
            grant(1);
            grant(2);
            var scopes = (List<?>) controller.operate(Map.of("operation", "scopes")).getData();
            assertEquals(3, scopes.size());
            verifyNoInteractions(client);
            for (Object scope : scopes) {
                var id = (String) scope;
                var family =
                        db.sql.queryForObject(
                                "select family_id from recipe_migration where id=?",
                                Long.class,
                                id);
                assertNotEquals(3L, family);
                start(id, family == null ? 2 : 1);
                finish(id, family);
            }
            assertNull(index.snapshot(45).mark());
            assertEquals(0L, sum("reserved"));
            family(() -> assertEquals(Set.of(42L, 43L, 46L), visible()));
            String approvals = options.releaseBatch;
            String home =
                    db.sql.queryForObject(
                            "select id from recipe_migration where family_id=1 and"
                                    + " status='RELEASED'",
                            String.class);
            options.releaseBatch =
                    String.join(
                            ",",
                            Arrays.stream(approvals.split(","))
                                    .filter(value -> !home.equals(value))
                                    .toList());
            assertFalse(access.released(1L, 1));
            assertTrue(access.released(2L, 1));
            assertTrue(access.released(null, 0));
            options.releaseBatch = "";
            assertFalse(access.released(null, 0));
            options.releaseBatch = approvals;
            db.sql.update("update account set deleted_at=current_timestamp where id=3");
            assertFalse(access.member(1L, 3));
            db.sql.update("update account set deleted_at=null where id=3");
            long v = consent.activeVersion(1);
            db.fresh(
                    () -> {
                        consent.revoke(1, 3, v);
                        return null;
                    });
            assertFalse(access.released(1L, v));
            clearInvocations(client);
            // 已撤销家庭不能伪装游客把本次问题送云，精确命中仍可走本地原文。
            family(
                    () -> {
                        assertTrue(visible().isEmpty());
                        assertTrue(
                                lookup.find("番茄炒蛋", 10, null, null).verifiedEvidence().stream()
                                        .anyMatch(e -> e.dishId() == 43L));
                    });
            verifyNoInteractions(client);
            assertEquals(Set.of(42L, 46L), visible());
            clearInvocations(client);
            options.enabled = false;
            flow.tick();
            assertTrue(index.scopePage(1L, v, 0, 10).isEmpty());
            assertFalse(index.scopePage(2L, consent.activeVersion(2), 0, 10).isEmpty());
            verifyNoInteractions(client);
            options.enabled = true;
            grant(1);
            assertTrue(access.activeVersion(1L) > v);
            var id =
                    flow.scopes(5).stream()
                            .filter(
                                    s ->
                                            Long.valueOf(1)
                                                    .equals(
                                                            db.sql.queryForObject(
                                                                    "select family_id from"
                                                                        + " recipe_migration where"
                                                                        + " id=?",
                                                                    Long.class,
                                                                    s)))
                            .findFirst()
                            .orElseThrow();
            start(id, 1);
            finish(id, 1L);
            family(() -> assertEquals(Set.of(42L, 43L, 46L), visible()));
        }
    }

    @Test
    void pausedAndChangedPlanRequiresSeparateCatchUp() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(5L);
            String first = flow.scopes(5).get(0);
            start(first, 2);
            db.sql.update("insert into sys_switch values('ai.master.enabled.mp',0)");
            flow.tick();
            assertEquals("PAUSED", flow.status(5, first).get("status"));
            verifyNoInteractions(client);
            db.sql.update("update sys_switch set enabled=1");
            flow.resume(5, first);
            flow.tick();
            flow.tick();
            assertNotNull(index.snapshot(42).mark());
            assertNotNull(index.snapshot(46).mark());
            // 已提交原件发生变化。不能挪用原额度，须独立核准追平。
            db.sql.update("update dish_step set text='小火收汁，不要再加盐' where id=12");
            worker.changed(42);
            db.sql.update("insert into dish(id,name) values(47,'合成新菜')");
            clearInvocations(client);
            flow.tick();
            assertEquals("BLOCKED", flow.status(5, first).get("status"));
            assertEquals(2, flow.status(5, first).get("total"));
            verifyNoInteractions(client);
            String next = flow.scopes(5).get(0);
            start(next, 3);
            finish(next, null);
            // 只计算新菜和改动的末步。
            verify(client, times(2)).send(any());
            assertEquals(0L, sum("reserved"));
        }
    }

    @Test
    void lostWatermarkCannotTurnIntoANewPaidInitialization() {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(5L);
            String id = flow.scopes(5).get(0);
            start(id, 2);
            finish(id, null);
            pg.update("delete from recipe_chunk where dish_id=42");
            pg.update("delete from recipe_watermark where dish_id=42");
            clearInvocations(client);
            var next = flow.scopes(5).get(0);
            assertThrows(CloudVectors.Failure.class, () -> flow.plan(5, next));
            verifyNoInteractions(client);
        }
    }

    @Test
    void newScopeMembersBetweenPagesRequireAnotherConfirmation() {
        db.sql.update(
                "insert into dish(id,name)"
                    + " values(51,'一'),(52,'二'),(53,'三'),(54,'四'),(55,'五'),(56,'六'),(57,'七'),(58,'八'),(59,'九')");
        String id = flow.scopes(5).get(0);
        var a = flow.plan(5, id);
        assertEquals(10, a.get("total"));
        assertFalse(a.containsKey("token"));
        db.sql.update("insert into dish(id,name) values(60,'页间新增')");
        var b = flow.plan(5, id);
        assertEquals(11, b.get("total"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        flow.confirm(
                                5,
                                id,
                                (String) b.get("token"),
                                ((Number) b.get("maxAttempts")).intValue(),
                                (long) b.get("maxNano")));
        verifyNoInteractions(client);
        assertEquals(0L, sum("reserved"));
    }
}
