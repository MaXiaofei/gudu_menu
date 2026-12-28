package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QwenJointCasesTest {
    @Test
    void hasTwelveUniqueTwoStepSamplesWithSafeTextAndValidExpectedSteps() {
        List<SemanticReplayCases.Sample> samples = QwenJointCases.all();
        assertEquals(12, samples.size());
        Set<String> ids = new HashSet<>();
        for (var sample : samples) {
            assertTrue(ids.add(sample.id()), "duplicate id: " + sample.id());
            assertEquals(2, sample.steps().size(), sample.id());
            assertTrue(QwenEvidence.safe(sample.action(), 12), sample.id() + " action");
            for (String step : sample.steps()) {
                assertTrue(QwenEvidence.safe(step, 120), sample.id() + " step");
            }
            assertFalse(sample.expected().stream().anyMatch(n -> n == null || n < 1 || n > 2), sample.id());
            assertEquals(sample.expected().size(), new HashSet<>(sample.expected()).size(), sample.id());
        }
        assertEquals(Set.of("M01", "M02", "M03", "M04", "M05", "M06", "M07", "M08", "M09", "M10", "M11", "M12"), ids);
    }

    @Test
    void developmentAndAcceptanceGroupsHaveRequiredRelations() {
        List<SemanticReplayCases.Sample> samples = QwenJointCases.all();
        List<SemanticReplayCases.Sample> development = samples.subList(0, 4);
        List<SemanticReplayCases.Sample> acceptance = samples.subList(4, 12);
        assertEquals(List.of("direct", "equivalent", "unknown", "conflict"),
                development.stream().map(SemanticReplayCases.Sample::relation).toList());
        assertEquals(8, acceptance.size());
        assertTrue(acceptance.stream()
                .allMatch(s -> Set.of("direct", "equivalent", "unknown", "conflict").contains(s.relation())));

        assertPositionBalance(development, 1, 1);
        assertPositionBalance(acceptance, 2, 2);
        assertNegativeBalance(development, 1);
        assertNegativeBalance(acceptance, 2);
    }

    private static void assertPositionBalance(List<SemanticReplayCases.Sample> samples, int first, int second) {
        assertEquals(first, samples.stream().filter(s -> !s.expected().isEmpty() && s.expected().get(0) == 1).count());
        assertEquals(second, samples.stream().filter(s -> !s.expected().isEmpty() && s.expected().get(0) == 2).count());
    }

    private static void assertNegativeBalance(List<SemanticReplayCases.Sample> samples, int expectedPerKind) {
        assertEquals(expectedPerKind, samples.stream().filter(s -> s.relation().equals("unknown")).count());
        assertEquals(expectedPerKind, samples.stream().filter(s -> s.relation().equals("conflict")).count());
        assertTrue(samples.stream().filter(s -> Set.of("unknown", "conflict").contains(s.relation()))
                .allMatch(s -> s.expected().isEmpty()));
    }
}
