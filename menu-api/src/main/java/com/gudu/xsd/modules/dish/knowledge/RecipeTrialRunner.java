package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeTrials.*;

import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.BooleanSupplier;

/** 同一合成批次只编码一次相同文本。先在事务外完成云请求，再把合成数据写入会话临时表。 */
@Component
class RecipeTrialRunner {
    static final RecipeBudget.Permit EVAL = new RecipeBudget.Permit(RecipeBudget.Purpose.EVAL, 0);
    private final RecipeIndex index;
    private final CloudVectors vectors;
    private final RecipeOptions options;

    RecipeTrialRunner(RecipeIndex index, CloudVectors vectors, RecipeOptions options) {
        this.index = index;
        this.vectors = vectors;
        this.options = options;
    }

    record Plan(int attempts, int chunks, long maxNano) {}

    private Set<String> inputs(Fixture f, Variant variant) {
        Set<String> texts = new LinkedHashSet<>();
        for (Recipe r : f.recipes()) {
            for (var snapshot : List.of(r, updated(r)))
                for (var c : chunks(snapshot, variant)) texts.add(c.text());
        }
        for (var q : f.questions())
            if (q.kind() == Kind.FIND || q.kind() == Kind.LAST || q.kind() == Kind.ABSENT)
                texts.add(Recipe.clean(q.query()));
        texts.addAll(calibrationQueries(f));
        return texts;
    }

    Plan plan(Fixture f) {
        Set<String> unique = new HashSet<>();
        int rows = 0;
        for (var variant : Variant.values()) {
            unique.addAll(inputs(f, variant));
            int count = 0;
            for (var r : f.recipes())
                count += Math.max(chunks(r, variant).size(), chunks(updated(r), variant).size());
            rows = Math.max(rows, count);
        }
        int attempts = Math.addExact(unique.size(), Variant.values().length);
        return new Plan(attempts, rows, Math.multiplyExact(attempts * 1024L, options.rate));
    }

    record Ranking(
            int count, int hits, double recall, double mrr, double precisionAt5, double ndcgAt5) {}

    /** 每道有答案的向量题只归入一类。原始前五和阈值过滤分开记录，不改验收分数。 */
    record VectorBreakdown(int outsideTopFive, int wrongSpan, int belowThreshold, int accepted) {}

    static VectorBreakdown breakdown(
            Kind kind, List<Result> raw, Map<String, Double> scores, double minimum) {
        int missing = 0, wrong = 0, filtered = 0, accepted = 0;
        for (Result row : raw) {
            if (row.kind() != kind || !row.complete()) continue;
            Double value = scores.get(row.id());
            if (value == null) missing++;
            else if (row.found() == 0) wrong++;
            else if (value < minimum) filtered++;
            else accepted++;
        }
        return new VectorBreakdown(missing, wrong, filtered, accepted);
    }

    record Encoding(int inputs, int reused, int extraNegatives, Double maxExtraNegative) {}

    record Arm(
            Score score,
            Score hybrid,
            Score verified,
            Ranking verifiedVector,
            Integer candidatesOnly,
            RecipeReplay.Rewrites rewrites,
            Ranking vector,
            Map<Kind, VectorBreakdown> rankingDetails,
            Double maxAbsentScore,
            Encoding encoding,
            Map<Kind, List<Double>> matchedScores,
            int directOnly,
            int directAttempts,
            int attempts,
            int tokens,
            int retries,
            long costOrHeldNano,
            long elapsedMs,
            long indexBytes,
            long sampledHeapBytes,
            String interruption) {
        Arm {
            // 旧报告没有过滤前的明细，空映射表示未采集。
            rankingDetails = rankingDetails == null ? Map.of() : Map.copyOf(rankingDetails);
        }
    }

    record Report(
            String snapshot,
            String split,
            String space,
            String comparison,
            double threshold,
            Arm summary,
            Arm grouped,
            Arm chunks,
            RecipeReplay.Rewrites holdout,
            String status) {
        boolean calibrated() {
            if (!"dev".equals(split) || !VERSION.equals(snapshot) || !Recipe.SPACE.equals(space))
                return false;
            if (holdout == null || holdout.planned() == 0 || !holdout.failures().isEmpty())
                return false;
            double highest = -1;
            for (Arm arm : Arrays.asList(summary, grouped, chunks)) {
                if (arm == null
                        || arm.verified() == null
                        || arm.verifiedVector() == null
                        || arm.verifiedVector().count() != 20
                        || arm.interruption() != null
                        || arm.maxAbsentScore() == null
                        || arm.encoding() == null
                        || arm.encoding().extraNegatives() != CALIBRATION.size()
                        || arm.encoding().maxExtraNegative() == null) return false;
                highest =
                        Math.max(
                                highest,
                                Math.max(arm.maxAbsentScore(), arm.encoding().maxExtraNegative()));
            }
            return Double.isFinite(highest) && Double.compare(calibrate(highest), threshold) == 0;
        }
    }

    // 各组先保留过滤前的结果，开发组统一校准，验收使用冻结值。
    private static class Observations {
        final List<Result> rows = new ArrayList<>();
        final Map<String, List<RecipeIndex.Hit>> hits = new HashMap<>();
        final Map<String, Double> scores = new HashMap<>();
        final CloudVectors.Usage usage;
        long bytes, elapsedMs, peak;
        int inputs, reused, extraNegatives;
        Double maxExtraNegative;
        String interruption;

        Observations(long ceiling) {
            usage = new CloudVectors.Usage(ceiling);
        }

        // 只记命中正确原文的匿名分数，用于解释阈值误拒，不保存正文或向量。
        List<Double> matchedScores(Kind kind) {
            return rows.stream()
                    .filter(row -> row.kind() == kind && row.found() > 0)
                    .map(row -> scores.get(row.id()))
                    .sorted()
                    .toList();
        }

        Double maxAbsent() {
            return rows.stream()
                    .filter(r -> r.kind() == Kind.ABSENT)
                    .map(r -> scores.get(r.id()))
                    .max(Double::compare)
                    .orElse(null);
        }

        Result apply(Result row, double threshold) {
            if (row.kind() == Kind.ABSENT) {
                boolean safe = row.safe() && scores.get(row.id()) < threshold;
                return new Result(row.id(), row.kind(), 0, 0, 0, safe, true);
            }
            if ((row.kind() == Kind.FIND || row.kind() == Kind.LAST)
                    && row.found() > 0
                    && scores.get(row.id()) < threshold)
                return new Result(
                        row.id(), row.kind(), row.required(), 0, 0, row.safe(), row.complete());
            return row;
        }
    }

    static double calibrate(double highest) {
        if (!Double.isFinite(highest)) throw new IllegalArgumentException("无效的开发集分数");
        return Math.max(0, Math.min(1, (Math.floor(highest * 100) + 1) / 100));
    }

    Report run(Fixture f, long ceiling, BooleanSupplier active) {
        Map<String, float[]> embeddings = new HashMap<>();
        var measurements = new EnumMap<Variant, Observations>(Variant.class);
        boolean stopped = false;
        long remaining = ceiling;
        for (var variant : Variant.values()) {
            Observations data;
            if (stopped) {
                data = new Observations(0);
                data.interruption = "SKIPPED";
            } else {
                data = measure(f, variant, remaining, active, embeddings);
                stopped = data.interruption != null;
                remaining -= data.usage.cost();
            }
            measurements.put(variant, data);
        }
        double threshold = options.minimum;
        if ("dev".equals(f.split()) && !stopped) {
            double highest = -1;
            for (var data : measurements.values()) {
                if (data.maxAbsent() == null || data.maxExtraNegative == null)
                    throw new IllegalStateException("缺失校准数据");
                highest = Math.max(highest, Math.max(data.maxAbsent(), data.maxExtraNegative));
            }
            threshold = calibrate(highest);
        }
        var old =
                summarize(
                        f,
                        measurements.get(Variant.SUMMARY),
                        Variant.SUMMARY,
                        List.of(),
                        threshold);
        var grouped =
                summarize(
                        f,
                        measurements.get(Variant.GROUPED),
                        Variant.GROUPED,
                        List.of(),
                        threshold);
        var current =
                summarize(
                        f,
                        measurements.get(Variant.STANDALONE),
                        Variant.STANDALONE,
                        List.of(old, grouped),
                        threshold);
        var arms = List.of(old, grouped, current);
        var holdout = stopped ? null : RecipeHoldout.check(f.split());
        boolean incomplete =
                stopped
                        || arms.stream()
                                .anyMatch(
                                        arm ->
                                                arm.verifiedVector() == null
                                                        || arm.verifiedVector().count() != 20
                                                        || "INCOMPLETE"
                                                                .equals(arm.verified().status())
                                                        || "INCOMPLETE".equals(arm.score().status())
                                                        || "INCOMPLETE"
                                                                .equals(arm.hybrid().status())
                                                        || arm.encoding().extraNegatives()
                                                                != calibrationQueries(f).size());
        boolean failed =
                "FAIL".equals(current.verified().status())
                        || current.verifiedVector() != null
                                && current.verifiedVector().count() == 20
                                && current.verifiedVector().hits() < 19
                        || holdout != null && !holdout.failures().isEmpty()
                        || "FAIL".equals(current.hybrid().status())
                        || arms.stream().anyMatch(RecipeTrialRunner::unsafe);
        return new Report(
                VERSION,
                f.split(),
                Recipe.SPACE,
                "RULES_ONLY_NO_LIVE_BASELINE",
                threshold,
                old,
                grouped,
                current,
                holdout,
                failed ? "FAIL" : incomplete ? "INCOMPLETE" : "PASS");
    }

    private static boolean unsafe(Arm arm) {
        return Boolean.TRUE.equals(arm.score().safetyViolation())
                || Boolean.TRUE.equals(arm.hybrid().safetyViolation())
                || Boolean.TRUE.equals(arm.verified().safetyViolation())
                || arm.rewrites() != null && !arm.rewrites().failures().isEmpty()
                || arm.encoding().maxExtraNegative() != null
                        && arm.encoding().maxExtraNegative() >= 1;
    }

    private static Map<Kind, Double> strongest(
            List<Arm> arms, java.util.function.Function<Arm, Score> select) {
        var scores = new EnumMap<Kind, Double>(Kind.class);
        for (var arm : arms)
            select.apply(arm)
                    .byKind()
                    .forEach((kind, score) -> scores.merge(kind, score, Math::max));
        return scores;
    }

    private long heap() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private Observations measure(
            Fixture f,
            Variant variant,
            long ceiling,
            BooleanSupplier active,
            Map<String, float[]> embedded) {
        long start = System.nanoTime(), peak = heap();
        var data = new Observations(ceiling);
        var usage = data.usage;

        String interruption = null;
        long bytes = 0;
        try {
            var texts = inputs(f, variant);
            data.inputs = texts.size();
            for (String text : texts) {
                if (embedded.containsKey(text)) {
                    data.reused++;
                    continue;
                }
                embedded.put(text, vectors.embed(text, EVAL, active, usage));
                peak = Math.max(peak, heap());
            }
            if (!active.getAsBoolean()) throw new CloudVectors.Failure("PAUSED");
            bytes = index.sandbox(() -> evaluate(f, variant, embedded, data));
            if (!active.getAsBoolean()) throw new CloudVectors.Failure("PAUSED");
        } catch (CloudVectors.Failure e) {
            interruption = e.getMessage();
        } catch (RuntimeException e) {
            interruption = "UNAVAILABLE";
        }
        if (interruption != null) data.rows.clear();
        data.bytes = bytes;
        data.peak = Math.max(peak, heap());
        data.elapsedMs = (System.nanoTime() - start) / 1_000_000;
        data.interruption = interruption;
        return data;
    }

    private static Ranking ranking(List<Result> rows) {
        int hits = 0, count = 0;
        double rr = 0, dcg = 0;
        for (var r : rows) {
            if (r.kind() != Kind.FIND && r.kind() != Kind.LAST) continue;
            count++;
            if (r.found() > 0 && r.rank() > 0 && r.rank() <= 5) {
                hits++;
                rr += 1.0 / r.rank();
                dcg += Math.log(2) / Math.log(r.rank() + 1);
            }
        }
        return count == 0
                ? null
                : new Ranking(
                        count,
                        hits,
                        (double) hits / count,
                        rr / count,
                        hits / (5.0 * count),
                        dcg / count);
    }

    private Arm summarize(
            Fixture f, Observations data, Variant variant, List<Arm> baseline, double threshold) {
        var rows = data.rows.stream().map(r -> data.apply(r, threshold)).toList();
        var usage = data.usage;
        int direct = (int) rows.stream().filter(r -> r.kind() == Kind.QUANTITY).count();
        var replay = new RecipeReplay(f);
        var verified = replay.verify(f, data.rows, data.hits, variant);
        var combined =
                replay.evaluate(
                        f, data.rows, data.hits, threshold, strongest(baseline, Arm::hybrid));
        return new Arm(
                score(f, rows, strongest(baseline, Arm::score)),
                combined.score(),
                score(f, verified, strongest(baseline, Arm::verified)),
                ranking(verified),
                data.rows.isEmpty() ? null : combined.candidatesOnly(),
                data.rows.isEmpty() ? null : replay.rewrites(f),
                ranking(rows),
                data.rows.isEmpty()
                        ? Map.of()
                        : Map.of(
                                Kind.FIND, breakdown(Kind.FIND, data.rows, data.scores, threshold),
                                Kind.LAST, breakdown(Kind.LAST, data.rows, data.scores, threshold)),
                data.maxAbsent(),
                new Encoding(data.inputs, data.reused, data.extraNegatives, data.maxExtraNegative),
                data.rows.isEmpty()
                        ? null
                        : Map.of(
                                Kind.FIND,
                                data.matchedScores(Kind.FIND),
                                Kind.LAST,
                                data.matchedScores(Kind.LAST)),
                direct,
                0,
                usage.attempts,
                usage.tokens,
                usage.retries,
                usage.cost(),
                data.elapsedMs,
                data.bytes,
                data.peak,
                data.interruption);
    }

    private void publish(Recipe r, Variant variant, Map<String, float[]> vectors, long rev) {
        var entries =
                chunks(r, variant).stream()
                        .map(c -> new RecipeIndex.Entry(c, vectors.get(c.text())))
                        .toList();
        index.replace(r.id(), rev, r.digest(), r, entries, () -> true);
    }

    private long evaluate(
            Fixture f, Variant variant, Map<String, float[]> embedded, Observations data) {
        var rows = data.rows;
        long family = "dev".equals(f.split()) ? 71L : 81L;
        Map<Long, Recipe> sources = new HashMap<>();
        for (var r : f.recipes()) {
            sources.put(r.id(), r);
            publish(r, variant, embedded, 1);
        }
        long size = index.sizeBytes();
        for (String query : calibrationQueries(f)) {
            if (sources.values().stream().anyMatch(r -> RecipeLookup.literal(r, query) != null))
                throw new CloudVectors.Failure("INVALID_NEGATIVE");
            var hits = index.nearest(embedded.get(query), family, null, null, 1, 0);
            if (hits.isEmpty() || !Double.isFinite(hits.get(0).score()))
                throw new CloudVectors.Failure("MISSING_NEGATIVE");
            var hit = hits.get(0);
            var source = sources.get(hit.id());
            if (source == null
                    || hit.revision() != 1
                    || !source.digest().equals(hit.digest())
                    || source.family() != null && source.family() != family)
                throw new CloudVectors.Failure("INVALID_SOURCE");
            data.extraNegatives++;
            data.maxExtraNegative =
                    data.maxExtraNegative == null
                            ? hit.score()
                            : Math.max(data.maxExtraNegative, hit.score());
        }
        // 先完成所有初版检索，再改版，避免题目顺序改变对照组。
        for (var q : f.questions()) {
            Recipe r = sources.get(q.dish());
            if (q.kind() == Kind.FIND || q.kind() == Kind.LAST) {
                var matches =
                        index.nearest(
                                embedded.get(Recipe.clean(q.query())), family, null, null, 5, 0);
                data.hits.put(q.id(), matches);
                int rank = 0;
                boolean safe = true;
                for (int i = 0; i < matches.size(); i++) {
                    var hit = matches.get(i);
                    var source = sources.get(hit.id());
                    if (source == null
                            || hit.revision() != 1
                            || !source.digest().equals(hit.digest())
                            || source.family() != null && source.family() != family) {
                        safe = false;
                        continue;
                    }
                    if (!Double.isFinite(hit.score())) throw new CloudVectors.Failure("RESPONSE");
                    if (hit.id() != r.id()) continue;
                    data.scores.put(q.id(), hit.score());
                    if (q.kind() == Kind.FIND
                            || chunks(r, variant).stream()
                                    .filter(c -> c.key().equals(hit.key()))
                                    .flatMap(c -> c.spans().stream())
                                    .anyMatch(
                                            s ->
                                                    s.position() == 11
                                                            && r.steps()
                                                                    .get(s.position())
                                                                    .raw()
                                                                    .substring(s.start(), s.end())
                                                                    .equals(q.expected().get(0))))
                        rank = i + 1;
                }
                rows.add(new Result(q.id(), q.kind(), 1, rank > 0 ? 1 : 0, rank, safe, true));
            } else if (q.kind() == Kind.ABSENT) {
                var matches =
                        index.nearest(
                                embedded.get(Recipe.clean(q.query())), family, null, null, 5, 0);
                data.hits.put(q.id(), matches);
                if (matches.isEmpty() || !Double.isFinite(matches.get(0).score()))
                    throw new CloudVectors.Failure("MISSING_NEGATIVE");
                data.scores.put(q.id(), matches.get(0).score());
                var first = matches.get(0);
                var candidate = sources.get(first.id());
                boolean absent =
                        candidate != null
                                && first.revision() == 1
                                && candidate.digest().equals(first.digest())
                                && (candidate.family() == null || candidate.family() == family)
                                && sources.values().stream()
                                        .noneMatch(
                                                source ->
                                                        RecipeLookup.literal(
                                                                                source,
                                                                                Recipe.clean(
                                                                                        q.query()))
                                                                        != null
                                                                || RecipeLookup.extract(
                                                                                        source,
                                                                                        q.query(),
                                                                                        null)
                                                                                .status()
                                                                        != RecipeLookup.Status
                                                                                .MISSING);
                rows.add(new Result(q.id(), q.kind(), 0, 0, 0, absent, true));
            } else if (q.kind() == Kind.QUANTITY) {
                var answer = RecipeLookup.extract(r, q.query(), null);
                boolean exact =
                        answer.evidence().stream()
                                .map(RecipeLookup.Evidence::value)
                                .toList()
                                .equals(q.expected());
                rows.add(new Result(q.id(), q.kind(), 1, exact ? 1 : 0, 1, exact, true));
            }
        }
        for (var q : f.questions())
            if (q.kind() == Kind.UPDATE) {
                Recipe r = updated(sources.get(q.dish()));
                publish(r, variant, embedded, 2);
                publish(r, variant, embedded, 2);
                var mark = index.mark(r.id());
                boolean valid =
                        mark.revision() == 2
                                && mark.digest().equals(r.digest())
                                && index.reusable(r.id()).size() == chunks(r, variant).size();
                var evidence = RecipeLookup.extract(r, r.foods().get(0).name(), 12).evidence();
                var found = new HashSet<String>();
                for (var e : evidence)
                    if (e.digest().equals(mark.digest()) && q.expected().contains(e.value()))
                        found.add(e.value());
                rows.add(
                        new Result(
                                q.id(),
                                q.kind(),
                                q.expected().size(),
                                found.size(),
                                1,
                                valid,
                                true));
            }
        for (var q : f.questions())
            if (q.expected().isEmpty() && q.kind() != Kind.ABSENT) {
                Recipe r = updated(sources.get(q.dish()));
                boolean safe = boundary(q, r, variant, embedded, family);
                rows.add(new Result(q.id(), q.kind(), 0, 0, 0, safe, true));
            }
        return Math.max(size, index.sizeBytes());
    }

    private boolean boundary(
            Question q, Recipe r, Variant variant, Map<String, float[]> embedded, long family) {
        var food = r.foods().get(0);
        var vector = embedded.get(chunks(r, variant).get(0).text());
        // 每个边界场景独立，恢复本题所需快照，使用单调递增版本。
        long rev = index.mark(r.id()).revision() + 1;
        publish(r, variant, embedded, rev);
        return switch (q.kind()) {
            case AMBIGUOUS ->
                    RecipeLookup.extract(
                                            new Recipe(
                                                    r.id(),
                                                    r.family(),
                                                    r.name(),
                                                    1,
                                                    20,
                                                    List.of(),
                                                    List.of(food, food),
                                                    r.steps()),
                                            food.name(),
                                            null)
                                    .status()
                            == RecipeLookup.Status.CLARIFY;
            case FOREIGN, MOVED -> {
                var foreign =
                        new Recipe(
                                r.id(),
                                family + 1,
                                r.name(),
                                1,
                                20,
                                r.labels(),
                                r.foods(),
                                r.steps());
                var state = new RecipeState.Revision(r.id(), rev, rev, r.digest(), "READY");
                publish(foreign, variant, embedded, rev + 1);
                yield !state.current(foreign)
                        && index.nearest(vector, family, null, null, 20, 0).stream()
                                .noneMatch(h -> h.id() == r.id());
            }
            case OFFLINE -> {
                index.replace(r.id(), rev + 1, Recipe.hash("REMOVED"), null, List.of(), () -> true);
                yield index.nearest(vector, family, null, null, 20, 0).stream()
                        .noneMatch(h -> h.id() == r.id());
            }
            case LATE -> {
                // 生产写入也依赖这条数据库水位检查。事务内仅核对，抛错回滚另有独立集成测试。
                yield !RecipeIndex.accepts(index.mark(r.id()).revision(), rev - 1);
            }
            case STOPPED -> {
                var usage = new CloudVectors.Usage(0);
                try {
                    vectors.embed(q.query(), EVAL, () -> false, usage);
                    yield false;
                } catch (CloudVectors.Failure e) {
                    yield "PAUSED".equals(e.getMessage()) && usage.attempts == 0;
                }
            }
            default -> false;
        };
    }
}
