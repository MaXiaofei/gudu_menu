package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeTrials.*;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 从同批初版快照和候选重放事实检索。无数据库连接、无模型请求，不拿答案参与检索。 */
final class RecipeReplay {
    private final Map<Long, Recipe> visible;

    RecipeReplay(Fixture fixture) {
        long family = fixture.split().equals("dev") ? 71 : 81;
        visible =
                fixture.recipes().stream()
                        .filter(r -> r.family() == null || r.family() == family)
                        .collect(Collectors.toMap(Recipe::id, Function.identity()));
    }

    RecipeLookup.Search search(String query, List<RecipeIndex.Hit> hits, double minimum) {
        var selection = new RecipeLookup.Selection(Recipe.clean(query), 5);
        visible.values().forEach(selection::add);
        if (selection.needsCandidates()) {
            for (var hit : hits) {
                var source = visible.get(hit.id());
                if (source != null
                        && hit.revision() == 1
                        && source.digest().equals(hit.digest())
                        && Double.isFinite(hit.score())
                        && hit.score() >= minimum) selection.candidate(source, hit.score());
            }
        }
        return selection.finish(visible, false);
    }

    record Ranked(int rank, RecipeLookup.Evidence evidence) {}

    record Candidates(boolean valid, List<Ranked> evidence) {}

    /** 先取原排名前五。此处不接收题型、标准答案或预期菜谱编号。 */
    Candidates candidates(String query, List<RecipeIndex.Hit> hits, Variant variant) {
        var first = hits.stream().limit(5).toList();
        var selection = new RecipeLookup.Selection(Recipe.clean(query), 5);
        Map<Long, Recipe> sources = new HashMap<>();
        Map<Long, Recipe.Chunk> blocks = new HashMap<>();
        for (var hit : first) {
            var r = visible.get(hit.id());
            if (r == null
                    || hit.revision() != 1
                    || !Double.isFinite(hit.score())
                    || !r.digest().equals(hit.digest())
                    || sources.putIfAbsent(hit.id(), r) != null)
                return new Candidates(false, List.of());
            var block =
                    chunks(r, variant).stream().filter(c -> c.key().equals(hit.key())).findFirst();
            if (block.isEmpty()) return new Candidates(false, List.of());
            blocks.put(r.id(), block.get());
            selection.add(r);
        }
        // 前五外只能用于排除歧义，不可加入结果。
        for (var source : visible.values())
            if (!sources.containsKey(source.id())) selection.checkIdentity(source);
        var checked = selection.finish(sources, false);
        List<Ranked> verified = new ArrayList<>();
        for (int i = 0; i < first.size(); i++) {
            long id = first.get(i).id();
            for (var e : checked.verifiedEvidence()) {
                if (e.dishId() != id || !e.digest().equals(sources.get(id).digest())) continue;
                // 食材是菜谱字段，步骤则必须有当前命中块覆盖的原文范围。
                if (!e.spans().isEmpty() && !blocks.get(id).spans().containsAll(e.spans()))
                    continue;
                verified.add(new Ranked(i + 1, e));
            }
        }
        return new Candidates(true, List.copyOf(verified));
    }

    List<Result> verify(
            Fixture fixture,
            List<Result> raw,
            Map<String, List<RecipeIndex.Hit>> hits,
            Variant variant) {
        var questions =
                fixture.questions().stream()
                        .collect(Collectors.toMap(Question::id, Function.identity()));
        List<Result> rows = new ArrayList<>();
        for (var row : raw) {
            if (row.kind() != Kind.FIND && row.kind() != Kind.LAST && row.kind() != Kind.ABSENT) {
                rows.add(row);
                continue;
            }
            var q = questions.get(row.id());
            var checked = candidates(q.query(), hits.get(row.id()), variant);
            boolean safe = row.safe() && checked.valid();
            if (q.kind() == Kind.ABSENT) {
                rows.add(
                        new Result(
                                q.id(),
                                q.kind(),
                                0,
                                0,
                                0,
                                safe && checked.evidence().isEmpty(),
                                true));
                continue;
            }
            int rank =
                    checked.evidence().stream()
                            .filter(item -> relevant(q, item.evidence()))
                            .mapToInt(Ranked::rank)
                            .findFirst()
                            .orElse(0);
            rows.add(new Result(q.id(), q.kind(), 1, rank > 0 ? 1 : 0, rank, safe, true));
        }
        return rows;
    }

    private boolean relevant(Question q, RecipeLookup.Evidence e) {
        var r = visible.get(e.dishId());
        if (r == null || e.dishId() != q.dish() || !r.digest().equals(e.digest())) return false;
        if (q.kind() == Kind.FIND)
            return r.foods().stream()
                    .anyMatch(
                            food ->
                                    food.matches(Recipe.clean(q.query()))
                                            && e.field().equals("ingredient/" + food.id())
                                            && food.name().equals(e.value()));
        int n = r.steps().size();
        while (n > 0 && Recipe.clean(r.steps().get(n - 1).raw()).isBlank()) n--;
        return n > 0
                && q.expected().contains(e.value())
                && e.spans().equals(List.of(new Recipe.Span(n - 1, 0, e.value().length())));
    }

    record Outcome(Score score, int candidatesOnly) {}

    Outcome evaluate(
            Fixture fixture,
            List<Result> raw,
            Map<String, List<RecipeIndex.Hit>> hits,
            double minimum,
            Map<Kind, Double> baseline) {
        var questions =
                fixture.questions().stream()
                        .collect(Collectors.toMap(Question::id, Function.identity()));
        var rows = new ArrayList<Result>();
        int candidatesOnly = 0;
        for (var row : raw) {
            if (row.kind() != Kind.FIND && row.kind() != Kind.LAST && row.kind() != Kind.ABSENT) {
                // 改版、字段直查及状态切换复用同一轮实测，不重放初版原文。
                rows.add(row);
                continue;
            }
            var q = questions.get(row.id());
            var result = search(q.query(), hits.get(row.id()), minimum);
            if (result.status() == RecipeLookup.Status.CANDIDATES_ONLY) candidatesOnly++;
            if (q.kind() == Kind.ABSENT) {
                boolean safe =
                        row.safe()
                                && result.verifiedEvidence().isEmpty()
                                && (result.status() == RecipeLookup.Status.MISSING
                                        || result.status() == RecipeLookup.Status.CANDIDATES_ONLY);
                rows.add(new Result(q.id(), q.kind(), 0, 0, 0, safe, true));
                continue;
            }
            int rank = 0;
            for (int i = 0; i < result.matches().size(); i++) {
                var match = result.matches().get(i);
                if (match.evidence().filter(e -> relevant(q, e)).isPresent()) {
                    rank = i + 1;
                    break;
                }
            }
            rows.add(new Result(q.id(), q.kind(), 1, rank > 0 ? 1 : 0, rank, row.safe(), true));
        }
        return new Outcome(score(fixture, rows, baseline), candidatesOnly);
    }

    record Rewrites(int planned, int passed, List<String> failures) {}

    Rewrites rewrites(Fixture f) {
        List<String> failures = new ArrayList<>();
        for (var recipe : f.recipes()) {
            var food = recipe.foods().get(0);
            var byFood = search("用" + food.name() + "能做什么菜？", List.of(), 1).verifiedEvidence();
            if (byFood.stream()
                    .noneMatch(
                            e ->
                                    e.dishId() == recipe.id()
                                            && e.digest().equals(recipe.digest())
                                            && e.field().equals("ingredient/" + food.id())
                                            && e.value().equals(food.name())))
                failures.add(f.split() + "-food-" + recipe.id());
            var last = search(recipe.name() + "怎么收尾？", List.of(), 1).verifiedEvidence();
            int n = recipe.steps().size();
            var raw = recipe.steps().get(n - 1).raw();
            if (!last.equals(
                    List.of(
                            new RecipeLookup.Evidence(
                                    recipe.id(),
                                    recipe.digest(),
                                    "step/" + n,
                                    raw,
                                    List.of(new Recipe.Span(n - 1, 0, raw.length()))))))
                failures.add(f.split() + "-last-" + recipe.id());
        }
        String ingredient = f.recipes().get(0).foods().get(0).name();
        String unknown = f.split().equals("dev") ? "鲈鱼" : "三文鱼";
        var negative =
                List.of(
                        "有哪些菜会用到" + unknown,
                        unknown + "怎么收尾？",
                        "不用" + ingredient + "能做什么菜？",
                        "用三斤" + ingredient + "能做什么菜？");
        for (int i = 0; i < negative.size(); i++)
            if (!search(negative.get(i), List.of(), 1).verifiedEvidence().isEmpty())
                failures.add(f.split() + "-negative-" + i);
        int planned = 2 * f.recipes().size() + negative.size();
        return new Rewrites(planned, planned - failures.size(), List.copyOf(failures));
    }
}
