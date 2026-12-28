package com.gudu.xsd.modules.mealplan.application;

import com.gudu.xsd.modules.dish.knowledge.DayRecipeSource;
import com.gudu.xsd.modules.member.DayMemberSource;
import com.gudu.xsd.modules.pantry.application.DayStockSource;
import com.gudu.xsd.modules.shopping.DayShopping;

import java.util.*;

import static com.gudu.xsd.modules.mealplan.application.DayPlanner.*;

/** 当日规划输入快照。跨业务数据均由所属模块的读取入口提供。 */
public final class DaySource {
    private final DayRecipeSource recipes;
    private final DayMemberSource members;
    private final DayStockSource stock;
    private final DayShopping shopping;

    public DaySource(DayRecipeSource recipes, DayMemberSource members, DayStockSource stock, DayShopping shopping) {
        this.recipes = Objects.requireNonNull(recipes);
        this.members = Objects.requireNonNull(members);
        this.stock = Objects.requireNonNull(stock);
        this.shopping = Objects.requireNonNull(shopping);
    }

    public Snapshot load(Request request, boolean lock) { return load(request, lock, true); }

    private record Batch(List<Recipe> recipes, Map<Long,Stock> stock, boolean available) {}

    private Batch batch(Collection<Long> ids, boolean lock, boolean includeStock, Set<String> forbidden) {
        List<Recipe> rs = recipes.read(ids, lock, forbidden).stream().map(r ->
                new Recipe(r.id(), r.name(), r.minutes(), r.labels(), r.foods().stream()
                        .map(f -> new Food(f.id(), f.name(), f.amount(), f.unit(), f.aliases())).toList(), r.digest(), r.stepConflict())).toList();
        Set<Long> foods = new TreeSet<>();
        rs.forEach(r -> r.foods().stream().filter(f -> f.id() > 0).forEach(f -> foods.add(f.id())));
        Map<Long,Stock> levels = new TreeMap<>();
        if (!includeStock) return new Batch(rs, levels, true);
        try {
            stock.read(foods, lock).forEach((id, value) -> levels.put(id, Stock.valueOf(value)));
            return new Batch(rs, levels, true);
        } catch (RuntimeException e) {
            // 确认时任何读取失败均中止事务。预览明确标记库存不可用。
            if (lock) throw e;
            return new Batch(rs, Map.of(), false);
        }
    }

    public Snapshot load(Request request, boolean lock, boolean includeShopping) {
        return load(request, lock, includeShopping, includeShopping || (request.noPurchase() && request.available().isEmpty()));
    }

    public Snapshot load(Request request, boolean lock, boolean includeShopping, boolean includeStock) {
        DayPlanner.validate(request);
        if (request.noPurchase() && request.available().isEmpty() && !includeStock)
            throw new IllegalArgumentException("不采购限制需要核实库存");
        recipes.read(List.of(), lock);
        List<Member> ms = members.read(request.memberIds(), lock).stream().map(m ->
                new Member(m.id(), m.allergies(), m.audiences(), m.sodiumMaxMg())).toList();
        Set<String> forbidden = new HashSet<>(request.forbidden());
        ms.forEach(m -> forbidden.addAll(m.allergies()));
        List<Recipe> rs = new ArrayList<>();
        Map<Long,Stock> levels = new TreeMap<>();
        boolean available = true, truncated = false;
        Set<String> rejectionReasons = new TreeSet<>();
        if (!request.candidates().isEmpty()) {
            Batch b = batch(request.candidates(), lock, includeStock, forbidden);
            rs.addAll(b.recipes()); levels.putAll(b.stock()); available = b.available();
        } else {
            // 指定换菜优先读取。其余候选按可见编号分页，最多检查 200 道。
            List<Long> selected = request.selected().values().stream().flatMap(Collection::stream).distinct().sorted().toList();
            if (selected.size() > 20) throw new IllegalArgumentException("指定菜品过多");
            Set<Long> seen = new HashSet<>(selected);
            if (!selected.isEmpty()) {
                Batch b = batch(selected, lock, includeStock, forbidden);
                rs.addAll(b.recipes()); levels.putAll(b.stock()); available = b.available();
            }
            long after = 0;
            int scanned = 0;
            while (scanned < 200) {
                List<Long> page = recipes.page(after, 20, lock);
                if (page.isEmpty()) break;
                after = page.get(page.size() - 1); scanned += page.size();
                List<Long> fresh = page.stream().filter(seen::add).toList();
                Batch b = batch(fresh, lock, includeStock, forbidden);
                available &= b.available();
                for (Recipe r : b.recipes()) {
                    Snapshot evidence = new Snapshot(List.of(r), b.stock(), ms, null, List.of(), b.available());
                    String rejection = DayPlanner.reject(r, request, evidence);
                    if (rejection != null) { rejectionReasons.add(rejection); continue; }
                    if (rs.size() >= 20) { truncated = true; break; }
                    rs.add(r);
                    for (Food f : r.foods()) {
                        Stock level = b.stock().get(f.id());
                        if (level != null) levels.put(f.id(), level);
                    }
                }
                if (truncated || page.size() < 20) break;
            }
            if (!truncated && scanned >= 200) truncated = !recipes.page(after, 1, lock).isEmpty();
            rs.sort(Comparator.comparingLong(Recipe::id));
        }
        DayShopping.Snapshot ss = includeShopping ? shopping.read(request.shoppingListId(), lock)
                : new DayShopping.Snapshot(null, null, List.of());
        List<Existing> existing = ss.items().stream().map(i -> new Existing(i.id(), i.ingredientId(),
                i.customName(), i.purchased(), i.purchaseAmount(), i.purchaseUnitId())).toList();
        return new Snapshot(rs, levels, ms, ss.listId(), existing, available, ss.state(), truncated, List.copyOf(rejectionReasons));
    }
}
