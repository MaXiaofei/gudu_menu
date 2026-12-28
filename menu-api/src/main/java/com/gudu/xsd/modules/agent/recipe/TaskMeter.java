package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Durable task allowances. All mutations serialize on the task row in an independent short
 * transaction. A SENT row is a durable point of no return; it must never be sent again.
 */
public final class TaskMeter {
    public enum Budget { DIRECT, SINGLE_ACTION, NORMAL, COMPLEX }
    public enum ModelKind { GENERATION, EMBEDDING, RERANK }
    public record Key(long familyId, long accountId, long memberId, String requestKey) {
        public Key {
            if (familyId <= 0 || accountId <= 0 || memberId <= 0 || requestKey == null
                    || requestKey.isBlank() || requestKey.length() > 128)
                throw new IllegalArgumentException("INVALID_KEY");
        }
    }
    public record Task(long id, Key key, boolean fresh) {}
    public record Claim(long id, long taskId, Key key) {}
    public record Stats(String state, int generations, int embeddings, int reranks, int handoffs,
                        int retries, int tools, long input, long output, long cost,
                        long reservedCost, int pending, String reason) {}
    public static final class Denied extends IllegalStateException {
        public Denied(String reason) { super(reason); }
    }
    private record Row(long id, String hash, String strategy, Budget budget, String state,
                       int handoffs, int tools, String reason) {}
    private record Attempt(long id, ModelKind kind, String model, String state, boolean retry,
                           boolean temporaryFailure, long in, long out,
                           long inRate, long outRate, Long actualIn, Long actualOut) {}
    private static final String SCOPE = "family_id=? AND account_id=? AND member_id=?";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public TaskMeter(DataSource source) {
        jdbc = new JdbcTemplate(Objects.requireNonNull(source));
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private <T> T transaction(Supplier<T> body) {
        return tx.execute(status -> body.get());
    }

    private static void identity(Key key) {
        Objects.requireNonNull(key);
        TenantContext current = TenantContextHolder.get();
        if (TenantContextHolder.isSystem() || current == null || !Objects.equals(current.familyId(), key.familyId())
                || !Objects.equals(current.accountId(), key.accountId())
                || !Objects.equals(current.profileId(), key.memberId()))
            throw new Denied("IDENTITY_MISMATCH");
    }

    public Task open(Key key, String goalHash, String strategy, Budget budget) {
        identity(key);
        if (goalHash == null || !goalHash.matches("[0-9a-fA-F]{64}") || strategy == null
                || strategy.isBlank() || strategy.length() > 24 || budget == null)
            throw new IllegalArgumentException("INVALID_TASK");
        String normalized = goalHash.toLowerCase(java.util.Locale.ROOT);
        return transaction(() -> {
            boolean fresh = true;
            try {
                jdbc.update("INSERT INTO recipe_task (family_id,account_id,member_id,request_key,"
                        + "goal_hash,strategy,budget,state) VALUES (?,?,?,?,?,?,?,'ACTIVE')",
                        key.familyId(), key.accountId(), key.memberId(), key.requestKey(),
                        normalized, strategy, budget.name());
            } catch (DuplicateKeyException duplicate) {
                fresh = false;
            }
            Row row = jdbc.queryForObject("SELECT * FROM recipe_task WHERE " + SCOPE
                            + " AND request_key=? FOR UPDATE", this::mapRow,
                    key.familyId(), key.accountId(), key.memberId(), key.requestKey());
            if (row == null || !row.hash.equals(normalized) || !row.strategy.equals(strategy)
                    || row.budget != budget) throw new Denied("REQUEST_KEY_CONFLICT");
            return new Task(row.id, key, fresh);
        });
    }

    private Row mapRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Row(rs.getLong("id"), rs.getString("goal_hash"), rs.getString("strategy"),
                Budget.valueOf(rs.getString("budget")), rs.getString("state"),
                rs.getInt("handoffs"), rs.getInt("tools"), rs.getString("reason"));
    }

    private Row lock(Task task) {
        Objects.requireNonNull(task);
        identity(task.key);
        List<Row> rows = jdbc.query("SELECT * FROM recipe_task WHERE id=? AND " + SCOPE
                + " AND request_key=? FOR UPDATE", this::mapRow, task.id,
                task.key.familyId(), task.key.accountId(), task.key.memberId(), task.key.requestKey());
        if (rows.size() != 1) throw new Denied("TASK_NOT_FOUND");
        return rows.get(0);
    }

    private static Task task(Claim claim) {
        return new Task(claim.taskId, claim.key, false);
    }

    private List<Attempt> attempts(Task task) {
        Key k = task.key;
        return jdbc.query("SELECT * FROM recipe_task_attempt WHERE task_id=? AND " + SCOPE
                        + " ORDER BY id", (rs, n) -> new Attempt(rs.getLong("id"),
                        ModelKind.valueOf(rs.getString("model_kind")), rs.getString("model_name"), rs.getString("state"),
                        rs.getBoolean("is_retry"), rs.getBoolean("temporary_failure"), rs.getLong("input_reserved"),
                        rs.getLong("output_reserved"), rs.getLong("input_rate"),
                        rs.getLong("output_rate"), rs.getObject("input_actual", Long.class),
                        rs.getObject("output_actual", Long.class)),
                task.id, k.familyId(), k.accountId(), k.memberId());
    }

    private Attempt attempt(Claim claim) {
        return attempts(task(claim)).stream().filter(a -> a.id == claim.id).findFirst()
                .orElseThrow(() -> new Denied("ATTEMPT_NOT_FOUND"));
    }

    private static void active(Row row) {
        if (!row.state.equals("ACTIVE")) throw new Denied("TASK_" + row.state);
    }

    private static long cost(long in, long out, long inRate, long outRate) {
        return Math.addExact(Math.multiplyExact(in, inRate), Math.multiplyExact(out, outRate));
    }

    private Stats summarize(Row row, List<Attempt> attempts, boolean includeReservationsInCounts) {
        int gen = 0, emb = 0, rerank = 0, retry = 0, pending = 0;
        long in = 0, out = 0, cost = 0, reserved = 0;
        for (Attempt a : attempts) {
            if (a.state.equals("RELEASED")) continue;
            if (includeReservationsInCounts || !a.state.equals("RESERVED")) {
                switch (a.kind) {
                    case GENERATION -> gen++;
                    case EMBEDDING -> emb++;
                    case RERANK -> rerank++;
                }
                if (a.retry) retry++;
            }
            if (a.state.equals("SETTLED")) {
                in = Math.addExact(in, a.actualIn);
                out = Math.addExact(out, a.actualOut);
                cost = Math.addExact(cost, cost(a.actualIn, a.actualOut, a.inRate, a.outRate));
            } else {
                pending++;
                in = Math.addExact(in, a.in);
                out = Math.addExact(out, a.out);
                reserved = Math.addExact(reserved, cost(a.in, a.out, a.inRate, a.outRate));
            }
        }
        return new Stats(row.state, gen, emb, rerank, row.handoffs, retry, row.tools,
                in, out, cost, reserved, pending, row.reason);
    }

    public Claim claim(Task task, ModelKind kind, String model, long input, long output,
                       long inputRate, long outputRate, boolean retry, String attemptKey) {
        if (kind == null || model == null || model.isBlank() || model.length() > 96
                || attemptKey == null || attemptKey.isBlank() || attemptKey.length() > 128
                || input < 0 || output < 0 || inputRate <= 0 || outputRate < 0
                || (kind == ModelKind.GENERATION && outputRate <= 0))
            throw new IllegalArgumentException("INVALID_CLAIM");
        cost(input, output, inputRate, outputRate);
        return transaction(() -> {
            Row row = lock(task);
            active(row);
            Key k = task.key;
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM recipe_task_attempt WHERE task_id=? AND "
                    + SCOPE + " AND attempt_key=?", Integer.class, task.id, k.familyId(), k.accountId(),
                    k.memberId(), attemptKey);
            if (exists != null && exists > 0) throw new Denied("DUPLICATE_ATTEMPT");
            List<Attempt> all = attempts(task);
            Stats s = summarize(row, all, true);
            Stats generation = summarize(row, all.stream().filter(a -> a.kind == ModelKind.GENERATION).toList(), true);
            int limit = switch (row.budget) {
                case DIRECT -> 0;
                case SINGLE_ACTION -> 1;
                case NORMAL -> 2;
                case COMPLEX -> 4;
            };
            if (limit == 0
                    || (kind == ModelKind.GENERATION && s.generations >= limit)
                    || (kind == ModelKind.EMBEDDING && s.embeddings >= limit)
                    || (kind == ModelKind.RERANK && s.reranks >= limit)
                    || (retry && s.retries >= 1)
                    || (kind == ModelKind.GENERATION &&
                        (input > 16000 - generation.input || output > 2000 - generation.output)))
                throw new Denied("LIMIT");
            if (retry && all.stream().noneMatch(a -> a.kind == kind && a.model.equals(model)
                    && a.temporaryFailure && a.state.equals("SETTLED") && !a.retry))
                throw new Denied("NO_RETRY_SOURCE");
            jdbc.update("INSERT INTO recipe_task_attempt (family_id,account_id,member_id,task_id,"
                            + "attempt_key,model_kind,model_name,state,is_retry,input_reserved,output_reserved,"
                            + "input_rate,output_rate) VALUES (?,?,?,?,?,?,?,'RESERVED',?,?,?,?,?)",
                    k.familyId(), k.accountId(), k.memberId(), task.id, attemptKey, kind.name(), model,
                    retry, input, output, inputRate, outputRate);
            Long id = jdbc.queryForObject("SELECT id FROM recipe_task_attempt WHERE task_id=? AND "
                    + SCOPE + " AND attempt_key=?", Long.class, task.id, k.familyId(), k.accountId(),
                    k.memberId(), attemptKey);
            return new Claim(Objects.requireNonNull(id), task.id, k);
        });
    }

    private void updateState(Claim claim, String state) {
        Key k = claim.key;
        jdbc.update("UPDATE recipe_task_attempt SET state=? WHERE id=? AND task_id=? AND " + SCOPE,
                state, claim.id, claim.taskId, k.familyId(), k.accountId(), k.memberId());
    }

    /** The guard runs immediately before marking SENT. A failed guard releases a known-unsent claim. */
    public boolean sent(Claim claim, Runnable guard) {
        Objects.requireNonNull(guard);
        try {
            return transaction(() -> {
                Row row = lock(task(claim));
                active(row);
                Attempt a = attempt(claim);
                if (!a.state.equals("RESERVED")) return false;
                guard.run();
                updateState(claim, "SENT");
                return true;
            });
        } catch (RuntimeException failure) {
            try { release(claim); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /**
     * Only the caller that committed this attempt may compensate a pre-transport denial.
     * Once this method returns true, even a timeout must retain the charge for reconciliation.
     */
    public boolean authorizeDispatch(Claim claim, Runnable reserve, Runnable verify, Runnable cancelUnsent) {
        Objects.requireNonNull(verify);
        Objects.requireNonNull(cancelUnsent);
        if (!sent(claim, reserve)) return false;
        try {
            transaction(() -> {
                active(lock(task(claim)));
                if (!attempt(claim).state.equals("SENT")) throw new Denied("NOT_DISPATCHABLE");
                return null;
            });
            verify.run();
            return true;
        } catch (RuntimeException denied) {
            try {
                transaction(() -> {
                    lock(task(claim));
                    String state = attempt(claim).state;
                    // stop() can classify this attempt as UNKNOWN during the preflight.
                    if (!state.equals("SENT") && !state.equals("UNKNOWN")) throw new Denied("NOT_DISPATCHABLE");
                    cancelUnsent.run();
                    updateState(claim, "RELEASED");
                    return null;
                });
            } catch (RuntimeException cleanup) {
                denied.addSuppressed(cleanup);
            }
            throw denied;
        }
    }

    public void release(Claim claim) {
        transaction(() -> {
            lock(task(claim));
            Attempt a = attempt(claim);
            if (a.state.equals("RELEASED")) return null;
            if (!a.state.equals("RESERVED")) throw new Denied("NOT_UNSENT");
            updateState(claim, "RELEASED");
            return null;
        });
    }

    public void settle(Claim claim, long actualInput, long actualOutput) {
        if (actualInput < 0 || actualOutput < 0) throw new IllegalArgumentException("INVALID_USAGE");
        transaction(() -> {
            Row row = lock(task(claim));
            Attempt a = attempt(claim);
            if (a.state.equals("SETTLED")) {
                if (!Objects.equals(a.actualIn, actualInput) || !Objects.equals(a.actualOut, actualOutput))
                    throw new Denied("USAGE_CONFLICT");
                return null;
            }
            if (!a.state.equals("SENT") && !a.state.equals("UNKNOWN")) throw new Denied("NOT_SENT");
            cost(actualInput, actualOutput, a.inRate, a.outRate);
            Key k = claim.key;
            jdbc.update("UPDATE recipe_task_attempt SET state='SETTLED',input_actual=?,output_actual=?"
                    + " WHERE id=? AND task_id=? AND " + SCOPE, actualInput, actualOutput, claim.id,
                    claim.taskId, k.familyId(), k.accountId(), k.memberId());
            if (actualInput > a.in || actualOutput > a.out) {
                setState(task(claim), "STOPPED", "USAGE_EXCEEDED");
                releaseReserved(task(claim));
            }
            return null;
        });
    }

    public void unknown(Claim claim) {
        transaction(() -> {
            lock(task(claim));
            Attempt a = attempt(claim);
            if (a.state.equals("UNKNOWN")) return null;
            if (!a.state.equals("SENT")) throw new Denied("NOT_SENT");
            updateState(claim, "UNKNOWN");
            setState(task(claim), "UNKNOWN", "USAGE_UNKNOWN");
            releaseReserved(task(claim));
            return null;
        });
    }

    /**
     * The caller may mark a classified temporary provider failure only after its
     * usage is known and settled. Unknown outcomes can never be retried.
     */
    public void markTemporaryFailure(Claim claim) {
        transaction(() -> {
            Row row = lock(task(claim));
            active(row);
            Attempt a = attempt(claim);
            if (!a.state.equals("SETTLED") || a.retry) throw new Denied("NOT_RETRYABLE");
            Key k = claim.key;
            jdbc.update("UPDATE recipe_task_attempt SET temporary_failure=TRUE WHERE id=? AND task_id=? AND "
                    + SCOPE, claim.id, claim.taskId, k.familyId(), k.accountId(), k.memberId());
            return null;
        });
    }

    private void setState(Task task, String state, String reason) {
        Key k = task.key;
        jdbc.update("UPDATE recipe_task SET state=?,reason=? WHERE id=? AND " + SCOPE,
                state, reason, task.id, k.familyId(), k.accountId(), k.memberId());
    }

    /** Called under the task lock. Sent and unknown reservations remain for reconciliation. */
    private void releaseReserved(Task task) {
        Key k = task.key;
        jdbc.update("UPDATE recipe_task_attempt SET state='RELEASED' WHERE task_id=? AND "
                + SCOPE + " AND state='RESERVED'", task.id, k.familyId(), k.accountId(), k.memberId());
    }

    /** Stops dispatch and releases only known-unsent reservations. In-flight calls remain reserved. */
    public void stop(Task task, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 64)
            throw new IllegalArgumentException("INVALID_REASON");
        transaction(() -> {
            lock(task);
            for (Attempt a : attempts(task)) {
                Claim c = new Claim(a.id, task.id, task.key);
                if (a.state.equals("RESERVED")) updateState(c, "RELEASED");
                else if (a.state.equals("SENT")) updateState(c, "UNKNOWN");
            }
            setState(task, "STOPPED", reason);
            return null;
        });
    }

    /** Recovery never resends or resumes an earlier execution. */
    public boolean resume(Task task) {
        stop(task, "RECOVERY_REQUIRED");
        return false;
    }

    public void handoff(Task task) {
        transaction(() -> {
            Row row = lock(task);
            active(row);
            if (row.handoffs >= 3) throw new Denied("HANDOFF_LIMIT");
            Key k = task.key;
            jdbc.update("UPDATE recipe_task SET handoffs=handoffs+1 WHERE id=? AND " + SCOPE,
                    task.id, k.familyId(), k.accountId(), k.memberId());
            return null;
        });
    }

    public void tool(Task task) {
        transaction(() -> {
            Row row = lock(task);
            active(row);
            if (row.tools >= 12) throw new Denied("TOOL_LIMIT");
            Key k = task.key;
            jdbc.update("UPDATE recipe_task SET tools=tools+1 WHERE id=? AND " + SCOPE,
                    task.id, k.familyId(), k.accountId(), k.memberId());
            return null;
        });
    }

    public Stats stats(Task task) {
        return transaction(() -> summarize(lock(task), attempts(task), false));
    }
}
