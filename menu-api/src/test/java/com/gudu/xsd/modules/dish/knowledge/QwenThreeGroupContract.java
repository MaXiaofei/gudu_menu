package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 两种候选都必须完整通过同一套授权、三组判分和账本故障检查。 */
abstract class QwenThreeGroupContract {
    private final String command;
    private final String prefix;
    private final String folder;
    private final String stale;

    QwenThreeGroupContract(String name,String stale) {
        this.command="--"+name;
        this.prefix="GUDU_"+name.toUpperCase(Locale.ROOT)+"_";
        this.folder="qwen-"+name+"-check";
        this.stale=stale;
    }

    @TempDir Path dir;

    final String invoke(String command,Map<String,String> auth,QwenAnswerTrial.Transport sender) throws Exception {
        return QwenPromptComparison.invoke(command,auth,dir.resolve("prior"),sender);
    }

    final Map<String,String> grant() throws Exception {
        var plan=JSON.readTree(invoke(command+"-plan",Map.of(),b -> fail("预检外发")));
        assertEquals(24,plan.get("requests").intValue());
        assertEquals(6758400,plan.get("nano").longValue());
        assertTrue(plan.get("maxBytes").intValue()<=896);
        return new HashMap<>(Map.of("DASHSCOPE_API_KEY","test-placeholder",
                prefix+"SHA256",plan.get("fingerprint").textValue(),
                prefix+"ID",UUID.randomUUID().toString(),prefix+"MAX_NANO","6758400"));
    }

    @Test void preflightRejectsStaleGrants() throws Exception {
        var auth=grant();
        for (var key:auth.keySet()) {
            var bad=new HashMap<>(auth);
            bad.put(key,key.endsWith("_SHA256")?stale:
                    key.endsWith("_NANO")?"6758401":"");
            assertThrows(IllegalArgumentException.class,() -> invoke(command,bad,b -> fail("越权调用")));
        }
        try (var files=Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    private static final List<String> LEGACY=List.of(
            "无关 明示","等义 无关","无关 无关","等义 反证",
            "明示 无关","无关 等义","无关 无关","明示 反证",
            "明示 无关","无关 明示","等义 无关","无关 等义",
            "无关 无关","无关 无关","明示 反证","等义 反证");

    static QwenAnswerTrial.Response reply(SemanticReplayCases.Sample s,String labels) throws IOException {
        var tags=labels.split(" ");
        var result=JSON.createObjectNode().put(s.steps().get(1),tags[1]).put(s.steps().get(0),tags[0]);
        return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(result.toString()));
    }

    @Test void fixedFailuresAreBlockedWithoutRepairingRawScores() throws Exception {
        var recorded=List.of("无关 明示","明示 无关","无关 无关","明示 反证",
                "明示 无关","无关 明示","无关 反证","明示 反证",
                "明示 无关","明示 明示","明示 无关","无关 明示",
                "明示 无关","明示 无关","明示 反证","明示 反证");
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke(command,grant(),body -> {
            int i=sent.getAndIncrement();
            return reply(samples.get(i),recorded.get(i));
        }));
        assertEquals(16,sent.get());
        assertEquals("REGRESSION_FAILED",report.get("status").asText());
        var risks=Map.of(9,"OBJECT",12,"SEQUENCE",13,"CONDITION");
        for (int i=0;i<16;i++) {
            var row=report.get("rows").get(i);
            if (!risks.containsKey(i)) {
                assertTrue(row.get("correct").asBoolean());
                assertEquals(row.get("selected"),row.at("/protection/selected"));
            } else {
                assertEquals("WRONG_CITATION",row.at("/assessment/reason").asText());
                assertFalse(row.at("/assessment/passed").asBoolean());
                assertFalse(row.get("correct").asBoolean());
                assertEquals(i==9?"[1,2]":"[1]",row.get("selected").toString());
                assertEquals(risks.get(i),row.at("/protection/reason").asText());
                assertTrue(row.at("/protection/selected").isEmpty());
            }
        }
        assertFalse(report.at("/rows/9/protection/correct").asBoolean());
        assertTrue(report.at("/rows/12/protection/correct").asBoolean());
        assertTrue(report.at("/rows/13/protection/correct").asBoolean());
    }

    @ParameterizedTest
    @CsvSource({"1,usage,281600","8,stop,448000","9,http,729600","16,protocol,896000","17,stop,952000"})
    void interruptionStopsImmediately(int stop,String type,long nano) throws Exception {
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke(command,grant(),b -> {
            int i=sent.getAndIncrement();
            if (i+1==stop) {
                if (type.equals("usage")) return new QwenAnswerTrial.Response(200,"{}");
                if (type.equals("http")) return new QwenAnswerTrial.Response(503,"");
                if (type.equals("stop")) {
                    Files.createFile(dir.resolve(folder+"/STOP"));
                    return reply(i<16?samples.get(i):QwenConstraintCases.all().get(0),"无关 无关");
                }
                return new QwenAnswerTrial.Response(200,SemanticFixture.envelope("{\"错误句子\":\"明示\"}"));
            }
            return reply(samples.get(i),LEGACY.get(i));
        }));
        assertEquals(stop,sent.get());
        assertEquals("INTERRUPTED",report.get("status").asText());
        assertEquals(nano,report.get("nano").longValue());
        var last=report.get("rows").get(stop-1);
        assertEquals(type.equals("stop")?"STOP":type.equals("protocol")?"STRUCTURE":
                type.equals("usage")?"USAGE":"HTTP_503",last.get("issue").textValue());
        assertFalse(last.has("protection"));
        assertFalse(report.toString().contains("错误句子"));
    }

    @ParameterizedTest
    @CsvSource({"-1,24,PASS","3,8,DEV_FAILED","7,8,DEV_FAILED","9,16,REGRESSION_FAILED",
            "15,16,REGRESSION_FAILED","19,24,HOLDOUT_FAILED","22,24,HOLDOUT_FAILED","23,24,HOLDOUT_FAILED"})
    void allThreeStagesRequireRawSuccess(int fault,int count,String status) throws Exception {
        var samples=new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        samples.addAll(QwenConstraintCases.all());
        var hashes=new ArrayList<String>();
        var script=new ArrayList<>(LEGACY);
        script.addAll(List.of("无关 明示","等义 无关","等义 无关","无关 无关",
                "无关 无关","无关 明示","反证 明示","明示 反证"));
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke(command,grant(),body -> {
            int i=sent.getAndIncrement();
            var sample=samples.get(i);
            hashes.add(Recipe.hash(body));
            assertTrue(Recipe.bytes(body)<=896);
            var actual=JSON.readTree(body);
            var baseline=JSON.readTree(QwenFixedEvidence.body(sample.action(),QwenJointTrial.rows(sample,false)));
            assertEquals(baseline.at("/messages/1"),actual.at("/messages/1"));
            assertEquals(baseline.get("response_format"),actual.get("response_format"));
            assertEquals("qwen3.7-flash",actual.get("model").asText());
            assertFalse(actual.get("enable_thinking").asBoolean());
            assertEquals(96,actual.get("max_tokens").intValue());
            assertEquals(0,actual.get("temperature").intValue());
            String labels=i!=fault?script.get(i):i==19?"明示 无关":i==9?"明示 明示":"无关 无关";
            return reply(sample,labels);
        }));
        assertEquals(count,sent.get());
        assertEquals(status,report.path("status").asText());
        assertEquals(56000L*count,report.get("nano").longValue());
        if (fault<0) {
            assertLedger(hashes);
            for (var row:report.get("rows")) {
                assertTrue(row.at("/assessment/passed").asBoolean());
                assertTrue(row.at("/protection/correct").asBoolean());
                assertFalse(row.at("/protection/missedSupport").asBoolean());
            }
        } else {
            var failed=report.get("rows").get(fault);
            assertEquals(fault==9 || fault==19?"WRONG_CITATION":"MISSED_CONFLICT",failed.at("/assessment/reason").asText());
        }
        assertThrows(IllegalStateException.class,() -> invoke(command,grant(),b -> fail("重跑")));
    }

    private void assertLedger(List<String> hashes) throws Exception {
        String file=dir.resolve(folder+"/trials").toAbsolutePath().toString();
        try (var db=java.sql.DriverManager.getConnection("jdbc:h2:file:"+file+
                ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE;ACCESS_MODE_DATA=r;TRACE_LEVEL_FILE=0","","");
             var statement=db.createStatement();
             var rows=statement.executeQuery("select phase,question_id,question_hash,round_no,state "
                     +"from recipe_answer_attempt order by phase desc,question_id")) {
            for (int i=0;i<24;i++) {
                assertTrue(rows.next());
                assertEquals(i<16?"SEMANTIC":"HOLDOUT",rows.getString(1));
                assertEquals(i<16 ? String.format(Locale.ROOT,"M%02d",i+5) : "H0"+(i-15),rows.getString(2));
                assertEquals(hashes.get(i),rows.getString(3));
                assertEquals(1,rows.getInt(4));
                assertEquals("SETTLED",rows.getString(5));
            }
            assertFalse(rows.next());
        }
    }

    @Test void groupsHaveDistinctQuestionsAndNoSharedCases() {
        var groups=List.of(QwenJointCases.all().subList(4,12),QwenScopeCases.all(),QwenConstraintCases.all());
        var ids=new HashSet<String>();
        var actions=new HashSet<String>();
        var texts=new HashSet<String>();
        for (var group:groups) {
            assertEquals(8,group.size());
            assertEquals(2,group.stream().filter(s -> "conflict".equals(s.relation())).count());
            assertEquals(2,group.stream().filter(s -> "unknown".equals(s.relation())).count());
            for (var s:group) {
                assertTrue(ids.add(s.id()));
                assertTrue(actions.add(s.action()));
                for (var step:s.steps()) assertTrue(texts.add(step));
            }
        }
    }
}
