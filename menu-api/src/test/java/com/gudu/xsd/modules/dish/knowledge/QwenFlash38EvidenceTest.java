package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;

class QwenFlash38EvidenceTest {
    @Test void onlyTheModelChangesAcrossAllFrozenQuestions() throws Exception {
        var samples=new ArrayList<>(QwenTimingEvidence.samples().subList(2,6));
        samples.addAll(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        samples.addAll(QwenConstraintCases.all());
        assertEquals(28,samples.size());
        var hashes=new HashSet<String>();
        for (var s:samples) {
            var rows=QwenJointTrial.rows(s,false);
            var oldBody=QwenOppositionEvidence.polarity(s.action(),rows);
            String body=QwenFlash38Evidence.body(s.action(),rows);
            assertEquals(oldBody.replace("\"model\":\"qwen3.7-flash\"","\"model\":\"qwen3.8-flash\""),body);
            var node=JSON.readTree(body);
            assertEquals("qwen3.8-flash",node.path("model").asText());
            assertFalse(node.get("enable_thinking").booleanValue());
            assertFalse(node.get("stream").booleanValue());
            assertEquals(96,node.get("max_tokens").asInt());
            assertTrue(node.at("/response_format/json_schema/strict").booleanValue());
            assertTrue(hashes.add(Recipe.hash(body)));
            assertTrue(Recipe.bytes(body)<=896);
        }
    }

    @Test void mismatchedVersionIsNeverAcceptedByEitherDecoder() throws Exception {
        var sample=QwenTimingEvidence.samples().get(2);
        var rows=QwenJointTrial.rows(sample,false);
        var old=QwenThreeGroupContract.reply(sample,"明示 无关").content();
        var current=((ObjectNode)JSON.readTree(old)).put("model","qwen3.8-flash").toString();
        assertEquals(QwenEvidence.Issue.ENVELOPE,QwenFixedEvidence.decode(200,current,rows).reply().issue());
        assertEquals(QwenEvidence.Issue.ENVELOPE,QwenFlash38Evidence.decode(200,old,rows).reply().issue());
        assertEquals(List.of(rows.firstKey()),QwenFlash38Evidence.decode(200,current,rows).reply().ids());
        assertEquals(QwenEvidence.Issue.USAGE,QwenFlash38Evidence.decode(200,"{}",rows).reply().issue());
    }
}
