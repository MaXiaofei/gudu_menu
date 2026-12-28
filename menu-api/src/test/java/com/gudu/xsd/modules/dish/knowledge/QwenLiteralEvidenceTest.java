package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenLiteralEvidenceTest {
    private static SortedMap<Integer,String> rows(String first,String second) {
        return new TreeMap<>(Map.of(45,first,56,second));
    }

    @ParameterizedTest
    @ValueSource(strings={"倒入清水","加入食盐","撒入芝麻","挤入青柠汁","淋入米醋"})
    void locationIsOptionalOnlyForUnqualifiedTransfers(String action) throws Exception {
        String instruction=null;
        for (var steps:List.of(rows("碗中放入面条","锅中倒入清水"),rows("锅中倒入清水","碗中放入面条"),
                rows("不加盐","锅中加盐"),rows("撒上香菜","撒入香葱"))) {
            var previous=JSON.readTree(QwenOppositionEvidence.body(action,steps));
            var body=QwenOppositionEvidence.literal(action,steps);
            var current=JSON.readTree(body);
            String rule=((ObjectNode)current.at("/messages/0")).remove("content").textValue();
            assertNotEquals(((ObjectNode)previous.at("/messages/0")).remove("content").textValue(),rule);
            assertEquals(previous,current);
            assertFalse(rule.contains(action));
            assertTrue(Recipe.bytes(body)<=896);
            if (instruction!=null) assertEquals(instruction,rule);
            instruction=rule;
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"锅中倒入清水","倒入锅中","紫砂锅内加水","倒入清水后搅拌","若太稠再倒入清水",
            "不要加水","倒入清水和醋","倒入清水再放盐","加入食盐或酱油","放凉","擦干表面","冷藏后揉匀面团"})
    void cannotIgnoreSpecifiedConstraints(String action) throws Exception {
        var pair=rows("碗中放入面条","锅中倒入清水");
        assertEquals(QwenOppositionEvidence.body(action,pair),QwenOppositionEvidence.literal(action,pair));
    }

    @Test void polarityPromptDoesNotLocateTheNegativeLine() throws Exception {
        String yes="这锅汤关火前加醋",no="这锅汤关火前不加醋";
        String prompt=null;
        for (var steps:List.of(rows(no,yes),rows(yes,no),rows("钢锅关火后不加盐","瓷碗关火前加糖"))) {
            var body=QwenOppositionEvidence.literal("关火前加醋",steps);
            assertNotEquals(QwenOppositionEvidence.body("关火前加醋",steps),body);
            var current=JSON.readTree(body).at("/messages/0/content").asText();
            assertFalse(current.contains("加醋"));
            if (prompt!=null) assertEquals(prompt,current);
            prompt=current;
        }
    }

    @Test void reversedLabelsCanHideBehindCorrectConflict() throws Exception {
        var steps=rows("这锅汤关火前不加醋","这锅汤关火前加醋");
        var text=JSON.createObjectNode().put(steps.get(45),"明示").put(steps.get(56),"反证");
        var actual=QwenFixedEvidence.decode(200,SemanticFixture.envelope(text.toString()),steps);
        assertEquals("conflict",actual.reply().relation());
        assertTrue(actual.reply().ids().isEmpty());
        assertEquals(List.of("明示","反证"),actual.labels());
        assertNotEquals(List.of("反证","明示"),actual.labels());
    }
}
