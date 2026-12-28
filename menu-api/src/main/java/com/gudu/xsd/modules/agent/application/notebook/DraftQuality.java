package com.gudu.xsd.modules.agent.application.notebook;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只验证已审核的三套操作顺序。公共目录、本人归属与版本由调用方另行核实。 */
final class DraftQuality {
    private DraftQuality() {}

    private record Recipe(Set<String> used, List<String> operations) {}

    // 每组操作与使用的食材一同维护，新增自由文本不能仅凭命中关键词放行。
    private static final Map<String, Recipe> RECIPES = Map.of(
            "番茄炒蛋", new Recipe(Set.of("番茄", "鸡蛋", "食用油", "食盐"), List.of(
                    "番茄洗净切块，鸡蛋打散",
                    "锅中放油，倒入蛋液炒至凝固后盛出",
                    "用锅中余油炒番茄至出汁，加入鸡蛋和盐，翻炒至熟透")),
            "凉拌黄瓜", new Recipe(Set.of("黄瓜", "食盐"), List.of(
                    "黄瓜洗净，切成薄片",
                    "加盐拌匀，静置5分钟，沥去多余汁水")),
            "清炒土豆丝", new Recipe(Set.of("土豆", "食用油", "食盐"), List.of(
                    "土豆洗净去皮切丝，冲去表面淀粉后沥干",
                    "热锅放油，加入土豆丝翻炒至熟透，加盐拌匀")));

    private static final Pattern AMOUNT = Pattern.compile("([1-9][0-9]{0,3}|0)([.][0-9]{1,2})?(克|毫升|个|根)");

    static List<String> issues(DraftRules.Draft draft) {
        if (draft == null || draft.title() == null || draft.ingredients() == null || draft.steps() == null) {
            return List.of("请补全标题、食材和步骤");
        }
        Recipe recipe = RECIPES.get(draft.title());
        if (recipe == null) return List.of("仅支持番茄炒蛋、凉拌黄瓜和清炒土豆丝");
        List<String> problems = new ArrayList<>();
        if (draft.unknown() == null || !draft.unknown().isEmpty()) {
            problems.add("请核对或移除未识别的已有食材");
        }
        Set<String> listed = new HashSet<>();
        int index = 0;
        for (String item : draft.ingredients()) {
            index++;
            int split = item == null ? -1 : item.indexOf(':');
            if (split <= 0) {
                problems.add("第" + index + "项请填写食材名称和用量");
                continue;
            }
            String name = switch (item.substring(0, split)) {
                case "西红柿" -> "番茄";
                case "盐" -> "食盐";
                default -> item.substring(0, split);
            };
            if (!recipe.used().contains(name)) {
                problems.add("第" + index + "项食材未在支持的步骤中使用");
            } else if (!listed.add(name)) {
                problems.add("请合并重复的" + name);
            } else if (!validAmount(name, item.substring(split + 1))) {
                problems.add("请核对" + name + "的用量，使用合理的正数和对应单位");
            }
        }
        recipe.used().stream().sorted().filter(name -> !listed.contains(name))
                .forEach(name -> problems.add("步骤使用了未列出的" + name));
        if (draft.steps().size() != recipe.operations().size()) {
            problems.add("请按原菜式补全关键操作并移除额外步骤");
        }
        for (int i = 0; i < Math.min(draft.steps().size(), recipe.operations().size()); i++) {
            String step = draft.steps().get(i);
            String expected = recipe.operations().get(i);
            if (step == null || !expected.equals(step.replace("西红柿", "番茄").replaceFirst("。$", ""))) {
                problems.add("第" + (i + 1) + "步含未核实的食材或操作，请改为“" + expected + "”");
            }
        }
        return List.copyOf(problems);
    }

    private static boolean validAmount(String name, String amount) {
        Matcher match = AMOUNT.matcher(amount);
        if (!match.matches()) return false;
        double value = Double.parseDouble(match.group(1) + (match.group(2) == null ? "" : match.group(2)));
        String unit = match.group(3);
        if (value <= 0) return false;
        return switch (name) {
            case "食盐" -> unit.equals("克") && value <= 10;
            case "食用油" -> (unit.equals("克") || unit.equals("毫升")) && value <= 100;
            default -> unit.equals("克") ? value >= 10 && value <= 2000
                    : unit.equals(name.equals("黄瓜") ? "根" : "个") && match.group(2) == null && value <= 12;
        };
    }
}
