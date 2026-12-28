package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static com.gudu.xsd.modules.dish.knowledge.RouteTrial.JSON;

/** Local synthetic evidence only. No provider or application connection. */
class NotebookStepReplay {
    @Test void replayFirstNine() throws Exception {
        var root = Path.of("data","recipe-notebook","notebook-stability-38-05");
        for (var sample : NotebookStabilityTrial.INPUTS.subList(0,9)) {
            var text = Files.readString(root.resolve(sample.name()).resolve("result.json"));
            var draft = JSON.readValue(text,NotebookGeneration.Result.class);
            var names = draft.ingredients().stream().map(line -> line.split(":")[0]).toList();
            assertThat(names).containsExactlyInAnyOrderElementsOf(sample.input().foods());
            LegacyNotebookProtocol.checkSteps(Set.copyOf(names),draft.steps());
        }
    }
}
