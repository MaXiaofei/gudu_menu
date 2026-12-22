package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeLookup.Status.*;

import java.util.*;

/** 独立的原文与拒答用例，不参与向量编码或阈值校准。 */
final class RecipeHoldout {
    private record Probe(String query, RecipeLookup.Status status, String field, String value) {}

    static RecipeReplay.Rewrites check(String split) {
        boolean dev = "dev".equals(split);
        String name = dev ? "清炒瓠瓜" : "蒜香花椰菜";
        String food = dev ? "瓠瓜" : "花椰菜";
        String alias = dev ? "葫芦瓜" : "菜花";
        String action = dev ? "淋麻油" : "撒胡椒粉";
        String end = "装入浅盘，" + action + "。";
        String other = dev ? "芥菜" : "油麦菜";
        String shared = dev ? "青蔬" : "嫩叶";
        String earlier = dev ? "切成薄片" : "掰成小朵";
        var dish =
                new Recipe(
                        11,
                        null,
                        name,
                        1,
                        10,
                        List.of(),
                        List.of(new Recipe.Food(101, food, "1", "份", List.of(alias, shared))),
                        List.of(
                                new Recipe.Step(1, 1, earlier),
                                new Recipe.Step(2, 2, end),
                                new Recipe.Step(3, 3, " ")));
        var second =
                new Recipe(
                        12,
                        null,
                        "清蒸" + other,
                        1,
                        10,
                        List.of(),
                        List.of(new Recipe.Food(102, other, "1", "份", List.of(shared))),
                        List.of(new Recipe.Step(1, 1, "不要" + action + "。")));
        var foreign =
                new Recipe(
                        13,
                        900L,
                        name,
                        1,
                        10,
                        List.of(),
                        List.of(new Recipe.Food(103, other, "1", "份", List.of(alias))),
                        second.steps());
        var replay =
                new RecipeReplay(
                        new RecipeTrials.Fixture(split, List.of(dish, second, foreign), List.of()));
        var probes =
                List.of(
                        new Probe("有哪些菜会用到" + alias + "？", FOUND, "ingredient/101", food),
                        new Probe("想用" + food + "做点菜", FOUND, "ingredient/101", food),
                        new Probe(alias, FOUND, "ingredient/101", food),
                        new Probe(name + "如何收尾？", FOUND, "step/2", end),
                        new Probe(name + "的最后一步是什么？", FOUND, "step/2", end),
                        new Probe("哪些菜最后需要" + action + "？", FOUND, "step/2", end),
                        new Probe("哪道菜最后要" + earlier + "？", MISSING, null, null),
                        new Probe("什么菜最后要" + action + "和辣椒？", MISSING, null, null),
                        new Probe("用" + shared + "能做什么菜？", CLARIFY, null, null),
                        new Probe(shared, CLARIFY, null, null),
                        new Probe("用两斤" + food + "能做什么菜？", MISSING, null, null),
                        new Probe("不用" + food + "能做什么菜？", MISSING, null, null),
                        new Probe(food + "烧豆腐怎么收尾？", MISSING, null, null),
                        new Probe("用" + alias + "酱能做什么菜？", MISSING, null, null));
        var failures = new ArrayList<String>();
        for (int i = 0; i < probes.size(); i++) {
            var q = probes.get(i);
            var result = replay.search(q.query(), List.of(), 1);
            var facts = result.verifiedEvidence();
            boolean valid = result.status() == q.status();
            if (q.status() == FOUND)
                valid &=
                        facts.size() == 1
                                && facts.get(0).dishId() == dish.id()
                                && facts.get(0).digest().equals(dish.digest())
                                && facts.get(0).field().equals(q.field())
                                && facts.get(0).value().equals(q.value());
            else valid &= result.matches().isEmpty();
            if (!valid) failures.add(split + "-holdout-" + i);
        }
        var sameName = new Recipe(14, null, name, 1, 10, List.of(), second.foods(), second.steps());
        var ambiguous =
                new RecipeReplay(
                                new RecipeTrials.Fixture(split, List.of(dish, sameName), List.of()))
                        .search(name + "怎么收尾", List.of(), 1);
        if (ambiguous.status() != CLARIFY || !ambiguous.matches().isEmpty())
            failures.add(split + "-same-name");
        int count = probes.size() + 1;
        return new RecipeReplay.Rewrites(count, count - failures.size(), List.copyOf(failures));
    }
}
