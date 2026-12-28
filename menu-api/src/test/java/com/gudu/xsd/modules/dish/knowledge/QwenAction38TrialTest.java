package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QwenAction38TrialTest extends QwenFlash38Contract {
    QwenAction38TrialTest() {
        super("action38",QwenPromptComparison.FLASH38_HASH,27551200L,"qwen-flash38-check");
    }

    @Test void sameModelCannotExchangeApprovedBudgets() throws Exception {
        for (long cap : new long[]{30195200L,27551200L}) {
            try (var trial=new QwenAnswerTrial(dir.resolve("test-"+cap),UUID.randomUUID(),Clock.systemUTC(),
                    cap,null,QwenGeneration.FLASH_38)) {
                String stale=cap==30195200L?QwenPromptComparison.ACTION38_HASH:QwenPromptComparison.FLASH38_HASH;
                assertThrows(IllegalArgumentException.class,()->trial.registerComparison(stale));
                assertThrows(IllegalArgumentException.class,()->trial.registerComparison(QwenPromptComparison.POLARITY_HASH));
            }
        }
    }
}
