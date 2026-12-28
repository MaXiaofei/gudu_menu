package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** 第一次结果单列记录。后续只能用于回归，不得把已调试的样本当作新题。 */
class QwenActionBlindTest {
    private record Case(String id, String action, String step, boolean supported) {}

    private static Case[] load(String resource, String digest, int pairs, int actions) throws IOException {
        Case[] cases;
        try (var stream = QwenActionBlindTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream);
            var json = new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(digest, Recipe.hash(json));
            cases = new ObjectMapper().readValue(json, Case[].class);
        }
        assertEquals(2 * pairs, cases.length);
        assertEquals(cases.length, Arrays.stream(cases).map(Case::id).distinct().count());
        assertEquals(cases.length, Arrays.stream(cases).map(Case::step).distinct().count());
        assertEquals(actions, Arrays.stream(cases).map(Case::action).distinct().count());
        for (int i = 0; i < pairs; i++) {
            assertEquals(cases[i].action(), cases[i + pairs].action());
            assertTrue(cases[i].supported());
            assertFalse(cases[i + pairs].supported());
        }
        return cases;
    }

    private record Score(int positives, List<String> missed, List<String> unsupported) {
        boolean improvesOver(Score baseline) {
            return positives > 0 && positives == baseline.positives && unsupported.isEmpty()
                    && missed.size() < positives && missed.size() < baseline.missed.size()
                    && baseline.missed.containsAll(missed);
        }
    }

    private static Score evaluate(Case[] rows, boolean baseline) {
        int positives = 0;
        var missed = new ArrayList<String>();
        var unsupported = new ArrayList<String>();
        for (var row : rows) {
            boolean found = baseline
                    ? QwenActionEvidence.matchesWholeStep(row.action(), row.step())
                    : !QwenAnswerTrial.cite(row.action(), List.of(row.step()), List.of(1)).isEmpty();
            if (row.supported()) {
                positives++;
                if (!found) missed.add(row.id());
            } else if (found) {
                unsupported.add(row.id());
            }
        }
        return new Score(positives, List.copyOf(missed), List.copyOf(unsupported));
    }

    @Test
    void improvementRequiresFewerMissesWithoutLosingPreviouslyVerifiedSteps() {
        var baseline = new Score(3, List.of("a", "b"), List.of());
        assertFalse(new Score(3, List.of("a", "b", "c"), List.of()).improvesOver(baseline));
        assertFalse(baseline.improvesOver(baseline));
        assertFalse(new Score(3, List.of("c"), List.of()).improvesOver(baseline));
        assertFalse(new Score(3, List.of(), List.of("d")).improvesOver(baseline));
        assertTrue(new Score(3, List.of("a"), List.of()).improvesOver(baseline));
    }

    private static Case[] previousRound() throws IOException {
        return load("/recipe-action-final.json",
                "3906eab47580fc7bcbb725f1f10c80c6bf1a579cc334db1058acad1d9d1b4553", 16, 8);
    }

    @Test
    void diagnosticGroupPreservesVerifiedCitationsAndRejectsUnsupportedSteps() throws IOException {
        var rows = load("/recipe-action-context.json",
                "a3a54e3c94aa4739a02692de6b4e35990352c886409337bea6c13853c6f40b90", 16, 8);
        var current = evaluate(rows, false);
        assertTrue(current.unsupported().isEmpty(), current.toString());
        // 仅锁定已审核通过的九条，不能为了消除漏答而从糖溶化推断搅匀。
        var confirmed = List.of("K01", "K02", "K03", "K04", "K06", "K07", "K08", "K09", "K13");
        assertTrue(current.missed().stream().noneMatch(confirmed::contains), current.toString());
        assertTrue(current.missed().containsAll(List.of("K15", "K16")), current.toString());
    }

    @Test
    void preserveExistingCitationsAndRejectUnsupportedSteps() throws IOException {
        var rows = previousRound();
        var old = evaluate(rows, true);
        var current = evaluate(rows, false);
        assertTrue(current.unsupported().isEmpty(), current.toString());
        assertTrue(old.missed().containsAll(current.missed()), current.toString());
        assertTrue(current.improvesOver(old), current.toString());
    }

    private static Case[] sixthRound() throws IOException {
        return load("/recipe-action-next.json",
                "5aa55d0b87d671d114b6b8c0227be5804269847f243f14798255fc37507a8d1d", 16, 8);
    }

    private static Case[] seventhRound() throws IOException {
        return load("/recipe-action-seventh.json",
                "3c3cf98ad6eeb253107043e596555431489b6421cdf6ddb4ed31d4b63b7ca5f2", 16, 8);
    }

    private static Case[] eighthRound() throws IOException {
        return load("/recipe-action-chain.json",
                "0616f517fc8bf13599908aaa2ddeae29a6e4976a60cf5d36d10e84e52c039adb", 16, 8);
    }

    private static Case[] independent() throws IOException {
        return load("/recipe-action-composed.json",
                "8268b177e1b374602504ceb8e19dc762282acaac10edb050f396694826e7da66", 16, 8);
    }

    // 第八轮同题输出只用于评分，不参与动作核验。
    private static final List<String> BASELINE = List.of();

    private static void verifyRegression(Case[] rows, List<String> confirmed) {
        var current = evaluate(rows, false);
        assertTrue(current.unsupported().isEmpty(), current.toString());
        var hits = Arrays.stream(rows).filter(Case::supported).map(Case::id)
                .filter(id -> !current.missed().contains(id)).toList();
        assertTrue(hits.containsAll(confirmed), current.toString());
    }

    @Test
    void phrasingGroupsRetainSupportedStepsWithoutFalseCitations() throws IOException {
        verifyRegression(previousRound(), List.of("F01", "F02", "F03", "F05", "F07", "F08", "F09",
                "F10", "F11", "F12", "F13", "F15", "F16"));
        verifyRegression(load("/recipe-action-phrasing.json",
                "52739473e860ed044260a39d63e130f24f9d71dad8db8ee0cd43c8b2ef81892b", 16, 8),
                List.of("D01", "D02", "D03", "D04", "D05", "D06", "D07", "D08", "D14", "D16"));
        verifyRegression(sixthRound(), List.of("N01", "N02", "N03", "N04", "N05", "N06", "N07", "N08", "N09", "N10", "N12", "N13", "N15", "N16"));
        verifyRegression(load("/recipe-action-scope.json",
                "cb763aa932ab1df1888354adadb2e2263aa495e67b543cc0c5bb895e1b5feda3", 16, 8),
                List.of("S01", "S02", "S03", "S04", "S05", "S06", "S07", "S08", "S09", "S12", "S14", "S16"));
        verifyRegression(seventhRound(), List.of("T701", "T704", "T705", "T706", "T707", "T708", "T709", "T714"));
        verifyRegression(eighthRound(), List.of("X01", "X02", "X03", "X04", "X05", "X06", "X07", "X08", "X09", "X10", "X12", "X13", "X14", "X15", "X16"));
        verifyRegression(independent(), BASELINE);
    }

    private static Score baseline(Case[] rows) {
        var positives = Arrays.stream(rows).filter(Case::supported).map(Case::id).toList();
        assertTrue(positives.containsAll(BASELINE));
        return new Score(positives.size(), positives.stream().filter(id -> !BASELINE.contains(id)).toList(), List.of());
    }

    /** 回归通过后还必须检查独立改进；持平时返回非零。 */
    public static void main(String[] args) throws IOException {
        var rows = independent();
        var old = baseline(rows);
        var current = evaluate(rows, false);
        boolean passed = current.improvesOver(old);
        System.out.printf("同题对照 %d 条，正例 %d 条%n", rows.length, current.positives());
        System.out.printf("第八轮定位器漏答 %s，误放 %s%n", old.missed(), old.unsupported());
        System.out.printf("动作核验漏答 %s，误放 %s，离线验收%s%n",
                current.missed(), current.unsupported(), passed ? "通过" : "失败");
        if (!passed) System.exit(1);
    }

    @TestFactory
    Stream<DynamicTest> frozenPairs() throws IOException {
        var initial = load("/recipe-action-blind.json",
                "e2c1990d6639a50d9321d401abd43601446681f89c6cb6cb3dc33130eed4c488", 12, 12);
        var previous = load("/recipe-action-check.json",
                "c2bb53d7ea3d2c87396829e09a1f5ada71631e3563c5656fe149d6bf15d5e54c", 8, 8);
        var compared = load("/recipe-action-unseen.json",
                "9fc0644cf9ce99eb90d2f4956924fe17f85d94245aa3fa5272772baac6a367a6", 16, 8);
        var transfer = load("/recipe-action-transfer.json",
                "68c94b9057cc53da1f02365fbfe79509d95786809212a981e454d62bd0f0cedf", 12, 8);
        // 已用于诊断的各组都转成严格回归，漏答和误放都必须失败。
        return Stream.of(initial, previous, compared, transfer).flatMap(Arrays::stream)
                .map(c -> DynamicTest.dynamicTest(c.id(), () -> {
                    var actual = QwenAnswerTrial.cite(c.action(), List.of(c.step()), List.of(1));
                    assertEquals(c.supported() ? List.of(1) : List.of(), actual, c.id());
                }));
    }
}
