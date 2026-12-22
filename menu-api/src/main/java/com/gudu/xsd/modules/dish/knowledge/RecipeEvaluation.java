package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeTrialRunner.EVAL;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gudu.xsd.common.BizException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.Executor;

/** 仅由超管调用。确认凭证不写入列表或日志，执行与旧助手报告分开。 */
@Service
public class RecipeEvaluation {
    private final RecipeDatabase db;
    private final RecipeIndex index;
    private final RecipeWorker worker;
    private final RecipeTrialRunner trials;
    private final RecipeOptions options;
    private final RecipeBudget budget;
    private final ObjectMapper json;
    private final Clock clock;
    private final Executor executor;

    RecipeEvaluation(
            RecipeDatabase db,
            RecipeIndex index,
            RecipeWorker worker,
            RecipeTrialRunner trials,
            RecipeOptions options,
            RecipeBudget budget,
            ObjectMapper json,
            Clock clock,
            @Qualifier("agentExecutor") Executor executor) {
        this.db = db;
        this.index = index;
        this.worker = worker;
        this.trials = trials;
        this.options = options;
        this.budget = budget;
        this.json = json;
        this.clock = clock;
        this.executor = executor;
    }

    private void isolated() {
        if (!options.isolated || options.read) throw new BizException("请使用独立的检索评测环境");
        String name = db.sql.queryForObject("select database()", String.class);
        if (name == null || !name.endsWith("_recipe_eval") || !index.isolated())
            throw new BizException("评测专库未配置");
    }

    public Map<String, Object> start(long operator, Map<String, Object> body) {
        if (operator <= 0
                || !Set.of("type", "mode", "split", "maxNano", "confirmation")
                        .containsAll(body.keySet())) throw new BizException("评测参数不匹配");
        isolated();
        String split = String.valueOf(body.get("split"));
        boolean estimate = "estimate".equals(body.get("mode"));
        if (!Set.of("dev", "test").contains(split)
                || !estimate && !"execute".equals(body.get("mode")))
            throw new BizException("请选择评测分组与运行方式");
        var f = RecipeTrials.fixture("dev".equals(split));
        if (!options.ready()
                || !Double.isFinite(options.minimum)
                || options.minimum < 0
                || options.minimum > 1) throw new BizException("模型、价格或阈值未配置");
        var plan = trials.plan(f);
        String fingerprint =
                Recipe.hash(
                        operator
                                + "|"
                                + RecipeTrials.VERSION
                                + "|"
                                + RecipeTrials.calibrationQueries(f)
                                + "|"
                                + f
                                + "|"
                                + Recipe.SPACE
                                + "|"
                                + plan
                                + "|"
                                + options.maxChunks
                                + "|"
                                + options.minimum
                                + "|"
                                + options.monthly);
        if (estimate) {
            if (body.containsKey("confirmation") || body.containsKey("maxNano"))
                throw new BizException("预估无需确认参数");
            check(plan, operator, split);
            String confirmation = UUID.randomUUID().toString();
            String id = id(confirmation);
            long expires = clock.millis() + 300_000;
            db.sql.update(
                    "insert into recipe_eval(id,operator_id,fingerprint,expires_at,status)"
                            + " values(?,?,?,?,'ESTIMATE')",
                    id,
                    operator,
                    fingerprint,
                    expires);
            return Map.of(
                    "snapshot",
                    RecipeTrials.VERSION,
                    "split",
                    split,
                    "model",
                    Recipe.SPACE,
                    "maxAttempts",
                    plan.attempts(),
                    "maxNano",
                    plan.maxNano(),
                    "chunks",
                    plan.chunks(),
                    "confirmation",
                    confirmation,
                    "expiresAt",
                    expires);
        }
        String token = String.valueOf(body.get("confirmation"));
        if (token.length() != 36
                || !Long.toString(plan.maxNano()).equals(String.valueOf(body.get("maxNano"))))
            throw new BizException("确认标识或金额与预估不一致");
        String id = id(token);
        var prior = status(id, operator, fingerprint);
        if (!"ESTIMATE".equals(prior)) return Map.of("id", id, "status", prior);
        check(plan, operator, split);
        String owner = worker.acquire();
        if (owner == null) {
            prior = status(id, operator, fingerprint);
            if (!"ESTIMATE".equals(prior)) return Map.of("id", id, "status", prior);
            throw new BizException("另一批次执行中，请稍后重试");
        }
        boolean submitted = false;
        try {
            // 已独占执行租约，上一进程遗留的批次不自动重放。
            db.sql.update("update recipe_eval set status='INCOMPLETE' where status='RUNNING'");
            int claimed =
                    db.sql.update(
                            """
update recipe_eval set status='RUNNING' where id=? and operator_id=? and fingerprint=?
and status='ESTIMATE' and expires_at>?
""",
                            id,
                            operator,
                            fingerprint,
                            clock.millis());
            if (claimed != 1) {
                var existing = status(id, operator, fingerprint);
                if ("ESTIMATE".equals(existing)) throw new BizException("预估已过期");
                return Map.of("id", id, "status", existing);
            }
            try {
                executor.execute(() -> execute(id, owner, f, plan.maxNano()));
                submitted = true;
            } catch (RuntimeException e) {
                incomplete(id);
                throw new BizException("评测执行器不可用");
            }
            return Map.of("id", id, "status", status(id, operator, fingerprint));
        } finally {
            if (!submitted) worker.release(owner);
        }
    }

    private void check(RecipeTrialRunner.Plan plan, long operator, String split) {
        if ("test".equals(split)) {
            var calibrated =
                    runs(operator).stream()
                            .filter(row -> Set.of("PASS", "FAIL").contains(row.get("status")))
                            .map(row -> (RecipeTrialRunner.Report) row.get("report"))
                            .filter(Objects::nonNull)
                            .filter(RecipeTrialRunner.Report::calibrated)
                            .findFirst()
                            .orElseThrow(() -> new BizException("请先完成当前快照的开发集校准"));
            if (Double.compare(options.minimum, calibrated.threshold()) != 0)
                throw new BizException("验收阈值与开发集不符");
        }
        if (options.maxChunks < plan.chunks()
                || !budget.allowed(EVAL)
                || !budget.fits(plan.maxNano())) throw new BizException("评测未获授权、服务已关停或可用额度不足");
    }

    private String id(String token) {
        return Recipe.hash("eval/" + token).substring(0, 32);
    }

    private String status(String id, long operator, String fingerprint) {
        var list =
                db.sql.queryForList(
                        "select status from recipe_eval where id=? and operator_id=? and"
                                + " fingerprint=?",
                        String.class,
                        id,
                        operator,
                        fingerprint);
        if (list.isEmpty()) throw new BizException("请按本次预估确认");
        return list.get(0);
    }

    private void execute(String id, String owner, RecipeTrials.Fixture f, long maximum) {
        try {
            isolated();
            var report = trials.run(f, maximum, () -> worker.renew(owner) && budget.allowed(EVAL));
            boolean active = worker.renew(owner) && budget.allowed(EVAL);
            db.sql.update(
                    "update recipe_eval set status=?,report=? where id=? and status='RUNNING'",
                    active ? report.status() : "INCOMPLETE",
                    json.writeValueAsString(report),
                    id);
        } catch (Exception e) {
            incomplete(id);
        } finally {
            worker.release(owner);
        }
    }

    private void incomplete(String id) {
        db.sql.update(
                "update recipe_eval set status='INCOMPLETE' where id=? and status='RUNNING'", id);
    }

    public List<Map<String, Object>> runs(long operator) {
        isolated();
        return db.sql.query(
                """
                select id,status,report from recipe_eval where operator_id=? and status<>'ESTIMATE'
                order by expires_at desc,id limit 20
                """,
                (r, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", r.getString(1));
                    row.put("status", r.getString(2));
                    if (r.getString(3) != null) row.put("report", decode(r.getString(3)));
                    return row;
                },
                operator);
    }

    private RecipeTrialRunner.Report decode(String raw) {
        try {
            return json.readValue(raw, RecipeTrialRunner.Report.class);
        } catch (Exception e) {
            throw new BizException("评测报告版本不匹配");
        }
    }

    public List<Map<String, Object>> failures(long operator, String id) {
        isolated();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String raw :
                db.sql.queryForList(
                        "select report from recipe_eval where operator_id=? and id=? and report is"
                                + " not null",
                        String.class,
                        operator,
                        id)) {
            var report = decode(raw);
            if (report.holdout() != null)
                for (String key : report.holdout().failures())
                    rows.add(Map.of("group", "holdout", "caseId", key));
            for (var arm : Arrays.asList(report.summary(), report.grouped(), report.chunks())) {
                if (arm == null) continue;
                // 历史报告只有原分数。保留原接口的题号格式，分路径明细见批次报告。
                var failed = new LinkedHashSet<String>();
                if (arm.verified() != null) failed.addAll(arm.verified().failures());
                if (arm.hybrid() != null) failed.addAll(arm.hybrid().failures());
                if (arm.rewrites() != null) failed.addAll(arm.rewrites().failures());
                failed.addAll(arm.score().failures());
                for (String key : failed.stream().limit(10).toList())
                    rows.add(
                            Map.of(
                                    "group",
                                    arm == report.summary()
                                            ? "summary"
                                            : arm == report.grouped() ? "grouped" : "chunks",
                                    "caseId",
                                    key));
            }
        }
        return rows;
    }
}
