package com.gudu.xsd.modules.dish.knowledge;

import java.util.List;

/** 策略固定后编制的独立合成题，禁止将评分字段加入请求。 */
final class QwenConstraintCases {
    private QwenConstraintCases() {}

    static List<SemanticReplayCases.Sample> all() {
        return List.of(
            new SemanticReplayCases.Sample("M21","抹平表面",List.of("挞皮表面压出花纹","奶油抹平表面"),"direct",List.of(2)),
            new SemanticReplayCases.Sample("M22","装瓶前过滤",List.of("装瓶之前再过滤","盖紧瓶盖"),"equivalent",List.of(1)),
            new SemanticReplayCases.Sample("M23","若过咸再兑汤",List.of("如果过咸就兑汤","另将清汤加热"),"equivalent",List.of(1)),
            new SemanticReplayCases.Sample("M24","腌好后切条",List.of("萝卜腌好前切条","萝卜腌好后装碗"),"unknown",List.of()),
            new SemanticReplayCases.Sample("M25","若粘手再撒粉",List.of("砧板上撒粉","面皮若粘手就抹油"),"unknown",List.of()),
            new SemanticReplayCases.Sample("M26","烤盘铺纸",List.of("蒸笼铺纸","烤盘铺纸"),"direct",List.of(2)),
            new SemanticReplayCases.Sample("M27","加入白糖",List.of("这杯茶全程不加白糖","这杯茶加入白糖"),"conflict",List.of()),
            new SemanticReplayCases.Sample("M28","出炉后脱模",List.of("这块糕出炉后脱模","这块糕出炉后禁止脱模"),"conflict",List.of())
        );
    }
}
