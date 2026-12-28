package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenJointCommandTest {
    @TempDir Path root;
    private final UUID id = UUID.randomUUID();
    private Map<String, String> approved() {
        return Map.of("GUDU_JOINT_ID", id.toString(),
                "GUDU_JOINT_SHA256", QwenJointTrial.FROZEN,
                "GUDU_JOINT_MAX_NANO", "13000000", "DASHSCOPE_API_KEY", "local-placeholder");
    }

    @Test
    void planDoesNotReadSecretsOrCreateState() throws Exception {
        String plan = QwenJointCommand.invoke("--plan", Map.of(), root, (ranking, body) -> fail());
        assertTrue(plan.contains("fingerprint"));
        assertFalse(plan.contains("local-placeholder"));
        try (var files = Files.list(root)) { assertEquals(0, files.count()); }
    }

    @Test
    void executionRequiresEveryExactAuthorizationFieldAndAnAllowedAction() throws Exception {
        var approved = approved();
        for (String key : approved.keySet()) {
            var missing = new HashMap<>(approved);
            missing.remove(key);
            assertThrows(IllegalArgumentException.class,
                    () -> QwenJointCommand.invoke("--dev", missing, root, (ranking, body) -> fail()));
        }
        var wrongFingerprint = new HashMap<>(approved);
        wrongFingerprint.put("GUDU_JOINT_SHA256", "0".repeat(64));
        assertThrows(IllegalArgumentException.class,
                () -> QwenJointCommand.invoke("--prepare", wrongFingerprint, root, (ranking, body) -> fail()));
        assertThrows(IllegalArgumentException.class,
                () -> QwenJointCommand.invoke("--url", approved, root, (ranking, body) -> fail()));
        assertFalse(Files.exists(root.resolve("trials.mv.db")));
    }

    @Test
    void approvalAndPhaseReportsCannotBeCreatedTwice() throws Exception {
        var approved = approved();
        QwenJointCommand.invoke("--prepare", approved, root, (ranking, body) -> fail());
        assertTrue(Files.isRegularFile(root.resolve("trials.mv.db")));
        assertThrows(IllegalStateException.class,
                () -> QwenJointCommand.invoke("--prepare", approved, root, (ranking, body) -> fail()));
        // 协议错误后不允许重开同一批。
        assertThrows(IllegalStateException.class,
                () -> QwenJointCommand.invoke("--dev", approved, root, (ranking, body) -> "{}"));
        assertThrows(IllegalStateException.class,
                () -> QwenJointCommand.invoke("--dev", approved, root, (ranking, body) -> fail()));
    }
}
