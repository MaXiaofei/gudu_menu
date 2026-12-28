package com.gudu.xsd.modules.menu;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.cookbook.CookingRecord;
import com.gudu.xsd.modules.dish.Dish;
import com.gudu.xsd.modules.dish.DishQueryService;
import com.gudu.xsd.modules.dish.mapper.DishMapper;
import com.gudu.xsd.modules.menu.mapper.MenuDishMapper;
import com.gudu.xsd.modules.menu.mapper.MenuMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MenuService extends ServiceImpl<MenuMapper, Menu> {

    private final MenuDishMapper menuDishMapper;
    private final DishMapper dishMapper;
    private final DishQueryService dishQueryService;
    private final MenuCalcService menuCalc;
    private final com.gudu.xsd.modules.cookbook.mapper.CookingRecordMapper cookingRecordMapper;

    /**
     * 分页查食集列表。按创建时间倒序。
     * status 非空时过滤（ACTIVE 进行中 / DONE 已完成）；缺省查全部。
     * 回填 dishCount + covers（前 3 个菜的封面，列表缩略堆叠用）。
     */
    public IPage<Menu> page(MenuPageQuery q) {
        QueryWrapper<Menu> w = new QueryWrapper<Menu>().orderByDesc("create_time");
        if (q.getStatus() != null && !q.getStatus().isBlank()) {
            w.eq("status", q.getStatus());
        }
        IPage<Menu> result = page(new Page<>(q.getPageNum(), q.getPageSize()), w);
        fillDishCountAndCovers(result.getRecords());
        return result;
    }

    /**
     * 批量回填当前页各食集的菜数 + 前 3 个菜的封面。
     * 一次查所有关联 menu_dish，再一次批量查 dish 取 coverUrl，消除 N+1。
     */
    private void fillDishCountAndCovers(List<Menu> menus) {
        if (menus == null || menus.isEmpty()) return;
        for (Menu m : menus) {
            m.setDishCount(0);
            m.setCovers(List.of());
        }
        List<Long> menuIds = menus.stream().map(Menu::getId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (menuIds.isEmpty()) return;
        // 当前页所有 menu_dish 关联，按 menuId 分组保留顺序
        List<MenuDish> mds = menuDishMapper.selectList(
                new QueryWrapper<MenuDish>().in("menu_id", menuIds).orderByAsc("id"));
        if (mds.isEmpty()) return;
        // 批量查涉及的菜，取 coverUrl
        List<Long> dishIds = mds.stream().map(MenuDish::getDishId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, Dish> dishById = dishIds.isEmpty() ? Map.of()
                : dishMapper.selectBatchIds(dishIds).stream()
                        .collect(java.util.stream.Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));
        // 按 menuId 分组，算菜数、取前 3 个有封面的 coverUrl
        Map<Long, List<MenuDish>> byMenu = mds.stream()
                .collect(java.util.stream.Collectors.groupingBy(MenuDish::getMenuId));
        for (Menu m : menus) {
            List<MenuDish> rels = byMenu.getOrDefault(m.getId(), List.of());
            m.setDishCount(rels.size());
            List<String> covers = rels.stream()
                    .map(MenuDish::getDishId)
                    .map(dishById::get)
                    .filter(java.util.Objects::nonNull)
                    .map(Dish::getCoverUrl)
                    .filter(c -> c != null && !c.isBlank())
                    .limit(3)
                    .toList();
            m.setCovers(covers);
        }
    }

    /** 菜谱可见性守卫（multi-tenant-family E.1）：别家私有菜谱 404；setter 注入保持既有构造器与单测。 */
    private com.gudu.xsd.modules.dish.DishVisibilityGuard dishGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDishGuard(com.gudu.xsd.modules.dish.DishVisibilityGuard dishGuard) {
        this.dishGuard = dishGuard;
    }

    private void requireVisible(Long dishId) {
        if (dishGuard != null) dishGuard.requireVisible(dishId);
    }

    private void requireAllVisible(java.util.Collection<Long> dishIds) {
        if (dishGuard != null) dishGuard.requireAllVisible(dishIds);
    }

    /** 只能把「公共 + 本家」菜谱放进食集：别家私有菜谱 id 一律视为不存在（防止借食集备菜 / 采购读出别家菜谱用料）。 */
    void assertDishesVisible(java.util.Collection<Long> dishIds) {
        requireAllVisible(dishIds);
    }

    /** 新加入的菜里不能有已下架的公共菜谱（V101）；本来就在食集里的菜不受影响（已用的保留）。 */
    private void assertNoNewOffline(Long menuId, java.util.Collection<Long> dishIds) {
        if (dishGuard == null || dishIds == null) return;
        java.util.Set<Long> fresh = dishIds.stream().filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
        if (menuId != null && !fresh.isEmpty()) {
            menuDishMapper.selectList(new QueryWrapper<MenuDish>().eq("menu_id", menuId))
                    .forEach(md -> fresh.remove(md.getDishId()));
        }
        dishGuard.requireNoneOffline(fresh);
    }

    public interface EditListener { void menuEdited(long menuId); }
    private EditListener editListener;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEditListener(EditListener listener) { this.editListener = listener; }

    private void edited(Long id) {
        if (editListener != null) editListener.menuEdited(id);
    }

    /** 编辑与撤销共用食集主行锁。 */
    private boolean lockExisting(Long id) {
        return id != null && baseMapper.selectOne(new QueryWrapper<Menu>()
                .eq("id", id).last("FOR UPDATE")) != null;
    }

    /** 在已有事务中锁定食集，供创建关联业务记录前校验。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY, rollbackFor = Exception.class)
    public void lockForReference(Long id) {
        if (!lockExisting(id)) throw BizException.notFound("食集不存在");
    }

    /** 保存菜单并整体替换其菜品关联。更新时食集必须属于当前家庭（否则 404）；新加入的菜不能是已下架的公共菜谱。 */
    @Transactional(rollbackFor = Exception.class)
    public void saveWithDishes(MenuSaveDTO dto) {
        saveWithDishes(dto, false);
    }

    /** 同 {@link #saveWithDishes}，但不拦已下架的菜：按已有餐程草稿 / 历史食集生成（已用的保留）。 */
    @Transactional(rollbackFor = Exception.class)
    public void saveWithDishesKeepingOffline(MenuSaveDTO dto) {
        saveWithDishes(dto, true);
    }

    private void saveWithDishes(MenuSaveDTO dto, boolean keepOffline) {
        Menu menu = dto.getMenu();
        if (menu.getId() != null && !lockExisting(menu.getId())) {
            throw com.gudu.xsd.common.BizException.notFound("食集不存在");
        }
        if (dto.getDishes() != null) {
            List<Long> ids = dto.getDishes().stream().map(MenuDish::getDishId).toList();
            assertDishesVisible(ids);
            if (!keepOffline) assertNoNewOffline(menu.getId(), ids);
        }
        if (menu.getServingCount() == null) {
            menu.setServingCount(1);
        }
        // 显式判断：id 非 null 走 update，避免 saveOrUpdate 智能判断在
        // 某些场景错走 insert（Duplicate entry for key 'menu.PRIMARY'）
        boolean replacing = menu.getId() != null;
        if (replacing) {
            updateById(menu);
        } else {
            save(menu);
        }
        menuDishMapper.delete(new QueryWrapper<MenuDish>().eq("menu_id", menu.getId()));
        if (dto.getDishes() != null) {
            for (MenuDish md : dto.getDishes()) {
                md.setId(null);
                md.setMenuId(menu.getId());
                menuDishMapper.insert(md);
            }
        }
        if (replacing) edited(menu.getId());
    }

    /**
     * 追加菜（咕嘟 Agent 确认后执行）：已在食集里的菜跳过，不整单替换（保留备注与点菜人）。
     *
     * @return 新增的菜 id（未新增的不含）
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> addDishes(Long menuId, List<Long> dishIds, Long memberId) {
        if (!lockExisting(menuId)) throw com.gudu.xsd.common.BizException.notFound("食集不存在");
        assertDishesVisible(dishIds);
        assertNoNewOffline(menuId, dishIds);
        java.util.Set<Long> existing = menuDishMapper.selectList(new QueryWrapper<MenuDish>().eq("menu_id", menuId))
                .stream().map(MenuDish::getDishId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        List<Long> added = new ArrayList<>();
        for (Long dishId : dishIds) {
            if (dishId == null || !existing.add(dishId)) continue;
            MenuDish md = new MenuDish();
            md.setMenuId(menuId);
            md.setDishId(dishId);
            md.setServingFactor(BigDecimal.ONE);
            md.setAddedByMemberId(memberId);
            menuDishMapper.insert(md);
            added.add(dishId);
        }
        if (!added.isEmpty()) edited(menuId);
        return added;
    }

    /** 详情：菜单 + 关联菜品列表（每项冗余菜名/封面/备注，避免前端逐菜 GET /dish/{id} 取名 N+1）。
     *  totalMinutes = Σ 各菜烹饪时间（原型副标题「约 N 分钟」）。 */
    public MenuDetail detail(Long id) {
        Menu menu = getById(id);
        // 不存在或不属于当前家庭（租户插件过滤后查不到）→ 404，而不是 200 + 空壳（menu=null），与其他入口一致
        if (menu == null) throw BizException.notFound("食集不存在");
        List<MenuDish> mds = menuDishMapper.selectList(
                new QueryWrapper<MenuDish>().eq("menu_id", id).orderByAsc("id"));
        if (mds.isEmpty()) return new MenuDetail(menu, List.of(), 0);
        // 一次批量查所有菜名/封面，消除前端 N+1（评审 gap）。
        List<Long> dishIds = mds.stream().map(MenuDish::getDishId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, Dish> dishById = dishIds.isEmpty() ? Map.of()
                : dishMapper.selectBatchIds(dishIds).stream()
                        .collect(java.util.stream.Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));
        int totalMinutes = 0;
        List<MenuDishVO> dishes = new ArrayList<>();
        for (MenuDish md : mds) {
            Dish d = dishById.get(md.getDishId());
            if (d != null && d.getCookTime() != null) totalMinutes += d.getCookTime();
            // V45：自定义菜名（dish_id 空）用 customName 作展示名；朋友点的带 addedByNickname
            dishes.add(new MenuDishVO(md.getId(), md.getMenuId(), md.getDishId(), md.getServingFactor(),
                    d != null ? d.getName() : md.getCustomName(),
                    d != null ? d.getCoverUrl() : null,
                    md.getNote(), md.getAddedByNickname(), md.getCustomName()));
        }
        return new MenuDetail(menu, dishes, totalMinutes);
    }

    /**
     * 修改/删除食集中某道菜的备注。
     * 按 menu_id + dish_id 定位行，只 update note 字段，不动其它行
     * （不能走 saveWithDishes 整单替换——那会丢全部备注）。
     * note 为 null 或空串 = 删除备注。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean updateDishNote(Long menuId, Long dishId, String note) {
        if (dishId == null || !lockExisting(menuId)) return false;
        List<MenuDish> rows = menuDishMapper.selectList(new QueryWrapper<MenuDish>()
                .eq("menu_id", menuId).eq("dish_id", dishId));
        if (rows.isEmpty()) return false;
        String value = (note == null || note.isBlank()) ? null : note.trim();
        boolean changed = false;
        for (MenuDish md : rows) {
            if (java.util.Objects.equals(md.getNote(), value)) continue;
            changed = true;
            // 用 LambdaUpdateWrapper.set 强制写 note（含 null 也要 SET，
            // updateById 默认跳过 null 字段，删除备注会失效）
            menuDishMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<MenuDish>()
                    .eq(MenuDish::getId, md.getId())
                    .set(MenuDish::getNote, value));
        }
        if (changed) edited(menuId);
        return true;
    }

    /**
     * 从食集中移除某道菜（删除 menu_dish 行，不动其它菜和食集本身）。
     * 行级删除，不走 saveWithDishes 整单替换（那会重建全部关联行）。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean removeDish(Long menuId, Long dishId) {
        if (dishId == null || !lockExisting(menuId)) return false;
        int deleted = menuDishMapper.delete(new QueryWrapper<MenuDish>()
                .eq("menu_id", menuId).eq("dish_id", dishId));
        if (deleted > 0) edited(menuId);
        return deleted > 0;
    }

    /** 一起吃 tab 数量（占位：协同点菜功能待建，先返回 0 让前端可显示汇总数量）。 */
    public int getTogetherCount(Long menuId) {
        return 0;
    }

    /**
     * 再做一次（食记单条详情）：复制食集 + 菜品关联（份数/备注/customName），
     * 新建为 ACTIVE（进行中）食集，added_by 归新 owner。返回新食集 id。
     * 食集已删（软删）时从做菜记录（cooking_record）重建菜品与份数。
     */
    @Transactional(rollbackFor = Exception.class)
    public Long copyMenu(Long menuId, Long memberId) {
        Menu src = getById(menuId);
        MenuSaveDTO dto = new MenuSaveDTO();
        Menu copy = new Menu();
        List<MenuDish> copies;
        if (src != null) {
            copy.setName(src.getName());
            copy.setTypeId(src.getTypeId());
            copy.setServingCount(src.getServingCount());
            copy.setStatus("ACTIVE");
            copy.setFinishedAt(null);
            dto.setMenu(copy);

            List<MenuDish> mds = menuDishMapper.selectList(
                    new QueryWrapper<MenuDish>().eq("menu_id", menuId).orderByAsc("id"));
            copies = mds.stream().map(d -> {
                MenuDish nd = new MenuDish();
                nd.setDishId(d.getDishId());
                nd.setCustomName(d.getCustomName());
                nd.setServingFactor(d.getServingFactor());
                nd.setNote(d.getNote());
                nd.setAddedByMemberId(memberId); // 复制后统一归新 owner
                nd.setAddedByNickname(null);
                return nd;
            }).toList();
        } else {
            // 食集已删：从做菜记录重建（整集做每条菜一条记录），名称标「再做这顿饭」
            List<CookingRecord> recs = cookingRecordMapper.selectList(
                    new QueryWrapper<CookingRecord>().eq("menu_id", menuId).orderByAsc("id"));
            if (recs.isEmpty()) {
                throw new BizException("食记不存在");
            }
            copy.setName("再做这顿饭");
            copy.setServingCount(1);
            copy.setStatus("ACTIVE");
            copy.setFinishedAt(null);
            dto.setMenu(copy);
            copies = recs.stream().map(r -> {
                MenuDish nd = new MenuDish();
                nd.setDishId(r.getDishId());
                nd.setServingFactor(r.getServingFactor());
                nd.setAddedByMemberId(memberId);
                return nd;
            }).toList();
        }
        dto.setDishes(copies);
        saveWithDishesKeepingOffline(dto); // 复制的是已有食集 / 历史做菜记录：已用的保留
        return copy.getId();
    }

    /** 菜单汇总：各菜份数营养（复用 NutritionCalcService），调 MenuCalcService 纯函数。
     *  V55：价格链路整体删除（食材去单位后不再按克计价）。 */
    public MenuSummary summary(Long id) {
        MenuDetail md = detail(id);
        List<MenuCalcService.MenuLine> lines = new ArrayList<>();
        for (MenuDishVO d : md.dishes()) {
            Map<Long, BigDecimal> nut = dishQueryService.nutrition(d.dishId(), BigDecimal.ONE);
            BigDecimal factor = (d.servingFactor() != null) ? d.servingFactor() : BigDecimal.ONE;
            lines.add(new MenuCalcService.MenuLine(nut, factor));
        }
        return new MenuSummary(menuCalc.totalNutrition(lines));
    }

    /** MenuDish 视图：冗余菜名/封面/备注，避免前端逐菜 GET /dish/{id} 取名（评审 N+1）。 */
    public record MenuDishVO(Long id, Long menuId, Long dishId, BigDecimal servingFactor,
                             String dishName, String coverUrl, String note,
                             String addedByNickname, String customName) {}

    /** 食集详情：menu + 菜列表 + 总烹饪分钟（Σ 各菜 cookTime，原型副标题「约 N 分钟」）。 */
    public record MenuDetail(Menu menu, List<MenuDishVO> dishes, int totalMinutes) {}

    public record MenuSummary(Map<Long, BigDecimal> totalNutrition) {}
}
