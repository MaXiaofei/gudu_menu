package com.gudu.xsd.modules.dish.knowledge;

import java.time.*;
import java.util.*;

/** 持久化隔离评测尝试。发送在事务之外，未知状态保留费用。 */
final class RecipeAnswerLedger {
    private static final long RERANK_HOLD = 512000;
    private final QwenGeneration generation;
    private final RecipeDatabase db;
    private final RecipeBudget budget;
    private final Clock clock;

    record Ticket(String id, String month, long shutdownEpoch) {
        Ticket(String id, String month) { this(id, month, -1); }
    }

    RecipeAnswerLedger(RecipeDatabase db, RecipeBudget budget, Clock clock) {
        this(db,budget,clock,QwenGeneration.FLASH_37);
    }

    RecipeAnswerLedger(RecipeDatabase db, RecipeBudget budget, Clock clock, QwenGeneration generation) {
        this.generation = Objects.requireNonNull(generation);
        this.db = db;
        this.budget = budget;
        this.clock = clock;
    }

    boolean allowed() {
        try {
            return db.fresh(this::allowedCurrent);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean allowedCurrent() {
        return budget.allowedCurrent(RecipeTrialRunner.EVAL)
                    && db.sql.queryForObject(
                            "select count(*) from recipe_cloud_grant where purpose='ANSWER_EVAL'"
                                    + " and subject_id=0 and expires_at>?",
                            Integer.class, clock.millis()) == 1;
    }

    private boolean valid(String run, String phase, String question, int round, String hash) {
        return run != null && run.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && ("DEV".equals(phase) && Set.of("D01", "D02").contains(question == null ? "" : question)
                        || ("SEMANTIC".equals(phase) || "RERANK".equals(phase)) && round == 1 && question != null
                        && question.matches("M(?:0[1-9]|1[0-9]|2[0-4])")
                        || "HOLDOUT".equals(phase) && question != null && question.matches("H0[1-8]"))
                && (round == 1 || round == 2) && hash != null && hash.matches("[0-9a-f]{64}");
    }

    private record Rates(long hold, long input, long output, int outputLimit, String space) {}
    private static Rates rates(String phase,QwenGeneration generation) {
        return "RERANK".equals(phase)
                ? new Rates(RERANK_HOLD, 500L, 0L, 0, "cn-beijing/qwen3-rerank")
                : new Rates(generation.hold(), generation.input, generation.output, 96, generation.space());
    }

    private void lockRun(String run) {
        db.sql.queryForObject("select run_id from recipe_answer_run where run_id=? for update",
                String.class, run);
    }

    Ticket reserve(String run, String phase, String question, int round, String hash) {
        if (!valid(run, phase, question, round, hash) || !allowed()) return null;
        try {
            return db.fresh(() -> {
                long epoch = db.shutdownEpoch();
                db.sql.update("insert into recipe_answer_run(run_id) values(?)"
                        + " on duplicate key update run_id=run_id", run);
                lockRun(run);
                if (!allowedCurrent()) return null;
                var previous = db.sql.query("""
                        select round_no,question_hash,state from recipe_answer_attempt
                        where run_id=? and phase=? and question_id=?
                        """, (r,n) -> new Object[]{r.getInt(1),r.getString(2),r.getString(3)},
                        run, phase, question);
                if (previous.size() != round - 1) return null;
                if (round == 2 && (!hash.equals(previous.get(0)[1])
                        || !"SETTLED".equals(previous.get(0)[2]))) return null;
                if (db.sql.queryForObject("""
                        select count(*) from recipe_answer_attempt where run_id=?
                        and state in ('RESERVED','SENT','UNKNOWN')
                        """, Integer.class, run) != 0) return null;
                Rates rates = rates(phase,generation);
                if (db.sql.queryForObject("""
                        select count(*) from recipe_answer_attempt a join recipe_charge c on c.attempt=a.attempt
                        where a.run_id=? and a.phase<>'RERANK' and c.space_id<>?
                        """,Integer.class,run,generation.space()) != 0) return null;
                long hold = rates.hold();
                LocalDate day = LocalDate.now(clock.withZone(RecipeBudget.ZONE));
                String month = YearMonth.from(day).toString();
                db.sql.update("insert into recipe_month(month_key) values(?)"
                        + " on duplicate key update month_key=month_key", month);
                db.sql.queryForObject("select reserved from recipe_month where month_key=? for update",
                        Long.class, month);
                Long total = db.sql.queryForObject("""
                        select coalesce(sum(coalesce(c.actual,c.reserved)),0)
                        from recipe_answer_attempt a join recipe_charge c on c.attempt=a.attempt
                        where a.run_id=? and a.state<>'RELEASED'
                        """, Long.class, run);
                if (total == null || total > generation.batchCap - hold || !budget.dailyFits(day,hold)
                        || !allowedCurrent()) return null;
                int updated = db.sql.update("""
                        update recipe_month set reserved=reserved+? where month_key=?
                        and blocked=0 and spent+reserved+?<=?
                        """, hold,month,hold,budget.limit());
                if (updated != 1) return null;
                String id = UUID.randomUUID().toString();
                db.sql.update("""
                        insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,
                        rate_nano,reserved,created_ms,cancelled) values(?,?,?,'ANSWER_EVAL',?,?,?,?,false)
                        """, id,month,day,rates.space(),rates.input(),hold,clock.millis());
                db.sql.update("""
                        insert into recipe_answer_attempt(attempt,run_id,phase,question_id,round_no,
                        question_hash,state,input_nano_per_token,output_nano_per_token)
                        values(?,?,?,?,?,?,'RESERVED',?,?)
                        """, id,run,phase,question,round,hash,rates.input(),rates.output());
                return new Ticket(id,month,epoch);
            });
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String runOf(Ticket t) {
        if (t == null || t.id() == null || t.month() == null) return null;
        var runs = db.sql.queryForList("""
                select a.run_id from recipe_answer_attempt a join recipe_charge c
                on c.attempt=a.attempt where a.attempt=? and c.month_key=?
                """, String.class,t.id(),t.month());
        return runs.size() == 1 ? runs.get(0) : null;
    }

    private String state(Ticket t) {
        return db.sql.queryForObject("select state from recipe_answer_attempt where attempt=?",
                String.class,t.id());
    }

    // 已发送的旧请求也可能在升级后才结算。只接受型号、两端费率、预占全部吻合的记录。
    private Rates originalRates(Ticket t,boolean sending) {
        return db.sql.queryForObject("""
                select a.phase,a.input_nano_per_token,a.output_nano_per_token,c.space_id,c.rate_nano,c.reserved
                from recipe_answer_attempt a join recipe_charge c on c.attempt=a.attempt
                where a.attempt=? and c.month_key=? and c.purpose='ANSWER_EVAL'
                """, (row,index) -> {
            for (var model : QwenGeneration.values()) {
                if (sending && model!=generation) continue;
                var r=rates(row.getString(1),model);
                if (r.input()==row.getLong(2) && r.output()==row.getLong(3)
                        && r.space().equals(row.getString(4)) && r.input()==row.getLong(5)
                        && r.hold()==row.getLong(6)) return r;
            }
            throw new IllegalStateException("选证费率不一致");
        },t.id(),t.month());
    }

    private void lockMonth(Ticket t) {
        db.sql.queryForObject("select reserved from recipe_month where month_key=? for update",
                Long.class,t.month());
    }

    boolean begin(Ticket t) {
        return begin(t, true);
    }

    /** 调用方已锁定批次和月份，且核实票据尚未发出。 */
    private void releaseUnsent(Ticket t, long hold) {
        if (db.sql.update("update recipe_answer_attempt set state='RELEASED' where attempt=? and state='RESERVED'",t.id()) != 1
                || db.sql.update("update recipe_charge set actual=0,tokens=0,cancelled=true where attempt=? and actual is null",
                        t.id()) != 1
                || db.sql.update("update recipe_month set reserved=reserved-? where month_key=? and reserved>=?",
                        hold,t.month(),hold) != 1)
            throw new IllegalStateException("未发预占不一致");
    }

    /** 预留之后、发送之前发现原文失效，按未发释放。 */
    boolean begin(Ticket t, boolean current) {
        try {
            return db.fresh(() -> {
                String run = runOf(t);
                if (run == null) return false;
                lockRun(run);
                lockMonth(t);
                long hold = originalRates(t,true).hold();
                if (!"RESERVED".equals(state(t))) return false;
                LocalDate today = LocalDate.now(clock.withZone(RecipeBudget.ZONE));
                var billed = db.sql.queryForObject("select billed_on from recipe_charge where attempt=?",
                        java.sql.Date.class,t.id()).toLocalDate();
                Integer blocked = db.sql.queryForObject("select blocked from recipe_month where month_key=?",
                        Integer.class,t.month());
                Long committed = db.sql.queryForObject(
                        "select spent+reserved from recipe_month where month_key=?", Long.class,t.month());
                if (!current || !allowedCurrent() || t.shutdownEpoch() != db.shutdownEpoch()
                        || blocked == null || blocked != 0 || !today.equals(billed)
                        || !YearMonth.from(today).toString().equals(t.month())
                        || committed == null || committed > budget.limit() || !budget.dailyFits(today,0)) {
                    releaseUnsent(t,hold);
                    return false;
                }
                db.sql.update("update recipe_answer_attempt set state='SENT' where attempt=?",t.id());
                return true;
            });
        } catch (RuntimeException e) {
            // 复核读取失败时，只释放能够核实且仍未发送的预占。
            try {
                db.fresh(() -> {
                    String run = runOf(t);
                    if (run == null) return null;
                    lockRun(run);
                    lockMonth(t);
                    if (!"RESERVED".equals(state(t))) return null;
                    long hold = originalRates(t,true).hold();
                    releaseUnsent(t,hold);
                    return null;
                });
            } catch (RuntimeException ignored) {
                // 无法核实的预占保留待核。
            }
            return false;
        }
    }

    /** 已结算不代表仍可交付，关闭后恢复也不能复用旧票。 */
    boolean deliverable(Ticket t) {
        try {
            return db.fresh(() -> {
                String run = runOf(t);
                if (run == null) return false;
                lockRun(run);
                lockMonth(t);
                originalRates(t,false);
                return "SETTLED".equals(state(t)) && allowedCurrent()
                        && t.shutdownEpoch() == db.shutdownEpoch();
            });
        } catch (RuntimeException e) {
            return false;
        }
    }

    boolean settle(Ticket t, int input, int output) {
        try {
            return db.fresh(() -> {
                String run = runOf(t);
                if (run == null) return false;
                lockRun(run);
                lockMonth(t);
                Rates rates = originalRates(t,false);
                long hold = rates.hold();
                if (!"SENT".equals(state(t))) return false;
                if (input < 0 || input > 1024 || output < 0 || output > rates.outputLimit()
                        || input + output == 0) {
                    db.sql.update("update recipe_answer_attempt set state='UNKNOWN' where attempt=?",t.id());
                    db.sql.update("update recipe_month set blocked=1 where month_key=?",t.month());
                    return false;
                }
                long cost = input * rates.input() + output * rates.output();
                db.sql.update("""
                        update recipe_answer_attempt set state='SETTLED',input_tokens=?,output_tokens=?
                        where attempt=?
                        """,input,output,t.id());
                db.sql.update("update recipe_charge set actual=?,tokens=? where attempt=?",
                        cost,input+output,t.id());
                db.sql.update("update recipe_month set reserved=reserved-?,spent=spent+? where month_key=?",
                        hold,cost,t.month());
                db.sql.update("update recipe_month set warned=1 where month_key=? and warned=0 and spent>=?",
                        t.month(), Math.min(16 * RecipeBudget.YUAN, budget.limit() * 4 / 5));
                return true;
            });
        } catch (RuntimeException e) {
            return false;
        }
    }
}
