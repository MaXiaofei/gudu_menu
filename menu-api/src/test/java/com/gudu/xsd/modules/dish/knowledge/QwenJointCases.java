package com.gudu.xsd.modules.dish.knowledge;

import java.util.List;

/** 合成的两步联合检索样本；期望关系与步号由题目编写者独立给定。 */
final class QwenJointCases {
    private QwenJointCases() {}

    static List<SemanticReplayCases.Sample> all() {
        return List.of(
            new SemanticReplayCases.Sample("M01", "切成细丝", List.of("胡萝卜切成细丝", "黄瓜切成圆片"), "direct", List.of(1)),
            new SemanticReplayCases.Sample("M02", "搅拌均匀", List.of("盖上碗静置片刻", "将面糊拌匀"), "equivalent", List.of(2)),
            new SemanticReplayCases.Sample("M03", "撒上芝麻", List.of("白芝麻装入小碟", "葱花撒入汤面"), "unknown", List.of()),
            new SemanticReplayCases.Sample("M04", "加入食盐", List.of("少量加盐调味", "全程不放盐"), "conflict", List.of()),
            new SemanticReplayCases.Sample("M05", "倒入清水", List.of("碗中放入面条", "锅中倒入清水"), "direct", List.of(2)),
            new SemanticReplayCases.Sample("M06", "煎至两面金黄", List.of("将豆腐煎到两面呈金黄色", "把豆腐盛入盘中"), "equivalent", List.of(1)),
            new SemanticReplayCases.Sample("M07", "剥去外壳", List.of("带壳虾洗净后沥干水分", "鱼片用厨房纸吸干水分"), "unknown", List.of()),
            new SemanticReplayCases.Sample("M08", "加入蜂蜜", List.of("蜂蜜拌入酸奶", "酸奶中不要加蜂蜜"), "conflict", List.of()),
            new SemanticReplayCases.Sample("M09", "切成小丁", List.of("苹果切成小丁", "胡萝卜切成薄片"), "direct", List.of(1)),
            new SemanticReplayCases.Sample("M10", "冷藏一小时", List.of("食材洗净后沥干", "放进冰箱冷藏六十分钟"), "equivalent", List.of(2)),
            new SemanticReplayCases.Sample("M11", "挤入柠檬汁", List.of("柠檬切开备用", "挤入橙汁调味"), "unknown", List.of()),
            new SemanticReplayCases.Sample("M12", "盖上锅盖焖煮", List.of("盖上锅盖焖煮五分钟", "全程敞开锅盖煮至收汁"), "conflict", List.of())
        );
    }
}
