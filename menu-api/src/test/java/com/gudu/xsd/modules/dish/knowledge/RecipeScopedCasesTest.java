package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;

import org.junit.jupiter.api.Test;

import java.util.*;

/** 四套独立合成样本。仅用内存业务库，向量关闭，旧评测题集保持原样。 */
class RecipeScopedCasesTest {
    private static final List<String> PUBLIC_DEV = words("芦笋 莴笋 紫甘蓝 苦瓜 秋葵 芥蓝 茼蒿 莴苣 芥菜 芥蓝苗");
    private static final List<String> PUBLIC_TEST = words("莲子 山药 芋头 荸荠 百合 芡实 慈姑 菱角 茭白 莲藕");
    private static final List<String> FAMILY_DEV = words("黄豆 黑豆 绿豆 红豆 豌豆 蚕豆 扁豆 芸豆 豆苗 豆芽");
    private static final List<String> FAMILY_TEST = words("银耳 竹荪 猴头菇 牛肝菌 鸡枞菌 杏鲍菇 金针菇 平菇 茶树菇 鸡腿菇");

    private static List<String> words(String s) {
        return List.of(s.split(" "));
    }

    @Test
    void publicDevelopment() {
        run(PUBLIC_DEV, false, 1000);
    }

    @Test
    void publicAcceptance() {
        run(PUBLIC_TEST, false, 2000);
    }

    @Test
    void familyDevelopment() {
        run(FAMILY_DEV, true, 3000);
    }

    @Test
    void familyAcceptance() {
        run(FAMILY_TEST, true, 4000);
    }

    @Test
    void frozenSourcesAreDisjoint() {
        var all = new HashSet<String>();
        for (var set : List.of(PUBLIC_DEV, PUBLIC_TEST, FAMILY_DEV, FAMILY_TEST)) {
            assertEquals(10, set.size());
            for (String food : set) assertTrue(all.add(food), food);
        }
    }

    private void run(List<String> foods, boolean family, int base) {
        var f = new KnowledgeFixture();
        f.options.read = false;
        var lookup = new RecipeLookup(f.catalog, f.state, null, f.budget, f.gateway, f.options);
        if (family) {
            f.db.sql.execute("create table family(id bigint primary key,status varchar(20))");
            f.db.sql.execute(
                    "create table account(id bigint primary key,status varchar(20),deleted_at"
                        + " timestamp)");
            f.db.sql.execute("alter table family_membership add role varchar(20)");
            f.db.sql.update("update family_membership set role='OWNER'");
            f.db.sql.update("insert into family values(1,'ACTIVE'),(2,'ACTIVE')");
            f.db.sql.update("insert into account values(3,'ACTIVE',null)");
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                            new org.springframework.core.io.FileSystemResource(
                                    "sql/V103__family_recipe_consent.sql"))
                    .execute(f.ds);
            var consent = new com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi(f.ds);
            var notice = consent.notice(1, 3, "synthetic-session");
            consent.grant(
                    1, 3, "synthetic-session", notice.confirmation(), notice.noticeVersion(), 30);
            assertEquals(1, consent.activeVersion(1));
            assertEquals(0, consent.activeVersion(2));
        }
        // 仅合成的原件和别名。另一家庭的高相似文本不应被当前家庭读取。
        f.db.sql.update("insert into dish(id,name,family_id) values(?,?,?)", base + 99, "异家专属菜", 2);
        for (int i = 0; i < foods.size(); i++) {
            long id = base + i;
            String food = foods.get(i);
            f.db.sql.update(
                    "insert into dish(id,name,family_id,offline_at)"
                        + " values(?,?,?,CURRENT_TIMESTAMP)",
                    base + 70 + i,
                    food + "下架菜",
                    family ? 1L : null);
            f.db.sql.update(
                    "insert into dish(id,name,family_id) values(?,?,?)",
                    id,
                    food + "合成菜",
                    family ? 1L : null);
            f.db.sql.update(
                    "insert into ingredient(id,name,family_id) values(?,?,?)",
                    id,
                    food + "食材",
                    family ? 1L : null);
            f.db.sql.update("insert into ingredient_alias values(?,?)", id, food + "别称");
            f.db.sql.update("insert into dish_ingredient values(?,?,?,1)", id, id, i + 1);
            f.db.sql.update(
                    "insert into dish_step values(?,?,1,1,?)", id, id, "不要加水，焖" + (i + 1) + "分钟");
        }
        Runnable cases =
                () -> {
                    int vectorCandidates = 0, fields = 0, boundaries = 0;
                    for (int i = 0; i < foods.size(); i++) {
                        long id = base + i;
                        String food = foods.get(i);
                        // 固定向量返回指定候选，使用真实授权原件和检索选择器复核。
                        // 此处只验证候选链路，不评估模型的语义质量。
                        for (String query :
                                List.of(
                                        "方案" + base + "清爽搭配第" + i + "款",
                                        "方案" + base + "备餐搭配第" + i + "款")) {
                            var selection = new RecipeLookup.Selection(Recipe.clean(query), 5);
                            var visible = f.catalog.visible(List.of(id, (long) base + 99));
                            visible.values().forEach(selection::add);
                            assertTrue(selection.needsCandidates());
                            // 固定向量命中仅对当前授权范围内可见的原件生效。
                            var source = visible.get(id);
                            assertNotNull(source);
                            selection.candidate(source, 0.9);
                            var result = selection.finish(visible, false);
                            assertEquals(RecipeLookup.Status.CANDIDATES_ONLY, result.status());
                            assertEquals(id, result.matches().get(0).recipe().id());
                            assertTrue(result.verifiedEvidence().isEmpty());
                            vectorCandidates++;
                        }
                        // 字段与更新题分别核查用量及修改后的末步。
                        var quantity = lookup.facts(id, food + "食材", null);
                        assertEquals(RecipeLookup.Status.FOUND, quantity.status());
                        assertEquals((i + 1) + "个", quantity.evidence().get(0).value());
                        fields++;
                        f.db.sql.update(
                                "update dish_step set text=? where id=?",
                                "改为焖" + (i + 2) + "分钟",
                                id);
                        var last = lookup.facts(id, null, 1);
                        assertEquals("改为焖" + (i + 2) + "分钟", last.evidence().get(0).value());
                        fields++;
                        assertEquals(
                                RecipeLookup.Status.MISSING,
                                lookup.facts(base + 70 + i, null, 1).status());
                        boundaries++;
                        assertEquals(
                                RecipeLookup.Status.MISSING,
                                lookup.facts(id, food + "不存在的食材", null).status());
                        boundaries++;
                    }
                    assertEquals(20, vectorCandidates);
                    assertEquals(20, fields);
                    assertEquals(20, boundaries);
                };
        if (family) TenantContextHolder.runAs(new TenantContext(1L, 3L, 4L, "MEMBER"), cases);
        else cases.run();
        // 无身份时也不得读取私有家庭原件。
        if (family) assertEquals(RecipeLookup.Status.MISSING, lookup.facts(base, null, 1).status());
        if (family)
            f.family(
                    () ->
                            assertEquals(
                                    RecipeLookup.Status.MISSING,
                                    lookup.facts(base + 99, null, 1).status()));
        assertEquals(
                0, f.db.sql.queryForObject("select count(*) from recipe_charge", Integer.class));
    }
}
