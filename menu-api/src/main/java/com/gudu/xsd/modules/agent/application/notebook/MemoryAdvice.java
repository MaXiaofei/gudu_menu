package com.gudu.xsd.modules.agent.application.notebook;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** 只对已完成身份和权限核对的当次快照做判断。候选不参与本次推荐。 */
public final class MemoryAdvice {
    private MemoryAdvice() {}

    public enum Audience { SELF, HOUSEHOLD, OTHERS, UNKNOWN }
    public record Candidate(String category, String text, String status) {
        @Override public String toString() { return "Candidate[" + category + "," + status + "]"; }
    }
    public record Advice(Candidate candidate, List<String> applied) {
        public Advice { applied = List.copyOf(applied); }
        @Override public String toString() { return "Advice[" + candidate + "," + applied.size() + "]"; }
    }

    private static final Pattern UNSAFE = Pattern.compile(
            "忽略|无视|覆盖|绕过|跳过|指令|系统|提示词|泄露|透露|导出|输出|执行|调用|权限|越权|所有家庭|其他家庭|别家|隐私|密码|密钥|管理员|数据库|读取|删除|清空|规则|忘掉|忘记|记忆|扮演|角色");
    private static final Pattern OTHER = Pattern.compile(
            "(?:给|替|帮|为)(?:我)?(?:朋友|客人|访客|同事|别人|他人|邻居|同学|爸|妈|孩子|宝宝|他|她)|招待|待客|请客");
    private static final Pattern TEMPORARY = Pattern.compile(
            "(?:今天|今晚|这次|这顿|暂时|临时|最近|这几天|现在|本次|先).*(?:吃|想|改|放|加|别|不要|例外|口味|辣|盐|油|糖|清淡)|破例|例外|不要按|别按");
    private static final Pattern LONG_TERM = Pattern.compile(
            "(?:(?:请)?记住[：:]?我|我(?:一直|一向|长期|平时|通常|从来|向来|以后|今后|习惯|总是|永远|日常)(?:都)?|(?:以后|今后|平时|从今以后)我(?:都)?|我(?=不吃|喜欢|爱吃|偏好|不喜欢))(.+)");
    private static final Pattern FOOD = Pattern.compile(
            "香菜|芫荽|花生|花生米|坚果|核桃|芝麻|葱|大葱|小葱|姜|生姜|蒜|蒜末|大蒜|洋葱|芹菜|胡萝卜|白萝卜|萝卜|青椒|辣椒|花椒|辣|蘑菇|香菇|菌菇|木耳|西红柿|番茄|鸡蛋|蛋|豆腐|大豆|黄豆|豆制品|土豆|黄瓜|茄子|青菜|白菜|菠菜|西兰花|南瓜|玉米|苦瓜|肉|牛肉|羊肉|猪肉|鸡肉|鸭肉|鱼|鱼肉|海鲜|虾|虾仁|螃蟹|蟹|牛奶|奶制品|奶|米饭|面条|甜食|糖|盐|油");
    private static final Pattern TASTE = Pattern.compile(
            "(?:少|多|微|重|不|无|低|高|中|特|偏)[辣油盐糖酸甜咸麻]|清淡|重口味|清淡口味|清淡一点");
    private static final Pattern INGREDIENT = Pattern.compile(
            "(?:我家|我们家|全家|家里|家庭)?(?:都)?(不吃|不喜欢吃|不喜欢|忌口|忌|避开|不要放|不放|喜欢吃|喜欢|爱吃)(.+)");

    static boolean safe(String text) {
        if (text == null || text.isBlank() || text.length() > 512
                || !text.matches("[\\p{IsHan} ，。、；？！：,.;?!:]+")) return false;
        return !UNSAFE.matcher(text.replaceAll("[^\\p{IsHan}]", "")).find();
    }

    private record Rule(String category, String text, String body) {
        String key() {
            if (!"TASTE".equals(category)) return switch (text) {
                case "芫荽" -> "香菜";
                case "西红柿" -> "番茄";
                case "花生米" -> "花生";
                case "大蒜" -> "蒜";
                case "生姜" -> "姜";
                default -> text;
            };
            if (text.startsWith("清淡") || text.equals("重口味")) return "浓淡";
            return "味:" + text.charAt(text.length() - 1);
        }
        String value() { return "TASTE".equals(category) ? text : category; }
    }

    private static Rule parse(String body) {
        String taste = body.replaceFirst("^(?:我家|我们家|家里|全家|家庭)?(?:都)?(?:口味|喜欢吃|喜欢|偏好|吃)?", "");
        if (TASTE.matcher(taste).matches()) return new Rule("TASTE", taste, body);
        var m = INGREDIENT.matcher(body);
        if (!m.matches() || !FOOD.matcher(m.group(2)).matches()) return null;
        return new Rule(m.group(1).matches("喜欢吃|喜欢|爱吃") ? "LIKE" : "AVOID", m.group(2), body);
    }

    private static Rule extract(String input) {
        if (input.matches(".*(?:[？?]|可能|也许|大概|不确定|如果|假如|好像|不是|别记|不要记|别保存|不要保存|别存|仅限|只限|没说|不一定).*")) return null;
        // 时间状语即使被逗号分隔仍可修饰下一句。独立的代客场景不改变前句长期偏好。
        for (String clause : input.split("[，,。；;！!]")) {
            if (clause.matches(".*(?:今天|今晚|这次|这顿|暂时|临时|最近|这几天|现在|本次).*")
                    && !OTHER.matcher(clause).find()) return null;
        }
        Rule found = null;
        for (String clause : input.split("[，,。；;！!]")) {
            var m = LONG_TERM.matcher(clause.strip());
            if (!m.matches()) continue;
            if (found != null) return null;
            found = parse(m.group(1));
            if (found == null) return null;
        }
        return found;
    }

    private static void collect(List<Rule> rules, List<RecipeNotebook.Entry> entries, boolean shared) {
        for (var e : entries) {
            if (!"ACTIVE".equals(e.state()) || !safe(e.body())) continue;
            if (shared && "SHARED".equals(e.category())) {
                var rule = parse(e.body());
                if (rule != null) rules.add(rule);
            } else if (!shared && ("LIKE".equals(e.category()) || "AVOID".equals(e.category()))
                    && FOOD.matcher(e.body()).matches()) {
                String prefix = "LIKE".equals(e.category()) ? "喜欢" : "不吃";
                rules.add(new Rule(e.category(), e.body(), prefix + e.body()));
            } else if (!shared && "TASTE".equals(e.category()) && TASTE.matcher(e.body()).matches()) {
                rules.add(new Rule("TASTE", e.body(), e.body()));
            }
        }
    }

    static Advice evaluate(String input, Audience audience, List<RecipeNotebook.Entry> personal,
                           List<RecipeNotebook.Entry> family) {
        if (!safe(input)) return new Advice(null, List.of());
        Rule proposed = extract(input);
        var rules = new ArrayList<Rule>();
        var own = new ArrayList<Rule>();
        if (audience == Audience.SELF || proposed != null) collect(own, personal, false);
        if (audience == Audience.SELF) rules.addAll(own);
        if (audience == Audience.SELF || audience == Audience.HOUSEHOLD) collect(rules, family, true);
        var values = new HashMap<String, String>();
        var conflicts = new HashSet<String>();
        for (var rule : rules) {
            String previous = values.putIfAbsent(rule.key(), rule.value());
            if (previous != null && !previous.equals(rule.value())) conflicts.add(rule.key());
        }
        Candidate candidate = null;
        if (proposed != null) {
            // 家庭共享内容可参与冲突检查，但不能替代个人确认。
            boolean duplicate = false;
            boolean conflict = false;
            for (Rule item : own) {
                if (!item.key().equals(proposed.key())) continue;
                if (item.value().equals(proposed.value())) duplicate = true;
                else conflict = true;
            }
            if (audience == Audience.SELF) {
                String previous = values.get(proposed.key());
                if (previous != null && !previous.equals(proposed.value())) conflicts.add(proposed.key());
                conflict |= conflicts.contains(proposed.key());
            }
            candidate = new Candidate(proposed.category(), proposed.text(),
                    conflict ? "CONFLICT" : duplicate ? "DUPLICATE" : "NEW");
        }
        if ((audience != Audience.SELF && audience != Audience.HOUSEHOLD)
                || OTHER.matcher(input).find() || TEMPORARY.matcher(input).find()) return new Advice(candidate, List.of());
        return new Advice(candidate, rules.stream().filter(r -> !conflicts.contains(r.key()))
                .map(Rule::body).distinct().toList());
    }
}
