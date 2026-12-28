package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RecipeEntityIntegrationTest extends SemanticFixture {
    @Test void wrongObjectSettlesSingleCallAndDoesNotTriggerCorrection() {
        var steps = List.of("柠檬切开备用", "挤入橙汁调味");
        load(steps);
        inputs.put("M01", new SemanticTrial.Input("挤入柠檬汁", steps));
        var trial = model(body -> reply(body, "equivalent", 2));
        var answer = ask(trial, "M01", 42, "哪步挤入柠檬汁？");
        assertEquals(List.of(2), trial.selected("M01"));
        assertEquals(RecipeAnswers.Status.MISSING, answer.status());
        assertTrue(citations(answer).isEmpty());
        assertEquals(1, trial.calls());
        assertEquals(56000, sum("spent"));
        assertEquals(0, sum("reserved"));
    }

    @Test void aliasCannotBypassSnapshotRecheck() {
        var steps = List.of("加入番茄");
        load(steps);
        inputs.put("M01", new SemanticTrial.Input("加入西红柿", steps));
        var trial = model(body -> {
            db.sql.update("update dish_step set text='加入辣椒' where dish_id=42");
            return reply(body, "equivalent", 1);
        });
        assertTrue(ask(trial, "M01", 42, "哪步加入西红柿").items().isEmpty());
        assertEquals(1, trial.calls());
        assertEquals(0, sum("reserved"));
    }
}
