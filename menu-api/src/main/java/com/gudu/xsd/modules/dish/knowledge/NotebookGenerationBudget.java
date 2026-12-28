package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.featureswitch.application.MiniRecipeGate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.*;
import java.util.UUID;

final class NotebookGenerationBudget {
    private static final QwenGeneration MODEL = QwenGeneration.FLASH_38;
    private static final long HOLD = 5_350_400L;
    private final RecipeDatabase db;
    private final RecipeBudget budget;
    private final Clock clock;
    private final RecipeOptions config;
    private final boolean isolated;

    NotebookGenerationBudget(RecipeDatabase db, RecipeBudget budget, Clock clock, RecipeOptions config) {
        this.db = db;
        this.budget = budget;
        this.clock = clock.withZone(RecipeBudget.ZONE);
        this.config = config;
        this.isolated = config.isolated;
    }

    record Ticket(String id, LocalDate day) {
        String month() { return YearMonth.from(day).toString(); }
    }

    Ticket ticket() {
        // 隔离评测每库只有一个固定批号，重启或换任务也无法重复消费。
        return new Ticket(isolated ? "notebook-eval-flash38-01" : UUID.randomUUID().toString(),LocalDate.now(clock));
    }

    boolean ready() {
        return config.ready() && config.isolated == isolated && MODEL.input * 4096 + MODEL.output * 768 == HOLD;
    }

    private void requireEnabled() {
        if (!ready() || !(isolated ? budget.allowedCurrent(RecipeTrialRunner.EVAL) : MiniRecipeGate.enabled(db.sql)))
            throw new IllegalStateException("NOT_AUTHORIZED");
    }

    void check() {
        db.fresh(() -> { requireEnabled(); return null; });
    }

    private void lock(Ticket t) {
        db.sql.queryForObject("select reserved from recipe_month where month_key=? for update",Long.class,t.month());
    }

    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(db.sql.getDataSource()))
            throw new IllegalStateException("SAME_DATABASE_REQUIRED");
    }

    void reserve(Ticket t) {
        requireTransaction();
        db.sql.update("insert into recipe_month(month_key) values(?) on duplicate key update month_key=month_key",t.month());
        lock(t);
        requireEnabled();
        if (!budget.dailyFits(t.day,HOLD) || !LocalDate.now(clock).equals(t.day)
                || db.sql.update("update recipe_month set reserved=reserved+? where month_key=? and blocked=0 and spent+reserved+?<=?",
                HOLD,t.month(),HOLD,budget.limit())!=1) throw new IllegalStateException("BUDGET_DENIED");
        db.sql.update("""
                insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,created_ms,cancelled)
                values(?,?,?,?,?,?,?,?,false)
                """,t.id,t.month(),t.day,isolated ? "NOTEBOOK_EVAL" : "NOTEBOOK",MODEL.space(),MODEL.input,HOLD,clock.millis());
    }

    void verifyDispatch(Ticket t) {
        var charge = new RecipeBudget.Ticket(t.id(), t.month(), MODEL.input);
        if (!budget.canSend(charge, HOLD)) throw new IllegalStateException("BUDGET_DENIED");
        check();
    }

    // Runs inside TaskMeter's compensation transaction. Never clear a concurrent freeze.
    void cancelUnsent(Ticket t) {
        requireTransaction();
        lock(t);
        if (db.sql.update("""
                update recipe_charge set actual=0,tokens=0,cancelled=true
                where attempt=? and month_key=? and billed_on=? and purpose=? and reserved=?
                and actual is null and cancelled=false
                """,t.id(),t.month(),t.day(),isolated ? "NOTEBOOK_EVAL" : "NOTEBOOK",HOLD)!=1
                || db.sql.update("update recipe_month set reserved=reserved-? where month_key=? and reserved>=?",
                HOLD,t.month(),HOLD)!=1) throw new IllegalStateException("CANCELLATION_FAILED");
    }

    void finish(Ticket t, int input, int output) {
        db.fresh(() -> {
            lock(t);
            if (input < 1 || output < 0 || input > 4096 || output > 768) {
                db.sql.update("update recipe_month set blocked=1 where month_key=?",t.month());
                return null;
            }
            long cost = input * MODEL.input + output * MODEL.output;
            if (db.sql.update("update recipe_charge set actual=?,tokens=? where attempt=? and month_key=? and reserved=? and actual is null",
                    cost,input+output,t.id,t.month(),HOLD)!=1
                    || db.sql.update("update recipe_month set spent=spent+?,reserved=reserved-? where month_key=? and reserved>=?",
                    cost,HOLD,t.month(),HOLD)!=1) throw new IllegalStateException("SETTLEMENT_FAILED");
            return null;
        });
    }
}
