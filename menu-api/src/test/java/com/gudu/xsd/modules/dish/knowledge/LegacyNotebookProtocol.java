package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.gudu.xsd.modules.dish.knowledge.NotebookGeneration.*;

/** Frozen comparator for old synthetic batches only. */
final class LegacyNotebookProtocol implements NotebookGeneration.Protocol {
    static final LegacyNotebookProtocol INSTANCE = new LegacyNotebookProtocol();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final QwenGeneration MODEL = QwenGeneration.FLASH_38;
    public String body(Options o) {
        if (o == null || o.foods().isEmpty() || o.foods().size() > 12 || !FOODS.containsAll(o.foods())
                || Set.copyOf(o.foods()).size() != o.foods().size()
                || o.taste() == null || !Set.of("清淡","家常","微辣").contains(o.taste())
                || o.method() == null || !Set.of("炒","蒸","煮","凉拌").contains(o.method())
                || o.people() < 1 || o.people() > 10 || o.minutes() < 10 || o.minutes() > 60)
            throw new IllegalArgumentException("INVALID_OPTIONS");
        String instruction = "按输入人数、分钟、口味和烹调方法写一份中文菜谱。仅用所给食材，肉蛋鱼虾须彻底熟制。"
                + "步骤可以使用清水，不把清水列入食材数组。未选的油盐糖不能另加，禁止使用高汤、汤底等额外配料。"
                + "只输出JSON对象，恰有title纯中文菜名、ingredients字符串数组、steps中文步骤字符串数组。"
                + "每项食材严格为原名:正数字用量单位，半角冒号，无空格，单位限克、毫升、个、根、片、颗、块、只。"
                + "步骤至少两步，不编号，不写备注，只用汉字、数字和中文逗号句号顿号。";
        try {
            String data = JSON.writeValueAsString(o);
            String value = JSON.writeValueAsString(Map.of("model",MODEL.model,"enable_thinking",false,
                    "stream",false,"max_tokens",768,"response_format",Map.of("type","json_object"),
                    "messages",List.of(Map.of("role","system","content",instruction),Map.of("role","user","content",data))));
            if (value.getBytes(StandardCharsets.UTF_8).length + 128 > 4096) throw new IllegalArgumentException("INPUT_TOO_LARGE");
            return value;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalArgumentException("INVALID_OPTIONS"); }
    }

    public Result decode(JsonNode content, Options options) {
        JsonNode ingredients = content.path("ingredients"), steps = content.path("steps");
        String title = content.path("title").textValue();
        if (!content.isObject() || content.size()!=3) throw new Rejection(true,Reason.CONTENT_FIELDS);
        if (!QwenEvidence.safe(title,40)) throw new Rejection(true,Reason.TITLE);
        if (!ingredients.isArray() || ingredients.isEmpty() || ingredients.size()>options.foods().size())
            throw new Rejection(true,Reason.INGREDIENT_COUNT);
        if (!steps.isArray() || steps.size()<2 || steps.size()>30) throw new Rejection(true,Reason.STEP_COUNT);
        Set<String> used = new HashSet<>();
        List<String> items = new ArrayList<>(), actions = new ArrayList<>();
        for (JsonNode ingredient : ingredients) {
            String item = ingredient.textValue();
            if (item == null || !item.contains(":")) throw new Rejection(true,Reason.ITEM_FORMAT);
            String name = item.substring(0,item.indexOf(':')), amount = item.substring(item.indexOf(':')+1);
            if (!options.foods().contains(name)) throw new Rejection(true,Reason.UNSELECTED);
            if (!used.add(name)) throw new Rejection(true,Reason.DUPLICATE);
            if (!amount.matches("(?:0|[1-9][0-9]{0,3})(?:[.][0-9]{1,2})?(?:克|毫升|个|根|片|颗|块|只)")
                    || amount.matches("0(?:[.]0{1,2})?[^0-9.]+"))
                throw new Rejection(true,Reason.AMOUNT);
            items.add(item);
        }
        for (JsonNode step : steps) {
            if (!QwenEvidence.safe(step.textValue(),200)) throw new Rejection(true,Reason.STEP_TEXT);
            actions.add(step.textValue());
        }
        checkSteps(used,actions);
        return new Result(title,List.copyOf(items),List.copyOf(actions));
    }

    // 只核对受支持目录及常见额外配料，不把文本校验当作试做或安全鉴定。
    private static final Map<String,List<String>> NAMES = Map.ofEntries(
            Map.entry("番茄",List.of("番茄","西红柿")),
            Map.entry("猪肉(瘦)",List.of("猪肉","瘦肉","猪瘦肉","猪里脊")),
            Map.entry("牛肉(瘦)",List.of("牛肉","牛柳")),
            Map.entry("鸡胸肉",List.of("鸡胸","鸡肉")),
            Map.entry("豆腐(北)",List.of("豆腐")),
            Map.entry("食用油",List.of("油")), Map.entry("食盐",List.of("盐")),
            Map.entry("白糖",List.of("糖")), Map.entry("虾仁",List.of("虾")),
            Map.entry("西蓝花",List.of("西蓝花","西兰花")),
            Map.entry("鸡蛋",List.of("鸡蛋","蛋液","蛋黄","蛋白","打蛋")),
            Map.entry("土豆",List.of("土豆","马铃薯")));
    static void checkSteps(Set<String> used,List<String> actions) {
        String text = String.join("，",actions);
        // A cut is not a species. Only a sole pork ingredient may rely on the legacy shorthand.
        boolean cut = text.contains("肉片") || text.contains("肉丝") || text.contains("肉丁")
                || text.contains("肉块") || text.contains("肉末");
        boolean otherMeat = used.contains("鸡胸肉") || used.contains("牛肉(瘦)");
        if (cut && !otherMeat && !used.contains("猪肉(瘦)"))
            throw new Rejection(true,Reason.UNDECLARED_IN_STEP);
        // Qualifiers such as 牛瘦肉 must not also match the pork shorthand 瘦肉.
        String names = text.replace("牛瘦肉","牛肉").replace("瘦牛肉","牛肉")
                .replace("鸡胸瘦肉","鸡胸肉").replace("蛋白质","营养成分");
        for (String food : FOODS) {
            boolean mentioned = NAMES.getOrDefault(food,List.of(food)).stream().anyMatch(names::contains);
            if (food.equals("猪肉(瘦)") && cut && !otherMeat) mentioned = true;
            if (mentioned != used.contains(food))
                throw new Rejection(true,mentioned ? Reason.UNDECLARED_IN_STEP : Reason.UNUSED_ITEM);
        }
        // Remove only an explicit surface-starch rinse; any other starch mention still fails.
        String extras = used.contains("土豆")
                ? text.replaceAll("(?:冲洗|清洗|洗|冲)(?:掉|去|干净)(?:土豆[丝片块]?|马铃薯[丝片块]?)?表面(?:的)?(?:多余的?)?淀粉","")
                : text;
        for (String extra : List.of("羊肉","鸭肉","鸡腿肉","鸡翅","五花肉","培根","火腿","花生","芝麻","坚果","酱油","蚝油","香油","生抽","老抽","料酒",
                "醋","蒜","姜","香菜","葱","淀粉","牛奶","辣椒","胡椒","味精","鸡精","黄油","面粉",
                "高汤","浓汤","清汤","上汤","老汤","骨汤","肉汤","鸡汤","鱼汤","蔬菜汤","汤底","汤料",
                "汤宝","汤块","汤粉","底料","浓缩汁","调味汁","卤水","椰汁","椰水","米酒","蜂蜜","猪油","矿泉水","苏打水","椰子水")) {
            if (extras.contains(extra)) throw new Rejection(true,Reason.EXTRA_INGREDIENT);
        }
    }
}
