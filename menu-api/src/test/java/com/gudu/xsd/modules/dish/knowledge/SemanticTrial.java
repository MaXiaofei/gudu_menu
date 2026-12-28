package com.gudu.xsd.modules.dish.knowledge;

import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicInteger;

/** 只装配在合成演练里。请求由固定样本生成，评测标签与传输层隔离。 */
final class SemanticTrial implements RecipeAnswers.SemanticPicker {
    record Input(String action, List<String> steps) {
        Input { steps = List.copyOf(steps); }
        @Override public String toString() { return "Input[已隐藏]"; }
    }

    interface Simulator {
        String respond(String request) throws Exception;
    }

    private final RecipeAnswerLedger ledger;
    private final UUID run;
    private final Map<String, Input> inputs;
    private final Simulator simulator;
    private final RecipeReranker reranker;
    private final AtomicInteger calls = new AtomicInteger();
    private int maxBytes;
    private final Map<String, List<Integer>> rawSelections = new HashMap<>();
    private final Map<String, String> relations = new HashMap<>();

    SemanticTrial(RecipeAnswerLedger ledger, UUID run, Map<String, Input> inputs, Simulator simulator) {
        this(ledger, run, inputs, simulator, null);
    }

    SemanticTrial(RecipeAnswerLedger ledger, UUID run, Map<String, Input> inputs, Simulator simulator,
                  RecipeReranker reranker) {
        this.reranker = reranker;
        this.ledger = ledger;
        this.run = run;
        this.inputs = Map.copyOf(inputs);
        this.simulator = simulator;
    }

    int calls() { return calls.get(); }
    int maxBytes() { return maxBytes; }
    List<Integer> selected(String task) { return rawSelections.getOrDefault(task, List.of()); }
    String relation(String task) { return relations.get(task); }

    @Override
    public synchronized List<Integer> choose(String task, String action,
            List<RecipeAnswers.Candidate> candidates, BooleanSupplier current) {
        var input = inputs.get(task);
        if (input == null || !task.matches("M(?:0[1-9]|1[0-9]|2[0-4])")
                || !input.action().equals(action) || candidates.isEmpty() || candidates.size() > 20
                || candidates.size() != input.steps().size() || !valid(current)) return List.of();
        // 同一批次每题独立的局部编号，不发菜谱、家庭、任务或真实步号。
        int base = 10000 + Math.floorMod(run.hashCode(), 150) * 500 + 20 * Integer.parseInt(task.substring(1));
        var rows = new TreeMap<Integer,String>();
        for (int i = 0; i < candidates.size(); i++) {
            var c = candidates.get(i);
            if (c.step() != i + 1 || !input.steps().get(i).equals(c.text())) return List.of();
            rows.put(base + i, c.text());
        }
        Set<Integer> eligible = rows.keySet();
        String body;
        try {
            if (reranker != null && rows.size() > 1) {
                // 全部可引用时请求最长，先验证上限，避免无效重排。
                QwenEvidence.rankedBody(action, rows, eligible);
                eligible = reranker.eligible(ledger, run, task, action, rows, () -> valid(current));
                if (eligible.isEmpty()) return List.of();
                body = QwenEvidence.rankedBody(action, rows, eligible);
            } else {
                body = QwenEvidence.semanticBody(action, rows);
            }
        } catch (IllegalArgumentException rejected) {
            return List.of();
        }
        maxBytes = Math.max(maxBytes, Recipe.bytes(body));
        var ticket = ledger.reserve(run.toString(), "SEMANTIC", task, 1, Recipe.hash(body));
        if (ticket == null || !ledger.begin(ticket, valid(current))) return List.of();
        QwenEvidence.SemanticReply reply;
        try {
            calls.incrementAndGet();
            reply = QwenEvidence.parseSemantic(200, simulator.respond(body), eligible);
        } catch (Exception unknown) {
            if (unknown instanceof InterruptedException) Thread.currentThread().interrupt();
            ledger.settle(ticket, -1, -1);
            return List.of();
        }
        if (!ledger.settle(ticket, reply.input(), reply.output()) || !ledger.deliverable(ticket)
                || !valid(current) || reply.relation() == null || reply.ids() == null) return List.of();
        relations.put(task, reply.relation());
        var positions = reply.ids().stream().map(id -> id - base + 1).sorted().toList();
        rawSelections.put(task, positions);
        return positions;
    }

    private static boolean valid(BooleanSupplier current) {
        try { return current.getAsBoolean(); }
        catch (RuntimeException unavailable) { return false; }
    }
}
