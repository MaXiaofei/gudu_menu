package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenScopedMergeTest {
    // 本轮原始两组的合法标签，缺测的独立题不参与。
    private static final List<String> RECORDED=List.of(
            "无关 明示","明示 无关","无关 无关","明示 反证",
            "明示 无关","无关 明示","无关 反证","明示 反证",
            "明示 反证","反证 明示","明示 无关","无关 明示",
            "明示 反证","无关 无关","明示 反证","明示 反证");

    @Test void replayKeepsRawFailuresAndChecksAllOutcomes() {
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var original=new ArrayList<String>();
        int matched=0;
        for (int i=0;i<16;i++) {
            var sample=samples.get(i);
            var tags=List.of(RECORDED.get(i).split(" "));
            var raw=QwenStepLabels.resolve(new QwenEvidence.Envelope("",1,1,true,true),
                    new TreeMap<>(Map.of(1,sample.steps().get(0),2,sample.steps().get(1))),tags).reply();
            if (!raw.ids().isEmpty() || !"conflict".equals(raw.relation()))
                assertEquals(sample.expected(),raw.ids());
            if (!raw.ids().equals(sample.expected())) original.add(sample.id());
            var merged=QwenScopedMerge.review(sample.action(),sample.steps(),tags);
            assertEquals(sample.expected(),merged.selected(),sample.id());
            assertEquals("conflict".equals(sample.relation()),"conflict".equals(merged.relation()),sample.id());
            if (merged.relation().equals(sample.relation())) matched++;
        }
        assertEquals(List.of("M13","M14"),original);
        assertEquals(12,matched);
    }

    @ParameterizedTest
    @CsvSource({
        "擦干外壁,玻璃杯擦干外壁,陶瓷锅外壁保持湿润,direct",
        "擦干外壁,玻璃杯擦干外壁,陶瓷杯外壁保持湿润,conflict",
        "擦干外壁,陶瓷碟擦干外壁,木盘外壁保持湿润,conflict",
        "擦干外壁,玻璃杯擦干外壁,所有器具都不要擦干外壁,conflict",
        "擦干外壁,玻璃杯擦干外壁,陶瓷锅和玻璃杯外壁保持湿润,conflict",
        "擦干外壁,玻璃杯擦干外壁,陶瓷锅外壁保持湿润且其余也一样,conflict",
        "擦干外壁,玻璃杯擦干外壁,陶瓷锅要求全部保持湿润,conflict",
        "擦干外壁,玻璃杯擦干外壁,另一只也不要擦干外壁,conflict",
        "擦干外壁,玻璃杯擦干外壁,陶瓷锅先不动,conflict",
        "玻璃杯擦干外壁,玻璃杯擦干外壁,陶瓷锅外壁保持湿润,conflict",
        "擦干外壁,玻璃杯不要擦干外壁,陶瓷锅外壁保持湿润,unknown",
        "开盖后倒出,开盖前倒出,开盖后禁止倒出,unknown",
        "若变酸再弃用,直接弃用,若变酸不要弃用,unknown",
        "煮开后关火,煮开后关火,煮开后禁止关火,conflict"
    })
    void localOppositionIsNotAutomaticallyGlobal(String action,String a,String b,String relation) {
        var left=QwenScopedMerge.review(action,List.of(a,b),List.of("明示","反证"));
        var right=QwenScopedMerge.review(action,List.of(b,a),List.of("反证","明示"));
        assertEquals(relation,left.relation());
        assertEquals(relation,right.relation());
        assertEquals("direct".equals(relation)?List.of(1):List.of(),left.selected());
        assertEquals("direct".equals(relation)?List.of(2):List.of(),right.selected());
    }

    @Test void noPromotionOfUnselectedOrInvalidEvidence() {
        var steps=List.of("玻璃杯擦干外壁","陶瓷锅外壁保持湿润");
        for (var tags : List.of(List.of("无关","反证"),List.of("等义","反证"),
                List.of("明示","未知"),List.of("反证","反证"),List.of("明示"))) {
            assertTrue(QwenScopedMerge.review("擦干外壁",steps,tags).selected().isEmpty());
        }
    }
}
