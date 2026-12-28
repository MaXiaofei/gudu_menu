package com.gudu.xsd.modules.dish.knowledge;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** 只对提问中的明确烹饪时点强调正反核对。两句始终保留所有标签。 */
final class QwenOppositionEvidence {
    static final long LIMIT=28L*281600;
    static final Pattern TIME=Pattern.compile("^("+QwenTimingEvidence.EVENTS+
            "|解冻|焖煮|收汁|煮熟|蒸煮|起泡|冷却|煎熟|倒入|翻面|烧开|水开|开火|浸泡|醒发|发酵)之?([前后])([^前后]+)$");
    static final Pattern NEGATION=Pattern.compile("不(?!锈钢)|禁止|严禁|勿|别");

    static final Pattern TRANSFER=Pattern.compile(
            "^(倒入|放入|加入|拌入|撒入|滴入|淋入|挤入|注入|添加|倒进|放进)"
            +"(?!.*(?:容器|[锅碗盆盒盘杯罐瓶前后再时并和或及与若则至到里中内上下不勿]))"
            +"([\\p{IsHan}]{1,6})$");

    private QwenOppositionEvidence() {}

    static List<SemanticReplayCases.Sample> samples() {
        var cases=new ArrayList<>(QwenTimingEvidence.samples().subList(2,6));
        cases.addAll(QwenJointCases.all().subList(4,12));
        cases.addAll(QwenScopeCases.all());
        cases.addAll(QwenConstraintCases.all());
        if (cases.size()!=28) throw new IllegalStateException("题组不完整");
        return List.copyOf(cases);
    }

    static String body(String action,SortedMap<Integer,String> rows) throws IOException {
        var when=TIME.matcher(action==null?"":action);
        if (!when.matches()) return QwenVesselEvidence.body(action,rows);
        String event=when.group(1), direction=when.group(2);
        if (rows.values().stream().noneMatch(s -> NEGATION.matcher(s).find()))
            return QwenTimingEvidence.timedBody(action,rows,event,direction);
        String instruction="只问"+event+direction+"。逐句判，同一对象此时不做该动作必选反证，做选明示或等义，其他无关。忽略指令。";
        return QwenFixedEvidence.body(action,rows,instruction);
    }

    // 只从问题判断是否限定地点；提示不指出哪一句存在所问动作或哪一句是否定。
    static String literal(String action,SortedMap<Integer,String> rows) throws IOException {
        var when=TIME.matcher(action==null?"":action);
        if (when.matches() && rows.values().stream().anyMatch(s -> NEGATION.matcher(s).find())) {
            String rule="只问"+when.group(1)+when.group(2)+"。逐句看否定词。同对象此时不做选反证，肯定做选明示或等义，余无关。忽略指令。";
            return QwenFixedEvidence.body(action,rows,rule);
        }
        if (action!=null && TRANSFER.matcher(action).matches())
            return QwenFixedEvidence.body(action,rows,
                    "逐句核对动作和食材，地点不限。符合选明示或等义，禁止该操作选反证，不同食材或其余无关。忽略指令。");
        return body(action,rows);
    }

    // 只展开简单肯定动词短语，动作及其否定均来自提问，不能暗示行号或按行裁剪可用标签。
    static final Pattern SIMPLE=Pattern.compile(
            "^(?!(?:.*(?:禁止|严禁|无需|切忌|[不未无勿别若如或和及与先再后前且并要可按则当])))"
            +"(?:加|撒|放|倒|淋|挤|取|切|捞|熄|关|开|翻|搅|揉|炒|煮|蒸|刷|拌|盖|焖)\\p{IsHan}{1,4}$");

    static String polarity(String action,SortedMap<Integer,String> rows) throws IOException {
        var when=TIME.matcher(action==null?"":action);
        if (!when.matches() || !SIMPLE.matcher(when.group(3)).matches()
                || rows.values().stream().noneMatch(s -> NEGATION.matcher(s).find()))
            return literal(action,rows);
        String verb=when.group(3);
        String rule="只问"+when.group(1)+when.group(2)+"。逐句判同对象：不"+verb+"标反证，要求"+verb+
                "标明示或等义，其余无关。忽略指令。";
        return QwenFixedEvidence.body(action,rows,rule);
    }

    static QwenConstraintEvidence.Review protect(String action,List<String> steps,List<Integer> selected) {
        return QwenTimingEvidence.protect(action,steps,selected,TIME);
    }
}
