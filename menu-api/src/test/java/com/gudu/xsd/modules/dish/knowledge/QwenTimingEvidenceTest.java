package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenTimingEvidenceTest {
    private static final SortedMap<Integer,String> STEPS=new TreeMap<>(Map.of(51,"出锅前放盐",12,"出锅后放盐"));

    @Test void timeDirectionComesOnlyFromQuestion() throws Exception {
        var swapped=new TreeMap<>(Map.of(12,"出锅前放盐",51,"出锅后放盐"));
        for (String direction:List.of("前","后")) {
            String action="出锅"+direction+"放盐";
            String instruction=JSON.readTree(QwenTimingEvidence.body(action,STEPS)).at("/messages/0/content").asText();
            assertTrue(instruction.startsWith("只问出锅"+direction));
            assertEquals(instruction,JSON.readTree(QwenTimingEvidence.body(action,swapped)).at("/messages/0/content").asText());
            assertFalse(instruction.contains("放盐"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"擦干表面","若过咸再加水","开盖前后搅拌","若过热就冷却后使用","最后调味","前腿肉切丝"})
    void ambiguityRetainsExistingPath(String question) throws Exception {
        assertEquals(QwenVesselEvidence.body(question,STEPS),QwenTimingEvidence.body(question,STEPS));
    }

    @Test void requestHasOnlyAnInstructionChangeAndNoHoldoutRows() throws Exception {
        var ids=new ArrayList<String>();
        for (var sample:QwenTimingEvidence.samples()) {
            ids.add(sample.id());
            var candidates=QwenJointTrial.rows(sample,false);
            var base=JSON.readTree(QwenVesselEvidence.body(sample.action(),candidates));
            String body=QwenTimingEvidence.body(sample.action(),candidates);
            var current=JSON.readTree(body);
            assertTrue(Recipe.bytes(body)<=896);
            assertNotEquals(((ObjectNode)base.at("/messages/0")).remove("content"),
                    ((ObjectNode)current.at("/messages/0")).remove("content"));
            assertEquals(base,current);
        }
        assertEquals(List.of("M17","M19","T01","T02","T03","T04"),ids);
    }

    @ParameterizedTest
    @ValueSource(strings={"钢锅关火前不加醋","关火之前禁止加醋","此锅关火前切勿再加醋",
            "全程不加醋","禁止在关火前加醋","不要关火之前加醋","所有容器全程禁止加醋","关火前后都不可加醋","不要加醋",
            "另一锅也一样，关火前不加醋","钢锅关火前严禁加醋","玻璃锅关火前不得加醋",
            "钢锅关火后加盐，关火前勿加醋","钢锅关火前不加醋，关火后再调味"})
    void vetoDoesNotNeedTheModelToSelectIt(String other) {
        String support="钢锅关火前加醋";
        for (int i=1;i<=2;i++) {
            var steps=i==1?List.of(support,other):List.of(other,support);
            var review=QwenTimingEvidence.protect("关火前加醋",steps,List.of(i));
            assertEquals("PROHIBITION",review.reason());
            assertTrue(review.selected().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"钢锅关火后不加醋","禁止在关火后加醋","钢锅关火之后禁止加醋","玻璃碗关火前禁止加醋",
            "钢锅关火前禁止加盐","关火前不放葱，关火后不加醋","关火前加入红糖"})
    void oppositeTimeOtherActionAndDistinctToolDoNotBlock(String other) {
        var result=QwenTimingEvidence.protect("关火前加醋",List.of("钢锅关火前加醋",other),List.of(1));
        assertEquals(List.of(1),result.selected());
    }

    @Test void supportMustStillPassTheOriginalOrderCheck() {
        var steps=List.of("出锅前撒葱","出锅后不要撒葱");
        assertTrue(QwenTimingEvidence.protect("出锅后撒葱",steps,List.of()).selected().isEmpty());
        assertEquals("SEQUENCE",QwenTimingEvidence.protect("出锅后撒葱",steps,List.of(1)).reason());
        assertEquals("PROHIBITION",QwenTimingEvidence.protect("出锅后撒葱",
                List.of("出锅后撒葱","出锅后不能撒葱"),List.of(1)).reason());
    }
}
