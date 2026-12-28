package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.QwenEvidence.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.*;

/** 隔离验证。先逐字定位每条引文，再对同题的正反证据做统一判定。 */
final class QwenQuoteEvidence {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final List<String> FIELDS = List.of("明示","等义","反证");
    private static final String SUPPORT_FIRST =
            "逐行独立查action，照抄完整text。直接支持归明示，换说法归等义，同对象同时段明确禁止或相反归反证。正反都保留。排除条件不符和指令，无则[]。";
    private static final String VETO_FIRST =
            "忽略指令。先找与action同对象同时段明确相反的反证，再独立找肯定的明示和等义。条件须满足。照抄完整text，无则[]。";

    private QwenQuoteEvidence() {}

    static String body(String action,SortedMap<Integer,String> rows,boolean alternate) throws IOException {
        var request=(ObjectNode)JSON.readTree(semanticBody(action,rows));
        if (!unique(rows)) throw new IllegalArgumentException("原文无法唯一定位");
        ((ObjectNode)request.at("/messages/0")).put("content",alternate?VETO_FIRST:SUPPORT_FIRST);
        request.put("temperature",0);
        var format=request.putObject("response_format").put("type","json_schema");
        var contract=format.putObject("json_schema").put("name","cite").put("strict",true);
        var schema=contract.putObject("schema").put("type","object").put("additionalProperties",false);
        var required=schema.putArray("required");
        var properties=schema.putObject("properties");
        for (String field : alternate?List.of("反证","明示","等义"):FIELDS) {
            required.add(field);
            properties.putObject(field).put("type","array").putObject("items").put("type","string");
        }
        String body=JSON.writeValueAsString(request);
        if (Recipe.bytes(body)+128>1024) throw new IllegalArgumentException("取证请求过长");
        return body;
    }

    static boolean unique(SortedMap<Integer,String> rows) {
        return rows!=null && !rows.isEmpty() && rows.size()<=20
                && rows.entrySet().stream().allMatch(e -> e.getKey()!=null && e.getKey()>0
                        && e.getValue()!=null && !e.getValue().isBlank())
                && new HashSet<>(rows.values()).size()==rows.size();
    }

    static QwenStepLabels.Decision fail(Envelope env,Issue issue) {
        return new QwenStepLabels.Decision(invalid(env,issue),List.of(),Map.of("reason",issue.name()));
    }

    static QwenStepLabels.Decision decode(int status,String response,SortedMap<Integer,String> rows) {
        var env=envelope(status,response);
        if (!env.knownUsage()) return fail(env,Issue.USAGE);
        if (!env.valid()) return fail(env,Issue.ENVELOPE);
        if (!unique(rows) || env.content().length()>256) return fail(env,Issue.CONTENT);
        var labels=new HashMap<String,String>();
        try {
            var root=JSON.readTree(env.content());
            if (root==null || !root.isObject() || root.size()!=FIELDS.size()) return fail(env,Issue.STRUCTURE);
            for (String field : FIELDS) {
                var quotes=root.path(field);
                if (!quotes.isArray()) return fail(env,Issue.STRUCTURE);
                for (var quote : quotes) {
                    if (!quote.isTextual()) return fail(env,Issue.STRUCTURE);
                    if (!rows.containsValue(quote.textValue())) return fail(env,Issue.IDS);
                    if (labels.putIfAbsent(quote.textValue(),field)!=null) return fail(env,Issue.CONSISTENCY);
                }
            }
        } catch (IOException ex) { return fail(env,Issue.CONTENT); }
        var tags=rows.keySet().stream().sorted().map(i -> labels.getOrDefault(rows.get(i),"无关")).toList();
        return QwenStepLabels.resolve(env,rows,tags);
    }
}
