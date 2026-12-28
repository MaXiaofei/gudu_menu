package com.gudu.xsd.modules.dish.knowledge;

import java.util.regex.Pattern;

/** 动作定位后，核验整步的限制、前置工序与本次操作的对象。 */
final class RecipeActionContext {
    private RecipeActionContext() {}

    private static final Pattern RESTRICTION = Pattern.compile(
            "不|未|没|勿|别|禁止|无需|无须|避免|切忌|若|如果|假如|假设|是否|可能|也许|或许|考虑|打算|计划|准备|"
            + "为了|以便|用于|用来|例如|比如|提到|提及|所谓|可以|建议|应该|应当|已经|曾经|改天|下次|稍后|等会|"
            + "决定|实际|改为|改成|讨论|如何|怎么|示范|演示|讲解|说明|主题|指令|方便|为例|打分|说法|明天|"
            + "可选|酌情|视情况|按需|需要时|的步骤|的动作|[？?：:；;\\r\\n]");
    private static final String WORD = "[一-龥]{1,10}";
    private static final Pattern SIMPLE = Pattern.compile(
            "尝(?:过|一尝|一下)(?:汤汁|酱汁|汤味|味道|咸淡)|锅热倒油|热锅倒油|锅热|油热|汤滚开|汤滚|汤开|(?:锅中|锅里)?(?:清水|水)(?:沸腾|沸|开|烧开)|(?:煎|烙)(?:至|到)(?:一面|底部|表面|底面)(?:金黄|定型)|开盖|热锅|热油|锅中热油|盖上锅盖|盖盖|揭开锅盖|热锅(?:放|加|倒入)油|盖好锅盖|拌面|把火调大|(?:开|转|改用)(?:大火|中火|小火)|水烧开|定型|煎好|关火|出锅|下锅|搅匀|拌匀|焯水");
    private static final Pattern CHANGE = Pattern.compile(
            "([一-龥]{0,10}?)(边缘|表面|底面|底部|饼底|一面|两面|一侧)?(变色|定型|凝固|金黄|微黄|变金黄|变黄|(?:煎|烙)(?:到|至|成|出)?(?:金?黄|焦脆色|微黄)|煎好)");
    private static final Pattern FRY_STATE = Pattern.compile(
            "(" + WORD + ")(?:煎|烙)(?:至|到)(?:底部|表面|边缘|一面|底面)?(?:变白|金黄|定型|变色|微黄)");
    private static final Pattern COOKED = Pattern.compile(
            "(" + WORD + ")(?:下锅|入锅|滚开|煮沸|烧沸|烧好|过油|沥干|洗好|切片|切丝|切丁|煮开|煮稠|烧开|洗净|切好|捞出)");
    private static final Pattern PREPARED = Pattern.compile(
            "(?:(?:往|向)(?:锅|汤|碗|盆|酱汁|汤汁)(?:里|中))?(?:洗净|切好|捞出|取出|切碎|添入?|加入|倒入|淋入|下入|放入)(?:少量|少许|适量|一点|一小勺)?(" + WORD + ")");
    private static final Pattern PLACED = Pattern.compile(
            "(?:把|将)?(" + WORD + ")(?:摆在|摆上|放在|放入|放进|倒入|倒进|打入|打进)(?:碗|热锅|锅|蒸架|蒸屉|蒸锅|蒸笼|案板|砧板|菜板)(?:中|里|上)?");
    private static final Pattern TIMED_COOKING = Pattern.compile(
            "(?:(?:将|把)(" + WORD + "))?(?:小火|中火|大火)?(?:煎|煮|蒸|炒|炖|焖|烤)"
                    + "(?:[1-9][0-9]?|半|[一二三四五六七八九十两]{1,3})(?:秒|分钟)");
    private static final Pattern TIMED = Pattern.compile("^(.+?)(?:之?后|以后|之?前|以前|时|再)(.*)$");
    private static final String WAY = "(?:先|再|继续|持续|立刻|立即|趁热|随后|一起|然后|接着|随后|最后|随即|来回|连续|不停地|不停|不断|反复|轻轻|迅速|快速|稍稍|充分|均匀|慢慢|"
            + "(?:开|转|用)?(?:中大火|中小火|大火|小火|中火|旺火)|依次|逐块|逐个){0,3}";
    private static final Pattern OBJECT = Pattern.compile(
            "(?:把|将|给|为|下入|放入|倒入|加入|倒进|放进)(" + WORD + "?)" + WAY);
    private static final Pattern LOCATION = Pattern.compile("(?:往|向|在)(" + WORD + ")(?:中|里)");
    private static final Pattern MEDIUM = Pattern.compile("(?:下入|下|放入|放进|投入|置于|在)(沸水|滚水|开水|凉水|冷水)(?:中|里)?$");
    private static final Pattern NON_FOOD = Pattern.compile(
            "锅盖|锅铲|筷子|盘子|餐盘|厨师|勺子|客人|大家|手机|书本|刀具|碗筷|砧板|菜板|标签|文字|图片|视频");
    private static final Pattern LIQUID = Pattern.compile("汤|酱汁|汁液|料汁|面糊|蛋液|温水|热水|粥|酸奶|清水|开水|沸水|凉水|冷水|牛奶|食用油|酱油|醋|^水$");

    static boolean blocked(String raw) {
        return raw == null || raw.length() > 64 || RESTRICTION.matcher(raw).find();
    }

    private static final Pattern LEADING = Pattern.compile(
            "^(?:先|再|然后|接着|随后)?(?:(?:锅|碗|盘)[中里]|(?:开|转|用)?[大中小旺]火)?");
    private static final Pattern TOOL = Pattern.compile("^(?:用|拿起)(?:筷子|锅铲|勺子|刀|菜刀|铲子|夹子|打蛋器|刮刀|木铲|炒勺)");

    private static boolean previous(String clause) {
        if (operation(clause)) return true;
        String stripped = LEADING.matcher(clause).replaceFirst("");
        return !stripped.equals(clause) && operation(stripped);
    }

    private static boolean operation(String clause) {
        if (SIMPLE.matcher(clause).matches()) return true;
        var fried = FRY_STATE.matcher(clause);
        if (fried.matches()) return verifiedFood("翻面", fried.group(1));
        var timed = TIMED_COOKING.matcher(clause);
        if (timed.matches()) return timed.group(1) == null || QwenActionEvidence.knownFood(timed.group(1));
        var change = CHANGE.matcher(clause);
        if (change.matches()) {
            String food = change.group(1);
            if (food.isEmpty()) return change.group(2) != null;
            return verifiedFood("翻面", food);
        }
        var placed = PLACED.matcher(clause);
        if (placed.matches()) return QwenActionEvidence.knownFood(placed.group(1));
        var cooked = COOKED.matcher(clause);
        var prepared = PREPARED.matcher(clause);
        return (cooked.matches() && QwenActionEvidence.knownFood(cooked.group(1)))
                || (prepared.matches() && QwenActionEvidence.knownFood(prepared.group(1)));
    }

    /** 时间参照只消耗一个已确认的前置工序，不将该工序本身当成当前动作。 */
    private static String afterTiming(String clause) {
        var timing = TIMED.matcher(clause);
        if (!timing.matches()) return clause;
        String prior = timing.group(1).replaceFirst("^(?:先|待|等)", "");
        return previous(prior) ? timing.group(2) : clause;
    }

    // 前句须明确把食材送入蒸具，才能把“蒸熟后取出”识别为同一连续操作。
    // 单独的“蒸熟后…”可能只是时间参照，不能截去尾句直接引用。
    private static final Pattern LOAD_STEAMER = Pattern.compile(
            "(?:把|将)?(" + WORD + ")(?:摆在|摆上|放在|放入|放进|置于|送入)(?:蒸锅|蒸屉|蒸架|蒸笼)(?:中|里|上)?");

    static boolean steamSequence(String step) {
        var parts = step.split("[，,]", -1);
        if (parts.length != 2 || !parts[1].strip().matches(
                "(?:再|然后)?(?:隔水|上锅|大火|中火)?蒸(?:熟|至熟透|到熟透)后(?:再)?(?:取出|出锅|盛出|关火)(?:放凉|装盘)?")) return false;
        var load = LOAD_STEAMER.matcher(parts[0].strip());
        return load.matches() && verifiedFood("蒸熟", load.group(1));
    }

    static boolean allows(String action, String step, int start) {
        String[] clauses = step.substring(0, start).split("[，,]", -1);
        for (int i = 0; i < clauses.length - 1; i++) {
            String prior = clauses[i].strip().replaceFirst("^(?:先|然后|接着|随后)", "");
            if (prior.isEmpty()) return false;
            String operation = afterTiming(prior);
            if (!operation.isEmpty() && !previous(operation)) return false;
        }
        String current = afterTiming(clauses[clauses.length - 1].strip());
        current = TOOL.matcher(current.replaceFirst("^" + WAY, "")).replaceFirst("")
                .replaceFirst("^" + WAY, "");
        var medium = MEDIUM.matcher(current);
        boolean immersed = medium.find();
        if (immersed) {
            if (!action.equals("焯水") || !medium.group(1).matches("沸水|开水|滚水")) return false;
            current = current.substring(0, medium.start()).replaceFirst("先$", "");
        }
        if (action.equals("切碎")) current = current.replaceFirst("放在(?:案板|菜板|砧板)上$", "");
        if (action.equals("蒸熟")) current = current.replaceFirst("(?:隔水|上锅|盖好锅盖|盖盖|放(?:入|进)蒸锅(?:中|里)?)$", "");
        if (action.equals("翻炒")) current = current.replaceFirst("(?:倒|放)(?:入|进)锅(?:中|里)?$", "");
        if (current.isEmpty()) return true;
        // 仅去除合法的容器、方位和方式，剩余对象仍须由食材表确认。
        if (action.equals("加盐") && current.matches("(?:往|向|给)(?:锅|碗|盘)(?:中|里)的.+"))
            return verifiedFood(action, current.substring(4));
        if (current.matches("(?:锅|碗|盘)(?:中|里)的?") && action.matches("加盐|搅匀|翻炒|收汁")) return true;
        current = current.replaceFirst("^(?:锅|碗|盘)(?:中|里)的?", "");
        current = current.replaceFirst("(?:持续|连续|来回|不停地|不断|充分|轻轻|快速|反复)$", "");
        if ((immersed || action.matches("翻面|切碎|蒸熟|翻炒|搅匀|焯水")) && verifiedFood(action, current)) return true;
        // 只有紧邻且唯一的固体对象可供“把它翻面”回指。
        if (action.equals("翻面") && current.matches("(?:把|将)它") && clauses.length == 2) {
            var antecedent = CHANGE.matcher(clauses[0].strip().replaceFirst("之?后$", ""));
            return antecedent.matches() && !antecedent.group(1).matches(".*[和与、].*")
                    && verifiedFood(action, antecedent.group(1));
        }

        var location = LOCATION.matcher(current);
        if (location.matches() && action.equals("加盐")) {
            String target = location.group(1);
            return target.matches("锅|汤|碗|盘") || verifiedFood(action, target);
        }
        var obj = OBJECT.matcher(current);
        return obj.matches() && verifiedFood(action, obj.group(1));
    }

    private static boolean verifiedFood(String action, String object) {
        if (NON_FOOD.matcher(object).find()) return false;
        if (!action.matches("加盐|搅匀|收汁") && LIQUID.matcher(object).find()) return false;
        return QwenActionEvidence.knownFood(object);
    }
}
