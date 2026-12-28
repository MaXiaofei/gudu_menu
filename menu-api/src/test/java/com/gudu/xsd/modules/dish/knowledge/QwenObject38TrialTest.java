package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QwenObject38TrialTest extends QwenFlash38Contract {
    QwenObject38TrialTest() {
        super("object38",QwenPromptComparison.ACTION38_HASH,26015000L,"qwen-action38-check");
    }

    @Test void previousVersionsCannotAuthorizeObjectTrial() throws Exception {
        for (long cap : new long[]{30195200L,27551200L,26015000L}) {
            try (var trial=new QwenAnswerTrial(dir.resolve("t-"+cap),UUID.randomUUID(),Clock.systemUTC(),
                    cap,null,QwenGeneration.FLASH_38)) {
                if (cap!=26015000L) {
                    assertThrows(IllegalArgumentException.class,()->trial.registerComparison(QwenPromptComparison.OBJECT38_HASH));
                } else {
                    assertThrows(IllegalArgumentException.class,()->trial.registerComparison(QwenPromptComparison.ACTION38_HASH));
                    assertThrows(IllegalArgumentException.class,()->trial.registerComparison(QwenPromptComparison.FLASH38_HASH));
                    assertThrows(IllegalArgumentException.class,()->trial.registerComparison("0".repeat(64)));
                }
            }
        }
    }
}
