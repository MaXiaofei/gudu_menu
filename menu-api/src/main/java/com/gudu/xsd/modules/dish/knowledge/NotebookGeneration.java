package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.gudu.xsd.modules.agent.recipe.TaskMeter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

@Component
public final class NotebookGeneration {
    public static final List<String> FOODS = List.of("番茄","鸡蛋","猪肉(瘦)","鸡胸肉","牛肉(瘦)","虾仁","草鱼",
            "豆腐(北)","西蓝花","土豆","胡萝卜","黄瓜","大白菜","青椒","米饭","食用油","白糖","食盐");
    public record Options(List<String> foods, String taste, String method, int people, int minutes) {
        public Options { foods = List.copyOf(foods); }
        @Override public String toString() { return "创作条件"; }
    }
    public record Result(String title, List<String> ingredients, List<String> steps) {
        @Override public String toString() { return "未验证草稿"; }
    }

    private static final QwenGeneration MODEL = QwenGeneration.FLASH_38;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final boolean isolated;
    private final NotebookGenerationBudget ledger;
    private final RouteModel.Transport transport;

    @Autowired
    NotebookGeneration(RecipeDatabase db, RecipeBudget budget, Clock clock, RecipeOptions options,
                       @Value("${gudu.recipe.notebook.cloud:false}") boolean enabled) {
        this(db,budget,clock,options,enabled && !options.isolated ? network(options) : null);
    }

    NotebookGeneration(RecipeDatabase db, RecipeBudget budget, Clock clock, RecipeOptions options,
                       RouteModel.Transport transport) {
        isolated = options.isolated;
        ledger = new NotebookGenerationBudget(db,budget,clock,options);
        this.transport = transport;
    }

    static NotebookGeneration isolated(RecipeDatabase db, RecipeBudget budget, Clock clock, RecipeOptions options) {
        if (!options.isolated) throw new IllegalArgumentException("ISOLATION_REQUIRED");
        return new NotebookGeneration(db,budget,clock,options,network(options));
    }

    public boolean available() { return transport != null && ledger.ready(); }

    private static RouteModel.Transport network(RecipeOptions options) {
        return body -> {
            var connection = (javax.net.ssl.HttpsURLConnection) QwenEvidence.ENDPOINT.toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(30000);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Authorization","Bearer " + options.key);
                connection.setRequestProperty("Content-Type","application/json");
                connection.setRequestProperty("Connection","close");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var out = connection.getOutputStream()) { out.write(bytes); }
                int status = connection.getResponseCode();
                if (status != 200) return new RouteModel.Response(status,null);
                try (var in = connection.getInputStream()) {
                    byte[] response = in.readNBytes(65537);
                    if (response.length > 65536) throw new IllegalStateException("RESPONSE_LIMIT");
                    return new RouteModel.Response(status,new String(response,StandardCharsets.UTF_8));
                }
            } finally { connection.disconnect(); }
        };
    }

    static String body(Options o) {
        if (o == null || o.foods.isEmpty() || o.foods.size() > 12 || !FOODS.containsAll(o.foods)
                || Set.copyOf(o.foods).size() != o.foods.size()
                || o.taste == null || !Set.of("清淡","家常","微辣").contains(o.taste)
                || o.method == null || !Set.of("炒","蒸","煮","凉拌").contains(o.method)
                || o.people < 1 || o.people > 10 || o.minutes < 10 || o.minutes > 60)
            throw new IllegalArgumentException("INVALID_OPTIONS");
        return StructuredNotebookProtocol.INSTANCE.body(o);
    }

    interface Protocol {
        String body(Options options);
        Result decode(JsonNode content, Options options);
    }

    enum Reason {
        TRANSPORT, ENVELOPE_JSON, USAGE, LEDGER_SETTLEMENT, TASK_SETTLEMENT,
        GUARD, LEDGER_CHECK, EMPTY_OUTPUT, MESSAGE, MESSAGE_FIELDS, CONTENT_JSON,
        CONTENT_FIELDS, TITLE, INGREDIENT_COUNT, STEP_COUNT, ITEM_FORMAT, UNSELECTED,
        DUPLICATE, AMOUNT, STEP_TEXT, UNDECLARED_IN_STEP, UNUSED_ITEM, EXTRA_INGREDIENT
    }

    // Never chain provider exceptions: their messages may contain response text.
    static final class Rejection extends IllegalStateException {
        final Reason reason;
        Rejection(boolean settled, Reason reason) {
            super(settled ? "INVALID_OR_REVOKED_RESULT" : "UNKNOWN_USAGE");
            this.reason = reason;
        }
    }

    public Result generate(Options options, Runnable guard, TaskMeter meter, TaskMeter.Task task) {
        return run(options,guard,meter,task,body(options),StructuredNotebookProtocol.INSTANCE);
    }

    Result evaluate(Protocol protocol,Options options,Runnable guard,TaskMeter meter,TaskMeter.Task task) {
        if (!isolated) throw new IllegalStateException("ISOLATION_REQUIRED");
        return run(options,guard,meter,task,protocol.body(options),protocol);
    }

    private Result run(Options options,Runnable guard,TaskMeter meter,TaskMeter.Task task,
                       String request,Protocol protocol) {
        if (!available() || !task.fresh()) throw new IllegalStateException("NOT_AVAILABLE");
        guard.run();
        var claim = meter.claim(task,TaskMeter.ModelKind.GENERATION,MODEL.model,4096,768,
                MODEL.input,MODEL.output,false,"notebook-create");
        var ticket = ledger.ticket();
        // 预占和任务发送标记在同一业务库事务内提交，事务失败不会留下月度预占。
        if (!meter.authorizeDispatch(claim,
                () -> { guard.run(); ledger.reserve(ticket); },
                () -> { ledger.verifyDispatch(ticket); guard.run(); },
                () -> ledger.cancelUnsent(ticket)))
            throw new IllegalStateException("SEND_DENIED");
        boolean charged = false;
        boolean settled = false;
        Reason stage = Reason.TRANSPORT;
        try {
            var response = transport.send(request);
            if (response == null || response.status() != 200 || response.body() == null || response.body().length() > 65536)
                throw new IllegalStateException();
            stage = Reason.ENVELOPE_JSON;
            JsonNode root = JSON.readTree(response.body());
            stage = Reason.USAGE;
            JsonNode usage = root.path("usage");
            int input = count(usage.path("prompt_tokens")), output = count(usage.path("completion_tokens"));
            JsonNode details = usage.path("completion_tokens_details");
            if (input < 1 || input > 4096 || output < 0 || output > 768
                    || count(usage.path("total_tokens")) != input + output
                    || (!details.isMissingNode() && !details.isNull() && (!details.isObject()
                    || (details.has("reasoning_tokens") && count(details.path("reasoning_tokens")) != 0))))
                throw new IllegalStateException();
            stage = Reason.LEDGER_SETTLEMENT;
            ledger.finish(ticket,input,output);
            charged = true;
            stage = Reason.TASK_SETTLEMENT;
            meter.settle(claim,input,output);
            settled = true;
            stage = Reason.GUARD;
            guard.run();
            stage = Reason.LEDGER_CHECK;
            ledger.check();
            stage = Reason.EMPTY_OUTPUT;
            if (output == 0) throw new IllegalStateException();
            stage = Reason.CONTENT_JSON;
            return protocol.decode(content(root),options);
        } catch (Exception failure) {
            if (!settled) {
                try { if (!charged) ledger.finish(ticket,-1,-1); }
                finally { meter.unknown(claim); }
            }
            if (failure instanceof Rejection rejection && settled && stage == Reason.CONTENT_JSON)
                throw rejection;
            throw new Rejection(settled,stage);
        }
    }

    private static int count(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() ? node.intValue() : -1;
    }

    private static JsonNode content(JsonNode root) throws Exception {
        JsonNode choices = root.path("choices"), choice = choices.path(0), message = choice.path("message");
        if (!MODEL.model.equals(root.path("model").textValue()) || !choices.isArray() || choices.size()!=1
                || !"stop".equals(choice.path("finish_reason").textValue())
                || (choice.has("index") && count(choice.path("index")) != 0)
                || !"assistant".equals(message.path("role").textValue()) || !message.path("content").isTextual())
            throw new Rejection(true,Reason.MESSAGE);
        var fields = message.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (field.equals("role") || field.equals("content")) continue;
            if (!Set.of("tool_calls","function_call","reasoning_content","refusal","audio","annotations").contains(field)
                    || !(message.get(field).isNull() || (field.equals("annotations")
                    && message.get(field).isArray() && message.get(field).isEmpty()))) throw new Rejection(true,Reason.MESSAGE_FIELDS);
        }
        return JSON.readTree(message.path("content").textValue());
    }
}
