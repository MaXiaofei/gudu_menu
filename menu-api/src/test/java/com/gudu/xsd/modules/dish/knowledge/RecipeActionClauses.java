package com.gudu.xsd.modules.dish.knowledge;

import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** 由后向前核对收尾工序。只有全部后续分句可解释时，才核验剩下的完整指令。 */
final class RecipeActionClauses {
    private RecipeActionClauses() {}

    private static final Pattern NEXT = Pattern.compile("^(?:随后|然后|接着|再|最后)");
    private static final String TIME = QwenActionEvidence.DURATION;
    private static final String SAUCE = "(?:(?:锅|碗)(?:中|里)的?)?(?:汤汁|酱汁|汁液)";
    private static final String DEGREE = "(?:慢慢|逐渐|稍微|略微|明显|稍|略)?";
    private static final String LIMIT = "(?:直到|直至|至|到)";
    private static final Pattern FINISH = Pattern.compile(
            "(?:约需|用时|大约需要|需)" + TIME + "|(?:盛出|捞出|取出|出锅)(?:沥干(?:水分)?|沥水|装盘|放凉|过凉水?)?|"
                    + "关火|装盘|(?:放凉|沥干|盛出)?备用|(?:倒|盛|放)入(?:锅|碗|盘)(?:中|里)");
    private static final Map<String, Pattern> RESULT = Map.of(
            "翻面", Pattern.compile("(?:继续)?(?:煎|烙)(?:熟?另一(?:面|侧)|" + TIME
                    + ")|(?:将|把)?另一(?:面|侧)(?:也)?(?:煎|烙)(?:熟|至金黄)"),
            "收汁", Pattern.compile("(?:继续)?(?:煮|熬|烧)?" + LIMIT + SAUCE + DEGREE
                    + "(?:变少|浓稠|变浓稠|变浓|收浓|收干)"),
            "翻炒", Pattern.compile("(?:继续)?炒?" + LIMIT + "(?:香气散出|出香味|香味飘出|断生|变软|变色|熟透|均匀)"),
            "搅匀", Pattern.compile(LIMIT + "(?:颜色|质地)?(?:一致|均匀|混合均匀)"),
            "蒸熟", Pattern.compile("(?:趁热)?(?:取出|出锅)(?:切片|压成泥|晾凉)"),
            "切碎", Pattern.compile("留作(?:最后)?(?:装饰|点缀|调味)|放入(?:碗|盘)(?:中|里)备用"),
            "加盐", Pattern.compile("(?:轻轻|充分)?(?:拌匀|搅匀|搅拌均匀|翻炒均匀|搅拌几下|翻炒几下)(?:即可)?|让(?:味道|咸味)更(?:均衡|均匀)"),
            "焯水", Pattern.compile("(?:捞出)?(?:过凉水?|过冷水|沥干水分)"));

    // 每段都必须完整匹配一个收尾操作。连接词本身不能作为结束，缺省宾语沿用当前食材。
    private static final Pattern CONNECTOR = Pattern.compile("然后|随后|接着|后再|之后|再|并且|并|后");
    private static final Pattern MODIFIER = Pattern.compile(
            "^(?:轻轻地?|快速地?|慢慢地?|小心地?|均匀地?|充分地?|缓慢地?|迅速地?|继续|趁热|立即|随即|稍微|略微|一起|用(?:筷子|锅铲|勺子|铲子)){1,2}");
    private static final String DISH = "(?:碟子?|碗|盘子?|锅|容器|盆)";
    private static final String VESSEL = "(?:小|大|干净的|热油|热|平底|汤|炒)?" + DISH + "(?:里|中|内)?";
    private static final Pattern TRANSFER = Pattern.compile(
            "(?:装|盛|倒|放|移|舀|捞)(?:入|进|到|在|至)" + VESSEL
            + "(?:备用|待用|放凉|摊开|炒香|沥干|拌匀|晾凉|盛放)?");
    private static final Pattern END_STATE = Pattern.compile(
            "(?:一面|底部|另一面|另一侧|两面|表面|边缘)?(?:都|也)?(?:微微|稍微|略微|略)?"
            + "(?:呈|变成|变得|变)?(?:金黄|焦黄|焦脆|微黄|酥脆|熟透|定型|变色)");
    private static final Pattern MOVE = Pattern.compile(
            "(?:盛出|捞出|取出|出锅|放凉|晾凉|沥干(?:水分)?|沥水|控干(?:水分)?|过(?:凉|冷)水?|捞(?:出|起|出来)|过(?:凉|冷)水?沥(?:干|水)|装盘|盛盘|备用|关火|开盖|放凉备用)"
            + "|(?:装|盛|倒|放)(?:入|进|到|在)(?:小|大)?(?:碟|碟子|碗|盘|盘子|锅)(?:里|中|内)?(?:备用|待用)?");
    private static final Pattern TASTE = Pattern.compile(
            "(?:尝(?:一尝|一下|尝)?(?:味|味道|咸淡)|(?:翻炒|搅拌|拌|搅|炒)(?:几下|均匀|匀)|调味)");
    private static final Pattern FRY = Pattern.compile(
            "(?:继续)?(?:煎|烙)(?:另一(?:面|侧|边)|" + TIME + ")(?:至金黄|至熟透)?");
    private static final Pattern RESERVE = Pattern.compile("留(?:着|作|下)(?:最后|下锅|出锅)?(?:调味|点缀|装饰|备用)");

    private static boolean operations(String action, String tail) {
        String[] parts = CONNECTOR.split(tail, -1);
        for (int i = 0; i < parts.length; i++) {
            String part = MODIFIER.matcher(parts[i]).replaceFirst("").replaceFirst("即可$", "");
            if (part.isEmpty()) return false;
            if (i + 1 < parts.length && part.matches("盛出|装盘|盛盘|备用")) return false;
            if (MOVE.matcher(part).matches() || TRANSFER.matcher(part).matches()) continue;
            if (action.equals("翻面") && part.matches("(?:煎|烙)(?:至|到).+")
                    && END_STATE.matcher(part.substring(2)).matches()) continue;
            if (action.equals("翻面") && FRY.matcher(part).matches()) continue;
            if (action.equals("切碎") && RESERVE.matcher(part).matches()) continue;
            if (action.matches("加盐|搅匀|翻炒") && TASTE.matcher(part).matches()) continue;
            return false;
        }
        return true;
    }

    static boolean supports(String action, String step, Predicate<String> direct) {
        Pattern result = RESULT.get(action);
        for (int end = step.length(); end > 0; ) {
            int comma = Math.max(step.lastIndexOf('，', end - 1), step.lastIndexOf(',', end - 1));
            if (comma <= 0) return false;
            String tail = NEXT.matcher(step.substring(comma + 1, end).strip()).replaceFirst("");
            if (!FINISH.matcher(tail).matches() && (result == null || !result.matcher(tail).matches())
                    && !operations(action, tail)) return false;
            if (direct.test(step.substring(0, comma).strip())) return true;
            end = comma;
        }
        return false;
    }
}
