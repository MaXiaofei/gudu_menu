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

    record Decision(SemanticReply reply, List<String> labels, Map<String,Object> diagnostic) {}

    private enum Fault { ROOT_TYPE, FIELD_MISSING, EXTRA_FIELDS, ARRAY_TYPE, COUNT, ITEM_TYPE, BAD_LABEL }

    private static Decision malformed(Envelope env, Fault reason, int expected, int actual) {
        Issue issue = reason == Fault.BAD_LABEL ? Issue.RELATION : Issue.STRUCTURE;
        return new Decision(invalid(env, issue), List.of(), Map.of(
                "reason", reason.name(), "expectedCount", expected, "actualCount", actual));
    }

    private static Decision reject(Envelope env, Issue issue) {
        return new Decision(invalid(env,issue),List.of(),Map.of());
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
        var tags=new ArrayList<String>();
        try {
            var root=JSON.readTree(env.content());
            int expected = rows.size();
            if (root == null || !root.isObject()) return malformed(env, Fault.ROOT_TYPE, expected, -1);
            var labels = root.path("labels");
            if (labels.isMissingNode()) return malformed(env, Fault.FIELD_MISSING, expected, -1);
            int actual = labels.isArray() ? labels.size() : -1;
            if (root.size() != 1) return malformed(env, Fault.EXTRA_FIELDS, expected, actual);
            if (!labels.isArray()) return malformed(env, Fault.ARRAY_TYPE, expected, actual);
            if (actual != expected) return malformed(env, Fault.COUNT, expected, actual);
            for (var label : labels) {
                if (!label.isTextual()) return malformed(env, Fault.ITEM_TYPE, expected, actual);
                tags.add(label.textValue());
            }
        } catch (IOException e) { return reject(env,Issue.CONTENT); }
        return resolve(env,rows,tags);
    }

    // 两种协议均按请求中的局部编号升序归并，不能依赖传入的比较器。
    static Decision resolve(Envelope env, SortedMap<Integer,String> rows, List<String> tags) {
        if (tags.size()!=rows.size()) return malformed(env,Fault.COUNT,rows.size(),tags.size());
        var selected=new ArrayList<Integer>();
        boolean veto=false, equivalent=false;
        int index=0;
        for (int id : rows.keySet().stream().sorted().toList()) {
            switch (tags.get(index++)) {
                case "明示" -> selected.add(id);
                case "等义" -> { selected.add(id); equivalent=true; }
                case "反证" -> veto=true;
                case "无关" -> { }
                default -> { return malformed(env,Fault.BAD_LABEL,rows.size(),tags.size()); }
            }
        }
        String relation=selected.isEmpty()?"unknown":veto?"conflict":equivalent?"equivalent":"direct";
        return new Decision(new SemanticReply(relation,veto?List.of():List.copyOf(selected),
                env.input(),env.output(),null),List.copyOf(tags),Map.of());
    }
}
