package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenTrialCommandTest {
    @TempDir Path root;
    private final UUID id = UUID.randomUUID();
    private final Map<String, String> approved = Map.of(
            "GUDU_QWEN_TRIAL_ID", id.toString(),
            "GUDU_QWEN_TRIAL_SHA256", QwenAnswerTrial.FROZEN,
            "GUDU_QWEN_TRIAL_MAX_NANO", "10000000",
            "DASHSCOPE_API_KEY", "local-placeholder");

    @Test
    void normalInvocationCannotOpenTheDatabaseOrConstructARequest() throws Exception {
        String plan = QwenTrialCommand.invoke("--plan", Map.of(), root, body -> fail());
        assertTrue(plan.contains("5632000"));
        assertFalse(plan.contains("local-placeholder"));
        for (String key : approved.keySet()) {
            var missing = new java.util.HashMap<>(approved);
            missing.remove(key);
            assertThrows(IllegalArgumentException.class,
                    () -> QwenTrialCommand.invoke("--dev", missing, root, body -> fail()));
        }
        assertThrows(IllegalArgumentException.class,
                () -> QwenTrialCommand.invoke("--url", approved, root, body -> fail()));
        assertFalse(Files.exists(root.resolve("trials.mv.db")));
    }

    @Test
    void lostDatabaseCannotRearmAnExistingApproval() throws Exception {
        QwenTrialCommand.invoke("--prepare", approved, root, body -> fail());
        Files.move(root.resolve("trials.mv.db"), root.resolve("lost-db"));
        for (String action : new String[]{"--prepare", "--dev", "--holdout"})
            assertThrows(IllegalStateException.class,
                    () -> QwenTrialCommand.invoke(action, approved, root, body -> fail()));
        assertFalse(Files.exists(root.resolve("trials.mv.db")));
    }

    @Test
    void stopBeforeASecondRequestSuppressesTheFirstAnswerAndRetainsCosts() throws Exception {
        QwenTrialCommand.invoke("--prepare", approved, root, body -> fail());
        var sent = new AtomicInteger();
        String report = QwenTrialCommand.invoke("--dev", approved, root, body -> {
            sent.incrementAndGet();
            Files.createFile(root.resolve("STOP"));
            return QwenAnswerTrialTest.correct(body);
        });
        assertEquals(1, sent.get());
        assertTrue(report.contains("PAUSED"));
        assertFalse(report.contains("local-placeholder"));
        assertFalse(report.contains("上锅蒸熟"));
        assertThrows(IllegalStateException.class,
                () -> QwenTrialCommand.invoke("--holdout", approved, root, body -> fail()));
    }

    @Test
    void preparedPermitExpiresEvenIfNeverUsed() throws Exception {
        var clock = Clock.systemUTC();
        try (var trial = new QwenAnswerTrial(root, id, clock)) {
            trial.approve(QwenAnswerTrial.FROZEN);
        }
        try (var trial = new QwenAnswerTrial(root, id,
                Clock.offset(clock, java.time.Duration.ofHours(1)))) {
            assertThrows(IllegalStateException.class, () -> trial.execute("DEV", body -> fail()));
            assertEquals(0, trial.total());
        }
    }

    @Test
    void separateProcessesCannotReplayPaidStages() throws Exception {
        assertEquals(0, worker("--prepare"));
        assertEquals(3, worker("--holdout"));
        assertEquals(0, worker("--dev"));
        assertEquals(3, worker("--dev"));
        assertEquals(0, worker("--holdout"));
        assertEquals(3, worker("--holdout"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var result = json.readTree(Files.readString(root.resolve("HOLDOUT.json")));
        assertTrue(result.path("passed").asBoolean());
        assertEquals(8, result.path("rows").size());
        assertEquals(152000, result.path("chargedOrHeldNano").asLong());
    }

    private int worker(String action) throws Exception {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), QwenTrialCommandTest.class.getName(),
                root.toString(), id.toString(), action);
        // 测试进程完全不继承环境变量，传输实现只接受合成数据。
        process.environment().clear();
        process.redirectErrorStream(true);
        process.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        var child = process.start();
        try {
            assertTrue(child.waitFor(25, java.util.concurrent.TimeUnit.SECONDS));
            return child.exitValue();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        var synthetic = Map.of("GUDU_QWEN_TRIAL_ID", args[1],
                "GUDU_QWEN_TRIAL_SHA256", QwenAnswerTrial.FROZEN,
                "GUDU_QWEN_TRIAL_MAX_NANO", "10000000", "DASHSCOPE_API_KEY", "local-placeholder");
        try {
            QwenTrialCommand.invoke(args[2], synthetic, Path.of(args[0]), QwenAnswerTrialTest::correct);
        } catch (IllegalStateException denied) {
            System.exit(3);
        }
    }

    @Test
    void wireUsesTheFixedBeijingDestinationAndCannotFollowRedirects() throws Exception {
        var connection = org.mockito.Mockito.mock(javax.net.ssl.HttpsURLConnection.class);
        var mock = org.mockito.Mockito.when(connection.getURL());
        mock.thenReturn(QwenEvidence.ENDPOINT.toURL());
        var sent = new java.io.ByteArrayOutputStream();
        org.mockito.Mockito.when(connection.getOutputStream()).thenReturn(sent);
        org.mockito.Mockito.when(connection.getResponseCode()).thenReturn(302);
        String body = QwenEvidence.body("收汁", Map.of(1, "大火收汁", 2, "起锅"), false);
        var result = QwenTrialCommand.post(connection, "synthetic-key", body);
        assertEquals(302, result.status());
        assertEquals(body, sent.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertFalse(result.toString().contains("synthetic-key"));
        org.mockito.Mockito.verify(connection).setInstanceFollowRedirects(false);
        org.mockito.Mockito.verify(connection).setFixedLengthStreamingMode(Recipe.bytes(body));
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.never()).getInputStream();
        org.mockito.Mockito.verify(connection).disconnect();
    }

    @Test
    void noSecretsOrPayloadReachUnexpectedHost() throws Exception {
        var connection = org.mockito.Mockito.mock(javax.net.ssl.HttpsURLConnection.class);
        org.mockito.Mockito.when(connection.getURL()).thenReturn(java.net.URI.create("https://example.invalid").toURL());
        assertThrows(IllegalArgumentException.class, () -> QwenTrialCommand.post(connection, "fake-key", "{}"));
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.never()).setRequestProperty(
                org.mockito.Mockito.anyString(), org.mockito.Mockito.anyString());
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.never()).getOutputStream();
    }
}
