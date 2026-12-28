package com.gudu.xsd.modules.pantry.application;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;

/** 当日规划读取家庭库存档位，确认事务内锁定家庭库存范围。 */
public final class DayStockSource {
    private final JdbcTemplate jdbc;
    public DayStockSource(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static Object[] stockArgs(Long family, List<Long> ids) {
        List<Object> args = new ArrayList<>();
        args.add(family);
        args.add(family);
        args.addAll(ids);
        return args.toArray();
    }

    public Map<Long,String> read(Collection<Long> ingredientIds, boolean lock) {
        TenantContext ctx = TenantContextHolder.get();
        if (ctx == null || ctx.familyId() == null || ctx.accountId() == null || TenantContextHolder.isSystem())
            throw new IllegalStateException("当前家庭不可用");
        if (lock && !TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("锁定库存需要事务");
        var membership = jdbc.queryForList("select family_id from family_membership where family_id=? and account_id=?"
                + (lock ? " for update" : ""), Long.class, ctx.familyId(), ctx.accountId());
        if (membership.size() != 1) throw new IllegalStateException("当前家庭不可用");
        Set<Long> ids = ingredientIds == null ? Set.of() : new HashSet<>(ingredientIds);
        if (ids.isEmpty()) return Map.of();
        // 通过家庭与食材复合索引锁定指定档位及未建档的键范围。
        List<Long> ordered = ids.stream().sorted().toList();
        String slots = String.join(",", Collections.nCopies(ordered.size(), "?"));
        var rows = jdbc.queryForList("select s.ingredient_id,s.level from ingredient_stock s "
                + "join ingredient i on i.id=s.ingredient_id and i.deleted=0 "
                + "and (i.family_id is null or i.family_id=?) "
                + "where s.family_id=? and s.ingredient_id in (" + slots + ") order by s.ingredient_id"
                + (lock ? " for update" : ""), stockArgs(ctx.familyId(), ordered));
        Map<Long,String> out = new TreeMap<>();
        for (var row : rows) {
            long id = ((Number) row.get("ingredient_id")).longValue();
            if (ids.contains(id)) {
                String level = Objects.toString(row.get("level"), "");
                if (!Set.of("ENOUGH", "LOW", "NONE").contains(level))
                    throw new IllegalStateException("库存档位不可用");
                out.put(id, level);
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
