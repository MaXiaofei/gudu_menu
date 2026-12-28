package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenPolarityEvidenceTest {
    @ParameterizedTest
    @ValueSource(strings={"加盐","关火","切片","放入葱花"})
    void operationAndNegationComeFromQuestionOnly(String action) throws Exception {
        String prompt=null;
        for (var pair:List.of(List.of("钢锅关火前不放水","钢锅关火前放水"),
                List.of("钢锅关火前放水","钢锅关火前不放水"),List.of("禁止撒糖","禁止撒芝麻"))) {
            var rows=new TreeMap<>(Map.of(11,pair.get(0),47,pair.get(1)));
            var body=QwenOppositionEvidence.polarity("出锅前"+action,rows);
            String rule=JSON.readTree(body).at("/messages/0/content").asText();
            assertTrue(rule.contains("出锅前"));
            assertTrue(rule.contains("不"+action));
            assertTrue(rule.indexOf(action)!=rule.lastIndexOf(action));
            assertFalse(rule.contains("钢锅") || rule.contains("放水"));
            if (prompt!=null) assertEquals(prompt,rule);
            prompt=rule;
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"关火前不要加醋","关火前禁止加醋","关火前若过稠再加水","沸后先加盐再搅拌",
            "若煮沸后翻面","出锅后撒盐，放葱","出锅前加盐或胡椒","倒入清水","盖上锅盖焖煮"})
    void noMechanicalNegation(String action) throws Exception {
        var rows=new TreeMap<>(Map.of(20,"不要加醋",42,"加醋"));
        assertEquals(QwenOppositionEvidence.literal(action,rows),QwenOppositionEvidence.polarity(action,rows));
    }
}
