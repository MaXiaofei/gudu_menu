package com.gudu.xsd.modules.dish.knowledge;

import static java.util.Map.entry;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** 仅供隔离试验。逐步核验明确的烹饪指令，无法解释的句式一律不引用。 */
final class QwenActionEvidence {
    private QwenActionEvidence() {}

    // 别名表只提供名词，不把别名替换进原文。不能用任意汉字通配，避免吞掉否定或条件。
    private static String ingredientNames() {
        var names = new TreeSet<String>();
        try (var stream = QwenActionEvidence.class.getResourceAsStream("/vision/ingredient-alias.json")) {
            if (stream == null) throw new IllegalStateException("食材别名表缺失");
            var aliases = new ObjectMapper().readTree(stream).path("alias");
            if (!aliases.isObject() || aliases.isEmpty()) throw new IllegalStateException("食材别名表异常");
            aliases.fields().forEachRemaining(e -> {
                names.add(e.getKey());
                names.add(e.getValue().asText());
            });
        } catch (IOException failure) {
            throw new IllegalStateException("食材别名表无法读取", failure);
        }
        var noun = Pattern.compile("[一-龥]{1,8}");
        var qualifier = Pattern.compile("不|未|没|禁止|无需|如果|是否|勿|考虑|准备");
        names.removeIf(s -> !noun.matcher(s).matches() || qualifier.matcher(s).find());
        return String.join("|", names);
    }

    private static final String FOOD = "(?:" + ingredientNames() + "|姜丝|香芹|胡萝卜|黄瓜|青菜|蔬菜|南瓜|红薯|土豆|"
            + "白菜|豆芽|西兰花|豆腐|菠菜|芥蓝|食材|配料|肉片|肉丝|肉|鱼片|鱼|凉菜|面团|面坯|面糊|粉料|"
            + "面饼|饼|面包|米饭|米|馅料|调料|芝麻酱|酸奶|清水|水|番茄汤|汤汁|酱汁|汤|粥|料汁)";
    private static final String LIQUID = "(?:清水|水|番茄汤|汤汁|酱汁|汤|粥|料汁|面糊|蛋液|鸡蛋液|牛奶|纯牛奶|酸奶|油|食用油|酱油|醋)";
    private static final String ATTRIBUTE = "(?:(?:碗|锅|盘)(?:里|中)的)?(?:洗净的|切好的|拌好的|备好的)?";
    private static final String NOUN = "(?:" + ATTRIBUTE + FOOD + ")";
    private static final String OBJECTS = objects(NOUN);
    // “将汤汁翻面”等句子即使动词匹配也不应放行。并列宾语中的每一项均需检查。
    private static final String SOLIDS = objects("(?:" + ATTRIBUTE + "(?!" + LIQUID + ")" + FOOD + ")");
    private static final String HEAT = "(?:开|用|转)?(?:大火|小火|中火|旺火)";
    private static final String WAY = "(?:" + HEAT + "|轻轻|快速|充分|均匀|慢慢|逐个|逐块|依次)";
    private static final String AMOUNT = "(?:少许|适量|少量|一点|(?:半|一|两|[1-9])(?:小勺|勺|克|撮))?";
    private static final String REDUCTION = "(?:至|到)(?:汤汁|酱汁)?(?:变浓|浓稠|变浓稠)";

    private static String objects(String noun) {
        return "(?:" + noun + "(?:(?:和|与|、)" + noun + "){0,3})";
    }

    // 仅消费可解释的完整前置工序或时间状语，不丢弃任意逗号前的限制或否定。
    private static final String STATE = "(?:(?:边缘|底面|表面|两面|饼底|一面)(?:(?:变|煎(?:至|到)?)?(?:金黄|黄)|变色|定型)|"
            + "(?:水|汤|汤汁)?(?:烧开|煮开|沸腾)|水开|汤开|汤汁开|油热|锅热|定型|搅匀|拌匀|出锅|煎好|焯水|关火|"
            + NOUN + "?下锅)";
    private static final Pattern WHEN = Pattern.compile(
            "^(?:(?:待|等)?" + STATE + "(?:之?后|时)[，,]?再?|(?:待|等)" + STATE + "[，,]?再|"
                    + "(?:关火|出锅|下锅)之?前[，,]?再?)");
    private static final Pattern PREP = Pattern.compile("^(?:(?:捞出|洗净|切好)" + NOUN
            + "|(?:沿锅边)?(?:加入|淋入|倒入)" + AMOUNT + "(?:清水|水|油))[，,]");
    private static final Pattern MANNER = Pattern.compile(
            "^(?:先|然后|接着|最后|再)?(?:用(?:筷子|锅铲|勺子)|(?:往|向|在)(?:汤|锅|碗|盘)(?:中|里))?"
                    + WAY + "?");

    /** 正则整体匹配，按动词限制宾语、受词标记和结果。 */
    private static Pattern instruction(String verb) {
        return instruction("将|把", SOLIDS, verb, "");
    }

    private static Pattern instruction(String marker, String objects, String verb, String result) {
        String predicate = "(?:" + verb + ")";
        String before = "(?:" + marker + ")" + objects + WAY + "?" + predicate;
        String after = predicate + objects + "?";
        return Pattern.compile("(?:" + before + "|" + after + ")" + result);
    }

    private static Pattern addition(String verb, String ingredient) {
        return Pattern.compile("(?:(?:给|为)" + NOUN + ")?(?:" + verb + ")" + AMOUNT + ingredient + "(?:调味)?");
    }

    // 动作、结果和宾语的搭配显式绑定。例如“揉至光滑”还须能确认揉的是面团。
    private static final Map<String, Pattern> COMMANDS = Map.ofEntries(
            entry("翻面", instruction("将|把|给|为", SOLIDS, "翻(?:个|一)?面", "")),
            entry("翻炒", instruction("将|把", SOLIDS, "翻炒", "(?:均匀|出香味|(?:至|到)(?:均匀|变色|断生|出香味))?")),
            entry("切丝", instruction("切(?:丝|成细?丝)")),
            entry("切块", instruction("切(?:块|成小?块)")),
            entry("切碎", instruction("切(?:碎|成碎?末)")),
            entry("搅匀", instruction("将|把", OBJECTS, "(?:搅拌?|拌)(?:匀|至?均匀)", "")),
            entry("搅拌", instruction("将|把", OBJECTS, "搅拌(?:至?均匀)?", "")),
            entry("挤汁", instruction("挤出?汁")),
            entry("焯水", instruction("将|把|给|下入|放入", SOLIDS, "(?:(?:放入|置于|在)(?:沸水|开水)(?:中|里)?)?焯水",
                    "(?:(?:至|到)(?:颜色变亮|变色|断生))?")),
            entry("过滤", instruction("将|把", OBJECTS, "过滤", "")),
            entry("捣碎", instruction("捣碎")),
            entry("沥干", instruction("(?:捞出)?沥干(?:水分)?")),
            entry("沥水", instruction("(?:捞出)?沥水")),
            entry("收汁", Pattern.compile("(?:(?:给|为)" + NOUN + ")?收汁(?:" + REDUCTION
                    + ")?|(?:把|将)?(?:汤汁|酱汁|汁液)" + WAY + "?收(?:浓|" + REDUCTION + ")")),
            entry("蒸熟", instruction("(?:放入蒸锅(?:中|里)?|上锅)?蒸熟")),
            entry("焙烤", instruction("(?:放入烤箱)?焙烤")),
            entry("烘烤", instruction("(?:放入烤箱)?烘烤")),
            entry("冷藏", Pattern.compile("(?:(?:把|将)?" + NOUN + ")?(?:放入冰箱)?冷藏")),
            entry("剥蒜", Pattern.compile("剥蒜|(?:把|将)蒜(?:瓣)?的外皮剥掉")),
            entry("剥虾壳", Pattern.compile("剥虾壳|(?:把|将)虾壳剥掉")),
            entry("揉面", Pattern.compile("揉面|(?:把|将)面团揉(?:至(?:表面)?光滑|匀)")),
            entry("洗米", Pattern.compile("洗米")),
            // 撒盐可以证明加盐，单写“加盐”不能证明是撒入的。
            entry("加盐", addition("(?:加|放)入?|撒[入上]?", "食?盐")),
            entry("放盐", addition("放入?", "食?盐")),
            entry("撒盐", addition("撒[入上]?", "食?盐")),
            entry("撒葱", addition("撒[入上]?", "葱(?:花)?")),
            entry("加糖", addition("加入?", "(?:白|白砂)?糖")),
            entry("加醋", addition("加入?", "醋")),
            entry("倒油", addition("倒入?", "(?:食用|植物)?油")));

    // 动作定位使用的名词槽位。保留原有名词表，允许明确的修饰、形状与并列食材。
    private static final Pattern CONTEXT_FOOD = Pattern.compile(objects(
            "(?:" + ATTRIBUTE + "(?:去皮|包好的|泡好的|泡软的|泡发的|去皮的|切碎的|切成块的|腌好的|切段的|煮好的)?(?:"
                    + FOOD + "|锅贴|虾饼|鱼饼|馄饨|花卷|薄饼|饺子|烧卖|小笼包|芦笋|葱白|姜|鸡排|牛排|鱼排|鸡翅中|馒头|肉馅|五花肉|肉末|葱段|葱姜|蒜末|葱末|玉米|胡萝卜丝|木耳|芹菜|香菇|蘑菇|青葱|生菜|油菜|菜心|葱油饼|煎蛋|鸡胸肉|猪肉|豆角|茄子|"
                    + "土豆饼|蛋饼|温水|热水|面条|青豆|豆酱|蒜苗|豆皮|虾仁|鱼肉|青虾|肉饼|饺子|鸡蛋|蛋白|蛋黄|包子|香菜|蒜瓣|葱花|小葱|蒜|大蒜|饼皮|鸡翅|鸡腿|鱼块|葱姜蒜|生姜|鸡肉|排骨|白糖|糖)"
                    + "(?:段|片|块|丝|丁|末|泥|粒)?)"));

    static boolean knownFood(String object) {
        return CONTEXT_FOOD.matcher(object).matches();
    }

    /** 定位动作后仅解析它右边的内容。左侧时序、对象及整步限制由语境校验负责。 */
    private record Action(Pattern verb, Pattern tail) {
        Action(String verb, String tail) {
            this(Pattern.compile(verb), Pattern.compile(tail));
        }

        boolean matches(String action, String step) {
            var hit = verb.matcher(step);
            while (hit.find()) {
                if (tail.matcher(step).region(hit.end(), step.length()).matches()
                        && RecipeActionContext.allows(action, step, hit.start())) return true;
            }
            return false;
        }
    }

    // 不能遇到逗号就截断。只接纳能识别的收尾工序，不能丢掉后置条件或纠正。
    private static final String FINISH = "(?:备用|即可|[，,](?:再|然后|随后|接着)?(?:轻轻|快速)?"
            + "(?:捞出(?:沥干(?:水分)?|沥水|过凉水?|过冷水)?|盛出|装盘|关火|出锅|放凉|取出(?:放凉)?|沥水|沥干|"
            + "搅匀|拌匀|拌开|炒匀|翻炒均匀|翻炒几下|留作调味|调开备用|尝(?:一尝)?咸淡|继续煎(?:另一面)?))?";
    static final String DURATION = "(?:大约|约)?(?:[1-9][0-9]?|半|[一二三四五六七八九十两]{1,3})(?:秒钟?|分钟)(?:左右)?";
    private static final String TIME = "(?:" + DURATION + ")?";
    private static final String FRY_RESULT = "(?:均匀|出香味|(?:[，,]炒)?(?:至|到)(?:" + NOUN
            + "|叶片|表面)?(?:均匀|变色|断生|出香味|散开|变软|金黄|熟透|熟)(?:熟透|均匀)?)?";
    private static final String EVEN = "(?:搅拌?|拌|打|调和|混合)(?:匀|均匀|(?:至|到)(?:" + OBJECTS + ")?(?:(?:颜色和质地|质地和颜色|质地)?均匀混合|混合均匀|(?:颜色和质地|质地和颜色|质地)?均匀))";
    private static final String SALT = "(?:加|放|撒)[入上]?(?:一小撮|" + AMOUNT + ")食?盐";
    // 必须明确盐是加入物，并限定去向；“把菜放进盐里”不能证明给菜加盐。
    private static final String INVERTED_SALT = "(?:把|将)(?:一小撮|" + AMOUNT
            + ")食?盐(?:撒|加|放|倒)(?:入|进|到)(?:锅|碗|汤|菜|蛋液|面糊|馅料)(?:里|中)";
    private static final String BLANCH = "焯水|焯一下|焯烫|汆烫|焯(?=" + DURATION + ")"
            + "|(?<=沸水中|开水中|沸水里|开水里|滚水中|滚水里)烫"
            + "(?=半分钟|一分钟|1分钟|[1-9][0-9]?秒|[一二三四五六七八九十]{1,3}秒)";
    private static final String STEAMED = "蒸熟|蒸" + TIME
            + "(?:至|到)(?:" + SOLIDS + ")?(?:内部|中心|面皮|肉质)?(?:也|已经|完全|软糯|充分|彻底)?熟(?:透|了)?";
    private static final Map<String, Action> LOCATORS = Map.of(
            "加盐", new Action(SALT + "|" + INVERTED_SALT, "(?:调味|提味)?" + FINISH),
            "翻面", new Action("翻(?:了个|个|一)?面|翻(?:至|到)另一(?:面|侧)|翻过来|翻转一面|转到另一(?:面|侧)(?=继续煎)", "(?:继续煎(?:透|熟)?)?" + FINISH),
            "翻炒", new Action("翻炒|拨炒|边翻边炒|翻动炒匀|(?:拨动|翻动)并炒匀", SOLIDS + "?" + TIME + FRY_RESULT + FINISH),
            "收汁", new Action("(?:煮|熬)" + TIME + "(?:至|到)(?:汤汁|酱汁)收浓|收汁|收浓(?:汤汁|酱汁)|(?<=汤汁|酱汁)(?:熬|煮)(?:至|到)(?:变浓|浓稠|变浓稠|变少|减少)",
                    "(?:" + REDUCTION + ")?" + FINISH),
            "切碎", new Action("(?:剁|切)(?:碎|成(?:碎|细)?末|成细碎小丁|成(?:小|细)?碎粒)",
                    SOLIDS + "?(?:后(?:放进|放入|装入)(?:小|大)?(?:碗|盘)(?:中|里)?备用)?" + FINISH),
            "蒸熟", new Action(STEAMED, SOLIDS + "?" + FINISH),
            "搅匀", new Action(EVEN, OBJECTS + "?" + FINISH),
            "焯水", new Action(BLANCH, SOLIDS + "?(?:片刻|" + DURATION + ")?"
                    + "(?:(?:至|到)(?:颜色变亮|变色|断生))?(?:再捞出)?" + FINISH));

    // 结果中的“没有结块”只修饰质地。其余否定、条件和纠正仍按整步阻断。
    private static final Pattern MIX_RESULT = Pattern.compile(
            "[，,](?:直?到|直?至)(?:碗里|碗中|盆里|盆中)?(?:没有|无|不留|看不见)(?:结块|颗粒|干粉|粉团|蛋清块|干粉团|粉粒)$");

    static boolean supports(String action, String raw) {
        if (action == null || raw == null || raw.length() > 64 || !COMMANDS.containsKey(action)) return false;
        String step = raw.strip().replaceFirst("[。！!]$", "");
        if (action.equals("搅匀")) step = MIX_RESULT.matcher(step).replaceFirst("");
        if (RecipeActionContext.blocked(step)) return false;
        if (action.equals("蒸熟") && RecipeActionContext.steamSequence(step)) return true;
        if (direct(action, step)) return true;
        return LOCATORS.containsKey(action)
                && RecipeActionClauses.supports(action, step, clause -> direct(action, clause));
    }

    private static boolean direct(String action, String step) {
        var locator = LOCATORS.get(action);
        return (locator != null && locator.matches(action, step)) || matchesWholeStep(action, step);
    }

    /** 上一版的整步规则。保留同输入对照，不允许它覆盖上下文的明确否决。 */
    static boolean matchesWholeStep(String action, String raw) {
        if (action == null || raw == null || raw.length() > 64) return false;
        Pattern command = COMMANDS.get(action);
        if (command == null) return false;
        String step = raw.strip().replaceFirst("[。！!]$", "");
        step = WHEN.matcher(step).replaceFirst("");
        var prep = PREP.matcher(step);
        if (prep.find()) step = WHEN.matcher(step.substring(prep.end())).replaceFirst("");
        step = MANNER.matcher(step).replaceFirst("");
        if (step.endsWith("备用")) step = step.substring(0, step.length() - 2);
        return command.matcher(step).matches();
    }
}
