package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.gudu.xsd.modules.dish.knowledge.NotebookGeneration.*;

/** IDs are one-based positions in the immutable, validated selection, never database keys. */
final class StructuredNotebookProtocol implements NotebookGeneration.Protocol {
    static final StructuredNotebookProtocol INSTANCE = new StructuredNotebookProtocol();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> UNITS = Set.of("克","毫升","个","根","片","颗","块","只");
    private static final String PROMPT = """
            根据人数、时限、口味和做法创作中文菜谱。用全所选食材，仅清水可额外使用，未选油盐糖也不要加。不另加调料、汤底或装饰。每种食材都在做法中写明。
            肉、蛋、鱼、虾各自在最后加热步骤明确写出名称和彻底熟透，不只写变色、翻炒几下或时长。生禽肉不写冲洗。
            不作杀菌、零风险或健康功效保证。蒸制可用耐热盘盖，不用保鲜膜。米饭用新鲜熟米饭。
            只输出一个JSON对象，严格按以下字段和类型：
            {"title":"菜名","ingredients":[{"id":1,"amount":200,"unit":"克"}],"steps":["第一步做法","第二步做法"]}
            每种输入食材各写一次，用输入中的整数id。amount是正数，最多四位整数、两位小数，按人数估算合理总量。鸡蛋用个且数量为整数，食用油用毫升，其余食材一律用克。切片、切块等只写在步骤中。
            步骤为二至三十条中文字符串，逐步描述做法，不写序号。
            正文写食材名称，不写编号，只用汉字、数字和中文逗号句号顿号。检查做法与食材清单一致。
            """;

    public String body(Options o) {
        var foods = new ArrayList<Map<String,Object>>();
        for (String name : o.foods()) foods.add(Map.of("id",foods.size()+1,"name",name));
        try {
            var data = JSON.writeValueAsString(Map.of("foods",foods,"taste",o.taste(),"method",o.method(),
                    "people",o.people(),"minutes",o.minutes()));
            String request = JSON.writeValueAsString(Map.of("model",QwenGeneration.FLASH_38.model,
                    "enable_thinking",false,"stream",false,"max_tokens",768,"response_format",Map.of("type","json_object"),
                    "messages",List.of(Map.of("role","system","content",PROMPT),Map.of("role","user","content",data))));
            if (request.getBytes(StandardCharsets.UTF_8).length+128>4096) throw new IllegalArgumentException("INPUT_TOO_LARGE");
            return request;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("INVALID_OPTIONS");
        }
    }

    private static int id(JsonNode node,int size,Reason failure) {
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue()<1 || node.intValue()>size)
            throw new Rejection(true,failure);
        return node.intValue();
    }

    public Result decode(JsonNode content,Options options) {
        if (!content.isObject() || content.size()!=3) throw new Rejection(true,Reason.CONTENT_FIELDS);
        String title = content.path("title").textValue();
        if (!QwenEvidence.safe(title,40)) throw new Rejection(true,Reason.TITLE);
        var ingredients = content.path("ingredients");
        int size = options.foods().size();
        if (!ingredients.isArray() || ingredients.size()!=size) throw new Rejection(true,Reason.INGREDIENT_COUNT);
        String[] lines = new String[size];
        for (var item : ingredients) {
            if (!item.isObject() || item.size()!=3) throw new Rejection(true,Reason.ITEM_FORMAT);
            int index = id(item.path("id"),size,Reason.UNSELECTED)-1;
            if (lines[index]!=null) throw new Rejection(true,Reason.DUPLICATE);
            var amount = item.path("amount");
            String unit = item.path("unit").textValue();
            if (!amount.isNumber() || !Double.isFinite(amount.doubleValue()) || unit==null || !UNITS.contains(unit)
                    || amount.decimalValue().signum()<=0 || amount.decimalValue().scale()>2
                    || amount.decimalValue().compareTo(java.math.BigDecimal.valueOf(10000))>=0)
                throw new Rejection(true,Reason.AMOUNT);
            lines[index] = options.foods().get(index)+":"+amount.decimalValue().stripTrailingZeros().toPlainString()+unit;
        }
        var steps = content.path("steps");
        if (!steps.isArray() || steps.size()<2 || steps.size()>30) throw new Rejection(true,Reason.STEP_COUNT);
        var actions = new ArrayList<String>();
        for (var step : steps) {
            String text = step.textValue();
            if (!QwenEvidence.safe(text,200)) throw new Rejection(true,Reason.STEP_TEXT);
            actions.add(text);
        }
        return new Result(title,List.of(lines),List.copyOf(actions));
    }
}
