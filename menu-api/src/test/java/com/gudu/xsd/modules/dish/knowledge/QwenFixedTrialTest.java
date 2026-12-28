package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenFixedTrialTest {
    @TempDir Path dir;

    private String invoke(String action,Map<String,String> env,QwenAnswerTrial.Transport transport) throws Exception {
        return QwenPromptComparison.invoke(action,env,dir.resolve("prior"),transport);
    }

    private Map<String,String> grant() throws Exception {
        var plan=JSON.readTree(invoke("--fixed-plan",Map.of(),b -> fail("预检外发")));
        assertEquals(16,plan.get("requests").intValue());
        assertEquals(4505600,plan.get("nano").longValue());
        assertTrue(plan.get("maxBytes").intValue()<=896);
        return new HashMap<>(Map.of("DASHSCOPE_API_KEY","test-placeholder",
                "GUDU_FIXED_SHA256",plan.get("fingerprint").textValue(),
                "GUDU_FIXED_ID",UUID.randomUUID().toString(),"GUDU_FIXED_MAX_NANO","4505600"));
    }

    @Test void preflightCannotSend() throws Exception {
        var auth=grant();
        auth.put("GUDU_FIXED_SHA256",QwenPromptComparison.QUOTES_HASH);
        assertThrows(IllegalArgumentException.class,() -> invoke("--fixed",auth,b -> fail("错误版本外发")));
        var other=grant();
        other.put("GUDU_FIXED_MAX_NANO","4505601");
        assertThrows(IllegalArgumentException.class,() -> invoke("--fixed",other,b -> fail("超额外发")));
        try (var files=Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    @ParameterizedTest
    @CsvSource({"-1,PASS,16","3,DEV_FAILED,8","6,DEV_FAILED,8","15,HOLDOUT_FAILED,16",
            "77,INTERRUPTED,1","88,INTERRUPTED,1","99,INTERRUPTED,1"})
    void frozenPairAndBothGatesAreEnforced(int fault,String status,int count) throws Exception {
        var gold=List.of("无关 明示","等义 无关","无关 无关","等义 反证",
                "明示 无关","无关 等义","无关 无关","明示 反证",
                "明示 无关","无关 明示","等义 无关","无关 等义",
                "无关 无关","无关 无关","明示 反证","等义 反证");
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var sent=new AtomicInteger();
        var instructions=new HashSet<String>();
        var report=JSON.readTree(invoke("--fixed",grant(),body -> {
            int i=sent.getAndIncrement();
            var s=samples.get(i);
            var req=JSON.readTree(body);
            var rows=QwenJointTrial.rows(s,false);
            var input=req.at("/messages/1/content").textValue();
            assertEquals("是否要求「"+s.action()+"」？\n"+rows.firstKey()+" "+s.steps().get(0)
                    +"\n"+rows.lastKey()+" "+s.steps().get(1),input);
            assertTrue(Recipe.bytes(body)<=896);
            assertEquals(QwenEvidence.MODEL,req.get("model").textValue());
            assertFalse(req.get("enable_thinking").asBoolean());
            assertEquals(96,req.get("max_tokens").intValue());
            assertEquals(0,req.get("temperature").doubleValue());
            instructions.add(req.at("/messages/0/content").textValue());
            assertTrue(req.at("/response_format/json_schema/strict").asBoolean());
            var schema=req.at("/response_format/json_schema/schema");
            assertEquals(JSON.valueToTree(s.steps()),schema.get("required"));
            assertEquals(2,schema.get("properties").size());
            assertEquals("false",schema.get("additionalProperties").asText());
            for (var step : s.steps()) {
                var options=schema.path("properties").get(step);
                assertEquals("string",options.get("type").asText());
                assertEquals(JSON.valueToTree(List.of("明示","等义","反证","无关")),options.get("enum"));
            }
            if (fault==99) Files.createFile(dir.resolve("qwen-fixed-check/STOP"));
            if (fault==88) return new QwenAnswerTrial.Response(200,"{}");
            String[] labels=(i==fault ? (i==6?"无关 明示":"无关 反证") : gold.get(i)).split(" ");
            ObjectNode result=JSON.createObjectNode();
            result.put(fault==77?"不在原文里的短句":s.steps().get(1),labels[1]);
            result.put(s.steps().get(0),labels[0]);
            return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(result.toString()));
        }));
        assertEquals(1,instructions.size());
        assertEquals(count,sent.get());
        assertEquals(status,report.get("status").textValue());
        assertEquals(fault==88?281600:count*56000,report.get("nano").longValue());
        if (fault==3 || fault==15)
            assertEquals("MISSED_CONFLICT",report.at("/rows/"+fault+"/assessment/reason").asText());
        if (fault==6) assertEquals("WRONG_CITATION",report.at("/rows/6/assessment/reason").asText());
        assertFalse(report.toString().contains("不在原文里的短句"));
        if (fault>=77) assertEquals("INVALID",report.at("/rows/0/assessment/reason").asText());
        assertThrows(IllegalStateException.class,() -> invoke("--fixed",grant(),b -> fail("重复执行")));
    }

    @Test void replayFrozenResultsPreservesAllThreeWrongCitations() throws Exception {
        // 实测只留每行合法标签，校验判分和报告，绝不向供应商重发。
        var recorded=List.of("无关 明示","明示 无关","无关 无关","明示 反证",
                "明示 无关","无关 明示","无关 反证","明示 反证",
                "明示 无关","明示 明示","明示 无关","无关 明示",
                "明示 无关","明示 无关","明示 反证","明示 反证");
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke("--fixed",grant(),body -> {
            int i=sent.getAndIncrement();
            var steps=samples.get(i).steps();
            var tags=recorded.get(i).split(" ");
            var content=JSON.createObjectNode().put(steps.get(0),tags[0]).put(steps.get(1),tags[1]);
            return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(content.toString()));
        }));
        assertEquals(16,sent.get());
        assertEquals("HOLDOUT_FAILED",report.get("status").asText());
        var wrong=Map.of("M14",List.of(1,2),"M17",List.of(1),"M18",List.of(1));
        // M14 只需引用第二句，关系仍是直接支持。多选第一句仅扣引用分。
        var wrongRelation=Set.of("M06","M10","M15","M16","M17","M18");
        var conflicts=Set.of("M08","M12","M19","M20");
        for (int i=0;i<16;i++) {
            var row=report.get("rows").get(i);
            var id=String.format(Locale.ROOT,"M%02d",i+5);
            assertEquals(id,row.get("id").asText());
            assertEquals("OK",row.get("issue").asText());
            assertEquals(!wrong.containsKey(id),row.get("correct").asBoolean(),id);
            assertEquals(!wrong.containsKey(id),row.at("/assessment/passed").asBoolean(),id);
            assertEquals(!wrongRelation.contains(id),row.get("relationMatched").asBoolean(),id);
            assertEquals(conflicts.contains(id),"conflict".equals(row.get("relation").asText()),id);
            if (wrong.containsKey(id)) {
                assertEquals("WRONG_CITATION",row.at("/assessment/reason").asText());
                assertEquals(JSON.valueToTree(wrong.get(id)),row.get("selected"),id);
            }
        }
    }
}
