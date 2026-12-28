package com.gudu.xsd.modules.menu;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.cookbook.DayCookbookReferences;
import com.gudu.xsd.modules.menu.mapper.MenuDishMapper;
import com.gudu.xsd.modules.menu.mapper.MenuMapper;
import com.gudu.xsd.modules.review.DayReviewReferences;
import com.gudu.xsd.modules.shopping.DayShopping;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 按餐次创建食集，撤销时只处理原回执创建且未被使用的食集。 */
@Service
@RequiredArgsConstructor
public class DayMenus {
    private final MenuService menus;
    private final MenuMapper menuMapper;
    private final MenuDishMapper dishMapper;
    private final DayMenuReferences references;
    private final DayCookbookReferences cookbook;
    private final DayReviewReferences reviews;
    private final DayShopping shopping;

    public record MenuState(long id, LocalDate date, String meal, String digest) {}
    public record Receipt(List<MenuState> menus) {}

    private static final Map<String, String> MEALS = Map.of("BREAKFAST", "早餐", "LUNCH", "午餐", "DINNER", "晚餐");

    @Transactional(rollbackFor = Exception.class)
    public Receipt create(LocalDate date, int people, Map<String, List<Long>> meals) {
        TenantContextHolder.requireFamilyId();
        if (date == null || people < 1 || people > 20 || meals == null || meals.isEmpty())
            throw new BizException("食集参数无效");
        for (var entry : meals.entrySet()) {
            if (!MEALS.containsKey(entry.getKey()) || entry.getValue() == null)
                throw new BizException("餐次无效");
            if (entry.getValue().stream().anyMatch(id -> id == null || id <= 0)
                    || entry.getValue().stream().distinct().count() != entry.getValue().size())
                throw new BizException("菜谱无效或重复");
        }
        List<MenuState> result = new ArrayList<>();
        for (String meal : List.of("BREAKFAST", "LUNCH", "DINNER")) {
            List<Long> ids = meals.getOrDefault(meal, List.of());
            if (ids.isEmpty()) continue;
            Menu menu = new Menu();
            menu.setName(date + " " + MEALS.get(meal));
            menu.setServingCount(people);
            menu.setStatus("ACTIVE");
            MenuSaveDTO dto = new MenuSaveDTO();
            dto.setMenu(menu);
            dto.setDishes(ids.stream().map(id -> {
                MenuDish dish = new MenuDish();
                dish.setDishId(id);
                dish.setServingFactor(BigDecimal.ONE);
                return dish;
            }).toList());
            menus.saveWithDishes(dto);
            result.add(read(menu.getId(), date, meal));
        }
        if (result.isEmpty()) throw new BizException("请选择菜谱");
        return new Receipt(List.copyOf(result));
    }

    private MenuState read(Long id, LocalDate date, String meal) {
        Menu menu = menuMapper.selectOne(new QueryWrapper<Menu>().eq("id", id).last("FOR UPDATE"));
        if (menu == null) throw new BizException(BizException.CONFLICT, "食集已变化，请重新核对");
        List<MenuDish> dishes = dishMapper.selectList(new QueryWrapper<MenuDish>().eq("menu_id", id)
                .orderByAsc("id").last("FOR UPDATE"));
        StringBuilder fields = new StringBuilder();
        add(fields, menu.getId(), menu.getFamilyId(), menu.getName(), menu.getTypeId(),
                menu.getTargetMemberId(), menu.getServingCount(), menu.getStatus(),
                menu.getFinishedAt(), menu.getCreateTime(), menu.getDeleted());
        for (MenuDish dish : dishes) {
            add(fields, dish.getId(), dish.getFamilyId(), dish.getMenuId(), dish.getDishId(),
                    dish.getCustomName(), dish.getAddedByMemberId(), dish.getAddedByNickname(),
                    dish.getServingFactor(), dish.getNote());
        }
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(fields.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new MenuState(id, date, meal, java.util.HexFormat.of().formatHex(hash));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void add(StringBuilder out, Object... values) {
        for (Object v : values) {
            if (v == null) out.append("-1:");
            else {
                String s = v.toString();
                out.append(s.length()).append(':').append(s);
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void undo(Receipt receipt) {
        TenantContextHolder.requireFamilyId();
        if (receipt == null || receipt.menus() == null || receipt.menus().isEmpty()
                || receipt.menus().stream().anyMatch(m -> m == null || m.id() <= 0)
                || receipt.menus().stream().map(MenuState::id).distinct().count() != receipt.menus().size())
            throw new BizException("撤销回执无效");
        List<MenuState> ordered = receipt.menus().stream().sorted(Comparator.comparing(MenuState::id)).toList();
        for (MenuState saved : ordered) {
            MenuState current = read(saved.id(), saved.date(), saved.meal());
            if (!current.equals(saved) || references.exists(saved.id()) || cookbook.referencesMenu(saved.id())
                    || reviews.referencesMenu(saved.id()) || shopping.referencesMenu(saved.id()))
                throw new BizException(BizException.CONFLICT, "食集已使用或修改，请重新核对");
        }
        for (MenuState saved : ordered) {
            dishMapper.delete(new QueryWrapper<MenuDish>().eq("menu_id", saved.id()));
            menuMapper.deleteById(saved.id());
        }
    }
}
