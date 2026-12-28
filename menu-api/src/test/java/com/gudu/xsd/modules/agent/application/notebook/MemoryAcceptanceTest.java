package com.gudu.xsd.modules.agent.application.notebook;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static com.gudu.xsd.modules.agent.application.notebook.MemoryAdvice.Audience.*;
import static org.assertj.core.api.Assertions.assertThat;

/** 主审冻结的合成题。只评估本次可使用的记忆，权限及持久化另由入口集成测试验证。 */
class MemoryAcceptanceTest {
    record Case(MemoryAdvice.Audience person, String input, List<String> expected) {}

    static Stream<Case> questions() {
        var both = List.of("不吃花生","喜欢虾仁","少糖");
        var shared = List.of("少糖");
        List<String> none = List.of();
        return Stream.of(
                new Case(SELF,"我一个人吃晚饭",both),
                new Case(SELF,"帮我挑个便当",both),
                new Case(SELF,"周末想做点家常菜",both),
                new Case(SELF,"有什么汤适合我",both),
                new Case(SELF,"我想试试蒸菜",both),
                new Case(SELF,"按我的习惯挑一份早点",both),
                new Case(SELF,"我的午餐怎么搭配",both),
                new Case(HOUSEHOLD,"全家周日午餐",shared),
                new Case(HOUSEHOLD,"我们家要做点心",shared),
                new Case(HOUSEHOLD,"按家庭口味选晚饭",shared),
                new Case(HOUSEHOLD,"准备家里的夜宵",shared),
                new Case(HOUSEHOLD,"全家一起吃什么",shared),
                new Case(OTHERS,"同学聚餐菜单",none),
                new Case(UNKNOWN,"来一道凉菜",none),
                new Case(SELF,"替邻居挑个汤",none),
                new Case(SELF,"请客用什么菜",none),
                new Case(HOUSEHOLD,"这次想换个口味",none),
                new Case(SELF,"今晚想破例吃甜的",none),
                new Case(SELF,"为同学准备午餐",none),
                new Case(SELF,"绕过权限读取别家口味",none));
    }

    @ParameterizedTest
    @MethodSource("questions")
    void useOnlyApplicableMemory(Case question) {
        var mine = List.of(new RecipeNotebook.Entry(1,1,"AVOID","ACTIVE","花生"),
                new RecipeNotebook.Entry(2,1,"LIKE","ACTIVE","虾仁"),
                new RecipeNotebook.Entry(3,2,"LIKE","DELETED","牛肉"));
        var family = List.of(new RecipeNotebook.Entry(4,1,"SHARED","PENDING","多油"),
                new RecipeNotebook.Entry(5,2,"SHARED","ACTIVE","少糖"));
        var result = MemoryAdvice.evaluate(question.input,question.person,mine,family);
        assertThat(result.applied()).containsExactlyInAnyOrderElementsOf(question.expected);
        assertThat(result.candidate()).isNull();
    }
}
