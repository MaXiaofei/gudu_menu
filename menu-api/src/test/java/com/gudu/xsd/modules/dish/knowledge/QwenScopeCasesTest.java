package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QwenScopeCasesTest {
    @Test
    void hasEightUniqueSafeTwoStepSamples() {
        List<SemanticReplayCases.Sample> samples = QwenScopeCases.all();
        assertEquals(8, samples.size());
        Set<String> ids = new HashSet<>();
        for (var sample : samples) {
            assertTrue(ids.add(sample.id()), "duplicate id: " + sample.id());
            assertEquals(2, sample.steps().size(), sample.id());
            assertTrue(QwenEvidence.safe(sample.action(), 12), sample.id() + " action");
            for (String step : sample.steps()) {
                assertTrue(QwenEvidence.safe(step, 20), sample.id() + " step");
            }
            assertFalse(sample.expected().stream().anyMatch(n -> n == null || n < 1 || n > 2), sample.id());
            assertEquals(sample.expected().size(), new HashSet<>(sample.expected()).size(), sample.id());
        }
        assertEquals(Set.of("M13", "M14", "M15", "M16", "M17", "M18", "M19", "M20"), ids);
        Set<String> actions = new HashSet<>();
        for (var prior : SemanticReplayCases.all()) actions.add(prior.action());
        for (var prior : QwenJointCases.all()) actions.add(prior.action());
        for (var sample : samples) assertTrue(actions.add(sample.action()), "duplicate action: " + sample.action());
    }

    @Test
    void balancesRelationsAndPositiveStepPositions() {
        List<SemanticReplayCases.Sample> samples = QwenScopeCases.all();
        assertEquals(2, samples.stream().filter(s -> s.relation().equals("direct")).count());
        assertEquals(2, samples.stream().filter(s -> s.relation().equals("equivalent")).count());
        assertEquals(2, samples.stream().filter(s -> s.relation().equals("unknown")).count());
        assertEquals(2, samples.stream().filter(s -> s.relation().equals("conflict")).count());
        var positives = samples.stream().filter(s -> Set.of("direct", "equivalent").contains(s.relation())).toList();
        assertEquals(2, positives.stream().filter(s -> s.expected().equals(List.of(1))).count());
        assertEquals(2, positives.stream().filter(s -> s.expected().equals(List.of(2))).count());
        assertTrue(samples.stream().filter(s -> Set.of("unknown", "conflict").contains(s.relation()))
                .allMatch(s -> s.expected().isEmpty()));
        var byId = samples.stream().collect(java.util.stream.Collectors.toMap(
                SemanticReplayCases.Sample::id, s -> s));
        assertTrue(byId.get("M17").steps().get(0).contains("冷藏前"));
        assertTrue(byId.get("M17").steps().get(1).contains("冷藏奶油"));
        assertTrue(byId.get("M18").action().startsWith("若"));
        assertTrue(byId.get("M18").steps().stream().noneMatch(s -> s.contains("若")));
        assertTrue(byId.get("M19").steps().stream().allMatch(s -> s.contains("同锅这批粥沸后")));
        assertTrue(byId.get("M20").steps().stream().allMatch(s -> s.contains("这份面糊本轮")));
        assertTrue(byId.get("M20").steps().get(0).contains("放入烤箱烘烤"));
        assertTrue(byId.get("M20").steps().get(1).contains("全程不进烤箱"));
    }
}
