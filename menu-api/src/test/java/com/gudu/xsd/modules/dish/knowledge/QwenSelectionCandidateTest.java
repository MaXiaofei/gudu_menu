package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class QwenSelectionCandidateTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void compareFrozenQuestionsWithoutChangingEvidenceOrLimits() throws Exception {
        Path report = Path.of("target","selection-candidate.txt");
        Files.deleteIfExists(report);
        assertEquals(QwenJointTrial.FROZEN, QwenJointTrial.plan().fingerprint());
        int total=0, max=0, oldMax=0;
        for (var group : List.of(QwenJointCases.all(),SemanticReplayCases.all())) {
            for (var sample : group) {
                for (boolean ranked : List.of(false,true)) {
                    var rows = QwenJointTrial.rows(sample,ranked);
                    List<Set<Integer>> sets = new ArrayList<>();
                    if (ranked) {
                        sets.add(rows.keySet());
                        for (var id : rows.keySet()) sets.add(Set.of(id));
                    } else sets.add(null);
                    for (var allowed : sets) {
                        String original = ranked ? QwenEvidence.rankedBody(sample.action(),rows,allowed)
                                : QwenEvidence.semanticBody(sample.action(),rows);
                        String candidate = QwenSelectionCandidate.body(sample.action(),rows,allowed);
                        var base = JSON.readTree(original);
                        var next = JSON.readTree(candidate);
                        String prompt = ((ObjectNode)next.at("/messages/0")).remove("content").asText();
                        assertNotEquals(((ObjectNode)base.at("/messages/0")).remove("content").asText(),prompt);
                        assertEquals(base,next);
                        assertTrue(prompt.contains("等义") && prompt.contains("条件") && prompt.contains("错对象"));
                        assertEquals(ranked,prompt.contains("allow"));
                        if (group.size()==12 && sample.id().equals("M01") && !ranked)
                            assertEquals(QwenProbe.FROZEN,Recipe.hash(original));
                        total++;
                        max=Math.max(max,Recipe.bytes(candidate));
                        oldMax=Math.max(oldMax,Recipe.bytes(original));
                    }
                }
            }
        }
        assertEquals(144,total);
        assertTrue(max+128<=1024);
        Files.writeString(report,"离线报文对照 "+total+"，原最长字节 "+oldMax+"，候选最长字节 "+max+"，未调用模型\n");
    }

    @Test void forbidCopyingExamplesAndMisusingOtherSteps() throws Exception {
        var ids = Set.of(10010,10011);
        for (int id : List.of(7,8,10012)) {
            var reply = QwenEvidence.parseSemantic(200,SemanticFixture.envelope(
                    "{\"relation\":\"direct\",\"ids\":["+id+"]}"),ids);
            assertEquals(QwenEvidence.Issue.IDS,reply.issue());
        }
        assertThrows(IllegalArgumentException.class,()->
                QwenSelectionCandidate.body("切丝",Map.of(10010,"胡萝卜切丝"),Set.of(10011)));
    }
}
