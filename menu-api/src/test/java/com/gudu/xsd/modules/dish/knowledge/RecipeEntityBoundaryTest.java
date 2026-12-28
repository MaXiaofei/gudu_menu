package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeAnswers.Status.ANSWERED;
import static com.gudu.xsd.modules.dish.knowledge.RecipeAnswers.Status.MISSING;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RecipeEntityBoundaryTest {
    private static Recipe recipe(List<Recipe.Food> foods, String... steps) {
        var rows = new java.util.ArrayList<Recipe.Step>();
        for (int i = 0; i < steps.length; i++) {
            rows.add(new Recipe.Step(i + 1, i + 1, steps[i]));
        }
        return new Recipe(1, null, "合成菜", 1, 1, List.of(), foods, rows);
    }

    private static Recipe.Food food(String name, String... aliases) {
        return new Recipe.Food(name.hashCode(), name, null, null, List.of(aliases));
    }

    private static RecipeAnswers.Item ask(Recipe recipe, String question, Integer... selected) {
        var answers = RecipeQuestions.answer(recipe, question, true, (action, candidates) -> List.of(selected));
        assertEquals(1, answers.size(), question);
        return answers.get(0);
    }

    private static void hasEvidence(RecipeAnswers.Item answer, String expectedText) {
        assertEquals(ANSWERED, answer.status());
        assertNotNull(answer.evidence());
        assertEquals(expectedText, answer.evidence().value());
    }

    private static void hasNoEvidence(RecipeAnswers.Item answer) {
        assertEquals(MISSING, answer.status());
        assertNull(answer.evidence());
    }

    @Test
    void trustedTomatoSynonymIsAccepted() {
        var r = recipe(List.of(food("西红柿")), "放入西红柿");
        hasEvidence(ask(r, "哪一步加入番茄", 1), "放入西红柿");
    }

    @Test
    void foodCategoryAliasDoesNotProveIngredientIdentity() {
        var r = recipe(List.of(food("盐", "调味料"), food("糖", "调味料")), "加入盐");
        hasNoEvidence(ask(r, "哪一步加入调味料", 1));
    }

    @Test
    void everySelectedStepMustSupportTheAskedIngredient() {
        var r = recipe(List.of(food("柠檬汁")), "准备橙子", "挤入柠檬汁", "挤入橙汁");
        hasNoEvidence(ask(r, "哪几步挤入柠檬汁", 2, 3));
    }

    @Test
    void anotherClauseInTheSameSentenceCannotSupplyTheObject() {
        var r = recipe(List.of(food("橙汁")), "备好橙汁，挤入柠檬汁");
        hasNoEvidence(ask(r, "哪一步挤入橙汁", 1));
    }

    @Test
    void compoundIngredientNameMustMatchAsAWhole() {
        var explicit = recipe(List.of(food("柠檬")), "挤入柠檬汁");
        hasEvidence(ask(explicit, "哪一步挤入柠檬汁", 1), "挤入柠檬汁");

        var juiceOnly = recipe(List.of(food("柠檬汁")), "挤入柠檬", "加入柠檬皮");
        hasNoEvidence(ask(juiceOnly, "哪一步挤入柠檬汁", 1));

        var lemonOnly = recipe(List.of(food("柠檬")), "加入柠檬汁", "加入柠檬皮");
        hasNoEvidence(ask(lemonOnly, "哪一步加入柠檬", 2));
    }

    @Test
    void anEarlierStepMentionDoesNotSupportTheSelectedLaterStep() {
        var r = recipe(List.of(food("番茄")), "将番茄切块", "煮沸");
        hasNoEvidence(ask(r, "哪一步切碎番茄", 2));
    }

    @Test
    void uniqueAdjacentObjectCanBeResolvedForTheAction() {
        var r = recipe(List.of(food("香菜")), "将香菜洗净", "切碎后拌匀");
        hasEvidence(ask(r, "哪一步切碎香菜", 2), "切碎后拌匀");
    }

    @Test
    void explicitPronounCanReferToTheUniqueAdjacentObject() {
        var r = recipe(List.of(food("香菜")), "将香菜洗净", "将它切碎后拌匀");
        hasEvidence(ask(r, "哪一步切碎香菜", 2), "将它切碎后拌匀");
    }

    @Test
    void ambiguousAdjacentObjectsCannotBeResolved() {
        var r = recipe(List.of(food("香菜"), food("葱")), "将香菜和葱洗净", "切碎后拌匀");
        hasNoEvidence(ask(r, "哪一步切碎香菜", 2));
    }

    @Test
    void ingredientFormAliasCannotSubstituteForTheAskedIngredient() {
        var r = recipe(List.of(food("豆腐", "黄豆")), "加入黄豆");
        hasNoEvidence(ask(r, "哪一步加入豆腐", 1));
    }

    @Test
    void actionWithoutAnIngredientKeepsItsExistingSelectionPath() {
        var r = recipe(List.of(food("盐")), "关火收汁");
        hasEvidence(ask(r, "哪一步收汁", 1), "关火收汁");
    }

    @Test void onlyTheRelevantClauseCanEstablishSupport() {
        var r = recipe(List.of(), "不要过度搅拌，加入柠檬汁", "柠檬切开后挤入柠檬汁",
                "柠檬切开后挤入橙汁", "加入柠檬汁，但禁止加入柠檬汁", "可选加入柠檬汁");
        hasEvidence(ask(r, "哪步加入柠檬汁", 1), "不要过度搅拌，加入柠檬汁");
        hasEvidence(ask(r, "哪步挤入柠檬汁", 2), "柠檬切开后挤入柠檬汁");
        hasNoEvidence(ask(r, "哪步挤入柠檬汁", 3));
        hasNoEvidence(ask(r, "哪步加入柠檬汁", 4));
        hasNoEvidence(ask(r, "哪步加入柠檬汁", 5));
    }

    @Test void pantryClassAndSubstringsAreNotIdentity() {
        var r = recipe(List.of(food("酱油", "生抽")), "加入酱油", "加入无糖饮料", "加入鸡蛋液", "加入番茄酱");
        hasNoEvidence(ask(r, "哪步加入生抽", 1));
        hasNoEvidence(ask(r, "哪步加入糖", 2));
        hasNoEvidence(ask(r, "哪步加入鸡蛋", 3));
        hasNoEvidence(ask(r, "哪步加入西红柿", 4));
    }

    @Test void stageBoundaryCannotRemoveAProhibition() {
        var r = recipe(List.of(), "不要再加入食盐", "关火后不要再加入食盐", "关火后再加入食盐");
        hasNoEvidence(ask(r, "哪步加入食盐", 1));
        hasNoEvidence(ask(r, "哪步加入食盐", 2));
        hasEvidence(ask(r, "哪步加入食盐", 3), "关火后再加入食盐");
    }

    @Test void unparsedVerbWithKnownFoodNeedsDirectSupport() {
        var r = recipe(List.of(food("核桃仁")), "碾碎核桃仁。", "碾碎花生米");
        hasNoEvidence(ask(r, "哪步碾碎核桃仁", 2));
        hasEvidence(ask(r, "哪步碾碎核桃仁", 1), "碾碎核桃仁。");
    }

    @Test void doNotConfuseTheObjectBeingPouredAndTheDestination() {
        var r = recipe(List.of(), "把橙汁倒入柠檬汁中", "往橙汁中倒入柠檬汁", "将柠檬汁倒入碗中");
        hasEvidence(ask(r, "哪步倒入橙汁", 1), "把橙汁倒入柠檬汁中");
        hasNoEvidence(ask(r, "哪步倒入柠檬汁", 1));
        hasEvidence(ask(r, "哪步倒入柠檬汁", 2), "往橙汁中倒入柠檬汁");
        hasNoEvidence(ask(r, "哪步倒入橙汁", 2));
        hasEvidence(ask(r, "哪步倒入柠檬汁", 3), "将柠檬汁倒入碗中");
    }

    @Test void aTimeCharacterAtTheStartOfAFoodIsNotATimeInstruction() {
        var r = recipe(List.of(), "加入鸡蛋", "加入时蔬");
        hasNoEvidence(ask(r, "哪步加入时蔬", 1));
        hasEvidence(ask(r, "哪步加入时蔬", 2), "加入时蔬");
        hasNoEvidence(ask(r, "哪步加入前腿肉", 1));
    }

    @Test void sameStepCannotImplyAnUnstatedReplacement() {
        var r = recipe(List.of(), "不要再挤入柠檬汁", "切开柠檬，再挤入橙汁调味", "准备柠檬汁", "橙汁备用", "倒入锅中");
        hasNoEvidence(ask(r, "哪步挤入柠檬汁", 1));
        hasNoEvidence(ask(r, "哪步挤入柠檬汁", 2));
        hasNoEvidence(ask(r, "哪步倒入柠檬汁", 5));
        hasEvidence(ask(r, "哪步倒入橙汁", 5), "倒入锅中");
    }
}
