package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

abstract class SemanticFixture extends KnowledgeFixture {
    static final ObjectMapper JSON = new ObjectMapper();
    final AnswerKitchen kitchen = new AnswerKitchen(this);
    final RecipeAnswerLedger ledger = new RecipeAnswerLedger(db, budget, clock);
    final UUID run = UUID.randomUUID();
    final Map<String, SemanticTrial.Input> inputs = new HashMap<>();
    static final List<String> STEPS = List.of("先洗净香菜", "将香菜剁成细末", "装盘");

    @BeforeEach void prepare() {
        new ResourceDatabasePopulator(new FileSystemResource("sql/V106__recipe_answer_attempt.sql")).execute(ds);
        db.sql.update("insert into recipe_cloud_grant values('ANSWER_EVAL',0,?)", Long.MAX_VALUE);
        load(STEPS);
        inputs.put("M01", new SemanticTrial.Input("切碎", STEPS));
    }

    void load(List<String> steps) {
        db.sql.update("delete from dish_step where dish_id=42");
        for (int i = 0; i < steps.size(); i++)
            db.sql.update("insert into dish_step values(?,42,?,?,?)", i+1, i+1, i+1, steps.get(i));
    }

    SemanticTrial model(SemanticTrial.Simulator simulator) {
        return new SemanticTrial(ledger, run, inputs, simulator);
    }

    RecipeAnswers.Result ask(SemanticTrial trial, String task, long dish, String question) {
        var result = new RecipeAnswers.Result[1];
        kitchen.member(() -> result[0] = kitchen.service().answer(
                new RecipeAnswers.Request(task, dish, null, question), trial));
        return result[0];
    }

    RecipeAnswers.Result ask(SemanticTrial trial) { return ask(trial, "M01", 42, "哪一步切碎？"); }

    static String envelope(String content) throws java.io.IOException {
        return JSON.writeValueAsString(Map.of("model", QwenEvidence.MODEL,
                "usage", Map.of("prompt_tokens", 200, "completion_tokens", 20, "total_tokens", 220),
                "choices", List.of(Map.of("finish_reason", "stop",
                        "message", Map.of("role","assistant","content",content)))));
    }

    static String reply(String request, String relation, Integer... positions) throws java.io.IOException {
        var user = JSON.readTree(request).path("messages").get(1).path("content").textValue();
        var data = JSON.readTree(user);
        assertFalse(data.has("expected"));
        assertFalse(data.has("relation"));
        var rows = data.path("rows");
        var ids = new ArrayList<Integer>();
        for (var position : positions) ids.add(rows.get(position - 1).path("id").intValue());
        return envelope(JSON.writeValueAsString(Map.of("relation",relation,"ids",ids)));
    }

    static List<Integer> citations(RecipeAnswers.Result answer) {
        return answer.items().stream().filter(item -> item.evidence() != null)
                .map(item -> Integer.parseInt(item.evidence().field().substring("step/".length()))).toList();
    }

}
