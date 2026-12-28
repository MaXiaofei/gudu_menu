package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long CAP = 281600L;

    @TempDir Path temp;

    private Map<String, String> authorized() {
        var env = new HashMap<String, String>();
        env.put("GUDU_PROBE_ID", UUID.randomUUID().toString());
        env.put("GUDU_PROBE_SHA256", QwenProbe.FROZEN);
        env.put("GUDU_PROBE_MAX_NANO", Long.toString(CAP));
        env.put("DASHSCOPE_API_KEY", "fake-probe-key-123");
        return env;
    }

    private JsonNode invokeOnce(Map<String, String> env, Path root,
                                QwenAnswerTrial.Transport transport) throws Exception {
        return JSON.readTree(QwenProbe.invoke("--once", env, root, transport));
    }

    @Test void planDoesNotWriteAnything() throws Exception {
        Path root = temp.resolve("untouched");
        JsonNode plan = JSON.readTree(QwenProbe.invoke("--plan", Map.of(), root,
                body -> { throw new AssertionError("plan must not call transport"); }));
        assertEquals("M01", plan.path("id").asText());
        assertEquals(1, plan.path("requests").asInt());
        assertEquals(CAP, plan.path("nano").asLong());
        assertFalse(Files.exists(root));
    }

    @Test void onceReturnsSanitizedSuccessReport() throws Exception {
        var env = authorized();
        JsonNode report = invokeOnce(env, temp.resolve("success"), body ->
                new QwenAnswerTrial.Response(200, SemanticFixture.reply(body, "direct", 1)));
        assertEquals("OK", report.path("issue").asText());
        assertEquals(56000L, report.path("nano").asLong());
        assertTrue(report.path("settled").asBoolean());
        assertTrue(report.path("matched").asBoolean());
    }

    @Test void malformedSemanticReplyReturnsSanitizedStructureIssue() throws Exception {
        var env = authorized();
        String privateField = "private_probe_marker";
        JsonNode report = invokeOnce(env, temp.resolve("structure"), body ->
                new QwenAnswerTrial.Response(200, SemanticFixture.envelope(
                        "{\"relation\":\"direct\",\"ids\":[1],\"" + privateField + "\":\"secret-value\"}")));
        assertEquals("STRUCTURE", report.path("issue").asText());
        assertEquals(56000L, report.path("nano").asLong());
        String serialized = report.toString();
        assertFalse(serialized.contains(privateField));
        assertFalse(serialized.contains("secret-value"));
    }

    @Test void transportTimeoutReturnsBoundedFailureReport() throws Exception {
        JsonNode report = invokeOnce(authorized(), temp.resolve("timeout"), body -> {
            throw new java.io.IOException("private transport detail");
        });
        assertEquals("TRANSPORT", report.path("issue").asText());
        assertEquals(CAP, report.path("nano").asLong());
        assertFalse(report.toString().contains("private transport detail"));
    }

    @Test void rejectsUnauthorizedAndRepeatedRunsBeforeTransport() throws Exception {
        Path unauthorizedRoot = temp.resolve("unauthorized");
        var unauthorized = authorized();
        unauthorized.put("GUDU_PROBE_SHA256", "wrong");
        var called = new AtomicBoolean();
        assertThrows(IllegalArgumentException.class, () -> QwenProbe.invoke("--once", unauthorized,
                unauthorizedRoot, body -> { called.set(true); return null; }));
        assertFalse(called.get());
        assertFalse(Files.exists(unauthorizedRoot));

        var repeated = authorized();
        Path repeatRoot = temp.resolve("repeated");
        var response = (QwenAnswerTrial.Transport) body -> new QwenAnswerTrial.Response(
                200, SemanticFixture.reply(body, "direct", 1));
        QwenProbe.invoke("--once", repeated, repeatRoot, response);
        assertThrows(Exception.class, () -> QwenProbe.invoke("--once", repeated, repeatRoot,
                body -> { called.set(true); return null; }));
        assertFalse(called.get());
    }

    @Test void refusesStoppedProbeDirectory() throws Exception {
        var env = authorized();
        Path root = Files.createDirectory(temp.resolve("stopped"));
        Files.createFile(root.resolve("STOP"));
        var called = new AtomicBoolean();
        assertThrows(IllegalStateException.class, () -> QwenProbe.invoke("--once", env, root,
                body -> { called.set(true); return null; }));
        assertFalse(called.get());
    }
}
