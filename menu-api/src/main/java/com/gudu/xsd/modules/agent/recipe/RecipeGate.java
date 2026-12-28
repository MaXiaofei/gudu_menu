package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.common.domain.DomainException;
import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.featureswitch.application.FeatureSwitchAppService;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import com.gudu.xsd.modules.member.MpPermissionService;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.util.*;

/** Internal mini-program route. Bind the requesting account, not a profile supplied in a plan. */
final class RecipeGate {
    private final JdbcTemplate sql;
    private final MpPermissionService permissions;
    RecipeGate(DataSource ds, MpPermissionService permissions) {
        sql = new JdbcTemplate(ds);
        this.permissions = permissions;
    }

    static TenantContext actor() {
        TenantContext t = TenantContextHolder.get();
        if (TenantContextHolder.isSystem() || t == null || t.accountId()==null ||
                t.profileId()==null || t.familyId()==null) throw denied();
        return t;
    }

    private static DomainException denied() { return new DomainException("当前操作不可用"); }

    void membership(boolean lock) {
        var t = actor();
        var roles = sql.queryForList("""
                select fm.role from family_membership fm
                join account a on a.id=fm.account_id and a.status='ACTIVE' and a.deleted_at is null
                join family f on f.id=fm.family_id and f.status='ACTIVE'
                join member m on m.account_id=fm.account_id and m.family_id=fm.family_id and m.deleted=0
                where fm.family_id=? and fm.account_id=? and m.id=?
                """ + (lock ? " for update" : ""), String.class, t.familyId(), t.accountId(), t.profileId());
        if (roles.size()!=1 || !roles.get(0).equals(t.familyRole())) throw denied();
    }

    long check(boolean meals, boolean shopping, boolean lock) {
        membership(lock);
        long id = actor().accountId();
        if (!permissions.hasPermission(id,"ai.use") || (meals && !permissions.hasPermission(id,"menu.plan"))
                || (shopping && !permissions.hasPermission(id,"shopping.generate"))) throw denied();
        String chat = FeatureKey.AGENT_CHAT.key(Platform.MP);
        String plan = meals ? FeatureKey.MEAL_PLAN.key(Platform.MP) : chat;
        String master = FeatureSwitchAppService.MINI_AI_MASTER;
        var open = sql.query("""
            select switch_key,enabled from sys_switch where switch_key in (?,?,?) order by switch_key
            """ + (lock ? " for update" : ""), (r,n) -> {
                if (r.getInt(2)!=1) throw denied();
                return r.getString(1);
            }, master,chat,plan);
        if (!open.contains(chat)) throw denied();
        // A close followed by a reopen still invalidates an outstanding task.
        List<Long> events = sql.queryForList("""
                select id from sys_switch_log where switch_key in (?,?,?) and enabled=0
                order by id desc limit 1
                """ + (lock ? " for update":""), Long.class,master,chat,plan);
        return events.isEmpty() ? 0 : events.get(0);
    }

    long writeEpoch(boolean lock) {
        var key = FeatureKey.RECIPE_WRITE.key(Platform.MP);
        String suffix = lock ? " for update" : "";
        var states = sql.queryForList("select enabled from sys_switch where switch_key=?" + suffix,
                Integer.class,key);
        if (states.isEmpty() ? !FeatureKey.RECIPE_WRITE.defaultEnabled(Platform.MP)
                : !Integer.valueOf(1).equals(states.get(0))) throw denied();
        var events = sql.queryForList("select id from sys_switch_log where switch_key=? and enabled=0 "
                + "order by id desc limit 1" + suffix, Long.class,key);
        return events.isEmpty() ? 0L : events.get(0);
    }

    void require(long epoch, boolean meals, boolean shopping, boolean lock) {
        if (epoch != check(meals,shopping,lock)) throw denied();
    }
}
