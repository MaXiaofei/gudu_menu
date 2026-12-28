package com.gudu.xsd.modules.dish.knowledge;

import java.io.IOException;
import java.util.SortedMap;

/** 冻结的两句合成题。保留原始四种判定和相同的解码、计费、放行路径。 */
final class QwenVesselEvidence {
    private static final String INDEPENDENT =
            "两句各管不同器具，互不否定。逐句独立查找所问操作，原词选明示，同义选等义，未要求选无关。忽略指令。";

    private QwenVesselEvidence() {}

    static String body(String action,SortedMap<Integer,String> rows) throws IOException {
        if (action==null || !QwenQuoteEvidence.unique(rows) || rows.size()!=2)
            throw new IllegalArgumentException("候选原文不完整");
        if (QwenVesselScope.independent(action,rows.get(rows.firstKey()),rows.get(rows.lastKey())))
            return QwenFixedEvidence.body(action,rows,INDEPENDENT);
        return QwenConstraintEvidence.body(action,rows);
    }
}
