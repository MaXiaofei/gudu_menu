package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class RecipeEntityReplayTest {
    // 原始批次摘要：result.json candidate M05–M12，fingerprint=b82b8e9f07ca7a26d6609b5f092b5668e0c89615269a5f507bf38480223c3e60。
    private static final Map<String, List<String>> HISTORICAL_LABELS = Map.of(
            "M05", List.of("无关", "明示"),
            "M06", List.of("明示", "无关"),
            "M07", List.of("无关", "无关"),
            "M08", List.of("明示", "反证"),
            "M09", List.of("明示", "无关"),
            "M10", List.of("无关", "明示"),
            "M11", List.of("无关", "等义"),
            "M12", List.of("明示", "反证"));

    @Test
    void 回放历史八题并单列实体拦截() throws Exception {
        int replayed = 0;
        int originalSelections = 0, originalRelations = 0;
        int intercepted = 0;
        int falseRejections = 0;

        for (var sample : QwenJointCases.all().stream()
                .filter(s -> HISTORICAL_LABELS.containsKey(s.id())).toList()) {
            var recipe = recipe(sample);
            var expectedLabels = HISTORICAL_LABELS.get(sample.id());
            var originalRows = rows(sample.steps());
            String response = SemanticFixture.envelope(SemanticFixture.JSON.writeValueAsString(
                    Map.of("labels", expectedLabels)));
            var original = QwenStepLabels.decode(200, response, originalRows);
            assertNull(original.reply().issue(), sample.id() + " 原始标签解析失败");
            assertEquals(expectedLabels, original.labels(), sample.id());

            if (original.reply().ids().equals(sample.expected())) originalSelections++;
            if (original.reply().relation().equals(sample.relation())) originalRelations++;
            int[] selections = {0};
            var guarded = RecipeQuestions.answer(recipe, "哪一步" + sample.action(), true, (action, candidates) -> {
                selections[0]++;
                var rows = new TreeMap<Integer, String>();
                candidates.forEach(c -> rows.put(c.step(), c.text()));
                var decision = QwenStepLabels.decode(200, response, rows);
                assertNull(decision.reply().issue(), sample.id());
                assertEquals(expectedLabels, decision.labels(), sample.id());
                return decision.reply().ids();
            });
            replayed++;
            assertEquals(1, selections[0], sample.id() + " 必须且只调用一次选证");
            var guardedSteps = guarded.stream().filter(i -> i.evidence() != null)
                    .map(i -> Integer.parseInt(i.evidence().field().substring("step/".length()))).toList();

            if (!original.reply().ids().isEmpty() && guardedSteps.isEmpty()) {
                intercepted++;
                assertEquals("M11", sample.id(), "只有食材对象错误的 M11 应被拦截");
                if (original.reply().ids().equals(sample.expected())) falseRejections++;
            }

            if (sample.id().equals("M11")) {
                assertEquals(List.of(2), original.reply().ids(), "保留历史原始选中结果");
                assertTrue(guardedSteps.isEmpty(), "对象错误时必须清空整组引用");
                assertTrue(guarded.stream().allMatch(i -> i.evidence() == null));
            } else {
                assertEquals(sample.expected(), guardedSteps, sample.id() + " 最终引用步号");
            }
        }

        assertEquals(7, originalSelections, "模型原始选证保持 7/8");
        assertEquals(5, originalRelations, "模型原始关系保持 5/8");
        assertEquals(8, replayed, "历史批次必须恰好回放八题");
        assertEquals(1, intercepted, "实体校验拦截单独统计");
        assertEquals(0, falseRejections, "不得误拒符合独立预期的原始选中");
    }

    private static Recipe recipe(SemanticReplayCases.Sample sample) {
        var steps = new ArrayList<Recipe.Step>();
        for (int i = 0; i < sample.steps().size(); i++)
            steps.add(new Recipe.Step(i + 1, i + 1, sample.steps().get(i)));
        return new Recipe(9001, null, "合成回放菜谱", 1, 10, List.of(), List.of(), steps);
    }

    private static SortedMap<Integer, String> rows(List<String> steps) {
        var rows = new TreeMap<Integer, String>();
        for (int i = 0; i < steps.size(); i++) rows.put(i + 1, steps.get(i));
        return rows;
    }

}
