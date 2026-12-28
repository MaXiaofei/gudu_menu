package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class QwenObject38EvidenceTest {
    @ParameterizedTest
    @CsvSource({"注入,温水","滴入,香油","淋入,青柠汁","加入,细砂糖","放进,花生碎"})
    void givenOnlyTheQuestionTheEntireObjectIsPreserved(String verb,String object) throws Exception {
        String question=verb+object;
        String instruction=null;
        for (var pair : List.of(List.of("碗里放米","锅中"+question),List.of("锅中"+question,"碗里放米"),
                List.of("生姜切片","拌入香菜末"))) {
            var rows=new TreeMap<>(Map.of(1,pair.get(0),4,pair.get(1)));
            var previous=JSON.readTree(QwenFlash38Evidence.actionBody(question,rows));
            var next=JSON.readTree(QwenFlash38Evidence.objectBody(question,rows));
            var rule=((ObjectNode)next.at("/messages/0")).remove("content").textValue();
            ((ObjectNode)previous.at("/messages/0")).remove("content");
            assertEquals(previous,next);
            assertTrue(rule.contains("动作="+verb) && rule.contains("所加物="+object));
            assertTrue(rule.contains("同句") && rule.contains("地点不限") && rule.contains("禁止"));
            assertFalse(rule.contains("食材") || rule.contains("香菜") || rule.contains("放米"));
            if (instruction!=null) assertEquals(instruction,rule);
            instruction=rule;
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"加入锅中","倒入碗里","倒入清水和白醋","倒入清水后搅匀","不要倒入凉水","出锅前加盐","挤成细条"})
    void noNewRuleForCompoundOrOutOfScopeQuestions(String question) throws Exception {
        var rows=new TreeMap<>(Map.of(1,"不要加盐",2,"撒盐"));
        assertEquals(QwenFlash38Evidence.actionBody(question,rows),QwenFlash38Evidence.objectBody(question,rows));
    }

    @Test void rejectAnyRequestThatWouldExceedTheByteLimit() {
        var rows=new TreeMap<>(Map.of(1,"取一杯水".repeat(20),2,"倒入温水".repeat(20)));
        assertThrows(IllegalArgumentException.class,()->QwenFlash38Evidence.objectBody("加入温水",rows));
    }
}
