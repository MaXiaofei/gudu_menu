package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QwenFlash38TrialTest extends QwenFlash38Contract {
    QwenFlash38TrialTest() {
        super("flash38",QwenPromptComparison.POLARITY_HASH,30195200L,"qwen-range-check");
    }

    @Test void defaultIsOfflineAndEqualsTheNewPlan() throws Exception {
        var requested=JSON.readTree(invoke("--flash38-plan",Map.of(),b -> fail("预检外发")));
        assertEquals(requested,JSON.readTree(invoke(QwenPromptComparison.defaultAction(),Map.of(),b -> fail())));
        assertEquals(30195200L,requested.path("nano").asLong());
        assertNotEquals(QwenPromptComparison.POLARITY_HASH,requested.path("fingerprint").asText());
        assertEquals(28,requested.path("requests").asInt());
    }

}
