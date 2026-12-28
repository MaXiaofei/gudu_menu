package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.aiguard.domain.model.AiGuardConfig;
import com.gudu.xsd.modules.aiguard.domain.port.AiSpendReader;
import com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository;
import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;
import com.gudu.xsd.modules.featureswitch.application.MiniRecipeGate;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;

/** 事务只覆盖业务库账本。所有金额以纳元存储，外部调用永不持有月行锁。 */
@Component
class RecipeBudget {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final long YUAN = 1_000_000_000L;
    static final int MAX_INPUT = 1024;

    enum Purpose {
        PUBLIC,
        FAMILY,
        QUERY,
        EVAL
    }

    record Permit(Purpose purpose, long subject) {
        static Permit dish(Recipe r) {
            return r.family() == null
                    ? new Permit(Purpose.PUBLIC, 0)
                    : new Permit(Purpose.FAMILY, r.family());
        }
    }

    record Ticket(String id, String month, long rate) {}

    private final RecipeDatabase db;
    private final FamilyRecipeConsentApi consent;
    private final RecipeOptions options;
    private final Clock clock;
    private final AiGuardConfigRepository guard;
    private final AiSpendReader spent;

    RecipeBudget(
            RecipeDatabase db,
            RecipeOptions options,
            Clock clock,
            AiGuardConfigRepository guard,
            AiSpendReader spent,
            FamilyRecipeConsentApi consent) {
        this.consent = consent;
        this.db = db;
        this.options = options;
        this.clock = clock;
        this.guard = guard;
        this.spent = spent;
    }

    boolean productOn() {
        return db.fresh(() -> MiniRecipeGate.enabled(db.sql));
    }

    long shutdownEpoch() {
        return db.fresh(db::shutdownEpoch);
    }

    boolean sameEpoch(long epoch) {
        try {
            return shutdownEpoch() == epoch;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean configured(Permit permit) {
        return options.ready() && options.isolated == (permit.purpose() == Purpose.EVAL);
    }

    boolean allowed(Permit permit) {
        return configured(permit) && db.fresh(() -> allowedCurrent(permit));
    }

    boolean allowedCurrent(Permit permit) {
        return configured(permit) && MiniRecipeGate.enabled(db.sql)
                && db.sql.queryForObject(
                        """
                        select count(*) from recipe_cloud_grant
                        where purpose=? and subject_id=? and expires_at>?
                        """,
                        Integer.class,
                        permit.purpose().name(),
                        permit.subject(),
                        clock.millis()) == 1;
    }

    boolean authorized(Permit permit, CloudVectors.Usage usage) {
        if (!allowed(permit)) return false;
        if (permit.purpose() != Purpose.FAMILY) return true;
        return usage.syncId != null
                && usage.revision > 0
                && usage.consentVersion > 0
                && db.fresh(() -> consent.activeVersion(permit.subject())) == usage.consentVersion;
    }

    long limit() {
        return options.monthly.movePointRight(9).longValueExact();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    boolean dailyFits(LocalDate day, long amount) {
        var values = guard.loadAll();
        BigDecimal daily =
                new BigDecimal(
                        values.getOrDefault(
                                AiGuardConfig.KEY_BUDGET, options.daily.toPlainString()));
        if (daily.signum() <= 0) return true;
        BigDecimal legacy = spent.spentFenSince(day.atStartOfDay()).movePointRight(7);
        BigDecimal charged =
                db.sql.queryForObject(
                        "select coalesce(sum(coalesce(actual,reserved)),0) from recipe_charge where"
                                + " billed_on=?",
                        BigDecimal.class,
                        day);
        return legacy.add(charged)
                        .add(BigDecimal.valueOf(amount))
                        .compareTo(daily.movePointRight(9))
                <= 0;
    }

    boolean fits(long total) {
        if (!options.ready() || total <= 0 || total > limit()) return false;
        return db.fresh(
                () -> {
                    LocalDate day = today();
                    return db.sql.queryForObject(
                                            """
select count(*) from recipe_month where month_key=? and (blocked=1 or spent+reserved+?>?)
""",
                                            Integer.class,
                                            YearMonth.from(day).toString(),
                                            total,
                                            limit())
                                    == 0
                            && dailyFits(day, total);
                });
    }

    Ticket reserve(Permit permit) {
        return reserve(permit, (Long) null);
    }

    Ticket reserve(Permit permit, Long syncId) {
        return reserve(permit, new CloudVectors.Usage(Long.MAX_VALUE, syncId), null);
    }

    private boolean batchFits(Permit permit, CloudVectors.Usage usage, long hold) {
        if (usage.batchId == null) return true;
        if (usage.syncId == null
                || usage.revision <= 0
                || permit.purpose() != Purpose.PUBLIC && permit.purpose() != Purpose.FAMILY)
            return false;
        Long family = permit.purpose() == Purpose.FAMILY ? permit.subject() : null;
        // 月行已加锁。跨月恢复也必须锁同一批次，未确认的发送不能当作免费。
        var plans =
                db.sql.query(
                        """
select max_nano,max_attempts from recipe_migration
where id=? and status='RUNNING' and consent_version=? and space_id=? and rate_nano=?
and (family_id=? or (family_id is null and ? is null)) for update
""",
                        (r, n) -> new long[] {r.getLong(1), r.getLong(2)},
                        usage.batchId,
                        usage.consentVersion,
                        Recipe.spaceV2(),
                        options.rate,
                        family,
                        family);
        if (plans.size() != 1 || plans.get(0)[0] < hold) return false;
        if (db.sql.queryForObject(
                        """
                        select count(*) from recipe_migration_item
                        where batch_id=? and dish_id=? and target_rev=? and status='PENDING'
                        """,
                        Integer.class,
                        usage.batchId,
                        usage.syncId,
                        usage.revision)
                != 1) return false;
        long[] limits = plans.get(0);
        return db.sql.queryForObject(
                """
                select count(*),coalesce(sum(coalesce(actual,reserved)),0),count(*)-count(actual)
                from recipe_charge where cancelled=false and batch_id=?
                """,
                (r, n) ->
                        r.getLong(1) < limits[1]
                                && r.getBigDecimal(2)
                                                .compareTo(BigDecimal.valueOf(limits[0] - hold))
                                        <= 0
                                && r.getLong(3) == 0,
                usage.batchId);
    }

    Ticket reserve(Permit permit, CloudVectors.Usage usage, String text) {
        Long syncId = usage.syncId;
        if (!authorized(permit, usage)) return null;
        return db.fresh(
                () -> {
                    LocalDate day = today();
                    String month = YearMonth.from(day).toString();
                    long maximum = Math.multiplyExact(MAX_INPUT, options.rate);
                    db.sql.update(
                            "insert into recipe_month(month_key) values(?) on duplicate key update"
                                    + " month_key=month_key",
                            month);
                    if (!batchFits(permit, usage, maximum)) return null;
                    int ok =
                            db.sql.update(
                                    """
                                    update recipe_month set reserved=reserved+?
                                    where month_key=? and blocked=0 and spent+reserved+?<=?
                                    """,
                                    maximum,
                                    month,
                                    maximum,
                                    limit());
                    if (ok == 0) return null;
                    if (!dailyFits(day, maximum)) {
                        db.sql.update(
                                "update recipe_month set reserved=reserved-? where month_key=?",
                                maximum,
                                month);
                        return null;
                    }
                    var t = new Ticket(UUID.randomUUID().toString(), month, options.rate);
                    db.sql.update(
                            """
insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,created_ms,sync_id)
values(?,?,?,?,?,?,?,?,?)
""",
                            t.id(),
                            month,
                            day,
                            permit.purpose().name(),
                            permit.purpose() == Purpose.EVAL ? Recipe.SPACE : Recipe.spaceV2(),
                            t.rate(),
                            maximum,
                            clock.millis(),
                            syncId);
                    if (usage.revision > 0 && syncId != null && text != null) {
                        Long family = permit.purpose() == Purpose.FAMILY ? permit.subject() : null;
                        db.sql.update(
                                """
update recipe_charge set batch_id=?,target_rev=?,consent_version=?,input_hash=?
where attempt=?
""",
                                usage.batchId,
                                usage.revision,
                                usage.consentVersion,
                                Recipe.inputHashV2(text, family, usage.consentVersion),
                                t.id());
                    }
                    return t;
                });
    }

    /** 仅在明确未发送、未受理或用量可核实时调用。超时保留预留并待核。 */
    void settle(Ticket t, int tokens) {
        finish(t, tokens, false);
    }

    void releaseUnsent(Ticket t) {
        finish(t, 0, true);
    }

    private void finish(Ticket t, int tokens, boolean unsent) {
        if (tokens < 0) throw new IllegalArgumentException();
        db.fresh(
                () -> {
                    long cost = Math.multiplyExact(t.rate(), tokens);
                    db.sql.queryForObject(
                            "select spent from recipe_month where month_key=? for update",
                            Long.class,
                            t.month());
                    var reserved =
                            db.sql.queryForObject(
                                    "select reserved from recipe_charge where attempt=? and"
                                            + " month_key=? and rate_nano=?",
                                    Long.class,
                                    t.id(),
                                    t.month(),
                                    t.rate());
                    if (db.sql.update(
                                    "update recipe_charge set actual=?, tokens=? where attempt=?"
                                            + " and actual is null",
                                    cost,
                                    tokens,
                                    t.id())
                            == 0) return false;
                    if (unsent)
                        db.sql.update(
                                "update recipe_charge set cancelled=true where attempt=?", t.id());
                    db.sql.update(
                            """
                            update recipe_month set reserved=reserved-?, spent=spent+?,
                            blocked=case when ?>? then 1 else blocked end where month_key=?
                            """,
                            reserved,
                            cost,
                            cost,
                            reserved,
                            t.month());
                    db.sql.update(
                            "update recipe_month set warned=1 where month_key=? and warned=0 and"
                                    + " spent>=?",
                            t.month(),
                            Math.min(16 * YUAN, limit() * 4 / 5));
                    return true;
                });
    }

    /** 预占已计入月行和日明细，发送时只核对余额，不再增加一次预占。 */
    boolean canSend(Ticket ticket) {
        return canSend(ticket, 0);
    }

    boolean canSend(Ticket ticket, long expectedHold) {
        try {
            return db.fresh(() -> {
                var rows = db.sql.query("""
                        select spent,reserved,blocked from recipe_month
                        where month_key=? for update
                        """, (r, n) -> new long[] {r.getLong(1), r.getLong(2), r.getLong(3)},
                        ticket.month());
                if (rows.size() != 1) return false;
                long[] month = rows.get(0);
                LocalDate day = today();
                if (month[2] != 0 || month[0] < 0 || month[1] < 0
                        || month[0] > limit() || month[1] > limit() - month[0]
                        || !YearMonth.from(day).toString().equals(ticket.month())) return false;
                var holds = db.sql.queryForList("""
                        select reserved from recipe_charge where attempt=? and month_key=?
                        and rate_nano=? and billed_on=? and actual is null and cancelled=false
                        and reserved>0
                        """, Long.class, ticket.id(), ticket.month(), ticket.rate(), day);
                return holds.size() == 1 && holds.get(0) <= month[1]
                        && (expectedHold == 0 || holds.get(0) == expectedHold)
                        && dailyFits(day, 0) && day.equals(today());
            });
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
