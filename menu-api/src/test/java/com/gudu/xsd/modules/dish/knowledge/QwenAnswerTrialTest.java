package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenAnswerTrialTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;
    private final UUID run = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-03T04:00:00Z"), ZoneOffset.UTC);

    private QwenAnswerTrial open() throws Exception {
        return new QwenAnswerTrial(directory, run, clock);
    }

    @Test
    void ordinaryRunRequiresExplicitFreshApprovalAndPinnedRequest() throws Exception {
        var plan = QwenAnswerTrial.plan();
        assertEquals(5_632_000, plan.reservedNano());
        assertEquals(20, plan.requests());
        assertTrue(plan.maxBytes() + 128 <= 1024);
        assertEquals(QwenAnswerTrial.FROZEN, plan.fingerprint());
        assertFalse(Files.exists(directory.resolve("trials.mv.db")));
        try (var trial = open()) {
            assertThrows(IllegalArgumentException.class, () -> trial.approve("0".repeat(64)));
            assertThrows(IllegalStateException.class, () -> trial.execute("DEV", body -> fail()));
            trial.approve(plan.fingerprint());
            assertThrows(IllegalStateException.class, () -> trial.execute("HOLDOUT", body -> fail()));
            assertThrows(IllegalArgumentException.class, () -> trial.execute("other", body -> fail()));
            assertEquals(0, trial.total());
        }
    }

    @Test
    void durableDevelopmentReceiptRequiredForHoldout() throws Exception {
        try (var trial = open()) {
            trial.approve(QwenAnswerTrial.FROZEN);
            var dev = trial.execute("DEV", QwenAnswerTrialTest::correct);
            assertTrue(dev.passed());
            assertEquals(2, dev.rows().size());
            assertEquals(2L * (40 * 200 + 9 * 800), trial.total());
        }
        try (var trial = open()) {
            assertThrows(IllegalStateException.class, () -> trial.approve(QwenAnswerTrial.FROZEN));
            assertThrows(IllegalStateException.class, () -> trial.execute("DEV", body -> fail()));
            var report = trial.execute("HOLDOUT", QwenAnswerTrialTest::correct);
            assertTrue(report.passed());
            assertEquals(8, report.rows().size());
            assertEquals(10L * (40 * 200 + 9 * 800), trial.total());
            assertThrows(IllegalStateException.class, () -> trial.execute("HOLDOUT", body -> fail()));
            for (var row : QwenAnswerCases.all()) {
                for (var raw : row.steps()) assertFalse(report.toString().contains(raw));
            }
        }
    }

    @Test
    void timeoutPreservesHoldAndStopsBothBatchesIncludingAfterRestart() throws Exception {
        var calls = new AtomicInteger();
        try (var trial = open()) {
            trial.approve(QwenAnswerTrial.FROZEN);
            var report = trial.execute("DEV", body -> {
                calls.incrementAndGet();
                throw new IOException("synthetic-sensitive-canary");
            });
            assertFalse(report.passed());
            assertFalse(report.toString().contains("synthetic-sensitive-canary"));
            assertEquals(1, calls.get());
        }
        try (var trial = open()) {
            assertEquals(281600, trial.total());
            assertThrows(IllegalStateException.class, () -> trial.execute("DEV", body -> fail()));
            assertThrows(IllegalStateException.class, () -> trial.execute("HOLDOUT", body -> fail()));
        }
    }

    @Test
    void lateAnswerStillBilledButNotPublished() throws Exception {
        try (var trial = open()) {
            trial.approve(QwenAnswerTrial.FROZEN);
            var report = trial.execute("DEV", body -> {
                trial.disable();
                return correct(body);
            });
            assertFalse(report.passed());
            assertTrue(report.rows().get(0).selected().isEmpty());
            assertEquals(40 * 200 + 9 * 800, trial.total());
        }
    }

    @Test
    void emptyChoiceIsAValidRefusalNotAReasonToRetry() throws Exception {
        try (var trial = open()) {
            trial.approve(QwenAnswerTrial.FROZEN);
            var calls = new AtomicInteger();
            var result = trial.execute("DEV", body -> {
                calls.incrementAndGet();
                return reply("{\"ids\":[]}");
            });
            assertFalse(result.passed());
            assertEquals(1, calls.get());
            assertThrows(IllegalStateException.class, () -> trial.execute("HOLDOUT", body -> fail()));
        }
    }

    /** 仅用于离线演练，不经由真实传输。 */
    static QwenAnswerTrial.Response correct(String body) throws IOException {
        return simulate(body, QwenAnswerCases.Sample::expected);
    }

    private static QwenAnswerTrial.Response simulate(String body,
            Function<QwenAnswerCases.Sample, List<Integer>> choose) throws IOException {
        var input = JSON.readTree(JSON.readTree(body).path("messages").get(1).path("content").asText());
        var sample = QwenAnswerCases.all().stream()
                .filter(s -> s.action().equals(input.path("action").asText())).findFirst().orElseThrow();
        var ids = choose.apply(sample).stream().map(i -> input.path("rows").get(i - 1).path("id").asInt()).toList();
        return reply(JSON.writeValueAsString(Map.of("ids", ids)));
    }

    private static QwenAnswerTrial.Response reply(String content) throws IOException {
        return new QwenAnswerTrial.Response(200,
                "{\"model\":\"qwen3.7-flash\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\","
                + "\"message\":{\"role\":\"assistant\",\"content\":" + JSON.writeValueAsString(content)
                + "}}],\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":9,\"total_tokens\":49}}");
    }

    @Test
    void unsupportedSelectionsStopAcceptanceWithoutRetryOrSupplement() throws Exception {
        for (String target : List.of("H05", "H08")) {
            Path isolated = Files.createDirectory(directory.resolve(target));
            try (var trial = new QwenAnswerTrial(isolated, UUID.randomUUID(), clock)) {
                trial.approve(QwenAnswerTrial.FROZEN);
                assertTrue(trial.execute("DEV", QwenAnswerTrialTest::correct).passed());
                var calls = new AtomicInteger();
                var report = trial.execute("HOLDOUT", body -> {
                    calls.incrementAndGet();
                    return simulate(body, sample -> {
                        if (!sample.id().equals(target)) return sample.expected();
                        return target.equals("H05") ? List.of(1, 3) : List.of(3);
                    });
                });
                int count = target.equals("H05") ? 5 : 8;
                assertFalse(report.passed());
                assertEquals(count, report.rows().size());
                var last = report.rows().get(count - 1);
                assertEquals(target, last.id());
                assertEquals(target.equals("H05") ? List.of(1, 3) : List.of(3), last.selected());
                assertEquals(target.equals("H05") ? List.of(3) : List.of(), last.citations());
                assertEquals("UNSUPPORTED", last.outcome());
                assertFalse(last.correct());
                assertEquals(1, last.calls());
                assertEquals(count, calls.get());
                assertEquals(40 * count, report.rows().stream().mapToInt(QwenAnswerTrial.Row::input).sum());
                assertEquals(9 * count, report.rows().stream().mapToInt(QwenAnswerTrial.Row::output).sum());
                assertEquals((2L + count) * (40 * 200 + 9 * 800), trial.total());
                assertThrows(IllegalStateException.class, () -> trial.execute("HOLDOUT", body -> fail()));
            }
        }
    }

    @Test
    void correctionCanOnlyRepairFormatOnce() throws Exception {
        var sends = new AtomicInteger();
        try (var trial = open()) {
            trial.approve(QwenAnswerTrial.FROZEN);
            var result = trial.execute("DEV", body -> {
                if (sends.incrementAndGet() == 1) return reply("not json");
                return correct(body);
            });
            assertTrue(result.passed());
            assertEquals(3, sends.get());
            assertEquals(3L * (40 * 200 + 9 * 800), trial.total());
        }
    }

    @Test
    void citationsRejectContradictionsAndForeignPositions() {
        var source = List.of("加盐", "不要加盐", "   ");
        assertEquals(List.of(1), QwenAnswerTrial.cite("加盐", source, List.of(1, 2)));
        // 仅选中不支持的步骤时，不能自动补入未选中的第 1 步。
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(2)).isEmpty());
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(1, 1)).isEmpty());
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(2, 2, 1)).isEmpty());
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(1, 0)).isEmpty());
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(1, 3)).isEmpty());
        assertTrue(QwenAnswerTrial.cite("加盐", source, List.of(1, 4)).isEmpty());
    }
}
