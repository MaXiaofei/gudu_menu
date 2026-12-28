package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenOppositionEvidenceTest {
    private static SortedMap<Integer,String> pair(String a,String b) {
        return new TreeMap<>(Map.of(32,a,51,b));
    }

    @ParameterizedTest
    @ValueSource(strings={"关火前","沸后","焯水之前","焖煮之后","解冻后"})
    void sameRuleInBothOrdersAndWithoutLeakingTheAction(String anchor) throws Exception {
        String action=anchor+"加醋";
        String yes="这锅汤"+action, no="这锅汤"+anchor+"不加醋";
        var forward=pair(yes,no);
        var backward=pair(no,yes);
        String original=QwenTimingEvidence.body(action,forward);
        String updated=QwenOppositionEvidence.body(action,forward);
        assertNotEquals(original,updated);
        String rule=JSON.readTree(updated).at("/messages/0/content").textValue();
        assertTrue(rule.contains(anchor.replace("之","")));
        assertTrue(rule.contains("反证"));
        assertFalse(rule.contains("加醋"));
        for (var rows:List.of(backward,pair("玻璃碗"+anchor+"禁止撒葱","钢锅"+anchor+"放盐"))) {
            assertEquals(rule,JSON.readTree(QwenOppositionEvidence.body(action,rows)).at("/messages/0/content").textValue());
        }
        for (var rows:List.of(forward,backward)) {
            var exact=JSON.createObjectNode().put(no,"反证").put(yes,"明示");
            var parsed=QwenFixedEvidence.decode(200,SemanticFixture.envelope(exact.toString()),rows).reply();
            assertEquals("conflict",parsed.relation());
            assertTrue(parsed.ids().isEmpty());
            var steps=List.copyOf(rows.values());
            var review=QwenOppositionEvidence.protect(action,steps,List.of(steps.indexOf(yes)+1));
            assertEquals("PROHIBITION",review.reason());
            assertTrue(review.selected().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"关火前后加醋","若沸腾后再加醋","最后加醋","前腿肉切丝","锅后放盐","擦干表面","关火后出锅前加醋"})
    void noTemporalRewriteForConditionsSpatialWordsOrMultipleAnchors(String question) throws Exception {
        var rows=pair("锅里加醋","碗里不要加醋");
        assertEquals(QwenVesselEvidence.body(question,rows),QwenOppositionEvidence.body(question,rows));
    }

    @Test void unchangedWhenNoProhibition() throws Exception {
        var rows=pair("不锈钢锅关火前加醋","瓷碗关火后加醋");
        assertEquals(QwenTimingEvidence.body("关火前加醋",rows),QwenOppositionEvidence.body("关火前加醋",rows));
    }

    @ParameterizedTest
    @ValueSource(strings={"钢锅解冻前不加盐","瓷碗解冻后不加盐","钢锅解冻后不加糖"})
    void oppositeTimeOtherObjectOrOtherActionStillAllowsVerifiedSupport(String other) {
        var steps=List.of(other,"钢锅解冻后加盐");
        assertEquals(List.of(2),QwenOppositionEvidence.protect("解冻后加盐",steps,List.of(2)).selected());
        assertTrue(QwenOppositionEvidence.protect("解冻后加盐",steps,List.of()).selected().isEmpty());
    }

    @Test void globalBanWins() {
        var steps=List.of("钢锅解冻后加盐","全程禁止加盐");
        assertEquals("PROHIBITION",QwenOppositionEvidence.protect("解冻后加盐",steps,List.of(1)).reason());
    }
}
