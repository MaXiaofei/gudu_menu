package com.gudu.xsd.modules.agent.application.notebook;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** 本地创作规则。目录只能查公共食材，不能按输入自动建档。 */
public final class DraftRules {
    private DraftRules() {}

    public record Draft(String title, List<String> ingredients, List<String> steps,
                 List<String> available, List<String> missing, List<String> unknown, List<Long> ingredientIds) {
        public Draft(String title, List<String> ingredients, List<String> steps,
                     List<String> available, List<String> missing, List<String> unknown) {
            this(title, ingredients, steps, available, missing, unknown, null);
        }
        @Override public String toString() { return "未验证创作草稿"; }
    }

    static Draft create(boolean requested, String main, List<String> available,
                        Function<String, String> catalog) {
        if (!requested) throw new IllegalArgumentException("请先明确发起创作");
        String name = resolve(text(main), catalog);
        if (name == null) throw new IllegalArgumentException("主料未在公共目录中识别");
        Draft recipe = switch (name) {
            case "番茄", "西红柿" -> new Draft("番茄炒蛋",
                    List.of("番茄:2个", "鸡蛋:2个", "食用油:15克", "食盐:2克"),
                    List.of("番茄洗净切块，鸡蛋打散。", "锅中放油，倒入蛋液炒至凝固后盛出。",
                            "用锅中余油炒番茄至出汁，加入鸡蛋和盐，翻炒至熟透。"),
                    available, List.of(), List.of());
            case "黄瓜" -> new Draft("凉拌黄瓜",
                    List.of("黄瓜:1根", "食盐:2克"),
                    List.of("黄瓜洗净，切成薄片。", "加盐拌匀，静置5分钟，沥去多余汁水。"),
                    available, List.of(), List.of());
            case "土豆" -> new Draft("清炒土豆丝",
                    List.of("土豆:2个", "食用油:15克", "食盐:2克"),
                    List.of("土豆洗净去皮切丝，冲去表面淀粉后沥干。", "热锅放油，加入土豆丝翻炒至熟透，加盐拌匀。"),
                    available, List.of(), List.of());
            default -> throw new IllegalArgumentException("暂无适配菜式，请更换主料");
        };
        return edit(recipe, catalog);
    }

    static Draft edit(Draft draft, Function<String, String> catalog) {
        if (draft == null) throw new IllegalArgumentException("草稿不能为空");
        String title = text(draft.title());
        List<String> ingredients = items(draft.ingredients(), 1);
        List<String> steps = items(draft.steps(), 1);
        List<String> available = items(draft.available(), 0);
        Set<String> known = new LinkedHashSet<>();
        Set<String> unknown = new LinkedHashSet<>();
        for (String item : available) {
            String standard = resolve(item, catalog);
            if (standard == null) unknown.add(item);
            else known.add(standard);
        }

        List<String> checked = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        for (String item : ingredients) {
            int colon = item.indexOf(':');
            if (colon <= 0 || colon != item.lastIndexOf(':')) {
                throw new IllegalArgumentException("食材须按名称:用量填写");
            }
            String amount = text(item.substring(colon + 1));
            String standard = resolve(text(item.substring(0, colon)), catalog);
            if (standard == null) throw new IllegalArgumentException("必需食材未在公共目录中识别");
            checked.add(standard + ":" + amount);
            if (!known.contains(standard)) missing.add(standard);
        }
        // 保留原始已有食材，供下次编辑时按最新目录重新解析。
        return new Draft(title, List.copyOf(checked), steps, available,
                List.copyOf(missing), List.copyOf(unknown));
    }

    private static String resolve(String name, Function<String, String> catalog) {
        if (name.equals("西红柿")) name = "番茄";
        String result = catalog.apply(name);
        if (result == null && name.equals("番茄")) result = catalog.apply("西红柿");
        return result == null ? null : text(result);
    }

    private static List<String> items(List<String> values, int min) {
        if (values == null || values.size() < min || values.size() > 30) {
            throw new IllegalArgumentException("草稿各项数量须在" + min + "至30之间");
        }
        return values.stream().map(DraftRules::text).toList();
    }

    private static String text(String value) {
        if (value != null && value.length() > 256) throw new IllegalArgumentException("单项最多256个字符");
        if (value == null || value.isBlank()) throw new IllegalArgumentException("草稿内容不能为空");
        return value.strip();
    }
}
