package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenPromptBoundaryTest {
    @TempDir Path root;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Map<String,String> env = Map.of("DASHSCOPE_API_KEY","test-placeholder",
            "GUDU_COMPARE_ID",UUID.randomUUID().toString(),"GUDU_COMPARE_SHA256",QwenPromptComparison.FROZEN,
            "GUDU_COMPARE_MAX_NANO","6758400");

    @Test void noNetworkOrStateWhenAuthorizationDiffers() throws Exception {
        for (var field : env.keySet()) {
            var changed = new HashMap<>(env);
            changed.put(field,"");
            assertThrows(IllegalArgumentException.class,
                    () -> QwenPromptComparison.invoke("--once",changed,root,b -> fail()));
        }
        try (var files = Files.list(root)) { assertTrue(files.findAny().isEmpty()); }
        assertEquals(QwenPromptComparison.FROZEN,JSON.readTree(
                QwenPromptComparison.invoke("--plan",Map.of(),root,b->fail())).path("fingerprint").asText());
    }

    @Test void malformedKnownResponseStopsAndOmitsUnexpectedFields() throws Exception {
        var count = new AtomicInteger();
        var report = QwenPromptComparison.invoke("--once",env,root,body -> {
            count.incrementAndGet();
            return new QwenAnswerTrial.Response(200,SemanticFixture.envelope("{\"privateKey\":\"privateContent\"}"));
        });
        var json=JSON.readTree(report);
        assertEquals(1,count.get());
        assertEquals("INTERRUPTED",json.path("status").asText());
        assertEquals("STRUCTURE",json.at("/rows/0/issue").asText());
        assertEquals(56000,json.path("nano").asLong());
        assertFalse(report.contains("private"));
        assertEquals(report, Files.readString(root.resolve("result.json")));
    }

    @Test void lateStopSettlesAndWithholdsSelection() throws Exception {
        var report = JSON.readTree(QwenPromptComparison.invoke("--once",env,root,body -> {
            Files.createFile(root.resolve("STOP"));
            return new QwenAnswerTrial.Response(200,SemanticFixture.reply(body,"direct",1));
        }));
        assertEquals("INTERRUPTED",report.path("status").asText());
        assertEquals(1,report.path("rows").size());
        assertEquals("STOP",report.at("/rows/0/issue").asText());
        assertTrue(report.at("/rows/0/selected").isEmpty());
        assertEquals(56000,report.path("nano").asLong());
    }
}
