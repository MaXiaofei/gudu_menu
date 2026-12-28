package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeBudget.*;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.dish.DishVectorService.RebuildResult;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.*;
import java.util.function.BooleanSupplier;

/** 同一个数据库租约串行执行增量、巡检和分批重建。发送前续租，租期长于一次 HTTP 超时。 */
@Component
public class RecipeWorker {
    private static final int PAGE = 10;
    private final RecipeDatabase db;
    private final RecipeState state;
    private final RecipeCatalog catalog;
    private final RecipeIndex index;
    private final RecipeBudget budget;
    private final CloudVectors cloud;
    private final RecipeOptions options;
    private final Clock clock;
    private RecipeAccess access;

    @org.springframework.beans.factory.annotation.Autowired
    void setAccess(RecipeAccess access) {
        this.access = access;
    }

    RecipeWorker(
            RecipeDatabase db,
            RecipeState state,
            RecipeCatalog catalog,
            RecipeIndex index,
            RecipeBudget budget,
            CloudVectors cloud,
            RecipeOptions options,
            Clock clock) {
        this.db = db;
        this.state = state;
        this.catalog = catalog;
        this.index = index;
        this.budget = budget;
        this.cloud = cloud;
        this.options = options;
        this.clock = clock;
    }

    /** 不启动异步线程，不捕获数据库异常，与菜谱事务一起提交或回滚。 */
    public void changed(long id) {
        state.invalidate(id);
    }

    public record AuditPage(
            int missing,
            int stale,
            int duplicate,
            int orphan,
            int unknown,
            int queued,
            long next) {}

    /** 修复仅登记已放行且归属可核实的记录。 */
    public AuditPage reconcile(long after, boolean repair) {
        if (after < 0) throw new IllegalArgumentException("游标无效");
        return TenantContextHolder.callAsSystem(
                () -> {
                    var ids =
                            new TreeSet<>(
                                    db.sql.queryForList(
                                            "select dish_id from recipe_sync where dish_id>? order"
                                                    + " by dish_id limit 10",
                                            Long.class,
                                            after));
                    ids.addAll(
                            db.sql.queryForList(
                                    "select id from dish where id>? and deleted=0 and offline_at is"
                                            + " null order by id limit 10",
                                    Long.class,
                                    after));
                    ids.addAll(index.auditPage(after, PAGE));
                    int missing = 0, stale = 0, duplicate = 0, orphan = 0, unknown = 0, queued = 0;
                    long next = 0;
                    for (long id : ids.stream().limit(PAGE).toList()) {
                        next = id;
                        var r = catalog.maintenance(id);
                        var rev = state.get(id);
                        RecipeIndex.Snapshot snap;
                        try {
                            snap = index.snapshot(id);
                        } catch (CloudVectors.Failure e) {
                            unknown++;
                            continue;
                        }
                        var mark = snap.mark();
                        if (r == null) {
                            if (mark == null || mark.count() == 0) continue;
                            orphan++;
                        } else if (mark == null) missing++;
                        else if (rev != null
                                && rev.current(r)
                                && index.matches(snap, r, mark.version(), rev.active())) continue;
                        else if (!Recipe.spaceV2().equals(mark.space())) {
                            unknown++;
                            continue;
                        } else stale++;
                        long version =
                                r == null || r.family() == null
                                        ? 0
                                        : access == null ? -1 : access.activeVersion(r.family());
                        Long family = r == null ? mark.family() : r.family();
                        if (repair
                                && access != null
                                && version >= 0
                                && access.released(family, version)
                                && !state.frozen(id)
                                && (mark != null
                                        && rev != null
                                        && mark.revision() == rev.active()
                                        && Objects.equals(mark.family(), family)
                                        && mark.version() == version)) {
                            state.invalidate(id);
                            queued++;
                        }
                    }
                    return new AuditPage(
                            missing,
                            stale,
                            duplicate,
                            orphan,
                            unknown,
                            queued,
                            ids.size() < PAGE ? 0 : next);
                });
    }

    String acquire() {
        String owner = UUID.randomUUID().toString();
        long now = clock.millis();
        return db.sql.update(
                                "update recipe_worker set owner=?,lease_until=? where id=1 and"
                                        + " lease_until<=?",
                                owner,
                                now + 60_000,
                                now)
                        == 1
                ? owner
                : null;
    }

    boolean renew(String owner) {
        long now = clock.millis();
        return db.sql.update(
                        "update recipe_worker set lease_until=? where id=1 and owner=? and"
                                + " lease_until>?",
                        now + 60_000,
                        owner,
                        now)
                == 1;
    }

    void release(String owner) {
        db.sql.update(
                "update recipe_worker set owner=null,lease_until=0 where id=1 and owner=?", owner);
    }

    @Scheduled(
            fixedDelayString = "${gudu.recipe.delay-ms:5000}",
            initialDelayString = "${gudu.recipe.initial-delay-ms:30000}")
    public void tick() {
        if (!options.ready() || options.isolated) return;
        String owner = acquire();
        if (owner == null) return;
        try {
            TenantContextHolder.runAsSystem(
                    () -> {
                        auditNext(owner);
                        var request = state.pending(clock.millis());
                        if (request != null) execute(request, owner);
                    });
        } finally {
            release(owner);
        }
    }

    private static String digest(Recipe r) {
        return r == null ? Recipe.hash("REMOVED") : r.digest();
    }

    private void execute(RecipeState.Revision job, String owner) {
        long id = job.id(), rev = job.target();
        try {
            long epoch = budget.shutdownEpoch();
            Recipe recipe = catalog.maintenance(id);
            var snap = index.snapshot(id);
            var mark = snap.mark();
            Long family = recipe == null ? mark == null ? null : mark.family() : recipe.family();
            long version = family == null ? 0 : access == null ? -1 : access.activeVersion(family);
            if (!options.ready() || !budget.productOn()) throw new CloudVectors.Failure("PAUSED");
            if (access == null || version < 0 || !access.released(family, version))
                throw new CloudVectors.Failure("CONSENT");
            Permit permit =
                    new Permit(
                            family == null ? Purpose.PUBLIC : Purpose.FAMILY,
                            family == null ? 0 : family);
            String digest = digest(recipe);
            BooleanSupplier valid =
                    () ->
                            budget.sameEpoch(epoch)
                                    && renew(owner)
                                    && state.get(id) != null
                                    && state.get(id).target() == rev
                                    && digest(catalog.maintenance(id)).equals(digest)
                                    && access.released(family, version)
                                    && (family == null || access.activeVersion(family) == version)
                                    && budget.allowed(permit);
            if (state.frozen(id)) throw new CloudVectors.Failure("UNKNOWN");
            if (mark == null && job.active() > 0) throw new CloudVectors.Failure("UNVERIFIED");
            if (recipe != null
                    && index.matches(snap, recipe, version, rev)
                    && valid.getAsBoolean()) {
                state.complete(id, rev, digest, false);
                return;
            }
            if (mark != null && index.tombstone(id, snap)) {
                if (rev <= mark.revision()) throw new CloudVectors.Failure("STALE");
            } else if (mark != null
                    && (!Objects.equals(mark.family(), family)
                            || mark.version() != version
                            || !Recipe.spaceV2().equals(mark.space())
                            || mark.revision() != job.active())) {
                // 已确认旧范围失效时只清理旧水位，随后登记更高修订。
                if (mark.revision() == job.active()
                        && rev > mark.revision()
                        && Recipe.spaceV2().equals(mark.space())) {
                    index.deleteScoped(id, rev, snap, valid);
                    if (valid.getAsBoolean()) state.invalidate(id);
                    return;
                }
                throw new CloudVectors.Failure("UNVERIFIED");
            }
            if (recipe == null) {
                if (mark != null) index.delete(id, rev, snap, valid);
            } else if (!index.matches(snap, recipe, version, rev)) {
                if (db.sql.queryForObject(
                                "select count(*) from recipe_charge where sync_id=? and"
                                        + " target_rev=? and batch_id is null and cancelled=false",
                                Integer.class,
                                id,
                                rev)
                        > 0) throw new CloudVectors.Failure("BILLING_REVIEW");
                var chunks = recipe.chunksV2(version);
                if (!index.fits(id, chunks.size(), options.maxChunks))
                    throw new CloudVectors.Failure("CAPACITY");
                var available = index.reusable(id, family, version);
                var rows = new ArrayList<RecipeIndex.Entry>();
                var usage = new CloudVectors.Usage(Long.MAX_VALUE, id, null, rev, version);
                for (var c : chunks) {
                    var vector =
                            available.computeIfAbsent(
                                    Recipe.inputHashV2(c.text(), family, version),
                                    k -> cloud.embed(c.text(), permit, valid, usage));
                    rows.add(new RecipeIndex.Entry(c, vector));
                }
                index.replace(
                        id, rev, recipe.digestV2(version), recipe, version, rows, snap, valid);
            }
            if (valid.getAsBoolean()) state.complete(id, rev, digest, recipe == null);
            else state.fail(job, "STALE", clock.millis());
        } catch (CloudVectors.Failure e) {
            state.fail(job, e.getMessage(), clock.millis());
        } catch (RuntimeException e) {
            state.fail(job, "STORAGE", clock.millis());
        }
    }

    // 只巡检已登记的菜，不会自行把整个历史库送往云端。
    private void auditNext(String owner) {
        long cursor =
                db.sql.queryForObject("select audit_id from recipe_worker where id=1", Long.class);
        var page =
                db.sql.queryForList(
                        "select dish_id from recipe_sync where dish_id>? and state in"
                                + " ('READY','REMOVED') order by dish_id limit 10",
                        Long.class,
                        cursor);
        var sources = catalog.maintenancePage(page);
        var revisions = state.read(page);
        for (long id : page) {
            var r = revisions.get(id);
            if (r != null && !digest(sources.get(id)).equals(r.digest()))
                db.sql.update(
                        "update recipe_sync set"
                            + " revision=revision+1,state='PENDING',resume_at=0,attempts=0,batch_id=null,error_code=null"
                            + " where dish_id=? and revision=active_rev and revision=?",
                        id,
                        r.target());
        }
        db.sql.update(
                "update recipe_worker set audit_id=? where id=1 and owner=?",
                page.size() < PAGE ? 0 : page.get(page.size() - 1),
                owner);
    }

    private record Batch(String id, long cursor, long upper, int total, int running) {}

    private Batch batch() {
        return db.sql.queryForObject(
                "select batch_id,cursor_id,upper_id,total,running from recipe_worker where id=1",
                (r, n) ->
                        new Batch(
                                r.getString(1),
                                r.getLong(2),
                                r.getLong(3),
                                r.getInt(4),
                                r.getInt(5)));
    }

    /** 旧入口仅展示已确认迁移的进度。 */
    public RebuildResult rebuild() {
        var rows =
                db.sql.query(
                        "select total,status,id from recipe_migration where status in"
                                + " ('RUNNING','BLOCKED','COMPLETE','RELEASED') order by expires_at"
                                + " desc limit 1",
                        (r, n) -> new Object[] {r.getInt(1), r.getString(2), r.getString(3)});
        if (rows.isEmpty()) return new RebuildResult(0, 0, "请先预检并确认迁移");
        var row = rows.get(0);
        int done =
                db.sql.queryForObject(
                        "select count(*) from recipe_migration_item where batch_id=? and"
                                + " status='VERIFIED'",
                        Integer.class,
                        row[2]);
        return new RebuildResult((Integer) row[0], done, "迁移状态 " + row[1]);
    }
}
