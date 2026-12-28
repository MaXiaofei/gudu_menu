package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.common.domain.DomainException;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.menu.MenuService;
import com.gudu.xsd.modules.shopping.DayShopping;
import com.gudu.xsd.modules.shopping.ShoppingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A committed edit permanently consumes the object's short-lived permission to undo.
 * All callers already hold the business rows in the same local transaction. */
final class DayUndoGuard implements MenuService.EditListener, ShoppingService.EditListener {
    private enum Kind { MENU, LIST, ITEM }
    private final JdbcTemplate sql;

    DayUndoGuard(DataSource source) {
        sql = new JdbcTemplate(source);
    }

    private long family() {
        if (!TransactionSynchronizationManager.hasResource(sql.getDataSource())
                || !TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("撤销保护须与业务修改在同一事务内");
        return TenantContextHolder.requireFamilyId();
    }

    @Override public void menuEdited(long id) { edited(Kind.MENU, id); }
    @Override public void listEdited(long id) { edited(Kind.LIST, id); }
    @Override public void itemEdited(long id) { edited(Kind.ITEM, id); }

    private void edited(Kind kind, long id) {
        sql.update("delete from recipe_day_undo_guard where family_id=? and object_kind=? and object_id=?",
                family(), kind.name(), id);
    }

    void prune(long now) {
        sql.update("delete from recipe_day_undo_guard where family_id=? and expires_ms<=? limit 64", family(), now);
    }

    void protect(long task, long until, List<Long> ids, DayShopping.Receipt shopping) {
        if (shopping == null) {
            register(task, until, Kind.MENU, ids);
        } else {
            if (shopping.created()) register(task, until, Kind.LIST, ids);
            register(task, until, Kind.ITEM, shopping.addedIds());
        }
    }

    private void register(long task, long until, Kind kind, List<Long> ids) {
        long family = family();
        sql.batchUpdate("""
                insert into recipe_day_undo_guard(family_id,object_kind,object_id,task_id,expires_ms)
                values(?,?,?,?,?)
                """, ids, 64, (ps, id) -> {
            ps.setLong(1, family);
            ps.setString(2, kind.name());
            ps.setLong(3, id);
            ps.setLong(4, task);
            ps.setLong(5, until);
        });
    }

    /** Consume after the business locks. A conflict rolls the entire compensation back. */
    void consume(long task, long now, List<Long> ids, DayShopping.Receipt shopping) {
        if (shopping == null) {
            requireAll(task, now, Kind.MENU, ids);
        } else {
            if (shopping.created()) requireAll(task, now, Kind.LIST, ids);
            requireAll(task, now, Kind.ITEM, shopping.addedIds());
        }
    }

    private void requireAll(long task, long now, Kind kind, List<Long> ids) {
        if (ids.isEmpty()) throw new DomainException("撤销依据不完整");
        var args = new ArrayList<Object>(List.of(family(), kind.name(), task, now));
        args.addAll(ids);
        int affected = sql.update("""
                delete from recipe_day_undo_guard
                where family_id=? and object_kind=? and task_id=? and expires_ms>? and object_id in (
                """ + String.join(",", Collections.nCopies(ids.size(), "?")) + ")", args.toArray());
        if (affected != ids.size()) throw new DomainException("对象已编辑或撤销已失效，请重新核对");
    }
}
