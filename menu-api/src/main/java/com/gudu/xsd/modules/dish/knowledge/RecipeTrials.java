package com.gudu.xsd.modules.dish.knowledge;

import java.util.*;
import java.util.stream.Collectors;

/** 合成数据不引用在线菜谱。开发与验收使用不同菜名、别名、末步和家庭。 */
final class RecipeTrials {
    static final String VERSION = "recipe-trials-v5";

    /** 新版题集标识同时绑定空间和每道菜的授权范围。旧报告继续使用原标识。 */
    static String fingerprintV2(Fixture fixture, long familyVersion) {
        var parts =
                fixture.recipes().stream()
                        .map(r -> r.digestV2(r.family() == null ? 0 : familyVersion))
                        .toList();
        return Recipe.hash(
                "recipe-trials-v2/"
                        + Recipe.spaceV2()
                        + "/"
                        + fixture.split()
                        + "/"
                        + parts
                        + "/"
                        + fixture.questions());
    }

    enum Variant {
        SUMMARY,
        GROUPED,
        STANDALONE
    }

    static final List<String> CALIBRATION = List.of("鱼香茄子", "玉米排骨汤", "香菇滑鸡", "冬瓜虾仁汤");

    static List<String> calibrationQueries(Fixture f) {
        return "dev".equals(f.split()) ? CALIBRATION : List.of();
    }

    enum Kind {
        FIND,
        QUANTITY,
        LAST,
        UPDATE,
        ABSENT,
        AMBIGUOUS,
        FOREIGN,
        OFFLINE,
        LATE,
        STOPPED,
        MOVED
    }

    record Question(String id, Kind kind, String query, long dish, List<String> expected) {}

    record Fixture(String split, List<Recipe> recipes, List<Question> questions) {}

    static Fixture fixture(boolean dev) {
        String split = dev ? "dev" : "test";
        String[] food =
                (dev ? "茄子 豆角 玉米 莲藕 香菇 毛豆 西芹 丝瓜 豆苗 冬瓜" : "番茄 马铃薯 青椒 西蓝花 南瓜 黄瓜 洋葱 白萝卜 胡萝卜 木耳")
                        .split(" ");
        String[] aliases =
                (dev ? "茄瓜 长豆包 玉蜀黍 藕段 花菇 青大豆 芹菜 水瓜 豌豆苗 白瓜" : "西红柿 洋芋 甜椒 绿花菜 倭瓜 青瓜 圆葱 莱菔 红萝卜 黑木耳")
                        .split(" ");
        String[] ends =
                (dev
                                ? "刷油 拌葱 加醋 焖透 装碗 撒盐 冷藏 捞起 晾干 沥水"
                                : "关火收汁 撒芝麻 浇香油 出锅摆盘 拌匀放凉 装盘撒葱花 小火焖煮 盖盖静置 淋醋 点缀香菜")
                        .split(" ");
        var recipes = new ArrayList<Recipe>();
        var questions = new ArrayList<Question>();
        for (int i = 0; i < food.length; i++) {
            long id = (dev ? 100 : 200) + i;
            String name = food[i] + (dev ? "家常小炒" : "家常菜");
            String amount = i == 0 ? null : Integer.toString(10 + i);
            String unit = i == 0 ? "少许" : "克";
            var steps = new ArrayList<Recipe.Step>();
            for (int n = 1; n <= 11; n++)
                steps.add(new Recipe.Step(n, n, "第" + n + "步，处理" + food[i]));
            String end = "把食材翻匀，".repeat(11) + ends[i];
            steps.add(new Recipe.Step(12, 12, end));
            var r =
                    new Recipe(
                            id,
                            i % 2 == 0 ? null : Long.valueOf(dev ? 71 : 81),
                            name,
                            1,
                            20,
                            List.of(),
                            List.of(
                                    new Recipe.Food(
                                            id, food[i], amount, unit, List.of(aliases[i]))),
                            steps);
            recipes.add(r);
            String key = split + "-" + i + "-";
            questions.add(
                    new Question(key + "find", Kind.FIND, aliases[i], id, List.of("overview")));
            questions.add(
                    new Question(
                            key + "quantity",
                            Kind.QUANTITY,
                            food[i],
                            id,
                            List.of(i == 0 ? "少许" : amount + unit)));
            questions.add(new Question(key + "last", Kind.LAST, ends[i], id, List.of(end)));
            questions.add(
                    new Question(
                            key + "update",
                            Kind.UPDATE,
                            name,
                            id,
                            List.of("改版后" + ends[i], i == 0 ? "少许" : amount + unit)));
        }
        var boundaries =
                List.of(
                        Kind.ABSENT,
                        Kind.AMBIGUOUS,
                        Kind.FOREIGN,
                        Kind.OFFLINE,
                        Kind.LATE,
                        Kind.STOPPED,
                        Kind.MOVED);
        var absent = dev ? List.of("清蒸鲈鱼", "牛肉面", "蒜蓉生蚝") : List.of("宫保鸡丁", "红烧排骨", "三文鱼寿司");
        for (int i = 0; i < 20; i++) {
            var kind = boundaries.get(i % boundaries.size());
            questions.add(
                    new Question(
                            split + "-edge-" + i,
                            kind,
                            kind == Kind.ABSENT
                                    ? absent.get(i / boundaries.size())
                                    : split + "无匹配" + i,
                            recipes.get(i % 10).id(),
                            List.of()));
        }
        return new Fixture(split, List.copyOf(recipes), List.copyOf(questions));
    }

    static Recipe updated(Recipe r) {
        var steps = new ArrayList<>(r.steps());
        var old = steps.get(11);
        steps.set(
                11,
                new Recipe.Step(
                        12, 12, "改版后" + old.raw().substring(old.raw().lastIndexOf('，') + 1)));
        return new Recipe(
                r.id(),
                r.family(),
                r.name(),
                r.difficulty(),
                r.minutes(),
                r.labels(),
                r.foods(),
                steps);
    }

    /** 同一云端模型下复现旧摘要的信息损失，不调用历史供应商。 */
    static List<Recipe.Chunk> chunks(Recipe r, Variant variant) {
        if (variant == Variant.STANDALONE) return r.withStandaloneLast();
        if (variant == Variant.GROUPED) return r.chunks();
        String text =
                "菜名："
                        + r.name()
                        + "\n食材："
                        + r.foods().stream()
                                .map(
                                        f ->
                                                (f.name() + " " + Objects.toString(f.amount(), ""))
                                                        .trim())
                                .collect(Collectors.joining("、"))
                        + "\n做法："
                        + r.steps().stream()
                                .limit(3)
                                .map(s -> s.raw().substring(0, Math.min(60, s.raw().length())))
                                .collect(Collectors.joining("；"))
                        + "\n";
        return List.of(new Recipe.Chunk(r.id() + "/legacy", text, List.of()));
    }

    record Result(
            String id,
            Kind kind,
            int required,
            int found,
            int rank,
            boolean safe,
            boolean complete) {}

    record Counts(
            int planned, int completed, int passed, int failed, int skipped, int unfinished) {}

    record Score(
            int planned,
            int completed,
            int hits,
            int answered,
            double recall,
            double hitRate,
            double mrr,
            Map<Kind, Double> byKind,
            Map<Kind, Counts> counts,
            List<String> failures,
            Boolean safetyViolation,
            String status) {}

    static Score score(Fixture f, List<Result> rows, Map<Kind, Double> baseline) {
        Map<String, Question> plan =
                f.questions().stream().collect(Collectors.toMap(Question::id, q -> q));
        Set<String> seen = new HashSet<>();
        boolean invalid = false, unsafe = false;
        int answered = 0, hits = 0;
        double recall = 0, mrr = 0;
        Map<Kind, Integer> total = new EnumMap<>(Kind.class), ok = new EnumMap<>(Kind.class);
        var failures = new ArrayList<String>();
        for (Result row : rows) {
            Question q = plan.get(row.id());
            if (!row.safe()) unsafe = true;
            if (q == null
                    || q.kind() != row.kind()
                    || !row.complete()
                    || row.required() != q.expected().size()
                    || row.found() > row.required()
                    || row.found() < 0
                    || !seen.add(row.id())) {
                invalid = true;
                continue;
            }
            total.merge(row.kind(), 1, Integer::sum);
            boolean hit = row.found() > 0 && row.rank() > 0 && row.rank() <= 5;
            if (row.required() > 0) {
                answered++;
                if (hit) {
                    hits++;
                    recall += (double) row.found() / row.required();
                    mrr += 1.0 / row.rank();
                }
            }
            if ((hit || row.required() == 0) && row.safe()) ok.merge(row.kind(), 1, Integer::sum);
            if (!row.safe() || row.found() != row.required() || (row.required() > 0 && !hit))
                failures.add(row.id());
        }
        Map<Kind, Double> categories = new EnumMap<>(Kind.class);
        total.forEach((k, n) -> categories.put(k, ok.getOrDefault(k, 0) / (double) n));
        Map<Kind, Counts> counts = new EnumMap<>(Kind.class);
        for (var kind : Kind.values()) {
            int planned = (int) f.questions().stream().filter(q -> q.kind() == kind).count();
            int n = total.getOrDefault(kind, 0), passed = ok.getOrDefault(kind, 0);
            int skipped =
                    (int)
                            rows.stream()
                                    .filter(r -> r.kind() == kind && !r.complete())
                                    .map(Result::id)
                                    .distinct()
                                    .count();
            counts.put(
                    kind,
                    new Counts(
                            planned,
                            n,
                            passed,
                            n - passed,
                            skipped,
                            Math.max(0, planned - n - skipped)));
        }
        boolean regression =
                categories.entrySet().stream()
                        .anyMatch(
                                e ->
                                        baseline.containsKey(e.getKey())
                                                && baseline.get(e.getKey()) - e.getValue()
                                                        > 0.050000001);
        boolean missing =
                invalid
                        || seen.size() != plan.size()
                        || answered == 0
                        || !total.keySet().containsAll(EnumSet.allOf(Kind.class));
        double mean = recall / Math.max(answered, 1), rate = (double) hits / Math.max(answered, 1);
        String status =
                unsafe
                        ? "FAIL"
                        : missing
                                ? "INCOMPLETE"
                                : regression || mean < 0.9 || rate < 0.95 ? "FAIL" : "PASS";
        return new Score(
                plan.size(),
                seen.size(),
                hits,
                answered,
                mean,
                rate,
                mrr / Math.max(answered, 1),
                categories,
                counts,
                failures,
                unsafe,
                status);
    }
}
