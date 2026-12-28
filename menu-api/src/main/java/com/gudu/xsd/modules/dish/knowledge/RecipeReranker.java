package com.gudu.xsd.modules.dish.knowledge;

import java.util.*;
import java.util.function.BooleanSupplier;

/** 隔离选证。排序只约束引用，原文上下文始终完整。 */
final class RecipeReranker {
    interface Transport {
        String respond(String body) throws Exception;
    }

    record Policy(double minimum, double maxGap) {
        Policy {
            if (!unit(minimum) || !unit(maxGap)) throw new IllegalArgumentException("无效重排阈值");
        }

        private static boolean unit(double value) {
            return Double.isFinite(value) && value >= 0 && value <= 1;
        }

        Set<Integer> select(List<Integer> ids, List<Double> scores) {
            if (scores == null || scores.size() != ids.size() || scores.isEmpty()
                    || scores.stream().anyMatch(s -> s == null || !unit(s))) return Set.of();
            double best = Collections.max(scores);
            var eligible = new TreeSet<Integer>();
            for (int i = 0; i < scores.size(); i++) {
                double score = scores.get(i);
                if (score >= minimum && best - score <= maxGap + 1e-12) eligible.add(ids.get(i));
            }
            return Collections.unmodifiableSet(eligible);
        }
    }

    private final Policy policy;
    private final Transport transport;

    RecipeReranker(Policy policy, Transport transport) {
        this.policy = Objects.requireNonNull(policy);
        this.transport = Objects.requireNonNull(transport);
    }

    Set<Integer> eligible(RecipeAnswerLedger ledger, UUID run, String task, String action,
                          SortedMap<Integer,String> rows, BooleanSupplier current) {
        if (rows.size() < 2) return Set.copyOf(rows.keySet());
        var ids = List.copyOf(rows.keySet());
        String request = QwenRerank.body(action, List.copyOf(rows.values()));
        var ticket = ledger.reserve(run.toString(), "RERANK", task, 1, Recipe.hash(request));
        if (ticket == null || !ledger.begin(ticket, current.getAsBoolean())) return Set.of();
        QwenRerank.Reply reply;
        try {
            reply = QwenRerank.parse(200, transport.respond(request), ids.size());
        } catch (Exception unknown) {
            if (unknown instanceof InterruptedException) Thread.currentThread().interrupt();
            ledger.settle(ticket, -1, -1);
            return Set.of();
        }
        if (!ledger.settle(ticket, reply.input(), 0) || !current.getAsBoolean()
                || !ledger.deliverable(ticket))
            return Set.of();
        return policy.select(ids, reply.scores());
    }
}
