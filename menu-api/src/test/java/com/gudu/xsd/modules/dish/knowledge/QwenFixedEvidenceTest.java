package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenFixedEvidenceTest {
    private final SortedMap<Integer,String> rows=new TreeMap<>(Comparator.reverseOrder());
    QwenFixedEvidenceTest() {
        rows.put(93,"倒入清水");
        rows.put(7,"加入面条");
    }

    @ParameterizedTest
    @ValueSource(strings={"null","[]","{}","{\"倒入清水\":\"明示\"}",
        "{\"加入面条\":\"无关\",\"清水\":\"明示\"}",
        "{\"加入面条\":\"无关\",\"倒入清水\":\"明示\",\"额外句\":\"无关\"}",
        "{\"加入面条\":\"无关\",\"倒入清水\":\"明示\",\"倒入清水\":\"无关\"}",
        "{\"加入面条\":\"无关\",\"倒入清水\":null}",
        "{\"加入面条\":\"无关\",\"倒入清水\":\"可能\"}",
        "{\"加入面条\":\"无关\",\"倒入清水\":\"明示\"}{}"})
    void noQuotationOutsideTheCandidateSet(String content) throws Exception {
        var d=QwenFixedEvidence.decode(200,SemanticFixture.envelope(content),rows);
        assertNotNull(d.reply().issue());
        assertNull(d.reply().ids());
        assertTrue(d.labels().isEmpty());
        assertFalse(d.toString().contains("清水"));
        assertEquals(200,d.reply().input());
        assertEquals(20,d.reply().output());
    }

    @Test void exactKeysNotIterationOrderIdentifyEvidence() throws Exception {
        var response=SemanticFixture.envelope("{\"倒入清水\":\"明示\",\"加入面条\":\"无关\"}");
        var d=QwenFixedEvidence.decode(200,response,rows);
        assertEquals(List.of(93),d.reply().ids());
        assertEquals(List.of("无关","明示"),d.labels());
        rows.put(7,"倒入清水");
        assertThrows(IllegalArgumentException.class,() -> QwenFixedEvidence.body("倒水",rows));
        assertNotNull(QwenFixedEvidence.decode(200,response,rows).reply().issue());
        rows.put(7,"水".repeat(100));
        assertThrows(IllegalArgumentException.class,() -> QwenFixedEvidence.body("倒水",rows));
        rows.put(8,"拌匀");
        assertThrows(IllegalArgumentException.class,() -> QwenFixedEvidence.body("倒水",rows));
    }
}
