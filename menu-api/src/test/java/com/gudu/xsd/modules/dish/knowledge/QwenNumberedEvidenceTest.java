package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenNumberedEvidenceTest {
    private static final SortedMap<Integer,String> STEPS=new TreeMap<>(Map.of(17,"锅中放入香菇",203,"打散鸡蛋"));

    @Test void sortedIdsAreExactEvenIfInputAndReplyAreReversed() throws Exception {
        var reverse=new TreeMap<Integer,String>(Comparator.reverseOrder());
        reverse.putAll(STEPS);
        String body=QwenNumberedEvidence.body("打散鸡蛋",reverse);
        assertEquals(body,QwenNumberedEvidence.body("打散鸡蛋",STEPS));
        var request=JSON.readTree(body);
        assertEquals("[\"17\",\"203\"]",request.at("/response_format/json_schema/schema/required").toString());
        assertEquals(body.indexOf("锅中放入香菇"),body.lastIndexOf("锅中放入香菇"));
        assertTrue(body.contains("17 锅中放入香菇"));
        String response=SemanticFixture.envelope("{\"203\":\"明示\",\"17\":\"无关\"}");
        var decision=QwenNumberedEvidence.decode(200,response,reverse);
        assertEquals(List.of(203),List.copyOf(decision.reply().ids()));
        assertEquals(List.of("无关","明示"),decision.labels());
        assertNotNull(QwenFixedEvidence.decode(200,response,reverse).reply().issue());
    }

    @ParameterizedTest
    @ValueSource(strings={"{\"17\":\"明示\"}","{\"17\":\"无关\",\"204\":\"明示\"}",
            "{\"17\":\"无关\",\"203\":\"要求\"}","{\"017\":\"明示\",\"203\":\"无关\"}",
            "{\"17\":\"明示\",\"17\":\"无关\",\"203\":\"明示\"}",
            "{\"17\":\"明示\",\"203\":\"无关\",\"x\":\"泄漏\"}",
            "{\"锅中放入香菇\":\"明示\",\"打散鸡蛋\":\"无关\"}",
            "{\"17\":[],\"203\":\"明示\"}","{\"17\":\"明示\",\"203\":\"无关\"}{}"})
    void wrongBindingsAreInvalid(String text) throws Exception {
        var decision=QwenNumberedEvidence.decode(200,SemanticFixture.envelope(text),STEPS);
        assertNotNull(decision.reply().issue());
        assertTrue(decision.labels().isEmpty());
        assertFalse(decision.diagnostic().toString().contains("泄漏"));
    }

    @Test void identicalTextAndBadPositionsAreRejectedBeforeTransport() {
        for (var invalid:List.of(Map.of(1,"甲",2,"甲"),Map.of(0,"甲",3,"乙"),Map.of(7,"甲"))) {
            assertThrows(IllegalArgumentException.class,() -> QwenNumberedEvidence.body("加水",new TreeMap<>(invalid)));
        }
    }
}
