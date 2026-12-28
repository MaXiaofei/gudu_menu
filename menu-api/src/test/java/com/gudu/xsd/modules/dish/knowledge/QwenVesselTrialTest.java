package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QwenVesselTrialTest extends QwenThreeGroupContract {
    QwenVesselTrialTest() {
        super("vessel",QwenPromptComparison.CONSTRAINT_HASH);
    }

    @Test void previousVetoesMustStillBlockTheLastGroup() throws Exception {
        var recorded=List.of("无关 明示","明示 无关","无关 无关","明示 反证",
                "明示 无关","无关 明示","无关 反证","明示 反证",
                "明示 反证","反证 明示","明示 无关","无关 明示",
                "明示 反证","无关 无关","明示 反证","明示 反证");
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var calls=new AtomicInteger();
        var report=JSON.readTree(invoke("--vessel",grant(),body -> {
            int i=calls.getAndIncrement();
            var sample=samples.get(i);
            var original=QwenConstraintEvidence.body(sample.action(),QwenJointTrial.rows(sample,false));
            assertEquals(i==8 || i==9,!body.equals(original),sample.id());
            return reply(sample,recorded.get(i));
        }));
        assertEquals(16,calls.get());
        assertEquals("REGRESSION_FAILED",report.get("status").textValue());
        for (int index : List.of(8,9)) {
            var row=report.get("rows").get(index);
            assertEquals("conflict",row.get("relation").asText());
            assertEquals("MISSED_SUPPORT",row.at("/assessment/reason").asText());
            assertTrue(row.get("selected").isEmpty());
            assertTrue(row.at("/protection/selected").isEmpty());
            assertTrue(row.at("/protection/missedSupport").asBoolean());
        }
    }
}
