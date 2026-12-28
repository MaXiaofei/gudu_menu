package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.modules.nutrition.domain.service.IngredientExclusions;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** 当日规划专用的授权原件读取。调用方在确认事务内传入 lock=true。 */
public final class DayRecipeSource {
    public record Food(long id, String name, BigDecimal amount, String unit, List<String> aliases) {
        public Food { aliases = List.copyOf(aliases); }
    }
    public record Source(long id, String name, Integer minutes, List<String> labels,
                         List<Food> foods, String digest, boolean stepConflict) {
        public Source(long id, String name, Integer minutes, List<String> labels, List<Food> foods, String digest) {
            this(id, name, minutes, labels, foods, digest, false);
        }
        public Source { labels = List.copyOf(labels); foods = List.copyOf(foods); }
    }

    private final JdbcTemplate jdbc;
    public DayRecipeSource(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<Source> read(Collection<Long> requested, boolean lock) {
        return read(requested, lock, Set.of());
    }

    public List<Source> read(Collection<Long> requested, boolean lock, Set<String> forbidden) {
        if (lock && !TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("锁定菜谱需要事务");
        TenantContext ctx = TenantContextHolder.get();
        if (ctx == null || ctx.familyId() == null || ctx.accountId() == null || TenantContextHolder.isSystem())
            throw new IllegalStateException("当前家庭不可用");
        String suffix = lock ? " for update" : "";
        List<Long> membership = jdbc.queryForList(
                "select family_id from family_membership where family_id=? and account_id=?" + suffix,
                Long.class, ctx.familyId(), ctx.accountId());
        if (membership.size() != 1) throw new IllegalStateException("当前家庭不可用");
        List<Long> ids = requested == null ? List.of() : requested.stream().filter(Objects::nonNull)
                .filter(id -> id > 0).distinct().sorted().toList();
        if (ids.size() > 20) throw new IllegalArgumentException("候选过多");
        if (ids.isEmpty()) return List.of();
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>(ids);
        args.add(ctx.familyId());
        record Head(long id, String name, Integer prep, Integer cook, Object family, Object difficulty, Object note) {}
        List<Head> heads = jdbc.query(
                "select id,name,prep_time,cook_time,family_id,difficulty,note from dish "
                        + "where id in (" + in + ") and deleted=0 and offline_at is null "
                        + "and (family_id is null or family_id=?) order by id" + suffix,
                (r,n) -> new Head(r.getLong(1), r.getString(2), r.getObject(3,Integer.class),
                        r.getObject(4,Integer.class), r.getObject(5), r.getObject(6), r.getObject(7)),
                args.toArray());
        if (heads.isEmpty()) return List.of();
        List<Long> visible = heads.stream().map(Head::id).toList();
        String v = String.join(",", Collections.nCopies(visible.size(), "?"));
        Object[] keys = visible.toArray();
        // 保存菜谱先写父行再替换子行。锁住父行后再锁各子行及其引用。
        var rels = jdbc.queryForList("select dish_id,dict_id,rel_type from dish_dict where dish_id in ("
                + v + ") order by dish_id,dict_id" + suffix, keys);
        var steps = jdbc.queryForList("select dish_id,sort_order,seq,text from dish_step where dish_id in ("
                + v + ") order by dish_id,sort_order,seq,id" + suffix, keys);
        var lines = jdbc.queryForList("select dish_id,ingredient_id,amount,unit_id from dish_ingredient where dish_id in ("
                + v + ") order by dish_id,ingredient_id,unit_id,amount,id" + suffix, keys);
        SortedSet<Long> ingredientIds = new TreeSet<>(), dictIds = new TreeSet<>();
        for (var line : lines) {
            if (line.get("ingredient_id") instanceof Number n) ingredientIds.add(n.longValue());
            if (line.get("unit_id") instanceof Number n) dictIds.add(n.longValue());
        }
        for (var rel : rels) if (rel.get("dict_id") instanceof Number n) dictIds.add(n.longValue());
        Map<Long,Map<String,Object>> ingredients = ingredientRows(ingredientIds, ctx.familyId(), suffix);
        Map<Long,Map<String,Object>> dicts = rowsById("sys_dict",
                "id,name,dict_group", dictIds, suffix);
        Map<Long,List<String>> aliases = new HashMap<>();
        List<Long> publicIds = ingredients.entrySet().stream()
                .filter(e -> e.getValue().get("family_id") == null && number(e.getValue().get("deleted")) == 0)
                .map(Map.Entry::getKey).sorted().toList();
        if (!publicIds.isEmpty()) {
            String slots = String.join(",", Collections.nCopies(publicIds.size(), "?"));
            var aliasRows = jdbc.queryForList("select ingredient_id,alias from ingredient_alias where ingredient_id in ("
                    + slots + ") order by ingredient_id,alias" + suffix, publicIds.toArray());
            for (var row : aliasRows) {
                if (row.get("alias") != null)
                    aliases.computeIfAbsent(number(row.get("ingredient_id")), k -> new ArrayList<>())
                            .add(row.get("alias").toString());
            }
        }
        IngredientExclusions blocked = IngredientExclusions.of(forbidden);
        List<Source> out = new ArrayList<>();
        for (Head h : heads) {
            List<String> labels = new ArrayList<>();
            List<Food> foods = new ArrayList<>();
            List<Object> evidence = new ArrayList<>();
            evidence.add(h);
            for (var rel : rels) if (number(rel.get("dish_id")) == h.id()) {
                evidence.add(rel);
                var d = dicts.get(number(rel.get("dict_id")));
                String relType = Objects.toString(rel.get("rel_type"), "");
                if (d != null && Set.of("cuisine", "tag", "category").contains(relType)
                        && relType.equals(d.get("dict_group")) && d.get("name") != null) {
                    labels.add(d.get("name").toString());
                    evidence.add(d);
                }
            }
            boolean stepConflict = false;
            for (var step : steps) if (number(step.get("dish_id")) == h.id()) {
                evidence.add(step);
                if (!stepConflict && !blocked.isEmpty()) {
                    stepConflict = blocked.matches(Objects.toString(step.get("text"), ""));
                }
            }
            for (var line : lines) if (number(line.get("dish_id")) == h.id()) {
                evidence.add(line);
                long id = number(line.get("ingredient_id"));
                var ing = ingredients.get(id);
                // 食材已删除或不属于公共范围和菜谱所属家庭时，保留缺证标记以拒绝整菜。
                boolean allowed = ing != null && number(ing.get("deleted")) == 0
                        && (ing.get("family_id") == null || (h.family() != null
                        && number(ing.get("family_id")) == number(h.family())));
                var unit = dicts.get(number(line.get("unit_id")));
                if (allowed) evidence.add(ing);
                if (unit != null) evidence.add(unit);
                String unitName = unit != null && "unit".equals(unit.get("dict_group"))
                        ? Objects.toString(unit.get("name"), null) : null;
                foods.add(new Food(allowed ? id : 0, allowed ? Objects.toString(ing.get("name"), null) : null,
                        line.get("amount") instanceof BigDecimal b ? b :
                                line.get("amount") == null ? null : new BigDecimal(line.get("amount").toString()),
                        unitName, aliases.getOrDefault(id, List.of())));
                if (allowed) evidence.add(aliases.getOrDefault(id, List.of()));
            }
            Integer minutes = null;
            if (h.prep() != null && h.cook() != null && h.prep() >= 0 && h.cook() >= 0) {
                long total = (long) h.prep() + h.cook();
                if (total <= Integer.MAX_VALUE) minutes = (int) total;
            }
            out.add(new Source(h.id(), h.name(), minutes, labels, foods, digest(evidence), stepConflict));
        }
        return List.copyOf(out);
    }

    private Map<Long,Map<String,Object>> ingredientRows(SortedSet<Long> ids, Long family, String suffix) {
        if (ids.isEmpty()) return Map.of();
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>(ids);
        args.add(family);
        var rows = jdbc.queryForList("select id,name,family_id,deleted from ingredient where id in ("
                + in + ") and deleted=0 and (family_id is null or family_id=?) order by id" + suffix,
                args.toArray());
        Map<Long,Map<String,Object>> result = new HashMap<>();
        for (var row : rows) result.put(number(row.get("id")), row);
        return result;
    }

    /** 与菜谱目录相同的可见性条件，按编号分页，调用方按限制筛选。 */
    public List<Long> page(long after, int limit, boolean lock) {
        if (limit < 1 || limit > 20) throw new IllegalArgumentException("分页大小不合法");
        if (lock && !TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("锁定菜谱需要事务");
        TenantContext ctx = TenantContextHolder.get();
        if (ctx == null || ctx.familyId() == null || ctx.accountId() == null || TenantContextHolder.isSystem())
            throw new IllegalStateException("当前家庭不可用");
        String suffix = lock ? " for update" : "";
        var membership = jdbc.queryForList("select family_id from family_membership where family_id=? and account_id=?"
                + suffix, Long.class, ctx.familyId(), ctx.accountId());
        if (membership.size() != 1) throw new IllegalStateException("当前家庭不可用");
        return jdbc.queryForList("select id from dish where id>? and deleted=0 and offline_at is null "
                        + "and (family_id is null or family_id=?) order by id limit " + limit + suffix,
                Long.class, after, ctx.familyId());
    }

    private Map<Long,Map<String,Object>> rowsById(String table, String fields, SortedSet<Long> ids, String suffix) {
        if (ids.isEmpty()) return Map.of();
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        var rows = jdbc.queryForList("select " + fields + " from " + table + " where id in ("
                + in + ") order by id" + suffix, ids.toArray());
        Map<Long,Map<String,Object>> result = new HashMap<>();
        for (var row : rows) result.put(number(row.get("id")), row);
        return result;
    }
    private static long number(Object value) { return value instanceof Number n ? n.longValue() : 0; }
    private static String digest(List<Object> evidence) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Object item : evidence) {
                byte[] bytes = String.valueOf(item).getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
