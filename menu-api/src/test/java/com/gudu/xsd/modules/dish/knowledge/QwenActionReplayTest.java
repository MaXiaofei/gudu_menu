package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** 仅重放 2026-12-22 脱敏报告的原始选择，不依赖模型、账本或仓库外层目录。 */
class QwenActionReplayTest {
    private static final Map<String, List<Integer>> SELECTED = Map.of(
            "D01", List.of(2),
            "D02", List.of(3),
            "H01", List.of(2),
            "H02", List.of(1, 3),
            "H03", List.of(),
            "H04", List.of(2),
            "H05", List.of(1, 3),
            "H06", List.of(3),
            "H07", List.of(1),
            "H08", List.of(3));

    @TestFactory
    Stream<DynamicTest> replayRecordedSelections() {
        var samples = QwenAnswerCases.all();
        assertEquals(samples.stream().map(QwenAnswerCases.Sample::id).sorted().toList(),
                SELECTED.keySet().stream().sorted().toList());
        return samples.stream().map(sample -> DynamicTest.dynamicTest(sample.id(), () -> {
            var selected = SELECTED.get(sample.id());
            var verified = QwenAnswerTrial.cite(sample.action(), sample.steps(), selected);
            assertEquals(sample.expected(), verified);
        }));
    }
}
