package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class QwenAnswerCasesTest {
    @Test void frozenShapeAndLabels() {
        var rows = QwenAnswerCases.all();
        assertEquals(List.of("D01","D02","H01","H02","H03","H04","H05","H06","H07","H08"),
                rows.stream().map(QwenAnswerCases.Sample::id).toList());
        assertEquals(10, rows.stream().map(QwenAnswerCases.Sample::id).distinct().count());
        assertEquals(List.of(2), rows.get(0).expected());
        assertEquals(List.of(3), rows.get(1).expected());
        assertEquals(List.of(2), rows.get(2).expected());
        assertEquals(List.of(1,3), rows.get(3).expected());
        assertEquals(List.of(), rows.get(4).expected());
        assertEquals(List.of(2), rows.get(5).expected());
        assertEquals(List.of(3), rows.get(6).expected());
        assertEquals(List.of(3), rows.get(7).expected());
        assertEquals(List.of(1), rows.get(8).expected());
        assertEquals(List.of(), rows.get(9).expected());
        for (var row : rows) {
            assertTrue(row.action().matches("[一-龥]{2,6}"), row.id());
            assertTrue(row.steps().size() >= 3 && row.steps().size() <= 4, row.id());
            assertEquals(row.steps().size(), row.steps().stream().distinct().count(), row.id());
            for (String step : row.steps())
                assertTrue(step.length() <= 16 && step.matches("[一-龥，]+"), row.id());
            int previous = 0;
            for (int n : row.expected()) {
                assertTrue(n > previous && n <= row.steps().size(), row.id());
                previous = n;
            }
        }
        assertTrue(QwenAnswerCases.digest().matches("[0-9a-f]{64}"));
        assertEquals("d225565799fae1bb4caf301ea9c3e02418e114e03cc14a890fd6c45e3b9379c6", QwenAnswerCases.digest());
    }

    @Test void baselineUsesOnlyTextAndExcludesNegation() {
        var rows = QwenAnswerCases.all();
        assertEquals(List.of(2), QwenAnswerCases.baseline(rows.get(0)));
        assertEquals(List.of(3), QwenAnswerCases.baseline(rows.get(1)));
        assertEquals(List.of(1,3), QwenAnswerCases.baseline(rows.get(3)));
        assertEquals(List.of(), QwenAnswerCases.baseline(rows.get(4)));
        // 同义改写不含字面动作，基线漏选，独立标注保留正确步号。
        assertEquals(List.of(), QwenAnswerCases.baseline(rows.get(5)));
        assertEquals(List.of(), QwenAnswerCases.baseline(rows.get(8)));
        var changed = new QwenAnswerCases.Sample("X", "撒葱", rows.get(1).steps(), List.of(1));
        assertEquals(List.of(3), QwenAnswerCases.baseline(changed));
    }

    @Test
    void compareBaselinePerGroup() {
        var all = QwenAnswerCases.all();
        assertEquals(List.of("H04", "H07"), all.stream()
                .filter(s -> !s.expected().equals(QwenAnswerCases.baseline(s)))
                .map(QwenAnswerCases.Sample::id).toList());
    }
}
