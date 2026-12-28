package com.gudu.xsd.modules.dish.knowledge;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenRangeEvidenceTest {
    @ParameterizedTest
    @ValueSource(strings={"出锅前","开盖后","水开之前","蒸熟之后"})
    void oppositeTimeIsSpecifiedRegardlessOfActualSteps(String time) throws Exception {
        String anchor=time.replace("之","");
        String opposite=anchor.substring(0,anchor.length()-1)+(time.endsWith("前")?"后":"前");
        String rule=null;
        for (var steps:List.of(List.of("出锅后淋香油","出锅前撒芝麻"),List.of("出锅前撒芝麻","出锅后淋香油"),
                List.of("不能加水","沸后加水"))) {
            var rows=new TreeMap<>(Map.of(2,steps.get(0),8,steps.get(1)));
            String body=QwenNumberedEvidence.range(time+"撒芝麻",rows);
            var prompt=JSON.readTree(body).at("/messages/0/content").textValue();
            assertTrue(prompt.contains(anchor));
            assertTrue(prompt.contains(opposite));
            assertTrue(prompt.contains("反证"));
            assertTrue(prompt.contains("无关"));
            if (rule!=null) assertEquals(rule,prompt);
            rule=prompt;
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"若煮沸后关火","烘烤面糊","冷藏后下锅前加盐","挤入柠檬汁","擦干表面","开盖前后加水"})
    void nonTemporalAndAmbiguousRequestsAreByteIdentical(String question) throws Exception {
        var rows=new TreeMap<>(Map.of(18,"灰盘撒盐",37,"盖盖焖煮"));
        assertEquals(QwenNumberedEvidence.body(question,rows),QwenNumberedEvidence.range(question,rows));
    }
}
