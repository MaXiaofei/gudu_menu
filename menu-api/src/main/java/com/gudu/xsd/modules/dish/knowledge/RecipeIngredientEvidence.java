package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.nutrition.domain.service.IngredientSpellings;

import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 对语义选证做否决校验。不能补选步骤，不能凭食材出现在整道菜里推断动作成立。 */
final class RecipeIngredientEvidence {
    private RecipeIngredientEvidence() {}

    // 只识别带明确宾语的操作。时间、火候、结果及未指定食材的动作仍由原路径处理。
    private static final String VERBS =
            "加入|放入|添加|倒入|倒进|淋入|挤入|挤进|撒入|撒上|拌入|打入|滴入|倒出|"
            + "洗净|清洗|剁碎|切碎|切开|切片|切丁|切丝|翻炒|煸炒|炒熟|煎熟|焯水|"
            + "搅匀|拌匀|揉匀|烘烤|腌制|去皮|挤出|淋上|挤|加(?!热|盖)|放(?!凉|置)";
    private static final Pattern VERB = Pattern.compile(VERBS);
    private static final Pattern AMOUNT = Pattern.compile(
            "^(?:适量|少许|少量|一点|[一二两三四五六七八九十半0-9]+(?:小勺|大勺|勺|克|滴|撮|毫升))");
    private static final Pattern INTRO = Pattern.compile(
            "^(?:先|再|随后|最后|然后|接着)?(?:(?:向|往|在)?(?:锅|碗|盆|盘)(?:内|中|里))?(?:慢慢|缓慢|均匀|轻轻)?");
    private static final Pattern FINISH = Pattern.compile(
            "(?:调味|备用|待用|搅拌均匀|翻炒|拌匀|搅匀|炒香|即可|入味|至均匀|煮沸|煮开)+$");
    private static final Pattern COMPLEMENT = Pattern.compile(
            "(?:再|后再?)(?:煮|炒|炸|拌|蒸|烤|煎)|(?:至|到)(?:金黄|变色|熟透|均匀|沸腾)|"
            + "[一二两三四五六七八九十半]+(?:分钟|秒|小时|次|下)|片刻|均匀");
    private static final Pattern VESSEL = Pattern.compile("(?:锅|碗|盆|盘)(?:内|中|里)");
    private static final Pattern UNSURE = Pattern.compile(
            "不|未|没|勿|别|禁止|无需|避免|切忌|可以|是否|建议|讨论|打算|计划|示例|提到|改成|改为");
    private static final Pattern BREAK = Pattern.compile("[，,；;。！!\\r\\n]+");
    private static final Pattern NEXT = Pattern.compile("(?:之后|然后|后|再|接着)(?=(?:再)?(?:" + VERBS + "))");
    private static final Pattern CONDITION = Pattern.compile("若|如果|按需|可选|酌情|或者|[？?]");
    private static final Pattern REFERENCE = Pattern.compile("(?:它|其|该食材|上述食材)?");
    private static final Pattern PREP = Pattern.compile(
            "(?:准备好?|取出|备好|洗净|切好|称好|量好|备齐|盛出|切开|切片|切丁|去皮|沥干|备用|待用)");

    static boolean supports(Recipe recipe, String action, Set<Integer> selected) {
        var request = parse(action);
        if (request == null) return checkOtherAction(recipe, action, selected);
        if (request.name().isEmpty() || COMPLEMENT.matcher(request.name()).matches()) return true;
        // 菜谱别名可能是营养归类（例如生抽归到酱油），只用于发现歧义，不能充当等义证明。
        String target = canonical(request.name());
        long owners = recipe.foods().stream().filter(food -> spellings(food)
                        .anyMatch(word -> canonical(word).equals(target)))
                .map(Recipe.Food::id).distinct().limit(2).count();
        if (owners > 1) return false;
        for (int step : selected) {
            String raw = recipe.steps().get(step - 1).raw();
            String previous = step > 1 ? recipe.steps().get(step - 2).raw() : "";
            if (!supportsStep(request, raw, previous)) return false;
        }
        return true;
    }

    private static Stream<String> spellings(Recipe.Food food) {
        return Stream.concat(Stream.of(food.name()), food.aliases().stream());
    }

    // 识别到快照中的食材，但无法可靠定位动作宾语时，只允许完整的直接指令。
    private static boolean checkOtherAction(Recipe recipe, String action, Set<Integer> selected) {
        boolean named = recipe.foods().stream().flatMap(RecipeIngredientEvidence::spellings)
                .map(Recipe::clean).anyMatch(name -> !name.isEmpty() && action.contains(name));
        if (!named) return true;
        return selected.stream().allMatch(n -> {
            String text = Recipe.clean(recipe.steps().get(n - 1).raw()).replaceFirst("[。！!]$", "");
            return !UNSURE.matcher(text).find() && !CONDITION.matcher(text).find() && action.equals(text);
        });
    }

    private record Operation(String verb, String name) {}

    private static Operation parse(String clause) {
        String text = INTRO.matcher(Recipe.clean(clause)).replaceFirst("");
        boolean fronted = text.startsWith("把") || text.startsWith("将");
        if (fronted) text = text.substring(1);
        var verb = VERB.matcher(text);
        if (!verb.find()) return null;
        String before = text.substring(0, verb.start());
        String after = text.substring(verb.end());
        after = FINISH.matcher(after).replaceFirst("");
        if (VESSEL.matcher(after).matches()) after = "";
        // “把甲倒入乙中”和“往乙中倒入甲”中，被倒入的食材都是甲。
        String object = fronted || after.isEmpty() ? before : after;
        return new Operation(verb.group(), AMOUNT.matcher(object).replaceFirst(""));
    }

    private static boolean supportsStep(Operation request, String raw, String previous) {
        if (CONDITION.matcher(raw).find()) return false;
        boolean found = false;
        String prior = previous;
        for (String clause : BREAK.split(raw)) {
            // 先判断整句限制，再划分连续动作，避免把“不要再加入”拆成肯定指令。
            boolean restricted = UNSURE.matcher(clause).find();
            for (String part : NEXT.split(clause)) {
                var actual = parse(part);
                if (actual != null && compatible(request.verb(), actual.verb())) {
                    if (restricted) return false;
                    boolean implicit = REFERENCE.matcher(actual.name()).matches();
                    found |= implicit ? singleAntecedent(prior, request.name())
                            : canonical(request.name()).equals(canonical(actual.name()));
                }
                prior = restricted ? "" : part;
            }
        }
        return found;
    }

    private static boolean singleAntecedent(String prior, String target) {
        if (prior == null || UNSURE.matcher(prior).find() || CONDITION.matcher(prior).find()) return false;
        String text = Recipe.clean(prior).replaceFirst("[。！!]$", "");
        // 必须能完整解释紧邻的单对象备料语句。多对象、跳步和复合句一律不跨步推断。
        String name = text.replaceFirst("^(?:将|把)", "");
        String bare = PREP.matcher(name).replaceAll("");
        if (bare.equals(name)) return false;
        return canonical(AMOUNT.matcher(bare).replaceFirst("")).equals(canonical(target));
    }

    private static String canonical(String name) {
        return IngredientSpellings.exactName(Recipe.clean(name));
    }

    private static boolean compatible(String requested, String actual) {
        if (requested.equals(actual)) return true;
        return switch (requested) {
            case "加入", "放入", "添加", "加", "放" ->
                    actual.matches("加入|放入|添加|加|放|倒入|倒进|淋入|挤入|挤进|撒入|撒上|打入|滴入|拌入");
            case "挤入", "挤进" -> actual.matches("挤入|挤进");
            case "倒入", "倒进" -> actual.matches("倒入|倒进");
            case "剁碎", "切碎" -> actual.matches("剁碎|切碎");
            default -> false;
        };
    }
}
