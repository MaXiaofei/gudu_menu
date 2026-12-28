package com.gudu.xsd.modules.dish.knowledge;

import java.time.YearMonth;
import java.util.*;

/** 本地只读对账。每个隔离评测库只提供一次，同一月份使用停止写入的快照。 */
final class RecipeMonthlyAudit {
    record Amount(long spentNano, long heldNano, long unsettled) {
        Amount plus(Amount other) {
            return new Amount(Math.addExact(spentNano,other.spentNano),
                    Math.addExact(heldNano,other.heldNano), Math.addExact(unsettled,other.unsettled));
        }
    }
    record Report(long spentNano, long heldNano, long unsettled, long unknownGateway,
                  boolean blocked, Map<String,Amount> byPurpose) {
        boolean closed() { return !blocked && unknownGateway == 0 && unsettled == 0 && heldNano == 0; }
    }

    static Report read(YearMonth month, RecipeDatabase business, List<RecipeDatabase> trials) {
        var sources = new ArrayList<>(trials);
        sources.add(business);
        var seen = new HashSet<String>();
        var groups = new TreeMap<String,Amount>();
        boolean blocked = false;
        for (var source : sources) {
            if (!seen.add(source.identity())) throw new IllegalArgumentException("重复账本");
            var totals = source.sql.query("""
                    select spent,reserved,blocked from recipe_month where month_key=?
                    """, (r,n) -> new long[]{r.getLong(1),r.getLong(2),r.getLong(3)}, month.toString());
            var rows = source.sql.query("""
                    select purpose,coalesce(sum(actual),0),
                           sum(case when actual is null then reserved else 0 end),count(*)-count(actual)
                    from recipe_charge where month_key=? group by purpose
                    """, (r,n) -> Map.entry(r.getString(1), new Amount(r.getBigDecimal(2).longValueExact(),
                            r.getBigDecimal(3).longValueExact(), r.getLong(4))), month.toString());
            if (totals.isEmpty() && rows.isEmpty()) continue;
            var sum = new Amount(0,0,0);
            for (var row : rows) {
                sum = sum.plus(row.getValue());
                groups.merge(row.getKey(),row.getValue(),Amount::plus);
            }
            if (totals.size()!=1 || totals.get(0)[0]!=sum.spentNano || totals.get(0)[1]!=sum.heldNano)
                throw new IllegalStateException("月账与费用明细不一致");
            blocked |= totals.get(0)[2]!=0;
        }
        // 旧网关以分记账。只统计一次网关尝试，不叠加业务日志和任务计量。
        var gateway = business.sql.queryForObject("""
                select coalesce(sum(cost_fen),0),count(*)-count(cost_fen) from ai_call_log
                where capability is not null and create_time>=? and create_time<?
                """, (r,n) -> new long[]{r.getBigDecimal(1).movePointRight(7).longValueExact(),r.getLong(2)},
                month.atDay(1).atStartOfDay(),month.plusMonths(1).atDay(1).atStartOfDay());
        groups.merge("GATEWAY",new Amount(gateway[0],0,0),Amount::plus);
        var total = groups.values().stream().reduce(new Amount(0,0,0),Amount::plus);
        return new Report(total.spentNano,total.heldNano,total.unsettled,gateway[1],blocked,Map.copyOf(groups));
    }
}
