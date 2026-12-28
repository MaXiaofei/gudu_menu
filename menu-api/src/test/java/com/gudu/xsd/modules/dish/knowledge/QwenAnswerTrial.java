package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository;

import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

import static com.gudu.xsd.modules.dish.knowledge.QwenAnswerCases.Sample;

/** 合成评测的唯一编排入口。只接受批次名，不能传入提问、用户、地址或模型。 */
final class QwenAnswerTrial implements AutoCloseable {
    static final String FROZEN = "9969acc19d88fc4b529e92f45f5a0e73d835cc5fab0dfef3a4e1cba0da5c324e";
    static final long CAP = 10_000_000L;
    private static final long ATTEMPT = 1024 * 200L + 96 * 800L;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Connection anchor;
    private final RecipeDatabase db;
    private final RecipeAnswerLedger ledger;
    private final RecipeBudget budget;
    private final String run;
    private final Clock clock;
    private final Path stop, parentStop;
    private final QwenGeneration generation;

    record Plan(String fingerprint, int requests, long reservedNano, int maxBytes) {}
    record Response(int status, String content) {
        @Override public String toString() { return "Response[status=" + status + "]"; }
    }

    interface Transport {
        Response send(String body) throws IOException, InterruptedException;
    }

    record Row(String id, List<Integer> expected, List<Integer> baseline, List<Integer> selected,
               List<Integer> citations, String outcome, int calls, int input, int output,
               long elapsedMs, long chargedOrHeldNano) {
        boolean correct() { return "PASS".equals(outcome); }
    }

    record Report(String phase, String fingerprint, boolean passed, int required, List<Row> rows,
                  long chargedOrHeldNano) {}

    // 编号不含菜谱标识。一次授权中各题、两轮的编号互不重叠。
    private static Map<Integer, String> candidates(Sample sample, int round, UUID runId) {
        int question = (sample.id().startsWith("D") ? 0 : 2) + Integer.parseInt(sample.id().substring(1));
        int base = 10_000 + Math.floorMod(runId.hashCode(), 350) * 250 + question * 20 + round * 5;
        var values = new LinkedHashMap<Integer, String>();
        for (int i = 0; i < sample.steps().size(); i++) values.put(base + i, sample.steps().get(i));
        return values;
    }

    static Plan plan() {
        var content = new StringBuilder(QwenAnswerCases.digest()).append('|').append(QwenEvidence.ENDPOINT)
                .append('|').append(ATTEMPT).append('|').append(CAP);
        int max = 0;
        int requests = 0;
        for (var row : QwenAnswerCases.all()) {
            for (int round = 1; round <= 2; round++) {
                var map = candidates(row, round, new UUID(0, 0));
                String body = QwenEvidence.body(row.action(), map, round == 2);
                max = Math.max(max, Recipe.bytes(body));
                content.append('|').append(Recipe.hash(body));
                requests++;
            }
        }
        if (requests != 20 || max + 128 > 1024 || requests * ATTEMPT > CAP)
            throw new IllegalStateException("预检超限");
        return new Plan(Recipe.hash(content.toString()), requests, requests * ATTEMPT, max);
    }

    QwenAnswerTrial(Path directory, UUID runId, Clock clock) throws Exception {
        this(directory, runId, clock, CAP);
    }

    QwenAnswerTrial(Path directory, UUID runId, Clock clock, long limit) throws Exception {
        this(directory,runId,clock,limit,null);
    }

    QwenAnswerTrial(Path directory, UUID runId, Clock clock, long limit, Path parentStop) throws Exception {
        this(directory,runId,clock,limit,parentStop,QwenGeneration.FLASH_37);
    }

    QwenAnswerTrial(Path directory,UUID runId,Clock clock,long limit,Path parentStop,QwenGeneration generation) throws Exception {
        this.generation=generation;
        this.parentStop = parentStop;
        this.run = runId.toString();
        this.clock = clock;
        Path root = Files.createDirectories(directory).toRealPath();
        stop = root.resolve("STOP");
        Path file = root.resolve("trials");
        if (file.toString().contains(";") || Files.isSymbolicLink(root.resolve("trials.mv.db")))
            throw new IllegalArgumentException("隔离目录无效");
        var ds = new DriverManagerDataSource("jdbc:h2:file:" + file
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;TRACE_LEVEL_FILE=0");
        anchor = ds.getConnection();
        try {
            db = new RecipeDatabase(ds);
            new ResourceDatabasePopulator(new FileSystemResource("sql/V102__recipe_knowledge.sql"),
                    new FileSystemResource("sql/V106__recipe_answer_attempt.sql")).execute(ds);
            // 本地内存兼容库不执行 V105 的动态建表语句，仅补齐记账所需字段。
            db.sql.execute("alter table recipe_charge add column if not exists cancelled boolean default false not null");
            db.sql.execute("create table if not exists sys_switch_log(id bigint auto_increment primary key,switch_key varchar(96),enabled int)");
            db.sql.execute("create table if not exists sys_switch(switch_key varchar(96) primary key,enabled int)");
            var options = new RecipeOptions();
            options.enabled = true;
            options.isolated = true;
            options.key = "isolated-transport-only";
            options.rate = 150;
            options.monthly = BigDecimal.valueOf(limit, 9);
            options.daily = options.monthly;
            budget = new RecipeBudget(db, options, clock, new LocalGuard(), since -> BigDecimal.ZERO, null);
            ledger = new RecipeAnswerLedger(db, budget, clock, generation);
        } catch (Exception ex) {
            anchor.close();
            throw ex;
        }
    }

    /** 该库不连接旧模型日志，不写线上配置。 */
    private static final class LocalGuard implements AiGuardConfigRepository {
        public Map<String, String> loadAll() { return Map.of(); }
        public void saveAll(List<Change> changes, Long id, String name, LocalDateTime at) {
            throw new UnsupportedOperationException();
        }
        public List<ChangeLog> recentLogs(int limit) { return List.of(); }
    }

    void approve(String fingerprint) {
        if (!FROZEN.equals(fingerprint) || !FROZEN.equals(plan().fingerprint()))
            throw new IllegalArgumentException("清单不符");
        register(fingerprint);
    }

    RecipeDatabase database() { return db; }
    RecipeAnswerLedger ledger() { return ledger; }

    void registerJoint(String fingerprint) {
        if (!QwenJointTrial.FROZEN.equals(fingerprint) || !QwenJointTrial.plan().fingerprint().equals(fingerprint))
            throw new IllegalArgumentException("联合验证清单不符");
        register(fingerprint);
    }

    QwenGeneration generation() { return generation; }

    void registerComparison(String hash) {
        if (generation==QwenGeneration.FLASH_38) {
            long limit=QwenPromptComparison.flash38Limit(hash);
            if (limit<=0 || budget.limit()!=limit)
                throw new IllegalArgumentException("选证版本或费用不符");
            register(hash);
            return;
        }
        if (!Set.of(QwenPromptComparison.FROZEN, QwenPromptComparison.HOLDOUT_HASH,
                QwenPromptComparison.SCOPE_HASH, QwenPromptComparison.STEP_HASH,
                QwenPromptComparison.ALIGNED_HASH, QwenPromptComparison.STRICT_HASH,
                QwenPromptComparison.RANGE_HASH, QwenPromptComparison.NUMBERED_HASH, QwenPromptComparison.POLARITY_HASH, QwenPromptComparison.LITERAL_HASH, QwenPromptComparison.OPPOSITION_HASH,
                QwenPromptComparison.TIMING_HASH, QwenPromptComparison.VESSEL_HASH, QwenPromptComparison.CONSTRAINT_HASH,
                QwenPromptComparison.FIXED_HASH,
                QwenPromptComparison.QUOTES_HASH, QwenPromptComparison.CONTRAST_HASH).contains(hash)) throw new IllegalArgumentException();
        register(hash);
    }

    void registerProbe() {
        register(QwenProbe.FROZEN);
    }

    private void register(String fingerprint) {
        db.fresh(() -> {
            if (db.sql.queryForObject("select count(*) from recipe_eval", Integer.class) != 0)
                throw new IllegalStateException("本库已接受过授权");
            long expires = clock.millis() + Duration.ofMinutes(30).toMillis();
            db.sql.update("insert into recipe_eval(id,operator_id,fingerprint,expires_at,status) values(?,0,?,?,'APPROVED')",
                    run, fingerprint, expires);
            db.sql.update("insert into sys_switch values('agent.chat.enabled.mp',1),('ai.master.enabled.mp',1)");
            db.sql.update("insert into recipe_cloud_grant values ('EVAL',0,?),('ANSWER_EVAL',0,?)", expires, expires);
            return true;
        });
    }

    void disable() {
        db.sql.update("update sys_switch set enabled=0 where switch_key='ai.master.enabled.mp'");
    }

    boolean enabled() {
        if (!Files.notExists(stop, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || (parentStop!=null && !Files.notExists(parentStop, java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
            disable();
            return false;
        }
        return ledger.allowed();
    }

    long total() {
        return db.sql.queryForObject("select coalesce(sum(spent+reserved),0) from recipe_month", Long.class);
    }

    private void claim(String phase, int count) {
        if (!Set.of("DEV", "HOLDOUT").contains(phase)) throw new IllegalArgumentException("阶段无效");
        boolean dev = phase.equals("DEV");
        var plan = plan();
        long maximum = count * 2L * ATTEMPT;
        if (!plan.fingerprint().equals(FROZEN) || !enabled() || !budget.fits(maximum)
                || total() > CAP - maximum) throw new IllegalStateException("未获许可或额度不足");
        db.fresh(() -> {
            if (db.sql.queryForObject("select count(*) from recipe_charge where actual is null", Integer.class) != 0)
                throw new IllegalStateException("存在未决费用");
            if (!dev && db.sql.queryForObject("""
                    select count(distinct a.question_id) from recipe_answer_attempt a
                    join recipe_charge c on a.attempt=c.attempt
                    where a.run_id=? and a.phase='DEV' and a.state='SETTLED' and c.actual is not null
                    """, Integer.class, run) != 2) throw new IllegalStateException("开发组未完整结算");
            int claimed = db.sql.update("""
                    update recipe_eval set status=? where id=? and fingerprint=? and status=? and expires_at>?
                    """, phase + "_RUNNING", run, FROZEN, dev ? "APPROVED" : "DEV_PASS", clock.millis());
            if (claimed != 1) throw new IllegalStateException("授权不存在、已使用或已过期");
            return true;
        });
    }

    Report execute(String phase, Transport transport) throws Exception {
        Objects.requireNonNull(transport);
        var rows = QwenAnswerCases.all().stream()
                .filter(s -> s.id().startsWith("DEV".equals(phase) ? "D" : "H")).toList();
        claim(phase, rows.size());
        var results = new ArrayList<Row>();
        for (var sample : rows) {
            var row = evaluate(phase, sample, transport);
            results.add(row);
            if (!row.correct() && (phase.equals("DEV") || !"MISMATCH".equals(row.outcome()))) break;
        }
        boolean passed = results.size() == rows.size() && results.stream().allMatch(Row::correct)
                && enabled();
        var report = new Report(phase, FROZEN, passed, rows.size(), List.copyOf(results), total());
        if (db.sql.update("update recipe_eval set status=?,report=? where id=? and status=?",
                phase + (passed ? "_PASS" : "_FAILED"), JSON.writeValueAsString(report), run, phase + "_RUNNING") != 1)
            throw new IllegalStateException("结果未登记");
        return report;
    }

    private Row evaluate(String phase, Sample row, Transport transport) {
        long start = System.nanoTime();
        String outcome = "BLOCKED";
        List<Integer> selected = List.of(), citations = List.of();
        int sent = 0, in = 0, out = 0;
        long cost = 0;
        String hash = Recipe.hash(FROZEN + "/" + row.id());
        for (int round = 1; round <= 2; round++) {
            var candidates = candidates(row, round, UUID.fromString(run));
            String body = QwenEvidence.body(row.action(), candidates, round == 2);
            if (!FROZEN.equals(plan().fingerprint()) || !enabled()) break;
            var ticket = ledger.reserve(run, phase, row.id(), round, hash);
            if (ticket == null) break;
            if (!Files.notExists(stop, java.nio.file.LinkOption.NOFOLLOW_LINKS)) disable();
            if (!ledger.begin(ticket)) break;
            sent++;
            cost += ATTEMPT;
            QwenEvidence.Reply reply;
            try {
                var response = transport.send(body);
                reply = QwenEvidence.parse(response.status(), response.content(), candidates.keySet());
            } catch (Exception error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                ledger.settle(ticket, -1, -1);
                outcome = "UNKNOWN";
                break;
            }
            if (!ledger.settle(ticket, reply.input(), reply.output())) {
                outcome = "UNKNOWN";
                break;
            }
            in += reply.input();
            out += reply.output();
            cost += 200L * reply.input() + 800L * reply.output() - ATTEMPT;
            if (!ledger.deliverable(ticket) || !enabled()) {
                outcome = "PAUSED";
                break;
            }
            if (reply.ids() == null) {
                outcome = "INVALID";
                if (round == 1 && reply.correctable()) continue;
                break;
            }
            var ids = List.copyOf(candidates.keySet());
            selected = reply.ids().stream().map(id -> ids.indexOf(id) + 1).sorted().toList();
            citations = cite(row.action(), row.steps(), selected);
            // 只有这里的对照环节接触期望，禁止把标准答案写入提示或补查。
            outcome = !citations.equals(selected) ? "UNSUPPORTED"
                    : selected.equals(row.expected()) ? "PASS" : "MISMATCH";
            break;
        }
        return new Row(row.id(), row.expected(), QwenAnswerCases.baseline(row), selected, citations, outcome,
                sent, in, out, Duration.ofNanos(System.nanoTime() - start).toMillis(), cost);
    }

    static List<Integer> cite(String action, List<String> steps, List<Integer> selection) {
        if (selection == null || selection.isEmpty() || steps == null || action == null
                || selection.size() > steps.size() || new HashSet<>(selection).size() != selection.size())
            return List.of();
        var source = new ArrayList<Recipe.Step>();
        for (String step : steps) source.add(new Recipe.Step(source.size() + 1, 1, step));
        Recipe snapshot = new Recipe(1, null, "合成评测", 1, 10, List.of(), List.of(), source);
        var cited = new ArrayList<Integer>();
        for (Integer position : selection) {
            if (position == null || position < 1 || position > steps.size()) return List.of();
            String raw = steps.get(position - 1);
            var result = RecipeLookup.extract(snapshot, null, position);
            if (result.status() != RecipeLookup.Status.FOUND || result.evidence().size() != 1)
                return List.of();
            var e = result.evidence().get(0);
            if (e.dishId() != snapshot.id() || !e.digest().equals(snapshot.digest())
                    || !e.field().equals("step/" + position) || !e.value().equals(raw)
                    || !e.spans().equals(List.of(new Recipe.Span(position - 1, 0, raw.length()))))
                return List.of();
            // 原文位置与动作分别核验。保留的子集仅供诊断，任何删减都会导致该题失败。
            if (QwenActionEvidence.supports(action, e.value())) cited.add(position);
        }
        return List.copyOf(cited);
    }

    @Override public void close() throws java.sql.SQLException {
        anchor.close();
    }
}
