package com.gudu.xsd.modules.dish;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.cookbook.CookingRecord;
import com.gudu.xsd.modules.cookbook.mapper.CookingRecordMapper;
import com.gudu.xsd.modules.dish.mapper.DishDictMapper;
import com.gudu.xsd.modules.dish.mapper.DishHistoryMapper;
import com.gudu.xsd.modules.dish.mapper.DishIngredientMapper;
import com.gudu.xsd.modules.dish.mapper.DishMapper;
import com.gudu.xsd.modules.dish.mapper.DishStepMapper;
import com.gudu.xsd.modules.nutrition.Ingredient;
import com.gudu.xsd.modules.nutrition.IngredientNutrition;
import com.gudu.xsd.modules.nutrition.NutritionCalcService;
import com.gudu.xsd.modules.nutrition.mapper.IngredientMapper;
import com.gudu.xsd.modules.nutrition.mapper.IngredientNutritionMapper;
import com.gudu.xsd.modules.dict.SysDict;
import com.gudu.xsd.modules.dict.mapper.DictMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DishService extends ServiceImpl<DishMapper, Dish> {

    /** 营养过滤前从 SQL 候选池取的最大条数，防 N+1 拖垮。 */
    static final int NUTRITION_CANDIDATE_CAP = 200;

    private final DishStepMapper stepMapper;
    private final DishDictMapper dictRelMapper;
    private final DishIngredientMapper dishIngMapper;
    private final DishHistoryMapper historyMapper;
    private final IngredientNutritionMapper ingredientNutritionMapper;
    private final IngredientMapper ingredientMapper;
    private final NutritionCalcService nutritionCalc;
    private final DictMapper dictMapper;
    private final CookingRecordMapper cookingRecordMapper;
    private final com.gudu.xsd.modules.pantry.PantryService pantryService;
    private final DishVectorService vectorService;

    /** 菜谱写权限（multi-tenant-family E.1）；setter 注入以保持构造器与既有单测兼容。 */
    private DishAccessGuard accessGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAccessGuard(DishAccessGuard accessGuard) {
        this.accessGuard = accessGuard;
    }

    /** 修改 / 删除前的写权限校验（Controller 在写历史快照前先调）。 */
    public void checkWritable(Long id) {
        if (accessGuard != null) accessGuard.checkWritable(id == null ? null : getById(id));
    }

    /** 读权限：公共或本家私有菜谱，否则 404。 */
    public Dish requireVisible(Long id) {
        Dish d = id == null ? null : getById(id);
        if (d == null) throw BizException.notFound("菜谱不存在");
        return d;
    }

    /**
     * 保存菜品（新增或更新），整体替换步骤 + 菜系/标签/分类关联 + 食材用量。
     * 新增：归属由 {@link DishAccessGuard} 决定（平台运营后台 → 公共；否则本家私有）；
     * 更新：先校验写权限，归属（family_id / source_dish_id）保持不变。
     */
    @Transactional(rollbackFor = Exception.class)
    public void saveFull(DishSaveDTO dto) {
        Dish dish = dto.getDish();
        if (accessGuard != null) {
            if (dish.getId() == null) {
                accessGuard.assignOwnerForCreate(dish);
            } else {
                Dish existing = getById(dish.getId());
                accessGuard.checkWritable(existing);
                dish.setFamilyId(existing.getFamilyId());
                dish.setSourceDishId(existing.getSourceDishId());
            }
        }
        saveOrUpdate(dish);
        Long dishId = dish.getId();

        // 步骤
        stepMapper.delete(new QueryWrapper<DishStep>().eq("dish_id", dishId));
        if (dto.getSteps() != null) {
            for (DishStep s : dto.getSteps()) {
                s.setId(null);
                s.setDishId(dishId);
                stepMapper.insert(s);
            }
        }

        // 字典关联（菜系/标签/分类）
        dictRelMapper.delete(new QueryWrapper<DishDict>().eq("dish_id", dishId));
        saveRels(dishId, dto.getCuisineIds(), "cuisine");
        saveRels(dishId, dto.getTagIds(), "tag");
        saveRels(dishId, dto.getCategoryIds(), "category");

        // 食材用量（V55：不再换算克数，用量原文 = amount + unitId）
        dishIngMapper.delete(new QueryWrapper<DishIngredient>().eq("dish_id", dishId));
        if (dto.getIngredients() != null) {
            for (DishIngredient ing : dto.getIngredients()) {
                ing.setId(null);
                ing.setDishId(dishId);
                dishIngMapper.insert(ing);
            }
        }
        // 只在当前事务登记版本，向量服务不参与保存。
        vectorService.upsertDish(dishId);
    }

    /** 上下架和内容编辑复用同一个事务内登记点。 */
    public void invalidateKnowledge(Long id) { vectorService.upsertDish(id); }

    private void saveRels(Long dishId, List<Long> dictIds, String relType) {
        if (dictIds == null) return;
        for (Long dictId : dictIds) {
            DishDict r = new DishDict();
            r.setDishId(dishId);
            r.setDictId(dictId);
            r.setRelType(relType);
            dictRelMapper.insert(r);
        }
    }

    /** 下架（V101）状态变化计数：餐程候选目录等缓存据此失效，下架 / 上架后立即生效。 */
    private static final java.util.concurrent.atomic.AtomicLong OFFLINE_EPOCH = new java.util.concurrent.atomic.AtomicLong();

    public static long catalogEpoch() {
        return OFFLINE_EPOCH.get();
    }

    public static void bumpCatalogEpoch() {
        OFFLINE_EPOCH.incrementAndGet();
    }

    /** 新入口可见的菜谱（排除已下架的公共菜谱）：对外「列表 / 推荐 / 候选池」入口统一用它。 */
    public List<Dish> listBrowsable() {
        if (com.gudu.xsd.common.security.TenantSession.isAdminScope()) return list(); // 运营后台管理菜谱，看得到已下架的
        return list(new QueryWrapper<Dish>().isNull("offline_at"));
    }

    /**
     * 冷启动热门菜：按 cooking_record 聚合做菜次数倒序取前 N（真实热度，cooked_count
     * 非表列而是聚合展示字段），聚合次数回填 cookedCount；不足 N 时用最新录入的新菜补位。
     * 已下架的公共菜谱不进热门（新入口隐藏）。
     */
    public List<Dish> hotDishes(int limit) {
        List<Map<String, Object>> rows = cookingRecordMapper.selectMaps(
                new QueryWrapper<CookingRecord>()
                        .select("dish_id, COUNT(*) AS cnt")
                        .isNotNull("dish_id")
                        .notInSql("dish_id", "SELECT id FROM dish WHERE offline_at IS NOT NULL")
                        .groupBy("dish_id")
                        .orderByDesc("cnt")
                        .last("LIMIT " + limit));
        List<Long> ids = rows.stream()
                .map(r -> ((Number) r.get("dish_id")).longValue()).toList();
        List<Dish> hot = ids.isEmpty() ? List.of() : listByIds(ids);
        // 保持聚合顺序 + 回填次数
        Map<Long, Dish> byId = hot.stream()
                .collect(Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));
        List<Dish> ordered = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            Dish d = byId.get(ids.get(i));
            if (d == null) continue;
            d.setCookedCount(((Number) rows.get(i).get("cnt")).intValue());
            ordered.add(d);
        }
        // 不足补最新录入（新菜曝光）
        if (ordered.size() < limit) {
            List<Long> hotIds = ordered.stream().map(Dish::getId).toList();
            List<Dish> fresh = list(new QueryWrapper<Dish>()
                    .notIn(!hotIds.isEmpty(), "id", hotIds)
                    .isNull("offline_at")
                    .orderByDesc("create_time")
                    .last("LIMIT " + (limit - ordered.size())));
            ordered.addAll(fresh);
        }
        return ordered;
    }

    /** 最新录入的菜（L1 冷启动：菜谱 <10 且无做菜历史时推最新）。 */
    public List<Dish> latestDishes(int limit) {
        return list(new QueryWrapper<Dish>()
                .isNull("offline_at")
                .orderByDesc("create_time")
                .last("LIMIT " + limit));
    }

    /**
     * 删除菜谱（错误数据清理，列表左滑删除）：连带物理清步骤/菜系标签分类关联/用料/编辑历史，
     * 主表软删（deleted=1）。做菜记录（cooking_record）保留——是历史行为记录，不随菜谱删除抹掉。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteFull(Long id) {
        checkWritable(id);
        stepMapper.delete(new QueryWrapper<DishStep>().eq("dish_id", id));
        dictRelMapper.delete(new QueryWrapper<DishDict>().eq("dish_id", id));
        dishIngMapper.delete(new QueryWrapper<DishIngredient>().eq("dish_id", id));
        historyMapper.delete(new QueryWrapper<DishHistory>().eq("dish_id", id));
        vectorService.removeDish(id);
        removeById(id);
    }

    /** 详情：菜品 + 步骤 + 菜系/标签/分类 ID + 食材用量。 */
    public DishDetail detail(Long id) {
        Dish dish = getById(id); // 可见性插件：别家私有菜谱读不到 → 404
        if (dish == null) throw BizException.notFound("菜谱不存在");
        List<DishStep> steps = stepMapper.selectList(
                new QueryWrapper<DishStep>().eq("dish_id", id).orderByAsc("sort_order", "seq"));
        List<DishDict> rels = dictRelMapper.selectList(new QueryWrapper<DishDict>().eq("dish_id", id));
        List<DishIngredient> ingredients = dishIngMapper.selectList(
                new QueryWrapper<DishIngredient>().eq("dish_id", id));

        // 批量回填食材名（一次查 ingredient 表，避免前端逐个查名字的 N+1）。
        if (!ingredients.isEmpty()) {
            Set<Long> ingIds = ingredients.stream()
                    .map(DishIngredient::getIngredientId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            if (!ingIds.isEmpty()) {
                List<Ingredient> ingRows = ingredientMapper.selectBatchIds(ingIds);
                Map<Long, String> nameMap = ingRows.stream()
                        .collect(Collectors.toMap(Ingredient::getId, Ingredient::getName));
                Map<Long, String> iconMap = new java.util.HashMap<>();
                for (Ingredient ing : ingRows) {
                    if (ing.getIconKey() != null) iconMap.put(ing.getId(), ing.getIconKey());
                }
                for (DishIngredient di : ingredients) {
                    di.setIngredientName(nameMap.get(di.getIngredientId()));
                    di.setIconKey(iconMap.get(di.getIngredientId()));
                }
            }
        }

        // 批量回填单位名（按 unitId 查 sys_dict；「适量/少许/一小把」量词单位回显原文，§16.3）。
        if (!ingredients.isEmpty()) {
            Set<Long> unitIds = ingredients.stream()
                    .map(DishIngredient::getUnitId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            if (!unitIds.isEmpty()) {
                Map<Long, String> unitNameMap = dictMapper.selectBatchIds(unitIds).stream()
                        .collect(Collectors.toMap(SysDict::getId, SysDict::getName));
                for (DishIngredient di : ingredients) {
                    di.setUnitName(unitNameMap.get(di.getUnitId()));
                }
            }
        }

        List<Long> cuisineIds = new ArrayList<>();
        List<Long> tagIds = new ArrayList<>();
        List<Long> categoryIds = new ArrayList<>();
        for (DishDict r : rels) {
            switch (r.getRelType()) {
                case "cuisine" -> cuisineIds.add(r.getDictId());
                case "tag" -> tagIds.add(r.getDictId());
                case "category" -> categoryIds.add(r.getDictId());
            }
        }
        // 批量回填库存档位（菜谱详情用料行「家里：充足/不足/用完」徽标数据源，B5）。
        if (!ingredients.isEmpty()) {
            List<Long> stockIngIds = ingredients.stream()
                    .map(DishIngredient::getIngredientId).filter(Objects::nonNull).distinct().toList();
            Map<Long, String> levelByIng = pantryService == null ? Map.of() : pantryService.levelMap(stockIngIds);
            for (DishIngredient di : ingredients) {
                di.setStockLevel(levelByIng.getOrDefault(di.getIngredientId(), "NONE"));
            }
        }

        // 回填菜系/分类/标签名，与 search 列表行为一致（避免详情页这几个字段为 null）。
        fillRelNames(List.of(dish));
        return new DishDetail(dish, steps, cuisineIds, tagIds, categoryIds, ingredients);
    }

    public record DishDetail(Dish dish, List<DishStep> steps,
                             List<Long> cuisineIds, List<Long> tagIds, List<Long> categoryIds,
                             List<DishIngredient> ingredients) {}

    /** 多维搜索分页：keyword + 菜系/标签/分类 + 最大耗时 + 最大难度（营养上限筛选 V1 强化）。 */
    public IPage<Dish> search(DishSearchDTO q) {
        Long curMember = currentDinerId();
        QueryWrapper<Dish> w = buildSearchWrapper(q, curMember);
        boolean sortByCooked = "cooked".equalsIgnoreCase(q.getSort()) && curMember != null;

        // 无营养约束：原 SQL 分页。
        Map<Long, BigDecimal> limits = q.getNutritionLimits();
        if (limits == null || limits.isEmpty()) {
            Page<Dish> page = new Page<>(q.getPageNum(), q.getPageSize());
            IPage<Dish> result = page(page, w);
            fillRelNames(result.getRecords());
            fillCookedCount(result.getRecords(), curMember);
            if (sortByCooked) {
                result.getRecords().sort(Comparator.comparingInt(Dish::getCookedCount).reversed());
            }
            return result;
        }

        // 有营养约束：先取候选池（按 NUTRITION_CANDIDATE_CAP 截断），内存算营养二次过滤后手动分页。
        List<Dish> filtered = filterByNutrition(list(w.last("LIMIT " + NUTRITION_CANDIDATE_CAP)), limits);

        int total = filtered.size();
        int from = Math.min((int) ((q.getPageNum() - 1) * q.getPageSize()), total);
        int to = Math.min(from + q.getPageSize(), total);
        List<Dish> pageRecords = from < to ? filtered.subList(from, to) : Collections.emptyList();

        Page<Dish> page = new Page<>(q.getPageNum(), q.getPageSize());
        page.setTotal(total);
        page.setRecords(pageRecords);
        fillRelNames(pageRecords);
        fillCookedCount(pageRecords, curMember);
        return page;
    }

    /**
     * 搜索候选池（sort=coverage 用：覆盖率需在全量候选上排序后再分页）。
     * 条件同 {@link #search}，最多 {@link #NUTRITION_CANDIDATE_CAP} 条，含营养二次过滤；不回填展示字段。
     */
    public List<Dish> searchPool(DishSearchDTO q) {
        QueryWrapper<Dish> w = buildSearchWrapper(q, currentDinerId());
        List<Dish> pool = list(w.last("LIMIT " + NUTRITION_CANDIDATE_CAP));
        Map<Long, BigDecimal> limits = q.getNutritionLimits();
        return limits == null || limits.isEmpty() ? pool : filterByNutrition(pool, limits);
    }

    /** 回填列表展示字段（菜系/分类/标签名 + 当前就餐成员做过次数），与 search 一致。 */
    public void decorateCards(List<Dish> dishes) {
        fillRelNames(dishes);
        fillCookedCount(dishes, currentDinerId());
    }

    /**
     * 家庭菜谱数（「我的」统计）：当前家庭的私有菜谱（family_id = 当前家庭）。
     */
    public long countFamilyDishes() {
        Long familyId = com.gudu.xsd.common.tenant.TenantContextHolder.familyIdOrNull();
        if (familyId == null) return 0;
        return count(new QueryWrapper<Dish>().eq("family_id", familyId));
    }

    /** 批量导入的公共库来源名（recipe-content-seed）。 */
    public static final String PUBLIC_IMPORT_SOURCE = "下厨房";

    /** 批量取多道菜的用料（一次查询；覆盖率/做菜确认用）。 */
    public List<DishIngredient> ingredientsOf(Collection<Long> dishIds) {
        List<Long> ids = dishIds == null ? List.of()
                : dishIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        return dishIngMapper.selectList(new QueryWrapper<DishIngredient>().in("dish_id", ids));
    }

    /** 用到任一指定食材的菜 id（临期主推/季节鲜用；未删除的菜由调用方 listByIds 再过滤）。 */
    public List<Long> dishIdsUsingIngredients(Collection<Long> ingredientIds) {
        List<Long> ids = ingredientIds == null ? List.of()
                : ingredientIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        return dishIngMapper.selectList(new QueryWrapper<DishIngredient>()
                        .select("DISTINCT dish_id").in("ingredient_id", ids))
                .stream().map(DishIngredient::getDishId).filter(Objects::nonNull).distinct().toList();
    }

    /** 有做法步骤的菜 id（首推只推「有封面 + 有步骤」的完整菜谱用）。 */
    public java.util.Set<Long> dishIdsWithSteps(Collection<Long> dishIds) {
        List<Long> ids = dishIds == null ? List.of() : dishIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return java.util.Set.of();
        return stepMapper.selectList(new QueryWrapper<DishStep>().select("DISTINCT dish_id").in("dish_id", ids))
                .stream().map(DishStep::getDishId).filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
    }

    /** 当前就餐成员（成员档案 id；未登录 null）。 */
    private Long currentDinerId() {
        return com.gudu.xsd.common.security.CurrentMember.id();
    }

    /**
     * 复制到我家（E.1）：把可见菜谱（通常是公共菜谱）复制为当前家庭私有菜谱，记录来源；
     * 用料、步骤、菜系/标签/分类关联一并复制。返回新菜谱 id。
     */
    @Transactional(rollbackFor = Exception.class)
    public Long fork(Long sourceId) {
        Dish src = requireVisible(sourceId);
        if (src.isOffline()) throw new BizException("该菜谱已下架，暂不能复制到我家");
        Dish copy = new Dish();
        copy.setName(src.getName());
        copy.setNote(src.getNote());
        copy.setCoverUrl(src.getCoverUrl());
        copy.setPrepTime(src.getPrepTime());
        copy.setCookTime(src.getCookTime());
        copy.setDifficulty(src.getDifficulty());
        copy.setSource(src.getSource());
        copy.setSourceName(src.getSourceName());
        copy.setSourceUrl(src.getSourceUrl());
        copy.setFamilyId(com.gudu.xsd.common.tenant.TenantContextHolder.requireFamilyId());
        copy.setSourceDishId(src.getId());
        save(copy);
        Long id = copy.getId();
        for (DishStep s : stepMapper.selectList(new QueryWrapper<DishStep>().eq("dish_id", sourceId))) {
            s.setId(null);
            s.setDishId(id);
            stepMapper.insert(s);
        }
        for (DishIngredient ing : dishIngMapper.selectList(new QueryWrapper<DishIngredient>().eq("dish_id", sourceId))) {
            ing.setId(null);
            ing.setDishId(id);
            dishIngMapper.insert(ing);
        }
        for (DishDict r : dictRelMapper.selectList(new QueryWrapper<DishDict>().eq("dish_id", sourceId))) {
            r.setId(null);
            r.setDishId(id);
            dictRelMapper.insert(r);
        }
        vectorService.upsertDish(id);
        return id;
    }

    private List<Dish> filterByNutrition(List<Dish> candidates, Map<Long, BigDecimal> limits) {
        return candidates.stream()
                .filter(d -> withinNutritionLimits(d.getId(), limits))
                .collect(Collectors.toList());
    }

    /** 搜索条件（search / searchPool 共用）。 */
    private QueryWrapper<Dish> buildSearchWrapper(DishSearchDTO q, Long curMember) {
        QueryWrapper<Dish> w = new QueryWrapper<>();
        // 下架（V101）：新入口隐藏已下架的公共菜谱。例外：运营后台登录（管理菜谱）、「我做过 / 我收藏」（已用的保留）
        boolean mineOnly = (Boolean.TRUE.equals(q.getDone()) || Boolean.TRUE.equals(q.getStar())) && curMember != null;
        if (!mineOnly && !com.gudu.xsd.common.security.TenantSession.isAdminScope()) {
            w.isNull("offline_at");
        }
        if (q.getKeyword() != null && !q.getKeyword().isBlank()) {
            w.like("name", q.getKeyword());
        }
        if (q.getMaxDifficulty() != null) {
            w.le("difficulty", q.getMaxDifficulty());
        }
        if (q.getMaxMinutes() != null) {
            w.apply("(IFNULL(prep_time,0) + IFNULL(cook_time,0)) <= {0}", q.getMaxMinutes());
        }
        addRelFilter(w, q.getCuisineIds(), "cuisine");
        addRelFilter(w, q.getTagIds(), "tag");
        addRelFilter(w, q.getCategoryIds(), "category");

        // 来源筛选
        if (q.getSource() != null && !q.getSource().isBlank()) {
            w.eq("source", q.getSource());
        }
        // 做过/收藏筛选（需要当前就餐成员）
        if (Boolean.TRUE.equals(q.getDone()) && curMember != null) {
            w.exists("SELECT 1 FROM cooking_record cr WHERE cr.dish_id = dish.id AND cr.member_id = " + curMember);
        }
        if (Boolean.TRUE.equals(q.getStar()) && curMember != null) {
            w.exists("SELECT 1 FROM favorite f WHERE f.dish_id = dish.id AND f.member_id = " + curMember);
        }

        // 食材筛选：按包含指定食材的菜谱过滤（交集：必须包含所有选中食材）
        if (q.getIngredientIds() != null && !q.getIngredientIds().isEmpty()) {
            int ingCount = q.getIngredientIds().size();
            String ingIds = q.getIngredientIds().stream()
                    .map(String::valueOf)
                    .collect(Collectors.joining(","));
            // 该菜品必须包含所有选中的食材
            w.exists("SELECT 1 FROM dish_ingredient di WHERE di.dish_id = dish.id " +
                    "AND di.ingredient_id IN (" + ingIds + ") " +
                    "GROUP BY di.dish_id HAVING COUNT(DISTINCT di.ingredient_id) = " + ingCount);
        }

        // 排序：缺省=创建时间倒序。cooked=做过最多：在 SQL 里按「当前成员做过次数」全局倒序再分页
        // （此前只在当前页内存排序，翻页后顺序错乱）；coverage 由 DishCoverageAppService 处理。
        if ("cooked".equalsIgnoreCase(q.getSort()) && curMember != null) {
            w.orderByDesc("(SELECT COUNT(*) FROM cooking_record cr WHERE cr.dish_id = dish.id AND cr.member_id = "
                    + curMember + ")");
        }
        w.orderByDesc("create_time");
        return w;
    }

    /** 批量填充菜品的菜系/分类/标签名（一次查 dish_dict + sys_dict，避免 N+1）。 */
    private void fillRelNames(List<Dish> dishes) {
        if (dishes == null || dishes.isEmpty()) return;
        List<Long> dishIds = dishes.stream().map(Dish::getId).filter(Objects::nonNull).toList();
        if (dishIds.isEmpty()) return;
        List<DishDict> rels = dictRelMapper.selectList(
                new QueryWrapper<DishDict>().in("dish_id", dishIds));
        if (rels.isEmpty()) return;
        Set<Long> dictIds = rels.stream().map(DishDict::getDictId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> nameMap = dictIds.isEmpty() ? Map.of()
                : dictMapper.selectBatchIds(dictIds).stream()
                .collect(Collectors.toMap(SysDict::getId, SysDict::getName));
        for (Dish d : dishes) {
            List<String> cuisines = new ArrayList<>();
            List<String> categories = new ArrayList<>();
            List<String> tags = new ArrayList<>();
            for (DishDict rel : rels) {
                if (rel.getDishId() != null && rel.getDishId().equals(d.getId())) {
                    String name = nameMap.get(rel.getDictId());
                    if (name == null) continue;
                    switch (rel.getRelType()) {
                        case "cuisine" -> cuisines.add(name);
                        case "category" -> categories.add(name);
                        case "tag" -> tags.add(name);
                        default -> {}
                    }
                }
            }
            d.setCuisineNames(cuisines);
            d.setCategoryNames(categories);
            d.setTagNames(tags);
        }
    }

    /**
     * 批量回填做过次数（按当前就餐成员统计 cooking_record）。
     * 一条 SQL 按 member_id + dish_id IN(...) GROUP BY，避免逐菜 N+1。
     * member 为 null 或无记录时回填 0。
     */
    private void fillCookedCount(List<Dish> dishes, Long memberId) {
        if (dishes == null || dishes.isEmpty()) return;
        for (Dish d : dishes) d.setCookedCount(0);
        if (memberId == null) return;
        List<Long> dishIds = dishes.stream().map(Dish::getId).filter(Objects::nonNull).toList();
        if (dishIds.isEmpty()) return;
        // selectMaps 返回聚合结果（COUNT(*) AS cnt），避免实体无 cnt 字段的映射问题
        List<Map<String, Object>> rows = cookingRecordMapper.selectMaps(
                new QueryWrapper<CookingRecord>()
                        .select("dish_id", "COUNT(*) AS cnt")
                        .eq("member_id", memberId)
                        .in("dish_id", dishIds)
                        .groupBy("dish_id"));
        Map<Long, Long> cntMap = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object dishIdObj = row.get("dish_id");
            Object cntObj = row.get("cnt");
            if (dishIdObj != null) {
                long cnt = cntObj == null ? 0L : ((Number) cntObj).longValue();
                cntMap.put(((Number) dishIdObj).longValue(), cnt);
            }
        }
        for (Dish d : dishes) {
            if (d.getId() != null && cntMap.containsKey(d.getId())) {
                d.setCookedCount(cntMap.get(d.getId()).intValue());
            }
        }
    }

    /** 该菜（1 份）各指标营养值是否全部 ≤ limits 上限；任一超限返回 false。 */
    private boolean withinNutritionLimits(Long dishId, Map<Long, BigDecimal> limits) {
        Map<Long, BigDecimal> nutrition = computeNutrition(dishId);
        for (Map.Entry<Long, BigDecimal> e : limits.entrySet()) {
            BigDecimal max = e.getValue();
            if (max == null) continue;
            BigDecimal v = nutrition.get(e.getKey());
            if (v != null && v.compareTo(max) > 0) return false;
        }
        return true;
    }

    /** 算单道菜 1 份营养（复用 NutritionCalcService；与 DishQueryService.nutrition 等价，避开循环依赖）。 */
    private Map<Long, BigDecimal> computeNutrition(Long dishId) {
        List<DishIngredient> dis = dishIngMapper.selectList(
                new QueryWrapper<DishIngredient>().eq("dish_id", dishId));
        if (dis.isEmpty()) return Collections.emptyMap();
        List<NutritionCalcService.Item> items = new ArrayList<>();
        for (DishIngredient di : dis) {
            List<IngredientNutrition> nuts = ingredientNutritionMapper.selectList(
                    new QueryWrapper<IngredientNutrition>().eq("ingredient_id", di.getIngredientId()));
            for (IngredientNutrition n : nuts) {
                // V55：无换算后 qty 直接取用量数字（营养本次未启用，走兜底语义）
                items.add(new NutritionCalcService.Item(n.getMetricId(), n.getValue(), di.getAmount()));
            }
        }
        return nutritionCalc.aggregateDish(items);
    }

    private void addRelFilter(QueryWrapper<Dish> w, List<Long> ids, String relType) {
        if (ids == null || ids.isEmpty()) return;
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        w.inSql("id", "SELECT dish_id FROM dish_dict WHERE rel_type='" + relType + "' AND dict_id IN (" + in + ")");
    }
}
