package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeBudget.*;

import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;
import com.gudu.xsd.modules.member.AdminChecker;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.*;
import java.util.function.BooleanSupplier;

@Component
public class RecipeMigration {
    private final RecipeDatabase db;
    private final RecipeState state;
    private final RecipeCatalog catalog;
    private final RecipeIndex index;
    private final RecipeBudget budget;
    private final RecipeOptions options;
    private final RecipeAccess access;
    private final FamilyRecipeConsentApi consent;
    private final AdminChecker admins;
    private final Clock clock;
    private final RecipeWorker worker;
    private final CloudVectors cloud;

    RecipeMigration(
            RecipeDatabase db,
            RecipeState state,
            RecipeCatalog catalog,
            RecipeIndex index,
            RecipeBudget budget,
            RecipeOptions options,
            RecipeAccess access,
            FamilyRecipeConsentApi consent,
            AdminChecker admins,
            Clock clock,
            RecipeWorker worker,
            CloudVectors cloud) {
        this.db = db;
        this.state = state;
        this.catalog = catalog;
        this.index = index;
        this.budget = budget;
        this.options = options;
        this.access = access;
        this.consent = consent;
        this.admins = admins;
        this.clock = clock;
        this.worker = worker;
        this.cloud = cloud;
    }

    static boolean finished(
            int total, int verified, int invalid, int pending, int blocked, int failed) {
        return total > 0
                && verified + invalid == total
                && pending == 0
                && blocked == 0
                && failed == 0;
    }

    private record Batch(
            String id,
            Long family,
            long version,
            long operator,
            String fingerprint,
            String token,
            long expires,
            long upper,
            int total,
            String status,
            long cursor,
            int round) {}

    private Batch batch(String id) {
        return db.sql.queryForObject(
                "select"
                    + " id,family_id,consent_version,operator_id,fingerprint,token_hash,expires_at,upper_id,total,status,cursor_id,round_no"
                    + " from recipe_migration where id=?",
                (r, n) ->
                        new Batch(
                                r.getString(1),
                                r.getObject(2, Long.class),
                                r.getLong(3),
                                r.getLong(4),
                                r.getString(5),
                                r.getString(6),
                                r.getLong(7),
                                r.getLong(8),
                                r.getInt(9),
                                r.getString(10),
                                r.getLong(11),
                                r.getInt(12)),
                id);
    }

    private void admin(long operator) {
        if (operator <= 0 || !admins.isAdmin(operator)) throw BizException.forbidden("仅平台管理员可操作");
    }

    private boolean permitted(Long family, long version) {
        return (family == null
                        ? version == 0
                        : version > 0 && consent.activeVersion(family) == version)
                && budget.allowed(
                        new Permit(
                                family == null ? Purpose.PUBLIC : Purpose.FAMILY,
                                family == null ? 0 : family));
    }

    private boolean capacity(String batch) {
        if (options.capacityExpires <= clock.millis()
                || options.capacityIdentity == null
                || options.businessIdentity == null
                || options.capacityFree <= 0
                || options.businessFree <= 0
                || !options.capacityIdentity.equals(index.databaseIdentity())
                || !options.businessIdentity.equals(db.identity())) return false;
        long requests =
                db.sql.queryForObject(
                        "select coalesce(sum(requests),0) from recipe_migration_item where"
                                + " batch_id=?",
                        Long.class,
                        batch);
        long peak =
                db.sql.queryForObject(
                        "select coalesce(max(requests),0) from recipe_migration_item where"
                                + " batch_id=?",
                        Long.class,
                        batch);
        long targetChunks =
                db.sql.queryForObject(
                        "select coalesce(sum(case when requests>0 then requests-1 else 0 end),0)"
                                + " from recipe_migration_item where batch_id=?",
                        Long.class,
                        batch);
        long total =
                db.sql.queryForObject(
                        "select total from recipe_migration where id=?", Long.class, batch);
        try {
            long vectors = Math.multiplyExact(Math.addExact(requests, peak), 65536L);
            long business = Math.multiplyExact(Math.addExact(total, 1), 4096L);
            return vectors <= options.capacityFree
                    && business <= options.businessFree
                    && targetChunks <= options.maxChunks;
        } catch (ArithmeticException e) {
            return false;
        }
    }

    private static String scopeKey(Long family, long version) {
        return (family == null ? "public" : "family/" + family) + "/" + version;
    }

    private static String snapshotHash(RecipeIndex.Snapshot s) {
        return Recipe.hash(String.valueOf(s.mark()) + "\n" + new TreeMap<>(s.inputs()));
    }

    private static String chunksHash(Recipe r, long v) {
        return Recipe.hash(
                r.chunksV2(v).stream()
                        .map(c -> c.key() + ":" + Recipe.inputHashV2(c.text(), r.family(), v))
                        .sorted()
                        .reduce("", (a, b) -> a + "\n" + b));
    }

    // Legacy vectors may only be replaced when the original source, revision and complete input
    // list agree.
    boolean known(Recipe r, long v, RecipeIndex.Snapshot s, RecipeState.Revision rev) {
        var m = s.mark();
        if (m == null) return s.inputs().isEmpty() && (rev == null || rev.active() == 0);
        if (Recipe.spaceV2().equals(m.space())
                && m.count() == 0
                && s.inputs().isEmpty()
                && Recipe.hash("removed/" + r.id() + "/" + m.revision()).equals(m.digest()))
            return true;
        if (index.matches(s, r, v, m.revision()))
            return rev != null && rev.active() == m.revision();
        // 原件修改后，只有历史已核实清单与当前业务激活修订、水位完全相符才可追平。
        if (r != null
                && Recipe.spaceV2().equals(m.space())
                && Objects.equals(r.family(), m.family())
                && m.version() == v
                && rev != null
                && rev.active() == m.revision()
                && rev.target() >= rev.active()
                && rev.digest() != null
                && Recipe.hash(
                                Recipe.spaceV2()
                                        + "/"
                                        + scopeKey(r.family(), v)
                                        + "/"
                                        + rev.digest())
                        .equals(m.digest())
                && m.count() == s.inputs().size()) {
            String manifest =
                    Recipe.hash(
                            s.inputs().entrySet().stream()
                                    .map(e -> e.getKey() + ":" + e.getValue())
                                    .sorted()
                                    .reduce("", (a, b) -> a + "\n" + b));
            int proof =
                    db.sql.queryForObject(
                            "select count(*) from recipe_migration_item i join recipe_migration b"
                                + " on b.id=i.batch_id where i.dish_id=? and i.target_rev=? and"
                                + " i.source_hash=? and i.chunks_hash=? and i.status='VERIFIED' and"
                                + " b.space_id=? and b.consent_version=? and "
                                    + (r.family() == null
                                            ? "b.family_id is null"
                                            : "b.family_id=?"),
                            Integer.class,
                            r.family() == null
                                    ? new Object[] {
                                        r.id(),
                                        m.revision(),
                                        m.digest(),
                                        manifest,
                                        Recipe.spaceV2(),
                                        v
                                    }
                                    : new Object[] {
                                        r.id(),
                                        m.revision(),
                                        m.digest(),
                                        manifest,
                                        Recipe.spaceV2(),
                                        v,
                                        r.family()
                                    });
            if (proof > 0) return true;
        }
        if (r == null
                || !Objects.equals(r.family(), m.family())
                || !Recipe.SPACE.equals(m.space())
                || rev == null
                || rev.active() != m.revision()
                || !r.digest().equals(m.digest())) return false;
        var expected = new HashMap<String, String>();
        for (var c : r.chunks()) expected.put(c.key(), c.inputHash());
        return expected.equals(s.inputs());
    }

    private boolean already(
            Recipe r, long version, RecipeIndex.Snapshot snap, RecipeState.Revision rev) {
        return rev != null && rev.current(r) && index.matches(snap, r, version, rev.active());
    }

    private long target(
            Recipe r, long version, RecipeIndex.Snapshot snap, RecipeState.Revision rev) {
        return already(r, version, snap, rev)
                ? rev.active()
                : Math.addExact(
                        Math.max(
                                rev == null ? 0 : rev.target(),
                                snap.mark() == null ? 0 : snap.mark().revision()),
                        1);
    }

    private List<Long> page(Long family, long after, long upper) {
        return db.sql.queryForList(
                "select id from dish where deleted=0 and offline_at is null and id>? and id<=? and "
                        + (family == null ? "family_id is null" : "family_id=?")
                        + " order by id limit 10",
                Long.class,
                family == null ? new Object[] {after, upper} : new Object[] {after, upper, family});
    }

    /**
     * Public scope is always available when permitted. Private selectors are opaque and short
     * lived.
     */
    public List<String> scopes(long operator) {
        admin(operator);
        return db.fresh(
                () -> {
                    var result = new ArrayList<String>();
                    if (permitted(null, 0)) result.add(selector(operator, null, 0));
                    for (var family :
                            db.sql.queryForList(
                                    "select distinct subject_id from recipe_cloud_grant where"
                                            + " purpose='FAMILY' and expires_at>?",
                                    Long.class,
                                    clock.millis())) {
                        long version = consent.activeVersion(family);
                        if (version > 0 && permitted(family, version))
                            result.add(selector(operator, family, version));
                    }
                    return result;
                });
    }

    private String selector(long operator, Long family, long version) {
        String id = UUID.randomUUID().toString();
        db.sql.update(
                "insert into"
                    + " recipe_migration(id,family_id,consent_version,operator_id,fingerprint,space_id,expires_at,upper_id,rate_nano,status)"
                    + " values(?,?,?,?,?,?,?,?,?,'SCOPE')",
                id,
                family,
                version,
                operator,
                Recipe.hash(scopeKey(family, version)),
                Recipe.spaceV2(),
                clock.millis() + 300_000,
                0,
                options.rate);
        return id;
    }

    /** One bounded page per call. The returned id is reused to continue the same plan. */
    public Map<String, Object> plan(long operator, String id) {
        admin(operator);
        return TenantContextHolder.callAsSystem(
                () ->
                        db.fresh(
                                () -> {
                                    var b = batch(id);
                                    if (b.operator() != operator
                                            || b.expires() <= clock.millis()
                                            || !permitted(b.family(), b.version()))
                                        throw new IllegalArgumentException("计划不可用");
                                    if ("SCOPE".equals(b.status())) {
                                        long upper =
                                                db.sql.queryForObject(
                                                        "select coalesce(max(id),0) from dish",
                                                        Long.class);
                                        db.sql.update(
                                                "update recipe_migration set"
                                                    + " status='DRAFT',upper_id=? where id=? and"
                                                    + " status='SCOPE'",
                                                upper,
                                                id);
                                        b = batch(id);
                                    }
                                    if (!"DRAFT".equals(b.status()))
                                        throw new IllegalArgumentException("计划状态无效");
                                    var ids = page(b.family(), b.cursor(), b.upper());
                                    String fingerprint = b.fingerprint();
                                    int count = b.total();
                                    for (long dish : ids) {
                                        Recipe r = catalog.maintenance(dish);
                                        if (r == null || !Objects.equals(r.family(), b.family()))
                                            throw new IllegalArgumentException("范围变化");
                                        var rev = state.get(dish);
                                        var snap = index.snapshot(dish);
                                        if (!known(r, b.version(), snap, rev) || state.frozen(dish))
                                            throw new CloudVectors.Failure("UNVERIFIED");
                                        long target = target(r, b.version(), snap, rev);
                                        String source = r.digestV2(b.version()),
                                                old = snapshotHash(snap),
                                                chunks = chunksHash(r, b.version());
                                        long version = b.version();
                                        int requests =
                                                (int)
                                                        r.chunksV2(version).stream()
                                                                .map(
                                                                        c ->
                                                                                Recipe.inputHashV2(
                                                                                        c.text(),
                                                                                        r.family(),
                                                                                        version))
                                                                .distinct()
                                                                .count();
                                        requests =
                                                already(r, version, snap, rev)
                                                        ? 0
                                                        : Math.addExact(requests, 1);
                                        fingerprint =
                                                Recipe.hash(
                                                        fingerprint
                                                                + "/"
                                                                + dish
                                                                + "/"
                                                                + target
                                                                + "/"
                                                                + source
                                                                + "/"
                                                                + old
                                                                + "/"
                                                                + chunks
                                                                + "/"
                                                                + requests);
                                        db.sql.update(
                                                "insert into"
                                                    + " recipe_migration_item(batch_id,dish_id,target_rev,source_hash,old_hash,chunks_hash,requests,status)"
                                                    + " values(?,?,?,?,?,?,?,'PENDING')",
                                                id,
                                                dish,
                                                target,
                                                source,
                                                old,
                                                chunks,
                                                requests);
                                        count++;
                                    }
                                    long cursor =
                                            ids.isEmpty() ? b.upper() : ids.get(ids.size() - 1);
                                    boolean complete = ids.size() < 10 || cursor >= b.upper();
                                    db.sql.update(
                                            "update recipe_migration set total=? where id=?",
                                            count,
                                            id);
                                    long planned =
                                            db.sql.queryForObject(
                                                    "select coalesce(sum(requests),0) from"
                                                        + " recipe_migration_item where batch_id=?",
                                                    Long.class,
                                                    id);
                                    long cost =
                                            Math.multiplyExact(
                                                    Math.multiplyExact(planned, MAX_INPUT),
                                                    options.rate);
                                    boolean spaceOk = capacity(id);
                                    boolean priceOk =
                                            options.rate
                                                    == db.sql.queryForObject(
                                                            "select rate_nano from recipe_migration"
                                                                    + " where id=?",
                                                            Long.class,
                                                            id);
                                    boolean budgetOk = cost == 0 || budget.fits(cost);
                                    String token =
                                            complete && count > 0 && spaceOk && priceOk && budgetOk
                                                    ? UUID.randomUUID().toString()
                                                    : null;
                                    db.sql.update(
                                            "update recipe_migration set"
                                                + " fingerprint=?,total=?,cursor_id=?,status=?,token_hash=?,expires_at=?"
                                                + " where id=?",
                                            fingerprint,
                                            count,
                                            cursor,
                                            complete ? "READY" : "DRAFT",
                                            token == null ? null : Recipe.hash(token),
                                            clock.millis() + 300_000,
                                            id);
                                    var out = new LinkedHashMap<String, Object>();
                                    out.put("id", id);
                                    out.put("complete", complete);
                                    out.put("total", count);
                                    long requests =
                                            db.sql.queryForObject(
                                                    "select coalesce(sum(requests),0) from"
                                                        + " recipe_migration_item where batch_id=?",
                                                    Long.class,
                                                    id);
                                    out.put("maxAttempts", requests);
                                    out.put(
                                            "maxNano",
                                            Math.multiplyExact(
                                                    Math.multiplyExact(requests, MAX_INPUT),
                                                    options.rate));
                                    out.put("scopeDigest", fingerprint);
                                    out.put("space", Recipe.spaceV2());
                                    out.put("rateNano", options.rate);
                                    out.put("usedVectorBytes", index.sizeBytes());
                                    out.put("freeVectorBytes", options.capacityFree);
                                    out.put("freeBusinessBytes", options.businessFree);
                                    long peak =
                                            db.sql.queryForObject(
                                                    "select coalesce(max(requests),0) from"
                                                        + " recipe_migration_item where batch_id=?",
                                                    Long.class,
                                                    id);
                                    out.put(
                                            "peakVectorBytes",
                                            Math.multiplyExact(
                                                    Math.addExact(requests, peak), 65536L));
                                    out.put("businessBytes", Math.multiplyExact(count + 1L, 4096L));
                                    if (token != null) out.put("token", token);
                                    else if (complete)
                                        out.put(
                                                "reason",
                                                count == 0
                                                        ? "EMPTY"
                                                        : !spaceOk
                                                                ? "CAPACITY"
                                                                : !priceOk ? "PRICE" : "BUDGET");
                                    return out;
                                }));
    }

    public Map<String, Object> confirm(
            long operator, String id, String token, int attempts, long nano) {
        admin(operator);
        if (token == null || attempts < 0 || nano < 0) throw new IllegalArgumentException("额度无效");
        String owner = worker.acquire();
        if (owner == null) throw new IllegalStateException("维护中");
        try {
            return db.fresh(
                    () -> {
                        if (!worker.renew(owner)) throw new IllegalStateException("维护租约失效");
                        var b = batch(id);
                        if (b.operator() != operator
                                || b.token() == null
                                || !b.token().equals(Recipe.hash(token)))
                            throw new IllegalArgumentException("凭证无效");
                        if (Set.of("RUNNING", "PAUSED", "BLOCKED", "COMPLETE", "RELEASED")
                                .contains(b.status())) {
                            var limits =
                                    db.sql.queryForMap(
                                            "select max_attempts,max_nano from recipe_migration"
                                                    + " where id=?",
                                            id);
                            if (((Number) limits.get("max_attempts")).longValue() != attempts
                                    || ((Number) limits.get("max_nano")).longValue() != nano)
                                throw new IllegalArgumentException("确认额度变化");
                            return Map.of("id", id, "status", b.status());
                        }
                        if (!"READY".equals(b.status())
                                || b.total() == 0
                                || b.expires() <= clock.millis()
                                || !permitted(b.family(), b.version()))
                            throw new IllegalArgumentException("计划失效");
                        long rate =
                                db.sql.queryForObject(
                                        "select rate_nano from recipe_migration where id=?",
                                        Long.class,
                                        id);
                        long needed =
                                db.sql.queryForObject(
                                        "select coalesce(sum(requests),0) from"
                                                + " recipe_migration_item where batch_id=?",
                                        Long.class,
                                        id);
                        long cost = Math.multiplyExact(Math.multiplyExact(needed, MAX_INPUT), rate);
                        if (rate != options.rate
                                || attempts != needed
                                || nano != cost
                                || !capacity(id)
                                || cost > 0 && !budget.fits(cost))
                            throw new IllegalArgumentException("计划额度不足或价格变化");
                        verifyPlan(b);
                        if (db.sql.queryForObject(
                                        "select count(*) from recipe_migration where"
                                                + " status='RUNNING'",
                                        Integer.class)
                                > 0) throw new IllegalStateException("已有活动批次");
                        db.sql.update(
                                "update recipe_migration set status='SUPERSEDED' where status in"
                                        + " ('RELEASED','COMPLETE','BLOCKED','PAUSED') and"
                                        + " consent_version=? and "
                                        + (b.family() == null
                                                ? "family_id is null"
                                                : "family_id=?"),
                                b.family() == null
                                        ? new Object[] {b.version()}
                                        : new Object[] {b.version(), b.family()});
                        db.sql.update(
                                "update recipe_migration set"
                                    + " status='RUNNING',max_attempts=?,max_nano=?,cursor_id=0,round_no=0"
                                    + " where id=?",
                                attempts,
                                nano,
                                id);
                        return Map.of("id", id, "status", "RUNNING");
                    });
        } finally {
            worker.release(owner);
        }
    }

    private void verifyPlan(Batch b) {
        TenantContextHolder.runAsSystem(
                () -> {
                    long cursor = 0;
                    int count = 0;
                    while (true) {
                        var ids = page(b.family(), cursor, Long.MAX_VALUE);
                        if (ids.isEmpty()) break;
                        for (long id : ids) {
                            if (id > b.upper()) throw new IllegalArgumentException("计划范围变化");
                            var rows =
                                    db.sql.queryForList(
                                            "select dish_id from recipe_migration_item where"
                                                    + " batch_id=? and dish_id=?",
                                            Long.class,
                                            b.id(),
                                            id);
                            if (rows.isEmpty()) throw new IllegalArgumentException("计划范围变化");
                            var i = item(b.id(), id);
                            var r = catalog.maintenance(id);
                            var rev = state.get(id);
                            var snap = index.snapshot(id);
                            long target = target(r, b.version(), snap, rev);
                            if (r == null
                                    || !Objects.equals(r.family(), b.family())
                                    || !r.digestV2(b.version()).equals(i.source())
                                    || !chunksHash(r, b.version()).equals(i.chunks())
                                    || !snapshotHash(snap).equals(i.old())
                                    || target != i.rev()
                                    || state.frozen(id)
                                    || !known(r, b.version(), snap, rev))
                                throw new IllegalArgumentException("计划内容变化");
                            count++;
                            cursor = id;
                        }
                        if (ids.size() < 10) break;
                    }
                    if (count != b.total()) throw new IllegalArgumentException("计划范围变化");
                });
    }

    private record Item(
            long dish, long rev, String source, String old, String chunks, String status) {}

    private Item item(String batch, long id) {
        return db.sql.queryForObject(
                "select dish_id,target_rev,source_hash,old_hash,chunks_hash,status from"
                        + " recipe_migration_item where batch_id=? and dish_id=?",
                (r, n) ->
                        new Item(
                                r.getLong(1),
                                r.getLong(2),
                                r.getString(3),
                                r.getString(4),
                                r.getString(5),
                                r.getString(6)),
                batch,
                id);
    }

    private void itemStatus(String batch, long dish, String status, String reason) {
        db.sql.update(
                "update recipe_migration_item set status=?,reason=? where batch_id=? and dish_id=?",
                status,
                reason,
                batch,
                dish);
    }

    private void block(String id, String reason) {
        db.sql.update(
                "update recipe_migration set status='BLOCKED',reason=? where id=? and"
                        + " status='RUNNING'",
                reason,
                id);
    }

    /** Single maintenance lease shared with ordinary synchronization. */
    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${gudu.recipe.migration-delay-ms:5000}",
            initialDelayString = "${gudu.recipe.initial-delay-ms:30000}")
    public void tick() {
        if (options.isolated) return;
        String owner = worker.acquire();
        if (owner == null) return;
        try {
            TenantContextHolder.runAsSystem(
                    () -> {
                        cleanup(owner);
                        if (!options.ready() || !budget.productOn()) {
                            db.sql.update(
                                    "update recipe_migration set status='PAUSED',reason='PAUSED'"
                                            + " where status='RUNNING'");
                            return;
                        }
                        var ids =
                                db.sql.queryForList(
                                        "select id from recipe_migration where status='RUNNING'"
                                                + " order by id limit 1",
                                        String.class);
                        if (ids.isEmpty()) return;
                        String id = ids.get(0);
                        var b = batch(id);
                        if (!permitted(b.family(), b.version())) {
                            db.sql.update(
                                    "update recipe_migration_item set"
                                        + " status='BLOCKED',reason='CONSENT' where batch_id=? and"
                                        + " status<>'INVALID'",
                                    id);
                            block(id, "CONSENT");
                            return;
                        }
                        if (!capacity(id)) {
                            block(id, "CAPACITY");
                            return;
                        }
                        var next =
                                db.sql.queryForList(
                                        "select dish_id from recipe_migration_item where batch_id=?"
                                                + " and status='PENDING' order by dish_id limit 1",
                                        Long.class,
                                        id);
                        if (!next.isEmpty()) {
                            execute(b, item(id, next.get(0)), owner);
                            return;
                        }
                        reconcile(b, owner);
                    });
        } finally {
            worker.release(owner);
        }
    }

    private void execute(Batch b, Item i, String owner) {
        long id = i.dish(), version = b.version();
        try {
            long epoch = budget.shutdownEpoch();
            Recipe r = catalog.maintenance(id);
            if (r == null || !Objects.equals(r.family(), b.family())) {
                invalidate(b, i, owner, epoch);
                return;
            }
            if (!r.digestV2(version).equals(i.source())
                    || !chunksHash(r, version).equals(i.chunks())) {
                itemStatus(b.id(), id, "BLOCKED", "SOURCE");
                block(b.id(), "SOURCE");
                return;
            }
            var snap = index.snapshot(id);
            var rev = state.get(id);
            BooleanSupplier valid =
                    () ->
                            budget.sameEpoch(epoch)
                                    && worker.renew(owner)
                                    && "RUNNING".equals(batch(b.id()).status())
                                    && permitted(b.family(), version)
                                    && sameSource(id, r, version)
                                    && state.get(id) != null
                                    && state.get(id).target() == i.rev();
            if (index.matches(snap, r, version, i.rev())
                    && rev != null
                    && rev.target() == i.rev()) {
                if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
                state.complete(id, i.rev(), r.digest(), false);
                itemStatus(b.id(), id, "VERIFIED", null);
                return;
            }
            if (!snapshotHash(snap).equals(i.old())
                    || !known(r, version, snap, rev)
                    || !(rev != null
                                    && rev.target() == i.rev()
                                    && b.id().equals(
                                                    db.sql.queryForObject(
                                                            "select batch_id from recipe_sync where"
                                                                    + " dish_id=?",
                                                            String.class,
                                                            id))
                            || Math.max(
                                                    rev == null ? 0 : rev.target(),
                                                    snap.mark() == null
                                                            ? 0
                                                            : snap.mark().revision())
                                            + 1
                                    == i.rev())
                    || state.frozen(id)) throw new CloudVectors.Failure("UNVERIFIED");
            var chunks = r.chunksV2(version);
            if (!index.fits(id, chunks.size(), options.maxChunks))
                throw new CloudVectors.Failure("CAPACITY");
            // Register the new revision before writing vectors. A crash can resume this exact
            // revision.
            int updated =
                    rev != null && rev.target() == i.rev()
                            ? 1
                            : db.fresh(
                                    () -> {
                                        if (!budget.sameEpoch(epoch)
                                                || !worker.renew(owner)
                                                || !permitted(b.family(), version)
                                                || !sameSource(id, r, version)
                                                || !"RUNNING".equals(batch(b.id()).status()))
                                            return 0;
                                        if (rev == null)
                                            return db.sql.update(
                                                    "insert into"
                                                        + " recipe_sync(dish_id,revision,batch_id)"
                                                        + " values(?,?,?)",
                                                    id,
                                                    i.rev(),
                                                    b.id());
                                        return db.sql.update(
                                                "update recipe_sync set"
                                                    + " revision=?,state='PENDING',batch_id=?,attempts=0,resume_at=0,error_code=null"
                                                    + " where dish_id=? and revision=?",
                                                i.rev(),
                                                b.id(),
                                                id,
                                                rev.target());
                                    });
            if (updated != 1) throw new CloudVectors.Failure("STALE");
            if (db.sql.queryForObject(
                            "select count(*) from recipe_charge where cancelled=false and"
                                    + " batch_id=? and sync_id=?",
                            Integer.class,
                            b.id(),
                            id)
                    > 0) throw new CloudVectors.Failure("BILLING_REVIEW");
            var available = index.reusable(id, b.family(), version);
            var usage = new CloudVectors.Usage(Long.MAX_VALUE, id, b.id(), i.rev(), version);
            var rows = new ArrayList<RecipeIndex.Entry>();
            var permit =
                    new Permit(
                            b.family() == null ? Purpose.PUBLIC : Purpose.FAMILY,
                            b.family() == null ? 0 : b.family());
            for (var c : chunks) {
                String key = Recipe.inputHashV2(c.text(), b.family(), version);
                var vector =
                        available.computeIfAbsent(
                                key, k -> cloud.embed(c.text(), permit, valid, usage));
                rows.add(new RecipeIndex.Entry(c, vector));
            }
            index.replace(id, i.rev(), i.source(), r, version, rows, snap, valid);
            if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
            var written = index.snapshot(id);
            if (!index.matches(written, r, version, i.rev()))
                throw new CloudVectors.Failure("UNVERIFIED");
            state.complete(id, i.rev(), r.digest(), false);
            itemStatus(b.id(), id, "VERIFIED", null);
        } catch (CloudVectors.Failure e) {
            itemStatus(b.id(), id, "BLOCKED", e.getMessage());
            block(b.id(), e.getMessage());
        } catch (RuntimeException e) {
            itemStatus(b.id(), id, "BLOCKED", "STORAGE");
            block(b.id(), "STORAGE");
        }
    }

    private void invalidate(Batch b, Item i, String owner) {
        invalidate(b, i, owner, budget.shutdownEpoch());
    }

    private void invalidate(Batch b, Item i, String owner, long epoch) {
        long id = i.dish();
        var snap = index.snapshot(id);
        var m = snap.mark();
        BooleanSupplier valid =
                () -> {
                    var current = catalog.maintenance(id);
                    return budget.sameEpoch(epoch)
                            && worker.renew(owner)
                            && (current == null || !Objects.equals(current.family(), b.family()));
                };
        if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
        if (m != null) {
            boolean old = snapshotHash(snap).equals(i.old());
            boolean ours =
                    Objects.equals(m.family(), b.family())
                            && m.version() == b.version()
                            && m.revision() == i.rev();
            if (old || ours) {
                index.deleteScoped(id, Math.addExact(m.revision(), 1), snap, valid);
                var after = index.snapshot(id);
                if (after.mark() == null || after.mark().count() != 0 || !after.inputs().isEmpty())
                    throw new CloudVectors.Failure("UNVERIFIED");
            } else if (Objects.equals(m.family(), b.family()) && m.version() == b.version())
                throw new CloudVectors.Failure("UNVERIFIED");
        }
        if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
        itemStatus(b.id(), id, "INVALID", "SOURCE");
    }

    private boolean sameSource(long id, Recipe r, long version) {
        var current = catalog.maintenance(id);
        return current != null
                && Objects.equals(current.family(), r.family())
                && current.digestV2(version).equals(r.digestV2(version));
    }

    private void reconcile(Batch b, String owner) {
        var ids =
                db.sql.queryForList(
                        "select dish_id from recipe_migration_item where batch_id=? and dish_id>?"
                                + " order by dish_id limit 10",
                        Long.class,
                        b.id(),
                        b.cursor());
        for (long id : ids) {
            var i = item(b.id(), id);
            if ("INVALID".equals(i.status())) {
                var current = catalog.maintenance(id);
                if (current != null && Objects.equals(current.family(), b.family())) {
                    block(b.id(), "DIFFERENCE");
                    return;
                }
                continue;
            }
            var r = catalog.maintenance(id);
            var rev = state.get(id);
            if (r == null || !Objects.equals(r.family(), b.family())) {
                invalidate(b, i, owner);
                continue;
            }
            if (!i.source().equals(r.digestV2(b.version()))
                    || rev == null
                    || !rev.current(r)
                    || !index.matches(index.snapshot(id), r, b.version(), i.rev())) {
                block(b.id(), "DIFFERENCE");
                return;
            }
        }
        long cursor = ids.isEmpty() ? b.cursor() : ids.get(ids.size() - 1);
        if (ids.size() == 10) {
            db.sql.update(
                    "update recipe_migration set cursor_id=? where id=? and status='RUNNING'",
                    cursor,
                    b.id());
            return;
        }
        // Second pass also checks additions beyond the frozen upper bound.
        if (b.round() == 0) {
            db.sql.update(
                    "update recipe_migration set cursor_id=0,round_no=1 where id=? and"
                            + " status='RUNNING'",
                    b.id());
            return;
        }
        long missing =
                db.sql.queryForObject(
                        "select count(*) from dish d where d.deleted=0 and d.offline_at is null and"
                                + " "
                                + (b.family() == null ? "d.family_id is null" : "d.family_id=?")
                                + " and not exists(select 1 from recipe_migration_item i where"
                                + " i.batch_id=? and i.dish_id=d.id)",
                        Long.class,
                        b.family() == null
                                ? new Object[] {b.id()}
                                : new Object[] {b.family(), b.id()});
        if (missing > 0) {
            block(b.id(), "NEW_ITEMS");
            return;
        }
        db.sql.update(
                "update recipe_migration set status='COMPLETE',cursor_id=0,round_no=2 where id=?"
                        + " and status='RUNNING'",
                b.id());
    }

    public Map<String, Object> status(long operator, String id) {
        admin(operator);
        var b = batch(id);
        if (b.operator() != operator) throw new IllegalArgumentException("计划不可用");
        var counts =
                db.sql.queryForList(
                        "select status,count(*) as n from recipe_migration_item where batch_id=?"
                                + " group by status",
                        id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("status", b.status());
        out.put("total", b.total());
        out.put("round", b.round());
        out.put("counts", counts);
        out.put(
                "reason",
                Objects.toString(
                        db.sql.queryForObject(
                                "select reason from recipe_migration where id=?", String.class, id),
                        ""));
        out.put(
                "maxNano",
                db.sql.queryForObject(
                        "select max_nano from recipe_migration where id=?", Long.class, id));
        out.put(
                "maxAttempts",
                db.sql.queryForObject(
                        "select max_attempts from recipe_migration where id=?", Integer.class, id));
        out.put(
                "chargedOrReserved",
                db.sql.queryForObject(
                        "select coalesce(sum(coalesce(actual,reserved)),0) from recipe_charge where"
                                + " batch_id=?",
                        Long.class,
                        id));
        out.put(
                "attempts",
                db.sql.queryForObject(
                        "select count(*) from recipe_charge where cancelled=false and batch_id=?",
                        Long.class,
                        id));
        out.put("action", "BLOCKED".equals(b.status()) ? "核对原因与费用后恢复" : "无");
        return out;
    }

    public Map<String, Object> resume(long operator, String id) {
        admin(operator);
        String owner = worker.acquire();
        if (owner == null) throw new IllegalStateException("维护中");
        try {
            return db.fresh(
                    () -> {
                        var b = batch(id);
                        if (b.operator() != operator
                                || !Set.of("BLOCKED", "PAUSED").contains(b.status())
                                || !options.ready()
                                || !permitted(b.family(), b.version()))
                            throw new IllegalArgumentException("批次不可恢复");
                        if (db.sql.queryForObject(
                                        "select count(*) from recipe_migration where"
                                                + " status='RUNNING'",
                                        Integer.class)
                                > 0) throw new IllegalStateException("已有活动批次");
                        String reason =
                                db.sql.queryForObject(
                                        "select reason from recipe_migration where id=?",
                                        String.class,
                                        id);
                        if (!Set.of("STORAGE", "CAPACITY", "BUDGET", "PAUSED", "STALE")
                                        .contains(Objects.toString(reason, ""))
                                || !capacity(id)) throw new IllegalArgumentException("需要重新预检或核账");
                        long max =
                                db.sql.queryForObject(
                                        "select max_nano from recipe_migration where id=?",
                                        Long.class,
                                        id);
                        if (max > 0 && !budget.fits(max))
                            throw new IllegalArgumentException("预算不足");
                        // Recheck the actual index before any retry. Paid or unknown attempts must
                        // never be silently repeated.
                        db.sql.update(
                                "update recipe_migration_item set status='PENDING',reason=null"
                                        + " where batch_id=? and status='BLOCKED'",
                                id);
                        db.sql.update(
                                "update recipe_migration set status='RUNNING',reason=null where"
                                        + " id=?",
                                id);
                        return Map.of("id", id, "status", "RUNNING");
                    });
        } finally {
            worker.release(owner);
        }
    }

    public Map<String, Object> release(long operator, String id) {
        admin(operator);
        String owner = worker.acquire();
        if (owner == null) throw new IllegalStateException("维护中");
        try {
            return TenantContextHolder.callAsSystem(
                    () ->
                            db.fresh(
                                    () -> {
                                        if (!worker.renew(owner))
                                            throw new IllegalStateException("维护租约失效");
                                        var b = batch(id);
                                        if (!options.approved(id)
                                                || !options.read
                                                || b.operator() != operator
                                                || !"COMPLETE".equals(b.status())
                                                || b.round() != 2
                                                || !permitted(b.family(), b.version()))
                                            throw new IllegalArgumentException("批次不可放行");
                                        int newer =
                                                db.sql.queryForObject(
                                                        "select count(*) from recipe_migration"
                                                            + " where id<>? and consent_version=?"
                                                            + " and "
                                                                + (b.family() == null
                                                                        ? "family_id is null"
                                                                        : "family_id=?")
                                                                + " and status in"
                                                                + " ('RUNNING','PAUSED','BLOCKED','COMPLETE','RELEASED')",
                                                        Integer.class,
                                                        b.family() == null
                                                                ? new Object[] {id, b.version()}
                                                                : new Object[] {
                                                                    id, b.version(), b.family()
                                                                });
                                        if (newer > 0)
                                            throw new IllegalArgumentException("存在其他有效批次");
                                        int unresolved =
                                                db.sql.queryForObject(
                                                        "select count(*) from recipe_charge where"
                                                                + " batch_id=? and actual is null",
                                                        Integer.class,
                                                        id);
                                        if (unresolved > 0)
                                            throw new IllegalArgumentException("费用未核清");
                                        long cursor = 0;
                                        int count = 0;
                                        while (true) {
                                            var ids =
                                                    db.sql.queryForList(
                                                            "select dish_id from"
                                                                + " recipe_migration_item where"
                                                                + " batch_id=? and dish_id>? order"
                                                                + " by dish_id limit 10",
                                                            Long.class,
                                                            id,
                                                            cursor);
                                            for (long dish : ids) {
                                                var i = item(id, dish);
                                                var r = catalog.maintenance(dish);
                                                if ("INVALID".equals(i.status())) {
                                                    var snapshot = index.snapshot(dish);
                                                    var mark = snapshot.mark();
                                                    if (r != null
                                                                    && Objects.equals(
                                                                            r.family(), b.family())
                                                            || mark != null
                                                                    && mark.count() > 0
                                                                    && Objects.equals(
                                                                            mark.family(),
                                                                            b.family())
                                                                    && (mark.version()
                                                                                    == b.version()
                                                                            || Recipe.SPACE.equals(
                                                                                    mark.space())))
                                                        throw new IllegalArgumentException(
                                                                "失效范围变化");
                                                } else {
                                                    var rev = state.get(dish);
                                                    if (!"VERIFIED".equals(i.status())
                                                            || r == null
                                                            || !Objects.equals(
                                                                    r.family(), b.family())
                                                            || !i.source()
                                                                    .equals(r.digestV2(b.version()))
                                                            || rev == null
                                                            || !rev.current(r)
                                                            || rev.active() != i.rev()
                                                            || !index.matches(
                                                                    index.snapshot(dish),
                                                                    r,
                                                                    b.version(),
                                                                    i.rev())
                                                            || state.frozen(dish))
                                                        throw new IllegalArgumentException(
                                                                "目标尚未核实");
                                                }
                                                cursor = dish;
                                                count++;
                                            }
                                            if (ids.size() < 10) break;
                                        }
                                        long missing =
                                                db.sql.queryForObject(
                                                        "select count(*) from dish d where"
                                                                + " d.deleted=0 and d.offline_at is"
                                                                + " null and "
                                                                + (b.family() == null
                                                                        ? "d.family_id is null"
                                                                        : "d.family_id=?")
                                                                + " and not exists(select 1 from"
                                                                + " recipe_migration_item i where"
                                                                + " i.batch_id=? and"
                                                                + " i.dish_id=d.id)",
                                                        Long.class,
                                                        b.family() == null
                                                                ? new Object[] {id}
                                                                : new Object[] {b.family(), id});
                                        if (count != b.total()
                                                || missing != 0
                                                || !worker.renew(owner))
                                            throw new IllegalArgumentException("范围变化");
                                        db.sql.update(
                                                "update recipe_migration set status='RELEASED'"
                                                        + " where id=? and status='COMPLETE'",
                                                id);
                                        return Map.of("id", id, "status", "RELEASED");
                                    }));
        } finally {
            worker.release(owner);
        }
    }

    private void cleanup(String owner) {
        for (var task : consent.pendingCleanup(10)) {
            try {
                // Delete only a snapshot proven to belong to the revoked version.
                var ids = index.scopePage(task.familyId(), task.version(), 0, 10);
                boolean complete = true;
                for (long id : ids) {
                    var s = index.snapshot(id);
                    var m = s.mark();
                    if (m != null
                            && Objects.equals(m.family(), task.familyId())
                            && m.version() == task.version()) {
                        index.deleteScoped(
                                id, Math.addExact(m.revision(), 1), s, () -> worker.renew(owner));
                    }
                }
                if (!index.scopePage(task.familyId(), task.version(), 0, 1).isEmpty())
                    complete = false;
                if (complete) consent.cleaned(task.familyId(), task.version());
            } catch (RuntimeException unavailable) {
                // 清理任务保留，下一轮重试，其他家庭继续处理。
            }
        }
    }
}
