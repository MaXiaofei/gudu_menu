package com.gudu.xsd.modules.dish.knowledge;

import java.util.*;

/** 仅对已验证的逐句标签做离线对照。不接收题号、标准答案或外发接口。 */
final class QwenScopedMerge {
    private static final Set<String> LABELS=Set.of("明示","等义","反证","无关");
    private static final Result UNKNOWN=new Result(List.of(),"unknown");
    private static final Result CONFLICT=new Result(List.of(),"conflict");

    private QwenScopedMerge() {}
    record Result(List<Integer> selected,String relation) {
        Result { selected=List.copyOf(selected); }
    }

    static Result review(String action,List<String> steps,List<String> tags) {
        if (action==null || action.isBlank() || steps==null || steps.size()!=2 || tags==null || tags.size()!=2
                || tags.stream().anyMatch(t -> t==null || !LABELS.contains(t))
                || steps.stream().anyMatch(s -> s==null || s.isBlank()) || steps.get(0).equals(steps.get(1)))
            return UNKNOWN;
        var positive=new ArrayList<Integer>();
        for (int i=0;i<tags.size();i++) {
            if (tags.get(i).equals("明示") || tags.get(i).equals("等义")) positive.add(i+1);
        }
        if (positive.isEmpty()) return UNKNOWN;
        var checked=QwenConstraintEvidence.check(action,steps,positive);
        if (checked.selected().isEmpty()) return UNKNOWN;
        int veto=tags.indexOf("反证");
        if (veto>=0) {
            int support=positive.get(0)-1;
            if (!tags.get(support).equals("明示") || !QwenVesselScope.separate(action,steps.get(support),steps.get(veto)))
                return CONFLICT;
        }
        return new Result(checked.selected(),tags.contains("等义")?"equivalent":"direct");
    }
}
