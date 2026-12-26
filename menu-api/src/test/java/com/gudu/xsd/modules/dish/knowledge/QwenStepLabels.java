package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import static com.gudu.xsd.modules.dish.knowledge.QwenEvidence.*;

/** 一次判定各步骤；编号和冲突结果由程序计算。 */
final class QwenStepLabels {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private QwenStepLabels() {}

    static SemanticReply parse(int status,String response,SortedMap<Integer,String> rows) {
        return decode(status,response,rows).reply();
    }

    record Decision(SemanticReply reply,List<String> labels) {}

    private static Decision reject(Envelope env, Issue issue) {
        return new Decision(invalid(env,issue),List.of());
    }

    static Decision decode(int status,String response,SortedMap<Integer,String> rows) {
        var env=envelope(status,response);
        if (!env.knownUsage()) return reject(env,Issue.USAGE);
        if (!env.valid()) return reject(env,Issue.ENVELOPE);
        if (rows==null || rows.isEmpty() || rows.size()>20 || env.content().length()>256)
            return reject(env,Issue.CONTENT);
        for (Integer id : rows.keySet()) {
            if (id == null || id <= 0) return reject(env, Issue.IDS);
        }
        var selected=new ArrayList<Integer>();
        var tags=new ArrayList<String>();
        boolean veto=false, equivalent=false;
        try {
            var root=JSON.readTree(env.content());
            var labels=root.path("labels");
            if (!root.isObject() || root.size()!=1 || !labels.isArray() || labels.size()!=rows.size())
                return reject(env,Issue.STRUCTURE);
            // 请求序列化始终按局部编号升序排列，不能依赖调用方提供的比较器。
            for (int id : rows.keySet().stream().sorted().toList()) {
                var label=labels.get(tags.size());
                if (!label.isTextual()) return reject(env,Issue.STRUCTURE);
                switch (label.textValue()) {
                    case "明示" -> selected.add(id);
                    case "等义" -> { selected.add(id); equivalent=true; }
                    case "反证" -> veto=true;
                    case "无关" -> { }
                    default -> { return reject(env,Issue.RELATION); }
                }
                tags.add(label.textValue());
            }
        } catch (IOException e) { return reject(env,Issue.CONTENT); }
        String relation=selected.isEmpty()?"unknown":veto?"conflict":equivalent?"equivalent":"direct";
        return new Decision(new SemanticReply(relation,veto?List.of():List.copyOf(selected),
                env.input(),env.output(),null),List.copyOf(tags));
    }
}
