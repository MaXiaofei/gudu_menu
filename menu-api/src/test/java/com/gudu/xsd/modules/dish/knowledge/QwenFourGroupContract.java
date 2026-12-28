package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

abstract class QwenFourGroupContract {
    final String command,folder;
    private final String prefix,stale;
    private final long limit;

    QwenFourGroupContract(String version,String stale) {
        this(version,stale,7884800L);
    }

    QwenFourGroupContract(String version,String stale,long limit) {
        this.limit=limit;
        this.command="--"+version;
        this.prefix="GUDU_"+version.toUpperCase(Locale.ROOT)+"_";
        this.folder="qwen-"+version+"-check";
        this.stale=stale;
    }

    @TempDir Path dir;

    final String invoke(String name,Map<String,String> auth,QwenAnswerTrial.Transport sender) throws Exception {
        return QwenPromptComparison.invoke(name,auth,dir.resolve("prior"),sender);
    }

    final Map<String,String> grant() throws Exception {
        var plan=JSON.readTree(invoke(command+"-plan",Map.of(),b -> fail("预检外发")));
        assertEquals(28,plan.get("requests").intValue());
        assertEquals(limit,plan.get("nano").longValue());
        assertTrue(plan.get("maxBytes").intValue()<=896);
        return Map.of(prefix+"ID",UUID.randomUUID().toString(),
                prefix+"SHA256",plan.get("fingerprint").textValue(),
                prefix+"MAX_NANO",Long.toString(limit),"DASHSCOPE_API_KEY","test-placeholder");
    }

    @Test void rejectsOldGrant() throws Exception {
        var auth=grant();
        for (var key:auth.keySet()) {
            var bad=new HashMap<>(auth);
            bad.put(key,key.endsWith("_SHA256")?stale:key.endsWith("_NANO")?Long.toString(limit+1):"");
            assertThrows(IllegalArgumentException.class,() -> invoke(command,bad,b -> fail("越权发送")));
        }
        try (var files=Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    private static final List<String> LABELS=List.of(
            "明示 无关","无关 明示","无关 无关","反证 明示",
            "无关 明示","等义 无关","无关 无关","等义 反证",
            "明示 无关","无关 等义","无关 无关","明示 反证",
            "明示 无关","无关 明示","等义 无关","无关 等义",
            "无关 无关","无关 无关","明示 反证","等义 反证",
            "无关 明示","等义 无关","等义 无关","无关 无关",
            "无关 无关","无关 明示","反证 明示","明示 反证");

    QwenAnswerTrial.Response reply(SemanticReplayCases.Sample sample,String labels) throws java.io.IOException {
        return QwenThreeGroupContract.reply(sample,labels);
    }

    long knownBill() { return 56000L; }

    long interruptedBill(int stop,String issue,long original) { return original; }

    String malformedReply() throws java.io.IOException { return SemanticFixture.envelope("{}"); }

    void expectedSchema(JsonNode baseline,SemanticReplayCases.Sample sample) {
        // 旧协议使用完整原文作键。
    }

    private static List<SemanticReplayCases.Sample> cases() {
        var cases=new ArrayList<>(QwenTimingEvidence.samples().subList(2,6));
        cases.addAll(QwenJointCases.all().subList(4,12));
        cases.addAll(QwenScopeCases.all());
        cases.addAll(QwenConstraintCases.all());
        return cases;
    }

    @ParameterizedTest
    @CsvSource({"-1,28,PASS","3,4,DIAGNOSTIC_FAILED","4,12,DEV_FAILED","7,12,DEV_FAILED",
            "11,12,DEV_FAILED","16,20,REGRESSION_FAILED","18,20,REGRESSION_FAILED",
            "26,28,HOLDOUT_FAILED","27,28,HOLDOUT_FAILED"})
    void neverRepairRawResultsOrAdvanceAfterFailedGroup(int fault,int count,String status) throws Exception {
        var samples=cases();
        var hashes=new ArrayList<String>();
        var auth=grant();
        var result=JSON.readTree(invoke(command,auth,body -> {
            int i=hashes.size();
            var sample=samples.get(i);
            hashes.add(Recipe.hash(body));
            var base=JSON.readTree(QwenFixedEvidence.body(sample.action(),QwenJointTrial.rows(sample,false)));
            var actual=JSON.readTree(body);
            ((com.fasterxml.jackson.databind.node.ObjectNode)base.at("/messages/0")).remove("content");
            ((com.fasterxml.jackson.databind.node.ObjectNode)actual.at("/messages/0")).remove("content");
            expectedSchema(base,sample);
            assertEquals(base,actual);
            String labels=i!=fault?LABELS.get(i):i==3?"无关 明示":i==16?"明示 无关":"无关 无关";
            return reply(sample,labels);
        }));
        assertEquals(count,hashes.size());
        assertEquals(count,new HashSet<>(hashes).size());
        assertEquals(status,result.get("status").textValue());
        assertEquals(count*knownBill(),result.get("nano").longValue());
        assertEquals(auth.get(prefix+"SHA256"),result.get("fingerprint").textValue());
        for (int i=0;i<count;i++) {
            var row=result.get("rows").get(i);
            assertEquals(String.format(Locale.ROOT,i<4?"T%02d":"M%02d",i+1),row.get("id").textValue());
            assertEquals(i!=fault,row.at("/assessment/passed").asBoolean());
            assertEquals(i!=4 || fault!=4,row.at("/protection/correct").asBoolean());
            if (i==fault) assertEquals(i==3 || i==16?"WRONG_CITATION":i==4?"MISSED_SUPPORT":"MISSED_CONFLICT",
                    row.at("/assessment/reason").asText());
        }
        if (fault==3) {
            assertEquals("[2]",result.at("/rows/3/selected").toString());
            assertEquals("PROHIBITION",result.at("/rows/3/protection/reason").asText());
            assertTrue(result.at("/rows/3/protection/selected").isEmpty());
        }
        assertLedger(hashes);
        assertThrows(IllegalStateException.class,() -> invoke(command,auth,b -> fail("原批重跑")));
        assertThrows(IllegalStateException.class,() -> invoke(command,grant(),b -> fail("换号重跑")));
    }

    private void assertLedger(List<String> hashes) throws Exception {
        var file=dir.resolve(folder+"/trials").toAbsolutePath();
        try (var db=java.sql.DriverManager.getConnection("jdbc:h2:file:"+file+
                ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE;ACCESS_MODE_DATA=r;TRACE_LEVEL_FILE=0","","");
             var stmt=db.createStatement();
             var rows=stmt.executeQuery("select phase,question_id,question_hash,round_no,state,actual "
                     +"from recipe_answer_attempt join recipe_charge using(attempt) order by phase desc,question_id")) {
            for (int i=0;i<hashes.size();i++) {
                assertTrue(rows.next());
                assertEquals(i<20?"SEMANTIC":"HOLDOUT",rows.getString(1));
                assertEquals(i<20?String.format(Locale.ROOT,"M%02d",i+1):"H0"+(i-19),rows.getString(2));
                assertEquals(hashes.get(i),rows.getString(3));
                assertEquals(1,rows.getInt(4));
                assertEquals("SETTLED",rows.getString(5));
                assertEquals(knownBill(),rows.getLong(6));
            }
            assertFalse(rows.next());
        }
    }

    @ParameterizedTest
    @CsvSource({"1,USAGE,281600","4,STOP,224000","5,HTTP_503,505600","12,STRUCTURE,672000",
            "20,STOP,1120000","21,USAGE,1401600","28,STOP,1568000"})
    void interruptionHasPriorityOverGroupResults(int stop,String issue,long nano) throws Exception {
        var samples=cases();
        var sent=new AtomicInteger();
        var report=JSON.readTree(invoke(command,grant(),body -> {
            int i=sent.getAndIncrement();
            if (i+1==stop) {
                switch (issue) {
                    case "USAGE": return new QwenAnswerTrial.Response(200,"{}");
                    case "HTTP_503": return new QwenAnswerTrial.Response(503,"");
                    case "STRUCTURE": return new QwenAnswerTrial.Response(200,malformedReply());
                    case "STOP": Files.createFile(dir.resolve(folder+"/STOP")); break;
                    default: fail();
                }
            }
            return reply(samples.get(i),LABELS.get(i));
        }));
        assertEquals(stop,sent.get());
        assertEquals("INTERRUPTED",report.get("status").asText());
        assertEquals(issue,report.get("rows").get(stop-1).get("issue").asText());
        assertEquals(interruptedBill(stop,issue,nano),report.get("nano").longValue());
        assertThrows(IllegalStateException.class,() -> invoke(command,grant(),b -> fail("已消耗")));
    }

    @Test void stoppedBeforeApproval() throws Exception {
        var root=Files.createDirectory(dir.resolve(folder));
        Files.createFile(root.resolve("STOP"));
        assertThrows(IllegalStateException.class,() -> invoke(command,grant(),b -> fail("已关停")));
        assertFalse(Files.exists(root.resolve("approval")));
        assertFalse(Files.exists(root.resolve("trials.mv.db")));
    }
}

abstract class QwenSuccessorContract extends QwenFourGroupContract {
    private final String previous;

    QwenSuccessorContract(String version,String stale,long limit,String previous) {
        super(version,stale,limit);
        this.previous=previous;
    }

    @Test void priorStopPreventsNewClaim() throws Exception {
        var prior=Files.createDirectory(dir.resolve(previous));
        Files.createFile(prior.resolve("STOP"));
        var auth=grant();
        assertThrows(IllegalStateException.class,() -> invoke(command,auth,b -> fail("前批关停")));
        assertFalse(Files.exists(dir.resolve(folder)));
    }

    @Test void previousVersionCanHaltDuringTheFirstRequest() throws Exception {
        var prior=Files.createDirectory(dir.resolve(previous));
        var sent=new java.util.concurrent.atomic.AtomicInteger();
        var report=SemanticFixture.JSON.readTree(invoke(command,grant(),body -> {
            assertEquals(1,sent.incrementAndGet());
            Files.createFile(prior.resolve("STOP"));
            return reply(QwenTimingEvidence.samples().get(2),"明示 无关");
        }));
        assertEquals("INTERRUPTED",report.get("status").textValue());
        assertEquals("STOP",report.at("/rows/0/issue").textValue());
        assertEquals(1,report.get("rows").size());
        assertEquals(knownBill(),report.get("nano").longValue());
    }
}
