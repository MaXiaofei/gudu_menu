package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.Recipe.*;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;

import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

/** 先以当前身份选父记录，再用已验证的主键批量读取子记录。 */
@Component
class RecipeCatalog {
    private final RecipeDatabase db;

    RecipeCatalog(RecipeDatabase db) {
        this.db = db;
    }

    Long family() {
        TenantContext t = TenantContextHolder.current().orElse(null);
        if (t == null
                || t.accountId() == null
                || t.familyId() == null
                || TenantContextHolder.isSystem()) return null;
        return db.sql.queryForObject(
                                "select count(*) from family_membership where family_id=? and"
                                    + " account_id=?",
                                Integer.class,
                                t.familyId(),
                                t.accountId())
                        == 1
                ? t.familyId()
                : null;
    }

    Map<Long, Recipe> visible(Collection<Long> ids) {
        return load(ids, family(), false);
    }

    Recipe maintenance(long id) {
        if (!TenantContextHolder.isSystem()) throw new IllegalStateException("维护上下文缺失");
        return load(List.of(id), null, true).get(id);
    }

    Map<Long, Recipe> maintenancePage(List<Long> ids) {
        if (!TenantContextHolder.isSystem()) throw new IllegalStateException("维护上下文缺失");
        return load(ids, null, true);
    }

    /** 只读取可见菜名。找到第二个匹配即可澄清，避免在消歧前加载整批食材和步骤。 */
    List<Long> matchingTitles(String name) {
        record Title(long id, String value) {}
        Long family = family();
        String term = chineseTerm(name);
        List<Long> matches = new ArrayList<>(2);
        long after = 0;
        while (true) {
            var titles = db.named.query(
                    "select id,name from dish where deleted=0 and offline_at is null and id>:after"
                            + " and (family_id is null" + (family == null ? "" : " or family_id=:family") + ")"
                            + (term.isEmpty() ? "" : " and locate(:term,name)>0")
                            + " order by id limit 64",
                    Map.of("term", term, "after", after, "family", family == null ? 0 : family),
                    (row, n) -> new Title(row.getLong(1), row.getString(2)));
            for (var title : titles) {
                after = title.id();
                if (!name.equals(clean(title.value()))) continue;
                matches.add(title.id());
                if (matches.size() == 2) return matches;
            }
            if (titles.size() < 64) return matches;
        }
    }

    private static String chineseTerm(String query) {
        // 中文连续片段不会被清洗改变。先查候选主键，避免每次查询把全库菜谱组装成对象。
        var matcher = java.util.regex.Pattern.compile("[一-龥]+").matcher(query);
        String term = "";
        while (matcher.find()) if (matcher.group().length() > term.length()) term = matcher.group();
        return term;
    }

    List<Long> page(long after, int limit, Integer difficulty, Integer minutes, String query) {
        String term = chineseTerm(query);
        String filter =
                term.isEmpty()
                        ? ""
                        : """
 and (locate(:term,dish.name)>0
 or exists (select 1 from dish_step s where s.dish_id=dish.id and locate(:term,s.text)>0)
 or exists (select 1 from dish_dict x join sys_dict t on t.id=x.dict_id
            where x.dish_id=dish.id and locate(:term,t.name)>0)
 or exists (select 1 from dish_ingredient x join ingredient i on i.id=x.ingredient_id
            left join ingredient_alias a on a.ingredient_id=i.id
            where x.dish_id=dish.id and i.deleted=0 and (i.family_id is null or i.family_id=dish.family_id)
            and (locate(:term,i.name)>0 or locate(:term,a.alias)>0)))
""";

        Long family = family();
        return db.named.queryForList(
                "select id from dish where deleted=0 and offline_at is null and id>:after"
                        + " and (family_id is null"
                        + (family == null ? "" : " or family_id=:family")
                        + ")"
                        + (difficulty == null ? "" : " and difficulty<=:d")
                        + (minutes == null ? "" : " and cook_time<=:m")
                        + filter
                        + " order by id limit :lim",
                Map.of(
                        "term",
                        term,
                        "after",
                        after,
                        "family",
                        family == null ? 0 : family,
                        "d",
                        difficulty == null ? 0 : difficulty,
                        "m",
                        minutes == null ? 0 : minutes,
                        "lim",
                        limit),
                Long.class);
    }

    private Map<Long, Recipe> load(Collection<Long> ids, Long family, boolean all) {
        if (ids.isEmpty()) return Map.of();
        var recipes = new LinkedHashMap<Long, Recipe>();
        var heads =
                db.named.query(
                        "select id,family_id,name,difficulty,cook_time from dish where deleted=0 "
                                + "and offline_at is null and id in (:ids)"
                                + (all
                                        ? ""
                                        : " and (family_id is null"
                                                + (family == null ? "" : " or family_id=:f")
                                                + ")"),
                        Map.of("ids", ids, "f", family == null ? 0 : family),
                        (r, n) ->
                                new Recipe(
                                        r.getLong(1),
                                        r.getObject(2, Long.class),
                                        r.getString(3),
                                        r.getObject(4, Integer.class),
                                        r.getObject(5, Integer.class),
                                        List.of(),
                                        List.of(),
                                        List.of()));
        if (heads.isEmpty()) return Map.of();
        var params = Map.of("ids", heads.stream().map(Recipe::id).toList());
        Map<Long, List<String>> labels = new HashMap<>();
        Map<Long, List<Step>> steps = new HashMap<>();
        Map<Long, List<Food>> foods = new HashMap<>();
        Map<Long, List<String>> aliases = new HashMap<>();
        db.named.query(
                "select d.dish_id,s.name from dish_dict d join sys_dict s on d.dict_id=s.id "
                        + "where d.dish_id in (:ids) order by d.dish_id,s.id",
                params,
                (RowCallbackHandler)
                        r -> {
                            labels.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
                                    .add(r.getString(2));
                        });
        db.named.query(
                "select dish_id,sort_order,seq,text from dish_step where dish_id in (:ids) "
                        + "order by dish_id,sort_order,seq,id",
                params,
                (RowCallbackHandler)
                        r -> {
                            steps.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
                                    .add(new Step(r.getInt(2), r.getInt(3), r.getString(4)));
                        });
        db.named.query(
                """
                select distinct a.ingredient_id,a.alias from ingredient_alias a
                join dish_ingredient x on x.ingredient_id=a.ingredient_id
                join ingredient i on i.id=x.ingredient_id and i.deleted=0 and i.family_id is null
                where x.dish_id in (:ids) and not exists
                (select 1 from ingredient j where j.deleted=0 and j.family_id is null
                 and j.name=a.alias and j.id<>i.id) order by a.ingredient_id,a.alias
                """,
                params,
                (RowCallbackHandler)
                        r -> {
                            aliases.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
                                    .add(r.getString(2));
                        });
        db.named.query(
                """
                select x.dish_id,i.id,i.name,x.amount,u.name from dish_ingredient x
                join dish d on d.id=x.dish_id
                join ingredient i on i.id=x.ingredient_id and i.deleted=0
                  and (i.family_id is null or i.family_id=d.family_id)
                left join sys_dict u on u.id=x.unit_id and u.dict_group='unit'
                where x.dish_id in (:ids) order by x.dish_id,i.id,x.unit_id,x.amount
                """,
                params,
                (RowCallbackHandler)
                        r -> {
                            BigDecimal qty = r.getBigDecimal(4);
                            foods.computeIfAbsent(r.getLong(1), k -> new ArrayList<>())
                                    .add(
                                            new Food(
                                                    r.getLong(2),
                                                    r.getString(3),
                                                    qty == null
                                                            ? null
                                                            : qty.stripTrailingZeros()
                                                                    .toPlainString(),
                                                    r.getString(5),
                                                    aliases.getOrDefault(r.getLong(2), List.of())));
                        });
        for (var h : heads)
            recipes.put(
                    h.id(),
                    new Recipe(
                            h.id(),
                            h.family(),
                            h.name(),
                            h.difficulty(),
                            h.minutes(),
                            labels.getOrDefault(h.id(), List.of()),
                            foods.getOrDefault(h.id(), List.of()),
                            steps.getOrDefault(h.id(), List.of())));
        return recipes;
    }
}
