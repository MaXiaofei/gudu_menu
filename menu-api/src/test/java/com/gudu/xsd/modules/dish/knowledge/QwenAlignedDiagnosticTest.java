package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;

class QwenAlignedDiagnosticTest {
    @TempDir Path dir;

    private String run(String content, boolean stop) throws Exception {
        var calls = new AtomicInteger();
        var grant = Map.of("DASHSCOPE_API_KEY", "offline-placeholder",
                "GUDU_ALIGNED_ID", UUID.randomUUID().toString(),
                "GUDU_ALIGNED_SHA256", QwenPromptComparison.ALIGNED_HASH,
                "GUDU_ALIGNED_MAX_NANO", "4505600");
        var report = QwenPromptComparison.invoke("--aligned", grant, dir.resolve("prior"), body -> {
            calls.incrementAndGet();
            if (stop) Files.createFile(dir.resolve("qwen-aligned-check/STOP"));
            return new QwenAnswerTrial.Response(200, SemanticFixture.envelope(content));
        });
        assertEquals(1, calls.get());
        assertFalse(report.contains("private"));
        assertEquals(report, Files.readString(dir.resolve("qwen-aligned-check/result.json")));
        return report;
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"private":[]}                | FIELD_MISSING | -1
            {"labels":"private"}          | ARRAY_TYPE    | -1
            {"labels":["private"]}        | COUNT         | 1
            {"labels":[1,"private"]}      | ITEM_TYPE     | 2
            {"labels":[],"private":true}  | EXTRA_FIELDS  | 0
            {"labels":["private","无关"]} | BAD_LABEL     | 2
            """)
    void onlyFixedCodesAndCountsLeaveTheParser(String content, String reason, int count) throws Exception {
        var report = SemanticFixture.JSON.readTree(run(content, false));
        assertEquals("INTERRUPTED", report.path("status").asText());
        var row = report.at("/rows/0");
        assertEquals(56000, row.path("nano").asLong());
        assertFalse(row.path("correct").asBoolean());
        assertTrue(row.path("selected").isEmpty());
        var diagnostic = row.path("diagnostic");
        assertEquals(reason, diagnostic.path("reason").asText());
        assertEquals(2, diagnostic.path("expectedCount").intValue());
        assertEquals(count, diagnostic.path("actualCount").intValue());
        assertEquals(3, diagnostic.size());
    }

    @Test void lateStopSuppressesShapeEvenOnInvalidReply() throws Exception {
        var report = SemanticFixture.JSON.readTree(run("{\"labels\":[\"private\"]}", true));
        assertEquals("INTERRUPTED", report.path("status").asText());
        assertTrue(report.at("/rows/0/diagnostic").isEmpty());
    }
}
