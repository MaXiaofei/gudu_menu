package com.gudu.xsd.modules.dish.knowledge;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static org.junit.jupiter.api.Assertions.assertEquals;

class QwenActionHoldoutTest {
    record Example(String action, List<String> steps, List<Integer> selected, List<Integer> expected) {}

    @TestFactory
    Stream<DynamicTest> independentExamples() {
        return Stream.of(
            new Example("剥蒜", List.of("把蒜瓣的外皮剥掉。"), List.of(1), List.of(1)),
            new Example("切丝", List.of("将胡萝卜切成细丝。"), List.of(1), List.of(1)),
            new Example("搅拌", List.of("用筷子搅拌均匀。"), List.of(1), List.of(1)),
            new Example("沥干", List.of("捞出豆芽，沥干水分。"), List.of(1), List.of(1)),
            new Example("撒盐", List.of("在汤里撒盐。"), List.of(1), List.of(1)),
            new Example("挤汁", List.of("把柠檬挤出汁。"), List.of(1), List.of(1)),
            new Example("冷藏", List.of("拌好的酸奶放入冰箱冷藏。"), List.of(1), List.of(1)),
            new Example("翻面", List.of("待底面变黄后再翻面。"), List.of(1), List.of(1)),
            new Example("蒸熟", List.of("水烧开后放入蒸锅蒸熟。"), List.of(1), List.of(1)),
            new Example("切块", List.of("洗净土豆。", "把土豆切成小块。"), List.of(1, 2), List.of(2)),
            new Example("剥虾壳", List.of("准备剥虾壳。"), List.of(1), List.of()),
            new Example("加糖", List.of("加糖之前先尝一下。"), List.of(1), List.of()),
            new Example("倒油", List.of("倒油后会更香，先把锅洗净。"), List.of(1), List.of()),
            new Example("放盐", List.of("不要放盐。"), List.of(1), List.of()),
            new Example("加醋", List.of("如果加醋，味道会变酸。"), List.of(1), List.of()),
            new Example("捣碎", List.of("把姜切成片。"), List.of(1), List.of()),
            new Example("烘烤", List.of("将面包放进冰箱冷藏。"), List.of(1), List.of()),
            new Example("洗米", List.of("把锅盖盖好。"), List.of(1), List.of()),
            new Example("过滤", List.of("过滤前先准备纱布。", "把汤汁倒过纱布过滤。"), List.of(1), List.of()),
            new Example("揉面", List.of("将面粉倒入盆中。", "把面团揉至光滑。", "揉面之前先洗手。"), List.of(1, 2, 3), List.of(2))
        ).map(e -> DynamicTest.dynamicTest(e.action() + " " + e.steps().get(0),
            () -> assertEquals(e.expected(), QwenAnswerTrial.cite(e.action(), e.steps(), e.selected()))));
    }
}
