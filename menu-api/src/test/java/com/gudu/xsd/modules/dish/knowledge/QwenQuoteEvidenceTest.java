package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QwenQuoteEvidenceTest {
    private final SortedMap<Integer,String> rows = new TreeMap<>(Comparator.reverseOrder());
    QwenQuoteEvidenceTest() {
        rows.put(72,"拌匀后盛出");
        rows.put(13,"将其搅拌均匀");
        rows.put(44,"不拌");
    }

    private QwenStepLabels.Decision decode(String content) throws Exception {
        return QwenQuoteEvidence.decode(200,SemanticFixture.envelope(content),rows);
    }

    @Test void inputOrderAndSourceOrderCanDiffer() throws Exception {
        var result=decode("{\"明示\":[\"拌匀后盛出\"],\"等义\":[\"将其搅拌均匀\"],\"反证\":[]}");
        assertEquals(List.of(13,72),result.reply().ids());
        assertEquals(List.of("等义","无关","明示"),result.labels());
        assertEquals("equivalent",result.reply().relation());
        var both=decode("{\"明示\":[\"拌匀后盛出\"],\"等义\":[],\"反证\":[\"不拌\"]}");
        assertEquals("conflict",both.reply().relation());
        assertEquals(List.of(),both.reply().ids());
        var veto=decode("{\"明示\":[],\"等义\":[],\"反证\":[\"不拌\"]}");
        assertEquals("unknown",veto.reply().relation());
        assertEquals(List.of(),veto.reply().ids());
    }

    @ParameterizedTest
    @ValueSource(strings={
        "null","[]","{}","{\"明示\":[],\"反证\":[]}",
        "{\"明示\":[],\"等义\":[],\"反证\":[],\"伪造\":[]}",
        "{\"明示\":[],\"等义\":[],\"反证\":[],\"反证\":[]}",
        "{\"明示\":[],\"等义\":[],\"反证\":[]}{}",
        "{\"明示\":null,\"等义\":[],\"反证\":[]}",
        "{\"明示\":[72],\"等义\":[],\"反证\":[]}",
        "{\"明示\":[\"拌匀\"],\"等义\":[],\"反证\":[]}",
        "{\"明示\":[\"拌匀后盛出 \"],\"等义\":[],\"反证\":[]}",
        "{\"明示\":[\"拌匀后盛出\",\"伪造\"],\"等义\":[],\"反证\":[]}",
        "{\"明示\":[\"拌匀后盛出\",\"拌匀后盛出\"],\"等义\":[],\"反证\":[]}",
        "{\"明示\":[\"拌匀后盛出\"],\"等义\":[],\"反证\":[\"拌匀后盛出\"]}"})
    void noPartialCreditOrRawText(String content) throws Exception {
        var decision=decode(content);
        assertNotNull(decision.reply().issue());
        assertNull(decision.reply().ids());
        assertTrue(decision.labels().isEmpty());
        assertEquals(200,decision.reply().input());
        assertEquals(20,decision.reply().output());
        assertFalse(decision.toString().contains("伪造"));
        assertFalse(decision.toString().contains("拌匀"));
    }

    @Test void ambiguityAndOverflowAreBlockedBeforeSending() throws Exception {
        rows.put(53,"拌匀后盛出");
        assertThrows(IllegalArgumentException.class, () -> QwenQuoteEvidence.body("拌匀",rows,false));
        assertNotNull(decode("{\"明示\":[\"拌匀后盛出\"],\"等义\":[],\"反证\":[]}").reply().issue());
        rows.put(53,"姜".repeat(110));
        assertThrows(IllegalArgumentException.class, () -> QwenQuoteEvidence.body("拌匀",rows,true));
    }
}
