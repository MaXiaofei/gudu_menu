package com.gudu.xsd.modules.mealplan.application;

import java.math.BigDecimal;
import com.gudu.xsd.modules.nutrition.domain.service.IngredientExclusions;
import java.time.LocalDate;
import java.util.*;

/** 单日规划的纯计算。输入证据由 DaySource 在当前身份下读取。 */
public final class DayPlanner {
    public static final List<String> MEALS = List.of("BREAKFAST", "LUNCH", "DINNER");

    public record Request(LocalDate date, int people, Map<String,Integer> counts,
                          Integer maxDishMinutes, Integer maxMealMinutes,
                          Set<String> forbidden, Set<String> available, boolean noPurchase,
                          List<Long> candidates, Map<String,List<Long>> selected, Long shoppingListId,
                          Set<String> preferences, List<Long> memberIds, Set<String> requirements) {
        public Request(LocalDate date, int people, Map<String,Integer> counts,
                       Integer maxDishMinutes, Integer maxMealMinutes, Set<String> forbidden,
                       Set<String> available, boolean noPurchase, List<Long> candidates,
                       Map<String,List<Long>> selected, Long shoppingListId,
                       Set<String> preferences, List<Long> memberIds) {
            this(date, people, counts, maxDishMinutes, maxMealMinutes, forbidden, available, noPurchase,
                    candidates, selected, shoppingListId, preferences, memberIds, Set.of());
        }
        public Request {
            counts = counts == null ? Map.of() : Map.copyOf(counts);
            forbidden = forbidden == null ? Set.of() : Set.copyOf(forbidden);
            available = available == null ? Set.of() : Set.copyOf(available);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            selected = copyMeals(selected);
            preferences = preferences == null ? Set.of() : Set.copyOf(preferences);
            memberIds = memberIds == null ? List.of() : List.copyOf(memberIds);
            requirements = requirements == null ? Set.of() : Set.copyOf(requirements);
        }
    }
    public enum Stock { ENOUGH, LOW, NONE, UNKNOWN, UNAVAILABLE }
    public record Food(long id, String name, BigDecimal amount, String unit, List<String> aliases) {
        public Food { aliases = List.copyOf(aliases); }
        public Food(long id, String name, BigDecimal amount, String unit) { this(id, name, amount, unit, List.of()); }
    }
    public record Recipe(long id, String name, Integer minutes, List<String> labels,
                         List<Food> foods, String digest, boolean stepConflict) {
        public Recipe(long id, String name, Integer minutes, List<String> labels, List<Food> foods, String digest) {
            this(id, name, minutes, labels, foods, digest, false);
        }
        public Recipe { labels = List.copyOf(labels); foods = List.copyOf(foods); }
    }
    public record Member(long id, Set<String> allergies, Set<String> audiences, Integer sodiumMaxMg) {
        public Member { allergies = Set.copyOf(allergies); audiences = Set.copyOf(audiences); }
    }
    public record Existing(long id, Long ingredientId, String customName, Integer purchased,
                           BigDecimal purchaseAmount, Long purchaseUnitId) {}
    public record Snapshot(List<Recipe> recipes, Map<Long,Stock> stock, List<Member> members,
                           Long shoppingListId, List<Existing> existing, boolean stockAvailable, String shoppingState, boolean truncated, List<String> rejectionReasons) {
        public Snapshot(List<Recipe> recipes, Map<Long,Stock> stock, List<Member> members,
                        Long shoppingListId, List<Existing> existing, boolean stockAvailable,
                        String shoppingState, boolean truncated) {
            this(recipes, stock, members, shoppingListId, existing, stockAvailable, shoppingState, truncated, List.of());
        }
        public Snapshot(List<Recipe> recipes, Map<Long,Stock> stock, List<Member> members,
                        Long shoppingListId, List<Existing> existing, boolean stockAvailable) {
            this(recipes, stock, members, shoppingListId, existing, stockAvailable, null, false);
        }
        public Snapshot(List<Recipe> recipes, Map<Long,Stock> stock, List<Member> members,
                        Long shoppingListId, List<Existing> existing, boolean stockAvailable, String shoppingState) {
            this(recipes, stock, members, shoppingListId, existing, stockAvailable, shoppingState, false);
        }
        public Snapshot {
            recipes = List.copyOf(recipes); stock = Map.copyOf(stock);
            members = List.copyOf(members); existing = List.copyOf(existing); rejectionReasons = List.copyOf(rejectionReasons);
        }
    }
    public record Plan(LocalDate date, int people, Map<String,List<Long>> meals,
                       List<String> gaps, List<Recipe> sources, boolean noPurchase) {
        public Plan(LocalDate date, int people, Map<String,List<Long>> meals, List<String> gaps, List<Recipe> sources) {
            this(date, people, meals, gaps, sources, false);
        }
        public Plan { meals = copyMeals(meals); gaps = List.copyOf(gaps); sources = List.copyOf(sources); }
    }
    public record Origin(String meal, long recipeId, String recipeName, BigDecimal amount, String unit) {}
    public record Need(long ingredientId, String name, Stock stock, boolean selectable,
                       boolean selected, List<Origin> origins, BigDecimal quantity, String unit, String reason) {
        public Need { origins = List.copyOf(origins); }
    }
    private static Map<String,List<Long>> copyMeals(Map<String,List<Long>> input) {
        if (input == null) return Map.of();
        Map<String,List<Long>> out = new LinkedHashMap<>();
        input.forEach((k,v) -> out.put(k, List.copyOf(v)));
        return Collections.unmodifiableMap(out);
    }

    public static void validate(Request request) {
        Objects.requireNonNull(request);
        if (request.date() == null) throw new IllegalArgumentException("请明确规划日期");
        if (request.people() < 1 || request.people() > 20) throw new IllegalArgumentException("人数须为 1 至 20");
        if (request.counts().isEmpty() || !MEALS.containsAll(request.counts().keySet())
                || !request.counts().keySet().containsAll(request.selected().keySet()))
            throw new IllegalArgumentException("餐次不合法");
        if (request.counts().values().stream().anyMatch(n -> n < 1 || n > 20)
                || (request.maxDishMinutes() != null && request.maxDishMinutes() <= 0)
                || (request.maxMealMinutes() != null && request.maxMealMinutes() <= 0))
            throw new IllegalArgumentException("道数或时间不合法");
        if (request.candidates().size() > 20 || new HashSet<>(request.candidates()).size() != request.candidates().size())
            throw new IllegalArgumentException("候选须为不重复的至多 20 道菜");
        if (request.candidates().stream().anyMatch(id -> id <= 0)
                || request.memberIds().stream().anyMatch(id -> id <= 0)
                || request.selected().values().stream().flatMap(Collection::stream).anyMatch(id -> id <= 0)
                || request.selected().values().stream().flatMap(Collection::stream).distinct().count() > 20)
            throw new IllegalArgumentException("菜品或成员编号不合法");
        if (java.util.stream.Stream.of(request.forbidden(), request.available(), request.preferences(), request.requirements())
                .flatMap(Collection::stream).anyMatch(String::isBlank))
            throw new IllegalArgumentException("食材或限制不能为空");
        if (request.shoppingListId() != null && request.shoppingListId() <= 0)
            throw new IllegalArgumentException("采购单编号不合法");
        for (var e : request.selected().entrySet()) {
            if (e.getValue().size() > request.counts().get(e.getKey())
                    || (!request.candidates().isEmpty() && !request.candidates().containsAll(e.getValue())))
                throw new IllegalArgumentException("指定菜品超出候选或道数");
        }
    }

    public Plan plan(Request request, Snapshot snapshot) {
        validate(request);
        Objects.requireNonNull(snapshot);
        Map<Long,Recipe> recipes = new TreeMap<>();
        for (Recipe r : snapshot.recipes())
            if (request.candidates().isEmpty() || request.candidates().contains(r.id())) recipes.put(r.id(), r);
        Set<String> rejections = new TreeSet<>(snapshot.rejectionReasons());
        IngredientExclusions exclusions = exclusions(request, snapshot);
        Map<Long,String> rejected = new HashMap<>();
        List<Recipe> eligible = new ArrayList<>();
        for (Recipe r : recipes.values()) {
            String reason = reject(r, request, snapshot, exclusions);
            if (reason != null) { rejected.put(r.id(), reason); rejections.add(reason); }
            else eligible.add(r);
        }
        Map<String,List<Long>> meals = new LinkedHashMap<>();
        List<String> gaps = new ArrayList<>();
        if (snapshot.truncated()) gaps.add("候选检索已达范围上限，结果仅基于已检查菜谱，可指定候选收窄范围");
        Set<Long> used = new HashSet<>(), ingredients = new HashSet<>();
        Set<Long> reserved = new HashSet<>();
        request.selected().values().forEach(reserved::addAll);
        List<Recipe> sources = new ArrayList<>();
        for (String meal : MEALS) {
            Integer count = request.counts().get(meal);
            if (count == null) continue;
            List<Long> chosen = new ArrayList<>();
            long minutes = 0;
            List<Long> explicit = request.selected().getOrDefault(meal, List.of());
            for (long id : explicit) {
                Recipe r = recipes.get(id);
                String reason = r == null ? "菜谱不可见或已下架" : rejected.get(id);
                if (reason == null && chosen.contains(id)) reason = "同餐重复";
                if (reason == null && !fitsMeal(r, minutes, request)) reason = "整餐时长超限或缺少依据";
                if (reason != null) { gaps.add(meal + " 指定菜品 " + id + "：" + reason); continue; }
                chosen.add(id); used.add(id); r.foods().forEach(f -> ingredients.add(f.id()));
                if (r.minutes() != null) minutes += r.minutes();
                sources.add(r);
            }
            // 指定餐次是用户编辑结果，空列表代表明确删菜，不自动补回。
            if (!request.selected().containsKey(meal)) {
                int target = count;
                List<Recipe> byTime = List.of();
                if (request.maxMealMinutes() != null) {
                    byTime = eligible.stream().filter(r -> !used.contains(r.id()) && !reserved.contains(r.id())
                                    && r.minutes() != null && r.minutes() > 0)
                            .sorted(Comparator.comparingInt(Recipe::minutes)).toList();
                    target = Math.min(count, feasibleCount(byTime, used, reserved, -1, request.maxMealMinutes() - minutes));
                }
                final List<Recipe> orderedTimes = byTime;
                while (chosen.size() < target) {
                    final long elapsed = minutes;
                    final int remaining = target - chosen.size() - 1;
                    Recipe best = eligible.stream()
                            .filter(r -> !used.contains(r.id()) && !reserved.contains(r.id())
                                    && fitsMeal(r, elapsed, request))
                            .filter(r -> request.maxMealMinutes() == null || feasibleCount(
                                    orderedTimes, used, reserved, r.id(),
                                    request.maxMealMinutes() - elapsed - r.minutes()) >= remaining)
                            .sorted(Comparator.<Recipe>comparingInt(r -> preference(r, request)).reversed()
                                    .thenComparing(Comparator.<Recipe>comparingLong(r -> r.foods().stream()
                                            .filter(f -> ingredients.contains(f.id())).count()).reversed())
                                    .thenComparingLong(Recipe::id)).findFirst().orElse(null);
                    if (best == null) break;
                    chosen.add(best.id()); used.add(best.id());
                    best.foods().forEach(f -> ingredients.add(f.id()));
                    if (best.minutes() != null) minutes += best.minutes();
                    sources.add(best);
                }
            }
            meals.put(meal, chosen);
            if (chosen.size() < count) {
                String why = rejections.isEmpty() ? "可用候选不足、重复或整餐时长超限" : String.join("、", rejections);
                gaps.add(meal + " 缺 " + (count - chosen.size()) + " 道，" + why
                        + "；可调整候选、时间或限制后重试");
            }
        }
        return new Plan(request.date(), request.people(), meals, gaps, sources, request.noPurchase());
    }

    /** 按最短已知时长计算预算内最多可选道数。 */
    private static int feasibleCount(List<Recipe> byTime, Set<Long> used, Set<Long> reserved,
                                     long excluded, long budget) {
        if (budget < 0) return 0;
        long total = 0;
        int count = 0;
        for (Recipe r : byTime) {
            if (r.id() == excluded || used.contains(r.id()) || reserved.contains(r.id())) continue;
            if (total + r.minutes() > budget) break;
            total += r.minutes();
            count++;
        }
        return count;
    }

    private static boolean fitsMeal(Recipe r, long elapsed, Request q) {
        return q.maxMealMinutes() == null || (r.minutes() != null && r.minutes() > 0
                && (long) elapsed + r.minutes() <= q.maxMealMinutes());
    }
    private static int preference(Recipe r, Request q) {
        return (int) q.preferences().stream().filter(p -> matches(r, p)).count();
    }
    private static IngredientExclusions exclusions(Request q, Snapshot s) {
        Set<String> forbidden = new HashSet<>(q.forbidden());
        s.members().forEach(m -> forbidden.addAll(m.allergies()));
        return IngredientExclusions.of(forbidden);
    }
    static String reject(Recipe r, Request q, Snapshot s) {
        return reject(r, q, s, exclusions(q, s));
    }
    private static String reject(Recipe r, Request q, Snapshot s, IngredientExclusions exclusions) {
        if (r == null) return "菜谱不可见或已下架";
        if (r.foods().isEmpty() || r.foods().stream().anyMatch(f -> f.id() <= 0 || f.name() == null || f.name().isBlank()))
            return "食材证据不足";
        if (q.maxDishMinutes() != null && (r.minutes() == null || r.minutes() <= 0 || r.minutes() > q.maxDishMinutes()))
            return "单菜时长超限或缺少依据";
        if (r.stepConflict() || hardConflict(r, exclusions)) return "含禁用食材或忌口";
        for (String requirement : q.requirements()) {
            boolean supported = switch (requirement) {
                case "少油", "低脂" -> r.labels().stream().anyMatch(l -> l.equals(requirement));
                case "素食", "吃素" -> r.labels().stream().anyMatch(l -> l.equals("素菜") || l.equals("素食") || l.equals("纯素"));
                case "辅食" -> r.labels().stream().anyMatch(l -> l.equals("辅食") || l.equals("宝宝辅食"));
                default -> r.labels().stream().anyMatch(l -> l.equals(requirement));
            };
            if (!supported) return "缺少所需限制依据";
        }
        if (s.members().stream().anyMatch(m -> m.audiences().contains("高血脂")))
            return "缺少可核实的脂肪含量";
        boolean lowOil = s.members().stream().anyMatch(m -> m.audiences().contains("少油"));
        boolean vegetarian = s.members().stream().anyMatch(m -> m.audiences().contains("吃素") || m.audiences().contains("素食"));
        if (lowOil && !r.labels().stream().anyMatch(l -> l.equals("少油")))
            return "缺少少油依据";
        if (vegetarian && !r.labels().stream().anyMatch(l -> l.equals("素菜") || l.equals("素食") || l.equals("纯素")))
            return "缺少素食依据";
        if (s.members().stream().anyMatch(m -> m.audiences().contains("宝宝辅食"))
                && !r.labels().stream().anyMatch(l -> l.equals("辅食") || l.equals("宝宝辅食"))) return "缺少辅食依据";
        if (s.members().stream().anyMatch(m -> m.sodiumMaxMg() != null || m.audiences().contains("高血压")))
            return "缺少可核实的钠含量";
        if (q.noPurchase()) {
            for (Food f : r.foods()) {
                boolean stated = q.available().stream().anyMatch(v -> same(v, f.name()));
                if (!q.available().isEmpty() && !stated) return "超出用户指定的现有食材";
                Stock stock = s.stock().getOrDefault(f.id(), s.stockAvailable() ? Stock.UNKNOWN : Stock.UNAVAILABLE);
                if (!stated && stock != Stock.ENOUGH) return "无法核实现有食材足够";
            }
        }
        return null;
    }
    private static final Set<String> FUZZY_UNITS = Set.of("适量", "少许", "一小把", "少量", "若干", "一点点", "一点");
    private static boolean hardConflict(Recipe r, IngredientExclusions exclusions) {
        if (exclusions.isEmpty()) return false;
        if (exclusions.matches(r.name())) return true;
        for (String label : r.labels()) if (exclusions.matches(label)) return true;
        for (Food f : r.foods()) {
            if (exclusions.matches(f.name())) return true;
            for (String alias : f.aliases()) if (exclusions.matches(alias)) return true;
        }
        return false;
    }

    private static boolean matches(Recipe r, String term) {
        if (term == null || term.isBlank()) return false;
        String q = canonical(term);
        return r.name() != null && norm(r.name()).contains(q)
                || r.labels().stream().anyMatch(l -> norm(l).contains(q))
                || r.foods().stream().anyMatch(f -> (f.name() != null && canonical(f.name()).contains(q))
                || f.aliases().stream().anyMatch(a -> canonical(a).contains(q)));
    }
    private static String canonical(String s) {
        return com.gudu.xsd.modules.nutrition.domain.service.IngredientSpellings.exactName(norm(s));
    }
    private static String norm(String s) { return s == null ? "" : s.strip().toLowerCase(Locale.ROOT); }
    private static boolean same(String a, String b) { return !canonical(a).isEmpty() && canonical(a).equals(canonical(b)); }

    private static void indexName(Map<String,Set<Long>> index, String name, long id) {
        String key = canonical(name);
        if (!key.isEmpty()) index.computeIfAbsent(key, k -> new HashSet<>()).add(id);
    }

    public List<Need> needs(Plan plan, Snapshot snapshot) {
        if (plan.noPurchase()) return List.of();
        Map<Long,List<Origin>> origins = new TreeMap<>();
        Map<Long,String> names = new HashMap<>();
        Map<Long,Recipe> recipes = new HashMap<>();
        plan.sources().forEach(r -> recipes.put(r.id(), r));
        for (String meal : MEALS) for (Long id : plan.meals().getOrDefault(meal, List.of())) {
            Recipe r = recipes.get(id);
            if (r == null) throw new IllegalArgumentException("缺少菜谱来源");
            for (Food f : r.foods()) {
                if (f.id() <= 0) continue;
                names.put(f.id(), f.name());
                origins.computeIfAbsent(f.id(), k -> new ArrayList<>())
                        .add(new Origin(meal, r.id(), r.name(), f.amount(), f.unit()));
            }
        }
        Map<String,Set<Long>> nameIds = new HashMap<>();
        for (Recipe r : recipes.values()) for (Food f : r.foods()) {
            if (f.id() <= 0 || !origins.containsKey(f.id())) continue;
            indexName(nameIds, f.name(), f.id());
            for (String alias : f.aliases()) indexName(nameIds, alias, f.id());
        }
        Set<Long> ambiguousIds = new HashSet<>();
        for (Set<Long> ids : nameIds.values()) if (ids.size() > 1) ambiguousIds.addAll(ids);
        Set<Long> customMatches = new HashSet<>();
        for (Existing e : snapshot.existing()) {
            if ((e.purchased() == null || e.purchased() == 0) && e.ingredientId() == null)
                customMatches.addAll(nameIds.getOrDefault(canonical(e.customName()), Set.of()));
        }
        Set<Long> existingIds = new HashSet<>();
        for (Existing e : snapshot.existing())
            if ((e.purchased() == null || e.purchased() == 0) && e.ingredientId() != null)
                existingIds.add(e.ingredientId());
        List<Need> out = new ArrayList<>();
        origins.forEach((id, origin) -> {
            Stock stock = snapshot.stockAvailable() ? snapshot.stock().getOrDefault(id, Stock.UNKNOWN) : Stock.UNAVAILABLE;
            if (stock == Stock.ENOUGH) return;
            boolean existing = existingIds.contains(id);
            boolean ambiguous = ambiguousIds.contains(id) || customMatches.contains(id);
            String reason = existing ? "目标清单已有未买项" : ambiguous ? "目标清单同名项需核对" : switch (stock) {
                case NONE -> "用完，建议核对采购";
                case LOW -> "余量少，需核对";
                case UNKNOWN -> "未建库存档，需核对";
                case ENOUGH -> "库存充足";
                case UNAVAILABLE -> "库存读取失败";
            };
            String unit = origin.get(0).unit();
            boolean sum = unit != null && !unit.isBlank()
                    && !FUZZY_UNITS.contains(IngredientExclusions.normalize(unit))
                    && origin.stream().allMatch(o ->
                    Objects.equals(unit, o.unit()) && o.amount() != null && o.amount().signum() > 0);
            BigDecimal quantity = sum ? origin.stream().map(Origin::amount).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
            out.add(new Need(id, names.get(id), stock, !existing && !ambiguous && stock != Stock.UNAVAILABLE,
                    false, origin, quantity, sum ? unit : null, reason));
        });
        return List.copyOf(out);
    }
}
