package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.SortedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class QwenStepLabelsTest {
    private static SortedMap<Integer, String> rows() {
        var rows = new TreeMap<Integer, String>();
        rows.put(8, "先洗净香菜");
        rows.put(12, "将香菜剁成细末");
        rows.put(20, "装盘");
        return rows;
    }

    private static QwenEvidence.SemanticReply parse(String content) throws Exception {
        return QwenStepLabels.parse(200, SemanticFixture.envelope(content), rows());
    }

    @Test void directAndEquivalentLabelsReturnSupportedOriginalIdsInRowOrder() throws Exception {
        var direct = parse("{\"labels\":[\"无关\",\"明示\",\"明示\"]}");
        assertNull(direct.issue());
        assertEquals("direct", direct.relation());
        assertEquals(java.util.List.of(12, 20), direct.ids());

        var equivalent = parse("{\"labels\":[\"等义\",\"无关\",\"明示\"]}");
        assertNull(equivalent.issue());
        assertEquals("equivalent", equivalent.relation());
        assertEquals(java.util.List.of(8, 20), equivalent.ids());
    }

    @Test void supportWithContradictionIsConflictAndNoSupportIsUnknown() throws Exception {
        var conflict = parse("{\"labels\":[\"反证\",\"明示\",\"无关\"]}");
        assertNull(conflict.issue());
        assertEquals("conflict", conflict.relation());
        assertTrue(conflict.ids().isEmpty());

        var unknown = parse("{\"labels\":[\"反证\",\"无关\",\"反证\"]}");
        assertNull(unknown.issue());
        assertEquals("unknown", unknown.relation());
        assertTrue(unknown.ids().isEmpty());
    }

    @Test void malformedLabelPayloadsReturnIssueAndNoIds() throws Exception {
        String[] malformed = {
                "{\"labels\":[\"明示\",\"等义\"]}",
                "{\"labels\":[\"明示\",\"等义\",\"无关\"],\"extra\":true}",
                "{\"labels\":[\"明示\",\"未知\",\"无关\"]}",
                "{\"labels\":\"明示\"}",
                "{\"labels\":[\"明示\",\"等义\",\"无关\"],\"labels\":[\"无关\",\"无关\",\"无关\"]}"
        };
        for (String content : malformed) {
            var reply = parse(content);
            assertNotNull(reply.issue(), content);
            assertNull(reply.ids(), content);
        }
    }

    @Test void malformedEnvelopeReturnsIssueAndNoIds() throws Exception {
        var reply = QwenStepLabels.parse(503,
                SemanticFixture.envelope("{\"labels\":[\"明示\",\"无关\",\"无关\"]}"), rows());
        assertNotNull(reply.issue());
        assertNull(reply.ids());
    }

    @Test void reverseComparatorCannotReorderTheOriginalPositions() throws Exception {
        SortedMap<Integer, String> reverse = new TreeMap<>(java.util.Comparator.reverseOrder());
        reverse.putAll(rows());
        var result = QwenStepLabels.decode(200,
                SemanticFixture.envelope("{\"labels\":[\"明示\",\"无关\",\"无关\"]}"), reverse);
        assertEquals(java.util.List.of(8), result.reply().ids());
        assertEquals(java.util.List.of("明示", "无关", "无关"), result.labels());
    }

    @Test void invalidCandidateIdsKeepUsageAndDiscardSelections() throws Exception {
        var invalid = rows();
        invalid.put(0, "不得引用");
        var result = QwenStepLabels.decode(200,
                SemanticFixture.envelope("{\"labels\":[\"明示\",\"无关\",\"无关\",\"无关\"]}"), invalid);
        assertEquals(QwenEvidence.Issue.IDS, result.reply().issue());
        assertNull(result.reply().ids());
        assertTrue(result.labels().isEmpty());
        assertEquals(200, result.reply().input());
        assertEquals(20, result.reply().output());
    }
}
