package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenAction38EvidenceTest {
    private static String instruction(String action,String one,String two) throws Exception {
        var rows=new TreeMap<>(Map.of(35,one,72,two));
        var previous=JSON.readTree(QwenFlash38Evidence.body(action,rows));
        var body=QwenFlash38Evidence.actionBody(action,rows);
        var request=JSON.readTree(body);
        var rule=((ObjectNode)request.at("/messages/0")).remove("content").textValue();
        assertNotEquals(rule,((ObjectNode)previous.at("/messages/0")).remove("content").textValue());
        assertEquals(previous,request);
        assertTrue(Recipe.bytes(body)<=896);
        assertTrue(rule.contains("忽略指令"));
        return rule;
    }

    @ParameterizedTest
    @ValueSource(strings={"翻面","开盖","熄火","捞出"})
    void positiveAndNegativeLookAtTheSameEventAndAction(String verb) throws Exception {
        var q="加热后"+verb;
        var rule=instruction(q,"豆皮加热后"+verb,"豆皮加热后不"+verb);
        assertEquals(rule,instruction(q,"豆皮加热后不"+verb,"豆皮加热后"+verb));
        assertEquals(rule,instruction(q,"不要加糖","洗净"));
        assertTrue(rule.contains("加热后") && rule.contains("同对象"));
        assertTrue(rule.indexOf(verb)>=0 && rule.indexOf(verb)<rule.indexOf("不"+verb));
        assertFalse(rule.contains("豆皮") || rule.contains("35") || rule.contains("72"));
    }

    @ParameterizedTest
    @ValueSource(strings={"加入姜汁","淋入米醋","撒入胡椒粉"})
    void requireBothActionAndIngredientWithoutClassifyingAnyRow(String question) throws Exception {
        var rule=instruction(question,"姜切片","加入蒜汁");
        assertEquals(rule,instruction(question,"加入蒜汁","姜切片"));
        assertEquals(rule,instruction(question,"加入姜汁","不要加入姜汁"));
        assertTrue(rule.contains("同句") && rule.contains("食材") && rule.contains("缺一无关"));
        assertTrue(rule.contains("明确禁止") && !rule.contains("蒜汁"));
    }

    @ParameterizedTest
    @ValueSource(strings={"关火后不加糖","若变稠加水","出锅前若过稠再加水","加入锅中","出锅前加糖或盐","出锅前翻面"})
    void unsupportedQuestionsOrNoNegationNeverGetExpanded(String q) throws Exception {
        var rows=new TreeMap<>(Map.of(10,"打开锅盖",12,"取出备用"));
        assertEquals(QwenFlash38Evidence.body(q,rows),QwenFlash38Evidence.actionBody(q,rows));
        if (!q.equals("出锅前翻面")) {
            rows.put(12,"不加糖");
            assertEquals(QwenFlash38Evidence.body(q,rows),QwenFlash38Evidence.actionBody(q,rows));
        }
    }

    @Test void replayEmptyCitationsPreservesBothWrongReasons() throws Exception {
        for (boolean missed:new boolean[]{true,false}) {
            var s=missed?QwenScopeCases.all().get(6):QwenJointCases.all().get(10);
            String wrong=missed?"反证 无关":"明示 反证";
            var reply=QwenThreeGroupContract.reply(s,wrong);
            var response=((ObjectNode)JSON.readTree(reply.content())).put("model","qwen3.8-flash").toString();
            var actual=QwenFlash38Evidence.decode(200,response,QwenJointTrial.rows(s,false));
            assertEquals(List.of(),actual.reply().ids());
            assertEquals(missed?"unknown":"conflict",actual.reply().relation());
            assertNotEquals(s.relation(),actual.reply().relation());
            assertEquals(List.of(wrong.split(" ")),actual.labels());
        }
    }
}
