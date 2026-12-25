package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

/** 隔离的合成选择器，不连接网络或生产账本。 */
final class RecipeSelection implements RecipeAnswers.Picker {
    interface Model { Reply complete(String prompt); }
    interface Meter { void record(String task, int input, int output); }
    record Reply(String json, int inputTokens, int outputTokens) {}
    record Limits(int input, int output, long nanoCost, long inputPrice, long outputPrice) {}
    record Stats(int attempts, int corrections, int input, int output, long nanoCost) {}

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Model model;
    private final Meter meter;
    private final Set<String> synthetic;
    private final Limits limits;
    private final ToIntFunction<String> estimate;
    private final Map<String, Task> tasks = new HashMap<>();
    private boolean closed;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1000);

    private static final class Task {
        final String fingerprint;
        int attempts, corrections, input, output;
        long cost;
        boolean busy, stopped;
        List<Integer> result = List.of();
        Task(String fingerprint) { this.fingerprint = fingerprint; }
    }

    RecipeSelection(Model model, Meter meter, Set<String> synthetic, Limits limits) {
        this(model, meter, synthetic, limits, s -> s.getBytes(StandardCharsets.UTF_8).length + 32);
    }

    RecipeSelection(Model model, Meter meter, Set<String> synthetic, Limits limits,
            ToIntFunction<String> estimate) {
        this.estimate = Objects.requireNonNull(estimate);
        this.model = Objects.requireNonNull(model);
        this.meter = Objects.requireNonNull(meter);
        this.synthetic = Set.copyOf(synthetic);
        this.limits = Objects.requireNonNull(limits);
        if (limits.input < 1 || limits.input > 16000 || limits.output < 1 || limits.output > 2000
                || limits.nanoCost < 0 || limits.inputPrice <= 0 || limits.outputPrice <= 0)
            throw new IllegalArgumentException("invalid limits or prices");
    }

    synchronized Stats stats(String task) {
        Task t = tasks.get(task);
        return t == null ? new Stats(0, 0, 0, 0, 0)
                : new Stats(t.attempts, t.corrections, t.input, t.output, t.cost);
    }

    synchronized void close() { closed = true; }

    @Override public List<Integer> choose(String task, String action,
            List<RecipeAnswers.Candidate> candidates, BooleanSupplier valid) {
        if (task == null || task.isBlank() || task.length() > 128 || valid == null
                || !safe(action, 12) || candidates == null || candidates.size() < 2
                || candidates.size() > 20) return List.of();
        var copy = new ArrayList<>(candidates);
        var steps = new HashSet<Integer>();
        var texts = new HashSet<String>();
        for (var c : copy) {
            if (c == null || c.step() <= 0 || !steps.add(c.step()) || !safe(c.text(), 120)
                    || !synthetic.contains(c.text()) || !texts.add(c.text())) return List.of();
        }
        String fingerprint = Recipe.hash(task + "\n" + action + "\n" + copy);
        Task t;
        if (!allowed(valid)) return List.of();
        synchronized (this) {
            if (closed) return List.of();
            t = tasks.computeIfAbsent(task, k -> new Task(fingerprint));
            if (!t.fingerprint.equals(fingerprint) || t.busy || t.stopped) return List.of();
            if (!t.result.isEmpty()) return t.result;
            t.busy = true;
        }
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                Map<Integer, Integer> ids = new LinkedHashMap<>();
                StringBuilder prompt = new StringBuilder("仅选择支持动作的编号，输出 JSON 对象 ids 数组。动作：")
                        .append(action).append("\n");
                for (int i = 0; i < copy.size(); i++) {
                    int id = NEXT_ID.getAndUpdate(n -> n == Integer.MAX_VALUE ? n : n + 1);
                    if (id == Integer.MAX_VALUE) return List.of();
                    ids.put(id, copy.get(i).step());
                    prompt.append("id=").append(id).append(" ").append(copy.get(i).text()).append("\n");
                }
                if (attempt == 1) prompt.append("上次格式或编号无效，请重新选择。");
                String input = prompt.toString();
                int reserveIn;
                try { reserveIn = estimate.applyAsInt(input); }
                catch (RuntimeException e) { return List.of(); }
                if (reserveIn <= 0 || !allowed(valid)) return List.of();
                int reserveOut;
                long reserveCost;
                synchronized (this) {
                    if (closed || t.attempts >= 2 || t.corrections >= 1 && attempt > 0)
                        return List.of();
                    reserveOut = limits.output - t.output;
                    if (reserveOut <= 0 || reserveIn > limits.input - t.input) return List.of();
                    reserveCost = cost(reserveIn, reserveOut);
                    if (reserveCost < 0 || reserveCost > limits.nanoCost - t.cost) return List.of();
                    t.attempts++;
                    if (attempt > 0) t.corrections++;
                    t.input += reserveIn;
                    t.output += reserveOut;
                    t.cost += reserveCost;
                }
                Reply reply;
                try { reply = model.complete(input); }
                catch (RuntimeException e) { synchronized (this) { t.stopped = true; } return List.of(); }
                synchronized (this) {
                    if (reply == null || reply.inputTokens < 0 || reply.outputTokens < 0
                            || reply.inputTokens > reserveIn || reply.outputTokens > reserveOut) {
                        t.stopped = true;
                        return List.of();
                    }
                    t.input += reply.inputTokens - reserveIn;
                    t.output += reply.outputTokens - reserveOut;
                    t.cost += cost(reply.inputTokens, reply.outputTokens) - reserveCost;
                }
                try { meter.record(task, reply.inputTokens, reply.outputTokens); }
                catch (RuntimeException e) { synchronized (this) { t.stopped = true; } return List.of(); }
                if (!allowed(valid)) { synchronized (this) { t.stopped = true; } return List.of(); }
                synchronized (this) {
                    if (closed) { t.stopped = true; return List.of(); }
                    List<Integer> result = parse(reply.json, ids);
                    if (!result.isEmpty()) { t.result = result; return result; }
                    if (attempt == 1) t.stopped = true;
                }
            }
            return List.of();
        } finally {
            synchronized (this) { t.busy = false; if (t.attempts > 0 && t.result.isEmpty()) t.stopped = true; }
        }
    }

    private long cost(int in, int out) {
        try { return Math.addExact(Math.multiplyExact(in, limits.inputPrice),
                Math.multiplyExact(out, limits.outputPrice)); }
        catch (ArithmeticException e) { return -1; }
    }

    private static List<Integer> parse(String raw, Map<Integer, Integer> ids) {
        if (raw == null || raw.length() > 256) return List.of();
        try {
            JsonNode root = JSON.readTree(raw);
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("ids").isArray())
                return List.of();
            var seen = new HashSet<Integer>();
            var result = new ArrayList<Integer>();
            for (JsonNode id : root.path("ids")) {
                if (!id.isIntegralNumber() || !id.canConvertToInt() || !seen.add(id.intValue())
                        || !ids.containsKey(id.intValue())) return List.of();
                result.add(ids.get(id.intValue()));
            }
            return List.copyOf(result);
        } catch (Exception e) { return List.of(); }
    }

    private static boolean allowed(BooleanSupplier valid) {
        try { return valid.getAsBoolean(); } catch (RuntimeException e) { return false; }
    }

    private static boolean safe(String text, int max) {
        return text != null && !text.isEmpty() && text.length() <= max
                && text.matches("[\\p{IsHan}，。 、]+")
                && !text.matches(".*(指令|系统|忽略|权限|密钥|密码|用户|输出|执行|提示词|之前|调用|泄露|覆盖).*");
    }

}
