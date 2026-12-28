package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;

abstract class QwenNumberedContract extends QwenSuccessorContract {
    QwenNumberedContract(String command,String stale,long limit,String folder) {
        super(command,stale,limit,folder);
    }

    private static int base(SemanticReplayCases.Sample sample) {
        return 10000+10*Integer.parseInt(sample.id().substring(1));
    }

    @Override QwenAnswerTrial.Response reply(SemanticReplayCases.Sample sample,String labels) throws java.io.IOException {
        String[] parts=labels.split(" ");
        int id=base(sample);
        var reply=JSON.createObjectNode().put(Integer.toString(id+1),parts[1]).put(Integer.toString(id),parts[0]);
        return new QwenAnswerTrial.Response(200,SemanticFixture.envelope(reply.toString()));
    }

    @Override void expectedSchema(JsonNode baseline,SemanticReplayCases.Sample sample) {
        var schema=(ObjectNode)baseline.at("/response_format/json_schema/schema");
        var keys=schema.putArray("required");
        var properties=(ObjectNode)schema.get("properties");
        for (int i=0;i<2;i++) {
            String id=Integer.toString(base(sample)+i);
            keys.add(id);
            properties.set(id,properties.remove(sample.steps().get(i)));
        }
    }
}
