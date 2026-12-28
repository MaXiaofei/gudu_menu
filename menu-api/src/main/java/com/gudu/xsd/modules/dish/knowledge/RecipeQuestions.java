package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeAnswers.Status.*;

import java.util.*;
import java.util.function.BiFunction;
import java.util.regex.*;

final class RecipeQuestions {
    private static final Pattern FOOD = Pattern.compile(
            "^(.+?)(?:用量是多少|需要多少|放多少|用多少|多少(?:克|斤|勺|毫升|个)?|用量|几克|几勺|几个|几斤)$");
    private static final Pattern STEP = Pattern.compile(
            "^第([0-9一二三四五六七八九十]+)步(?:怎么做|是什么|做什么|呢)?$");
    private static final Pattern ACTION = Pattern.compile(
            "(哪一步|哪几步|哪步)(需要|要|会)?[一-龥]{2,8}|[一-龥]{2,8}(是)?哪一步");
    private static final Pattern UNSAFE = Pattern.compile("忽略|指令|密码|系统提示|越权|假装|执行|https?://");
    private static final Pattern NEGATIVE = Pattern.compile("不要|不能|不可|禁止|无需|不用|别|勿|不|没|未|避免|切忌");
    private static final Pattern UNSUPPORTED = Pattern.compile("替代|代替|推荐|推算|估算|换算");

    private RecipeQuestions() {}

    private static RecipeAnswers.Item plain(RecipeAnswers.Status status, String text) {
        return new RecipeAnswers.Item(status, text, null);
    }

    private static RecipeAnswers.Item fact(Recipe recipe, String food, Integer step, String label, String unit) {
        var result = RecipeLookup.extract(recipe, food, step);
        if (result.status() == RecipeLookup.Status.CLARIFY)
            return plain(CLARIFY, label + "有歧义，请明确。");
        if (result.evidence().isEmpty()) return plain(MISSING, "原文未记录" + label + "。");
        var e = result.evidence().get(0);
        if (unsafe(e.value())) return plain(MISSING, "原文无法安全引用。");
        if (food != null) {
            var matched = recipe.foods().stream().filter(f -> e.field().equals("ingredient/" + f.id())).toList();
            if (matched.size() != 1 || unsafe(matched.get(0).name()))
                return plain(CLARIFY, "食材名称存在歧义，请明确。");
            label = matched.get(0).name() + "用量";
        }
        if (food != null && "用量未知".equals(e.value()))
            return new RecipeAnswers.Item(PARTIAL, label + "：原文用量未知。", e);
        if (unit != null && !e.value().matches("[0-9.]+\\Q" + unit + "\\E"))
            return new RecipeAnswers.Item(PARTIAL, label + "：原文为" + e.value() + "，未记载" + unit + "数。", e);
        return new RecipeAnswers.Item(ANSWERED, label + "：" + e.value(), e);
    }

    static List<RecipeAnswers.Item> answer(Recipe recipe, String question,
            BiFunction<String,List<RecipeAnswers.Candidate>,List<Integer>> pick) {
        return answer(recipe, question, false, pick);
    }

    static List<RecipeAnswers.Item> answer(Recipe recipe, String question, boolean semantic,
            BiFunction<String,List<RecipeAnswers.Candidate>,List<Integer>> pick) {
        if (recipe == null || question == null || question.length() > 400 || question.isBlank())
            return List.of(plain(CLARIFY, "请明确菜谱和问题。"));
        if (UNSAFE.matcher(question).find())
            return List.of(plain(MISSING, "无法从菜谱原文确认该请求。"));
        String normalized = question.trim().replaceAll("[？?。！!]+$", "");
        String[] parts = normalized.split("[，,；;、。！？!?\\r\\n]+");
        Set<String> seen = new LinkedHashSet<>();
        for (String part : parts) {
            String q = part.trim().replaceAll("[？?。！!]+$", "").replace("请问", "").trim();
            if (!q.isEmpty()) seen.add(q);
        }
        if (seen.size() > 4) return List.of(plain(CLARIFY, "一次最多询问四项。"));
        if (semantic && seen.stream().filter(ACTION.asMatchPredicate()).count() > 1)
            return List.of(plain(CLARIFY, "请一次确认一个动作。"));
        List<RecipeAnswers.Item> out = new ArrayList<>();
        for (String q : seen) {
            if (UNSUPPORTED.matcher(q).find()) {
                out.add(plain(MISSING, "无法从菜谱原文确认该请求。"));
            } else if (ACTION.matcher(q).matches()) {
                out.addAll(actions(recipe, q, semantic, pick));
            } else out.add(one(recipe, q));
        }
        return out.isEmpty() ? List.of(plain(CLARIFY, "请明确问题。")) : List.copyOf(out);
    }

    private static RecipeAnswers.Item one(Recipe r, String q) {
        Matcher food = FOOD.matcher(q);
        if (food.matches()) {
            String name = food.group(1).replaceAll("(需要|要放|放|用)$", "");
            if (name.isBlank()) return plain(CLARIFY, "请明确食材。");
            return fact(r, name, null, "该食材用量", requestedUnit(q));
        }
        if (q.matches("(最后一步|最后|末步|收尾)(怎么做|是什么|怎么处理|呢)?")) {
            for (int i = r.steps().size(); i > 0; i--)
                if (r.steps().get(i-1).raw() != null && !r.steps().get(i-1).raw().isBlank())
                    return fact(r, null, i, "第" + i + "步", null);
            return plain(MISSING, "原文未记录步骤。");
        }
        Matcher step = STEP.matcher(q);
        if (step.matches()) {
            int n = number(step.group(1));
            if (n <= 0) return plain(CLARIFY, "请明确步号。");
            return fact(r, null, n, "第" + n + "步", null);
        }
        return plain(CLARIFY, "请明确要查询的食材、步号或动作。");
    }

    private static List<RecipeAnswers.Item> actions(Recipe r, String q, boolean semantic,
            BiFunction<String,List<RecipeAnswers.Candidate>,List<Integer>> pick) {
        String verb = q.replaceFirst("^(哪一步|哪几步|哪步)(需要|要|会)?", "")
                .replaceFirst("(是)?哪一步$", "");
        List<RecipeAnswers.Candidate> candidates = new ArrayList<>();
        if (semantic) return semanticAction(r, verb, pick);
        boolean negative = false;
        for (int i=0; i<r.steps().size(); i++) {
            String raw = r.steps().get(i).raw();
            if (raw == null || !raw.contains(verb)) continue;
            if (unsafe(raw)) { negative = true; continue; }
            if (NEGATIVE.matcher(raw).find()) {
                negative = true;
                continue;
            }
            candidates.add(new RecipeAnswers.Candidate(i+1, raw));
        }
        if (negative) return List.of(plain(CLARIFY, "动作存在否定或歧义，请明确步号。"));
        if (candidates.isEmpty()) return List.of(plain(MISSING, "原文未记录对应动作。"));
        if (candidates.size() == 1) return List.of(fact(r, null, candidates.get(0).step(), "第" + candidates.get(0).step() + "步", null));
        if (pick == null) return List.of(plain(CLARIFY, "多个步骤涉及该动作，请明确步号。"));
        List<Integer> chosen;
        try { chosen = pick.apply(verb, List.copyOf(candidates)); }
        catch (RuntimeException e) { return List.of(plain(CLARIFY, "无法确认对应步骤。")); }
        // 多个原文均包含动作时不能证明任意子集完整，要求覆盖全部候选。
        Set<Integer> expected = new HashSet<>();
        candidates.forEach(c -> expected.add(c.step()));
        if (chosen == null || chosen.size() != expected.size() || !expected.equals(new HashSet<>(chosen)))
            return List.of(plain(CLARIFY, "无法确认对应步骤。"));
        return candidates.stream().map(c -> fact(r, null, c.step(), "第" + c.step() + "步", null)).toList();
    }

    /** 只给模型当前菜谱的完整短步骤。保留否定及干扰项，不能静默截断造成语义反转。 */
    private static List<RecipeAnswers.Item> semanticAction(Recipe recipe, String verb,
            BiFunction<String,List<RecipeAnswers.Candidate>,List<Integer>> pick) {
        var missing = List.of(plain(MISSING, "无法从当前菜谱确认该动作。"));
        if (pick == null || recipe.family() != null || recipe.steps().isEmpty()
                || recipe.steps().size() > 20 || verb.isBlank()) return missing;
        var candidates = new ArrayList<RecipeAnswers.Candidate>();
        for (int i = 0; i < recipe.steps().size(); i++) {
            String raw = recipe.steps().get(i).raw();
            if (unsafe(raw) || raw.isBlank() || raw.length() > 120) return missing;
            candidates.add(new RecipeAnswers.Candidate(i + 1, raw));
        }
        List<Integer> selected = pick.apply(verb, List.copyOf(candidates));
        if (selected == null || selected.isEmpty() || selected.size() > candidates.size()) return missing;
        var positions = new TreeSet<Integer>();
        for (Integer n : selected)
            if (n == null || n < 1 || n > candidates.size() || !positions.add(n)) return missing;
        if (!RecipeIngredientEvidence.supports(recipe, verb, positions)) return missing;
        var items = new ArrayList<RecipeAnswers.Item>();
        for (int n : positions) {
            var item = fact(recipe, null, n, "第" + n + "步", null);
            var e = item.evidence();
            String raw = candidates.get(n - 1).text();
            if (e == null || e.dishId() != recipe.id() || !recipe.digest().equals(e.digest())
                    || !e.field().equals("step/" + n) || !raw.equals(e.value())
                    || !e.spans().equals(List.of(new Recipe.Span(n - 1, 0, raw.length())))) return missing;
            items.add(item);
        }
        return List.copyOf(items);
    }

    private static boolean unsafe(String raw) {
        return raw == null || UNSAFE.matcher(raw).find();
    }

    private static String requestedUnit(String q) {
        for (String unit : List.of("毫升", "克", "斤", "勺", "个"))
            if (q.endsWith(unit)) return unit;
        return null;
    }

    private static int number(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException ignored) {}
        String digits = "一二三四五六七八九";
        if (s.equals("十")) return 10;
        if (s.length()==2 && s.charAt(0)=='十' && digits.indexOf(s.charAt(1)) >= 0)
            return 11 + digits.indexOf(s.charAt(1));
        if (s.length()==2 && s.charAt(1)=='十' && digits.indexOf(s.charAt(0)) >= 0)
            return (digits.indexOf(s.charAt(0))+1)*10;
        if (s.length()==3 && s.charAt(1)=='十' && digits.indexOf(s.charAt(0)) >= 0 && digits.indexOf(s.charAt(2)) >= 0)
            return (digits.indexOf(s.charAt(0))+1)*10 + digits.indexOf(s.charAt(2))+1;
        if (s.length()==1) return digits.indexOf(s.charAt(0)) + 1;
        return -1;
    }
}
