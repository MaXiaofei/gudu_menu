package com.gudu.xsd.modules.member;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

/** 只暴露规划所需的本家成员限制。健康档案由原服务的解密映射读取。 */
public final class DayMemberSource {
    public record Profile(long id, Set<String> allergies, Set<String> audiences, Integer sodiumMaxMg) {
        public Profile { allergies = Set.copyOf(allergies); audiences = Set.copyOf(audiences); }
    }
    private final MemberService members;
    private final JdbcTemplate jdbc;
    public DayMemberSource(MemberService members, JdbcTemplate jdbc) { this.members = members; this.jdbc = jdbc; }

    public List<Profile> read(Collection<Long> requested, boolean lock) {
        TenantContext ctx = TenantContextHolder.get();
        if (ctx == null || ctx.familyId() == null || ctx.accountId() == null || TenantContextHolder.isSystem())
            throw new IllegalStateException("当前家庭不可用");
        if (lock && !TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("锁定成员需要事务");
        var membership = jdbc.queryForList("select family_id from family_membership where family_id=? and account_id=?"
                + (lock ? " for update" : ""), Long.class, ctx.familyId(), ctx.accountId());
        if (membership.size() != 1) throw new IllegalStateException("当前家庭不可用");
        // 锁定家庭范围，包含默认就餐成员集合发生变化的情形。
        QueryWrapper<Member> query = new QueryWrapper<Member>().eq("family_id", ctx.familyId())
                .orderByAsc("id");
        if (lock) query.last("FOR UPDATE");
        List<Member> rows = members.list(query);
        Set<Long> wanted = requested == null ? Set.of() : new HashSet<>(requested);
        if (!wanted.isEmpty() && !rows.stream().map(Member::getId).toList().containsAll(wanted))
            throw new IllegalArgumentException("就餐成员不可用");
        List<Profile> result = new ArrayList<>();
        for (Member m : rows) {
            if (!wanted.isEmpty() && !wanted.contains(m.getId())) continue;
            Map<String,Object> hp = m.getHealthProfile() == null ? Map.of() : m.getHealthProfile();
            Integer sodium = null;
            if (hp.get("constraints") instanceof Map<?,?> c && c.get("sodiumMaxMg") instanceof Number n)
                sodium = n.intValue();
            result.add(new Profile(m.getId(), strings(hp.get("allergies")), strings(hp.get("audiences")), sodium));
        }
        return List.copyOf(result);
    }
    private static Set<String> strings(Object value) {
        Set<String> result = new TreeSet<>();
        if (value instanceof Collection<?> c)
            for (Object v : c) if (v != null && !v.toString().isBlank()) result.add(v.toString().trim());
        return result;
    }
}
