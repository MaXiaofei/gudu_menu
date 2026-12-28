package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenAlignedPlanTest {
    @Test void newPlanIsReadOnlyBoundedAndDistinct(@TempDir Path root) throws Exception {
        var plan = SemanticFixture.JSON.readTree(QwenPromptComparison.invoke(
                "--aligned-plan", Map.of(), root.resolve("prior"), body -> fail("预检不得外发")));
        assertEquals(16, plan.path("requests").asInt());
        assertEquals(4505600, plan.path("nano").asLong());
        assertTrue(plan.path("maxBytes").asInt() > 0 && plan.path("maxBytes").asInt() <= 896);
        assertEquals(QwenPromptComparison.ALIGNED_HASH, plan.path("fingerprint").asText());
        assertNotEquals(QwenPromptComparison.STEP_HASH, plan.path("fingerprint").asText());
        try (var files = Files.list(root)) { assertTrue(files.findAny().isEmpty()); }
    }

    @Test void allSixteenBodiesChangeOnlyTheInstruction() throws Exception {
        var samples = new ArrayList<>(QwenJointCases.all().subList(4, 12));
        samples.addAll(QwenScopeCases.all());
        assertEquals(16, samples.size());
        String common = null;
        for (var sample : samples) {
            var rows = QwenJointTrial.rows(sample, false);
            var old = SemanticFixture.JSON.readTree(QwenStepPrompt.body(sample.action(), rows));
            var current = SemanticFixture.JSON.readTree(QwenStepPrompt.aligned(sample.action(), rows));
            var oldRules = ((ObjectNode) old.at("/messages/0")).remove("content");
            var newRules = ((ObjectNode) current.at("/messages/0")).remove("content");
            assertEquals(old, current, sample.id());
            assertNotEquals(oldRules, newRules);
            if (common == null) common = newRules.textValue();
            assertEquals(common, newRules.textValue());
            assertFalse(common.contains(sample.action()), sample.id());
            assertFalse(common.contains(sample.id()), sample.id());
        }
    }

    @Test void unknownUsageStopsAndKeepsTheFullReservation(@TempDir Path root) throws Exception {
        var tags = Map.of("DASHSCOPE_API_KEY", "test-placeholder",
                "GUDU_ALIGNED_ID", UUID.randomUUID().toString(),
                "GUDU_ALIGNED_MAX_NANO", "4505600",
                "GUDU_ALIGNED_SHA256", QwenPromptComparison.ALIGNED_HASH);
        var sent = new AtomicInteger();
        var result = SemanticFixture.JSON.readTree(QwenPromptComparison.invoke(
                "--aligned", tags, root.resolve("prior"), body -> {
                    sent.incrementAndGet();
                    return new QwenAnswerTrial.Response(200, "{}");
                }));
        assertEquals(1, sent.get());
        assertEquals("INTERRUPTED", result.path("status").asText());
        assertEquals("USAGE", result.at("/rows/0/issue").asText());
        assertEquals(281600, result.path("nano").asLong());
    }
}
