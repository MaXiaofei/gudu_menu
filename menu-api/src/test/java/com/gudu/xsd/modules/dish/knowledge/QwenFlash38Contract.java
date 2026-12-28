package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import org.junit.jupiter.api.Test;

abstract class QwenFlash38Contract extends QwenSuccessorContract {
    QwenFlash38Contract(String version,String stale,long limit,String previous) {
        super(version,stale,limit,previous);
    }

    @Override long knownBill() { return 214000L; }

    @Override long interruptedBill(int stop,String issue,long original) {
        return switch (issue) {
            case "USAGE","HTTP_503" -> (stop-1)*214000L+1078400L;
            default -> stop*214000L;
        };
    }

    private String current(String raw) throws IOException {
        return ((ObjectNode)JSON.readTree(raw)).put("model","qwen3.8-flash").toString();
    }

    @Override String malformedReply() throws IOException { return current(SemanticFixture.envelope("{}")); }

    @Override QwenAnswerTrial.Response reply(SemanticReplayCases.Sample sample,String labels) throws IOException {
        return new QwenAnswerTrial.Response(200,current(super.reply(sample,labels).content()));
    }

    @Override void expectedSchema(JsonNode baseline,SemanticReplayCases.Sample sample) {
        ((ObjectNode)baseline).put("model","qwen3.8-flash");
    }

    @Test void oldModelCannotAnswerNewRequest() throws Exception {
        var report=JSON.readTree(invoke(command,grant(),body ->
                QwenThreeGroupContract.reply(QwenTimingEvidence.samples().get(2),"明示 无关")));
        assertEquals(1,report.path("rows").size());
        assertEquals("INTERRUPTED",report.path("status").asText());
        assertEquals("ENVELOPE",report.at("/rows/0/issue").asText());
        assertTrue(report.at("/rows/0/selected").isEmpty());
    }
}
