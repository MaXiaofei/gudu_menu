package com.gudu.xsd.modules.dish.knowledge;

import java.util.List;

/** 独立合成的冲突范围验收题。 */
final class QwenScopeCases {
    private QwenScopeCases() {}

    static List<SemanticReplayCases.Sample> all() {
        return List.of(
            new SemanticReplayCases.Sample("M13", "擦干表面", List.of("玻璃碗擦干表面水珠", "铝盘刷一层薄油"), "direct", List.of(1)),
            new SemanticReplayCases.Sample("M14", "润湿内壁", List.of("瓷碗内壁保持干燥", "钢盆用水润湿内壁"), "direct", List.of(2)),
            new SemanticReplayCases.Sample("M15", "揉至表面光滑", List.of("面团揉到表面光滑", "面团醒发时不再揉面"), "equivalent", List.of(1)),
            new SemanticReplayCases.Sample("M16", "焖十五分钟", List.of("小锅放入姜片", "盖上锅盖焖一刻钟"), "equivalent", List.of(2)),
            new SemanticReplayCases.Sample("M17", "冷藏后揉匀面团", List.of("面团冷藏前揉至均匀", "冷藏奶油取出后打匀"), "unknown", List.of()),
            new SemanticReplayCases.Sample("M18", "若变稠再加水", List.of("莲藕浆加水调稀", "豆浆变稠后倒入杯中"), "unknown", List.of()),
            new SemanticReplayCases.Sample("M19", "沸后关火", List.of("同锅这批粥沸后立即关火", "同锅这批粥沸后继续煮不关火"), "conflict", List.of()),
            new SemanticReplayCases.Sample("M20", "烘烤面糊", List.of("这份面糊本轮放入烤箱烘烤", "这份面糊本轮全程不进烤箱"), "conflict", List.of())
        );
    }
}
