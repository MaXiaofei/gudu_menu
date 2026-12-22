package com.gudu.xsd.modules.dish.knowledge;

import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 由业务库控制可读版本；没有确认的向量永远不能作为证据。 */
@Component
class RecipeState {
    private final RecipeDatabase db;

    RecipeState(RecipeDatabase db) {
        this.db = db;
    }

    record Revision(long id, long target, long active, String digest, String state) {
        boolean current(Recipe r) {
            return r != null
                    && r.id() == id
                    && target == active
                    && "READY".equals(state)
                    && r.digest().equals(digest);
        }
    }

    boolean frozen(long id) {
        return db.sql.queryForObject(
                                "select count(*) from recipe_sync where dish_id=? and"
                                        + " error_code='UNKNOWN'",
                                Integer.class,
                                id)
                        > 0
                || db.sql.queryForObject(
                                "select count(*) from recipe_charge where sync_id=? and actual is"
                                        + " null",
                                Integer.class,
                                id)
                        > 0;
    }

    void invalidate(long id) {
        db.sql.update(
                """
insert into recipe_sync(dish_id) values(?)
on duplicate key update revision=revision+1,state='PENDING',attempts=0,resume_at=0,error_code=null,batch_id=null
""",
                id);
    }

    Map<Long, Revision> read(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return db
                .named
                .query(
                        "select dish_id,revision,active_rev,digest,state from recipe_sync where"
                                + " dish_id in (:ids)",
                        Map.of("ids", ids),
                        (r, n) ->
                                new Revision(
                                        r.getLong(1),
                                        r.getLong(2),
                                        r.getLong(3),
                                        r.getString(4),
                                        r.getString(5)))
                .stream()
                .collect(Collectors.toMap(Revision::id, Function.identity()));
    }

    Revision get(long id) {
        return read(List.of(id)).get(id);
    }

    void complete(long id, long rev, String digest, boolean removed) {
        db.sql.update(
                "update recipe_sync set active_rev=?,digest=?,state=?,error_code=null,attempts=0"
                        + " where dish_id=? and revision=?",
                rev,
                digest,
                removed ? "REMOVED" : "READY",
                id,
                rev);
    }

    void fail(Revision r, String reason, long now) {
        // 未知费用、撤权和归属异常需要人工处理。临时关停及资源不足可等待恢复。
        boolean paused = Set.of("PAUSED", "CAPACITY", "BUDGET", "STALE").contains(reason);
        db.sql.update(
                """
update recipe_sync set state=?,error_code=?,attempts=attempts+1,resume_at=? where dish_id=? and revision=?
""",
                paused ? "PENDING" : "FAILED",
                reason,
                now + 60_000,
                r.id,
                r.target);
    }

    Revision pending(long now) {
        var ids =
                db.sql.queryForList(
                        """
select dish_id from recipe_sync where state='PENDING' and batch_id is null and resume_at<=?
order by resume_at,dish_id limit 1
""",
                        Long.class,
                        now);
        return ids.isEmpty() ? null : get(ids.get(0));
    }
}
