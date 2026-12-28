package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QwenProbeBoundaryTest {
    @TempDir Path root;
    private final Map<String,String> env = Map.of("DASHSCOPE_API_KEY","offline-placeholder",
            "GUDU_PROBE_ID",UUID.randomUUID().toString(),"GUDU_PROBE_SHA256",QwenProbe.FROZEN,
            "GUDU_PROBE_MAX_NANO","281600");

    @Test void exactOriginalPayloadAndLateStop() throws Exception {
        String summary = QwenProbe.invoke("--once",env,root,body -> {
            assertEquals(632,Recipe.bytes(body));
            assertEquals("694e02dd6b52019e7c4491ef2eafe12c515a885786021d7213ffd76079e5bff3",Recipe.hash(body));
            Files.createFile(root.resolve("STOP"));
            return new QwenAnswerTrial.Response(200,SemanticFixture.reply(body,"direct",1));
        });
        var result = SemanticFixture.JSON.readTree(summary);
        assertEquals("STOP",result.path("issue").asText());
        assertFalse(result.has("matched"));
        assertFalse(result.has("structure"));
        assertTrue(result.path("settled").asBoolean());
        assertEquals(56000,result.path("nano").asLong());
    }

    @Test void legalWrongIdIsSeparateFromProtocolFailure() throws Exception {
        String summary = QwenProbe.invoke("--once",env,root,body -> {
            return new QwenAnswerTrial.Response(200,SemanticFixture.reply(body,"direct",2));
        });
        var result = SemanticFixture.JSON.readTree(summary);
        assertEquals("OK",result.path("issue").asText());
        assertTrue(result.path("matched").isBoolean());
        assertFalse(result.path("matched").booleanValue());
    }
}
