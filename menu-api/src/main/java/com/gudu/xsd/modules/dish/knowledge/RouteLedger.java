package com.gudu.xsd.modules.dish.knowledge;

import java.time.*;
import java.util.*;
import com.gudu.xsd.modules.featureswitch.application.FeatureSwitchAppService;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;

/** 隔离评测独立批次。发送边界复用调用方业务库事务。 */
final class RouteLedger {
    private static final QwenGeneration MODEL = QwenGeneration.FLASH_38;
    private final RecipeDatabase db;
    private final RecipeBudget budget;
    private final Clock clock;
    record Ticket(String id, String month) {}
    record Summary(String state, int attempts, int sent, int settled, int unknown,
                   int reserved, long cost, long held) {}

    RouteLedger(RecipeDatabase db, RecipeBudget budget, Clock clock) {
        this.db = db;
        this.budget = budget;
        this.clock = clock;
    }

    private boolean allowed() {
        return budget.allowedCurrent(RecipeTrialRunner.EVAL) && db.sql.queryForObject(
                "select count(*) from recipe_cloud_grant where purpose='ROUTE_EVAL' and subject_id=0 and expires_at>?",
                Integer.class, clock.millis()) == 1;
    }

    private long epoch() {
        var events = db.sql.queryForList("""
                select id from sys_switch_log where switch_key in (?,?) and enabled=0
                order by id desc limit 1
                """, Long.class, FeatureSwitchAppService.MINI_AI_MASTER,
                FeatureKey.AGENT_CHAT.key(Platform.MP));
        return events.isEmpty() ? 0 : events.get(0);
    }

    private long expiry(String purpose) {
        return db.sql.queryForObject("select expires_at from recipe_cloud_grant where purpose=? and subject_id=0",
                Long.class,purpose);
    }

    /** 在当前事务内复查，关停再恢复也不能继续旧批次。 */
    private void requireCurrent(String run) {
        if (!allowed()) throw new IllegalStateException("NOT_AUTHORIZED");
        var valid = db.sql.queryForObject("""
                select count(*) from recipe_route_run where run_id=? and switch_epoch=?
                and eval_expiry=? and route_expiry=? and fingerprint=?
                """, Integer.class,run,epoch(),expiry("EVAL"),expiry("ROUTE_EVAL"),db.identity());
        if (valid != 1) throw new IllegalStateException("AUTHORIZATION_CHANGED");
    }

    void requireDelivery(String run) {
        db.fresh(() -> {
            lock(run);
            requireCurrent(run);
            if (!"RUNNING".equals(state(run))) throw new IllegalStateException("BATCH_CLOSED");
            return null;
        });
    }

    private static boolean uuid(String s) {
        return s != null && s.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    private static boolean hash(String s) { return s != null && s.matches("[0-9a-f]{64}"); }
    private void lock(String run) {
        db.sql.queryForObject("select state from recipe_route_run where run_id=? for update", String.class, run);
    }
    private String state(String run) {
        return db.sql.queryForObject("select state from recipe_route_run where run_id=?", String.class, run);
    }
    void start(String phase, String run, String fingerprint, int attempts) {
        int cap = "DEV".equals(phase) ? 9 : "FINAL".equals(phase) ? 27 : 0;
        if (cap == 0 || !uuid(run) || !hash(fingerprint) || attempts <= 0 || attempts > cap)
            throw new IllegalArgumentException("INVALID_BATCH");
        db.fresh(() -> {
            if (!allowed() || !fingerprint.equals(db.identity())) throw new IllegalStateException("NOT_AUTHORIZED");
            if ("FINAL".equals(phase)) {
                var states = db.sql.queryForList("select state from recipe_route_run where phase='DEV' for update", String.class);
                if (!states.equals(List.of("SUCCESS"))) throw new IllegalStateException("DEV_INCOMPLETE");
            }
            db.sql.update("insert into recipe_route_run(run_id,phase,fingerprint,max_attempts,switch_epoch,eval_expiry,route_expiry,state) values(?,?,?,?,?,?,?,'RUNNING')",
                    run, phase, fingerprint, attempts,epoch(),expiry("EVAL"),expiry("ROUTE_EVAL"));
            return null;
        });
    }

    /** 由本机隔离评测装配一次性提供已审核的请求摘要。 */
    void freeze(String run, Map<String,String> hashes) {
        Objects.requireNonNull(hashes);
        db.fresh(() -> {
            lock(run);
            requireCurrent(run);
            if (!allowed() || !"RUNNING".equals(state(run))) throw new IllegalStateException("NOT_AUTHORIZED");
            var row = db.sql.queryForMap("select phase,fingerprint,max_attempts from recipe_route_run where run_id=?",run);
            boolean dev = "DEV".equals(row.get("phase"));
            if (!db.identity().equals(row.get("fingerprint")) || hashes.size()!=((Number)row.get("max_attempts")).intValue()
                    || db.sql.queryForObject("select count(*) from recipe_route_frozen where run_id=?",Integer.class,run)!=0)
                throw new IllegalStateException("INVALID_FREEZE");
            for (int i=1;i<=(dev ? 2 : 6);i++) {
                String base = (dev ? "D0" : "F0") + i;
                for (String strategy : List.of("SINGLE","FIXED","DEMAND"))
                    if (!hashes.containsKey(base+"-"+strategy+"-1"))
                        throw new IllegalArgumentException("MISSING_QUESTION");
            }
            for (var entry : hashes.entrySet()) {
                String q = entry.getKey();
                if (q == null || !q.matches((dev ? "D0[12]" : "F0[1-6]") + "-(SINGLE|FIXED|DEMAND)-[12]")
                        || !hash(entry.getValue())) throw new IllegalArgumentException("INVALID_FREEZE");
                String[] p = q.split("-");
                if (p[2].equals("2") && (Set.of("D02","F01","F02","F03").contains(p[0])
                        || !hashes.containsKey(p[0]+"-"+p[1]+"-1")))
                    throw new IllegalArgumentException("INVALID_FREEZE");
            }
            for (var entry : hashes.entrySet())
                db.sql.update("insert into recipe_route_frozen(run_id,question_id,question_hash) values(?,?,?)",
                        run,entry.getKey(),entry.getValue());
            return null;
        });
    }

    Ticket reserve(String run, String question, String hash) {
        if (!uuid(run) || !hash(hash) || question == null ||
                !question.matches("(D0[12]|F0[1-6])-(SINGLE|FIXED|DEMAND)-[12]")) return null;
        String[] parts = question.split("-");
        boolean once = Set.of("D02","F01","F02","F03").contains(parts[0]);
        if (once && parts[2].equals("2")) return null;
        return db.fresh(() -> {
            lock(run);
            requireCurrent(run);
            if (!allowed() || !"RUNNING".equals(state(run))) return null;
            var rows = db.sql.queryForMap("select phase,fingerprint,max_attempts from recipe_route_run where run_id=?",run);
            String phase = (String) rows.get("phase");
            if (!db.identity().equals(rows.get("fingerprint")) ||
                    !question.startsWith("DEV".equals(phase) ? "D" : "F")) return null;
            if (db.sql.queryForObject("select count(*) from recipe_route_frozen where run_id=? and question_id=? and question_hash=?",
                    Integer.class,run,question,hash) != 1) return null;
            int count = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=?",Integer.class,run);
            int pending = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=? and state in ('RESERVED','SENT','UNKNOWN')",Integer.class,run);
            int duplicate = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=? and question_id=?",Integer.class,run,question);
            if (count >= ((Number)rows.get("max_attempts")).intValue() || pending != 0 || duplicate != 0) return null;
            if (parts[2].equals("2") && db.sql.queryForObject(
                    "select count(*) from recipe_route_attempt where run_id=? and question_id=? and state='SETTLED'",
                    Integer.class,run,parts[0]+"-"+parts[1]+"-1") != 1) return null;
            long hold = MODEL.hold();
            if ((count + 1L) * hold > ("DEV".equals(phase) ? 9L : 27L) * hold) return null;
            LocalDate day = LocalDate.now(clock.withZone(RecipeBudget.ZONE));
            String month = YearMonth.from(day).toString();
            db.sql.update("insert into recipe_month(month_key) values(?) on duplicate key update month_key=month_key",month);
            db.sql.queryForObject("select reserved from recipe_month where month_key=? for update",Long.class,month);
            if (!budget.dailyFits(day,hold) || !allowed()) return null;
            if (db.sql.update("update recipe_month set reserved=reserved+? where month_key=? and blocked=0 and spent+reserved+?<=?",
                    hold,month,hold,budget.limit()) != 1) return null;
            String id = UUID.randomUUID().toString();
            db.sql.update("insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,created_ms,cancelled) values(?,?,?,'ROUTE_EVAL',?,?,?,?,false)",
                    id,month,day,MODEL.space(),MODEL.input,hold,clock.millis());
            db.sql.update("insert into recipe_route_attempt(attempt,run_id,question_id,question_hash,state,input_rate,output_rate) values(?,?,?,?,'RESERVED',?,?)",
                    id,run,question,hash,MODEL.input,MODEL.output);
            return new Ticket(id,month);
        });
    }

    private String runOf(Ticket t) {
        if (t == null || !uuid(t.id) || t.month == null) throw new IllegalArgumentException("INVALID_TICKET");
        return db.sql.queryForObject("select a.run_id from recipe_route_attempt a join recipe_charge c on c.attempt=a.attempt where a.attempt=? and c.month_key=? and c.purpose='ROUTE_EVAL' and c.space_id=? and c.rate_nano=? and c.reserved=? and a.input_rate=? and a.output_rate=?",
                String.class,t.id,t.month,MODEL.space(),MODEL.input,MODEL.hold(),MODEL.input,MODEL.output);
    }
    private String attemptState(Ticket t) {
        return db.sql.queryForObject("select state from recipe_route_attempt where attempt=?",String.class,t.id);
    }
    private void lockMonth(Ticket t) {
        db.sql.queryForObject("select reserved from recipe_month where month_key=? for update",Long.class,t.month);
    }
    /** 必须在调用方事务内执行。 */
    void begin(Ticket t) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("TRANSACTION_REQUIRED");
        String run = runOf(t);
        lock(run);
        lockMonth(t);
        requireCurrent(run);
        if (!"RUNNING".equals(state(run)) || !"RESERVED".equals(attemptState(t)) || !allowed())
            throw new IllegalStateException("NOT_AUTHORIZED");
        String fingerprint = db.sql.queryForObject("select fingerprint from recipe_route_run where run_id=?",String.class,run);
        LocalDate day = LocalDate.now(clock.withZone(RecipeBudget.ZONE));
        LocalDate billed = db.sql.queryForObject("select billed_on from recipe_charge where attempt=?",java.sql.Date.class,t.id).toLocalDate();
        Integer blocked = db.sql.queryForObject("select blocked from recipe_month where month_key=?",Integer.class,t.month);
        if (!db.identity().equals(fingerprint) || !day.equals(billed) || blocked == null || blocked != 0)
            throw new IllegalStateException("STALE_RESERVATION");
        Long committed = db.sql.queryForObject("select spent+reserved from recipe_month where month_key=?",Long.class,t.month);
        if (committed == null || committed > budget.limit() || !budget.dailyFits(day,0))
            throw new IllegalStateException("BUDGET_CHANGED");
        db.sql.update("update recipe_route_attempt set state='SENT' where attempt=?",t.id);
    }

    void release(Ticket t) {
        db.fresh(() -> {
            String run = runOf(t); lock(run); lockMonth(t);
            if (!"RESERVED".equals(attemptState(t))) throw new IllegalStateException("NOT_UNSENT");
            db.sql.update("update recipe_route_attempt set state='RELEASED' where attempt=?",t.id);
            db.sql.update("update recipe_charge set actual=0,tokens=0,cancelled=true where attempt=?",t.id);
            db.sql.update("update recipe_month set reserved=reserved-? where month_key=?",MODEL.hold(),t.month);
            db.sql.update("update recipe_route_run set state='FAILED' where run_id=? and state='RUNNING'",run);
            return null;
        });
    }
    void settle(Ticket t, int input, int output) {
        db.fresh(() -> {
            String run = runOf(t); lock(run); lockMonth(t);
            if (!"SENT".equals(attemptState(t))) throw new IllegalStateException("NOT_SENT");
            if (input < 0 || input > 1024 || output < 0 || output > 96 || input + output == 0) {
                db.sql.update("update recipe_route_attempt set state='UNKNOWN' where attempt=?",t.id);
                db.sql.update("update recipe_month set blocked=1 where month_key=?",t.month);
                db.sql.update("update recipe_route_run set state='FAILED' where run_id=?",run);
                return null;
            }
            long cost = input * MODEL.input + output * MODEL.output;
            db.sql.update("update recipe_route_attempt set state='SETTLED',input_tokens=?,output_tokens=? where attempt=?",input,output,t.id);
            db.sql.update("update recipe_charge set actual=?,tokens=? where attempt=?",cost,input+output,t.id);
            db.sql.update("update recipe_month set reserved=reserved-?,spent=spent+? where month_key=?",MODEL.hold(),cost,t.month);
            return null;
        });
    }
    void finish(String run, boolean success) {
        db.fresh(() -> {
            lock(run);
            int pending = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=? and state in ('RESERVED','SENT','UNKNOWN')",Integer.class,run);
            int expected = db.sql.queryForObject("select max_attempts from recipe_route_run where run_id=?",Integer.class,run);
            int settled = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=? and state='SETTLED'",Integer.class,run);
            int total = db.sql.queryForObject("select count(*) from recipe_route_attempt where run_id=?",Integer.class,run);
            if (!"RUNNING".equals(state(run))) throw new IllegalStateException("BATCH_CLOSED");
            if (success && (pending != 0 || settled != expected || total != expected))
                throw new IllegalStateException("INCOMPLETE");
            if (success) requireCurrent(run);
            db.sql.update("update recipe_route_run set state=? where run_id=?",success ? "SUCCESS" : "FAILED",run);
            return null;
        });
    }
    Summary summary(String run) {
        return db.fresh(() -> {
            lock(run);
            String state = state(run);
            return db.sql.queryForObject("""
                select count(*),coalesce(sum(case when a.state in ('SENT','SETTLED','UNKNOWN') then 1 else 0 end),0),
                coalesce(sum(case when a.state='SETTLED' then 1 else 0 end),0),
                coalesce(sum(case when a.state='UNKNOWN' then 1 else 0 end),0),
                coalesce(sum(case when a.state='RESERVED' then 1 else 0 end),0),
                coalesce(sum(c.actual),0),coalesce(sum(case when c.actual is null then c.reserved else 0 end),0)
                from recipe_route_attempt a join recipe_charge c on c.attempt=a.attempt where a.run_id=?
                """,(r,n)->new Summary(state,r.getInt(1),r.getInt(2),r.getInt(3),r.getInt(4),r.getInt(5),r.getLong(6),r.getLong(7)),run);
        });
    }
}
