package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenConstraintEvidenceTest {
    @ParameterizedTest
    @CsvSource({
        "若结块再打散,将粉末打散,CONDITION",
        "若结块再打散,如果结块就打散,KEEP",
        "若结块再打散,若未结块再打散,CONDITION",
        "若结块再打散,若结块再过筛，另将蛋液打散,CONDITION",
        "若结块再打散,若结块则不要打散,CONDITION",
        "如果变干就补水,如果变干就补水,KEEP",
        "起锅前撒葱,起锅后撒葱,SEQUENCE",
        "起锅前撒葱,起锅之前再撒葱,KEEP",
        "蒸熟后切片,蒸熟前切片然后蒸熟,SEQUENCE",
        "蒸熟后切片,蒸熟之后立即切片,KEEP",
        "蒸熟后切片,蒸熟后不切片,SEQUENCE",
        "铺满底部,碗底部留空,OBJECT",
        "铺满底部,把米铺满底部,KEEP",
        "擦干外壁,不要擦干外壁,OBJECT",
        "焖半小时,加盖焖三十分钟,KEEP"
    })
    void sameSentenceChecksNeverAddEvidence(String action,String text,String expected) {
        var result=QwenConstraintEvidence.check(action,List.of("准备工具",text),List.of(2));
        assertEquals(expected,result.reason());
        assertEquals("KEEP".equals(expected)?List.of(2):List.of(),result.selected());
    }

    @Test void anyUnsupportedRowRejectsEntireSetAndDoesNotModifySelection() {
        var original=new ArrayList<>(List.of(1,2));
        var invalid=QwenConstraintEvidence.check("涂油",List.of("平底锅涂油","烤盘不涂油"),original);
        assertEquals(List.of(),invalid.selected());
        assertEquals(List.of(1,2),original);
        var valid=QwenConstraintEvidence.check("涂油",List.of("平底锅涂油","烤盘涂油"),original);
        assertEquals(List.of(1,2),valid.selected());
        original.clear();
        assertEquals(List.of(1,2),valid.selected());
        assertTrue(QwenConstraintEvidence.check("涂油",List.of("涂油","涂油"),List.of()).selected().isEmpty());
    }

    @Test void questionAloneDeterminesRulesAndCandidatesRemainUnchanged() throws Exception {
        var first=new TreeMap<>(Map.of(3,"把蛋液倒进碗里",42,"放入锅里蒸熟"));
        var second=new TreeMap<>(Map.of(1,"切片后装盘",2,"开锅后蒸五分钟"));
        Set<String> rules=new HashSet<>();
        for (String action:List.of("如果变干就补水","起锅前撒葱","倒入蛋液")) {
            var a=SemanticFixture.JSON.readTree(QwenConstraintEvidence.body(action,first));
            var b=SemanticFixture.JSON.readTree(QwenConstraintEvidence.body(action,second));
            assertEquals(a.at("/messages/0"),b.at("/messages/0"));
            rules.add(a.at("/messages/0/content").textValue());
            var base=SemanticFixture.JSON.readTree(QwenFixedEvidence.body(action,first));
            assertEquals(base.at("/messages/1"),a.at("/messages/1"));
            assertEquals(base.get("response_format"),a.get("response_format"));
        }
        assertEquals(3,rules.size());
    }
}
