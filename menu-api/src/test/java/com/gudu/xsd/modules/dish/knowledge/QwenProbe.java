package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** 仅复现第一题原始基线请求，禁止传入问题、地址和其他模型。 */
public final class QwenProbe {
    static final String FROZEN = "694e02dd6b52019e7c4491ef2eafe12c515a885786021d7213ffd76079e5bff3";
    private static final long CAP = 281600L;
    private static final String KEY = "DASHSCOPE_API_KEY";
    private static final ObjectMapper JSON = new ObjectMapper();

    private QwenProbe() {}

    public static void main(String[] args) {
        try {
            if (args.length > 1) throw new IllegalArgumentException();
            String action = args.length == 0 ? "--plan" : args[0];
            var env = "--once".equals(action) ? System.getenv() : Map.<String,String>of();
            System.out.println(invoke(action,env,Path.of("data","qwen-probe-m01"),body ->
                    QwenTrialCommand.post((HttpsURLConnection)QwenEvidence.ENDPOINT.toURL().openConnection(),
                            env.get(KEY),body)));
        } catch (Exception ex) {
            System.err.println("首题诊断未完成，请检查授权和隔离账本，禁止重试。");
            System.exit(2);
        }
    }

    static String invoke(String action, Map<String,String> env, Path root,
                         QwenAnswerTrial.Transport transport) throws Exception {
        var sample = QwenJointCases.all().get(0);
        var rows = QwenJointTrial.rows(sample,false);
        String body = QwenEvidence.semanticBody(sample.action(),rows);
        if (!FROZEN.equals(Recipe.hash(body)) || !QwenJointTrial.FROZEN.equals(QwenJointTrial.plan().fingerprint()))
            throw new IllegalStateException("请求已变化");
        if ("--plan".equals(action)) return JSON.writeValueAsString(Map.of(
                "id","M01","requests",1,"bytes",Recipe.bytes(body),"nano",CAP,"fingerprint",FROZEN));
        if (!"--once".equals(action) || !FROZEN.equals(env.get("GUDU_PROBE_SHA256"))
                || !Long.toString(CAP).equals(env.get("GUDU_PROBE_MAX_NANO"))
                || !env.getOrDefault(KEY,"").matches("[!-~]{8,512}")) throw new IllegalArgumentException();
        String id = env.getOrDefault("GUDU_PROBE_ID","");
        UUID run = UUID.fromString(id);
        if (!run.toString().equals(id)) throw new IllegalArgumentException();
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(root.toAbsolutePath().getParent())
                || !Files.notExists(root.resolve("STOP"),LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(root.resolve("trials.mv.db"),LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException();
        Files.createDirectories(root);
        Files.writeString(root.resolve("approval"),id,StandardOpenOption.CREATE_NEW);
        try (var store = new QwenAnswerTrial(root,run,Clock.systemUTC(),CAP)) {
            store.registerProbe();
            var ledger = store.ledger();
            var ticket = ledger.reserve(id,"SEMANTIC","M01",1,FROZEN);
            if (ticket==null || !ledger.begin(ticket,store.enabled())) throw new IllegalStateException();
            QwenAnswerTrial.Response response = null;
            try {
                response = transport.send(body);
            } catch (Exception transportError) {
                if (transportError instanceof InterruptedException) Thread.currentThread().interrupt();
            }
            int status = response==null ? 0 : response.status();
            String content = response==null ? null : response.content();
            var reply = QwenEvidence.parseSemantic(status,content,rows.keySet());
            boolean settled = ledger.settle(ticket,reply.input(),reply.output());
            var report = new TreeMap<String,Object>();
            report.put("id","M01");
            report.put("status",status);
            report.put("input",reply.input());
            report.put("output",reply.output());
            report.put("nano",store.total());
            report.put("settled",settled);
            boolean active = store.enabled() && ledger.deliverable(ticket);
            String issue = response==null ? "TRANSPORT" : reply.issue()!=null ? reply.issue().name()
                    : !settled ? "SETTLEMENT" : !active ? "STOP" : "OK";
            report.put("issue",issue);
            if ("OK".equals(issue)) {
                report.put("relation",reply.relation());
                report.put("matched",reply.ids().equals(List.of(rows.firstKey())));
            }
            if (active && status==200 && content!=null && content.length()<=65536)
                report.put("structure",structure(content));
            String summary = JSON.writeValueAsString(report);
            store.database().sql.update("update recipe_eval set status=?,report=? where id=?",
                    "OK".equals(issue)?"PROBE_DONE":"PROBE_STOPPED",summary,id);
            Files.writeString(root.resolve("result.json"),summary,StandardOpenOption.CREATE_NEW);
            return summary;
        }
    }

    // 禁止输出模型提供的字段名、未知值、原文与异常信息。
    static Map<String,Object> structure(String content) {
        var result = new TreeMap<String,Object>();
        try {
            var root = JSON.readTree(content);
            result.put("modelMatched",QwenEvidence.MODEL.equals(root.path("model").textValue()));
            var choice = root.path("choices").path(0);
            result.put("stop","stop".equals(choice.path("finish_reason").textValue()));
            var message = choice.path("message");
            result.put("messageFields",message.size());
            var raw = message.path("content");
            if (!raw.isTextual()) return result;
            result.put("length",raw.textValue().length());
            JsonNode data = JSON.readTree(raw.textValue());
            result.put("fields",data.size());
            result.put("relationType",data.path("relation").getNodeType());
            var ids = data.path("ids");
            result.put("idsType",ids.getNodeType());
            result.put("idsCount",ids.size());
            result.put("firstType",ids.path(0).getNodeType());
        } catch (Exception invalid) {
            result.put("invalidJson",true);
        }
        return result;
    }
}
