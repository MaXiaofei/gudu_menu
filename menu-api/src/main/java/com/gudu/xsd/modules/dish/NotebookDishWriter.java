package com.gudu.xsd.modules.dish;

import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.security.TenantSession;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.contentsecurity.application.ContentSecurityAppService;
import com.gudu.xsd.modules.dict.DictService;
import com.gudu.xsd.modules.dish.application.RecipeWriteSwitchPolicy;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import com.gudu.xsd.modules.member.MpPermissionService;
import com.gudu.xsd.modules.nutrition.application.IngredientCatalogAppService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** 将已确认的草稿新建为本家菜谱，不接收归属、已有菜谱编号或来源编号。 */
@Service
@RequiredArgsConstructor
public class NotebookDishWriter {
    private static final Pattern AMOUNT = Pattern.compile("([0-9]{1,8}(?:\\.[0-9]{1,2})?)\\s*([a-zA-Z一-龥]+)");
    private final DishService dishes;
    private final IngredientCatalogAppService catalog;
    private final DictService dictionary;
    private final MpPermissionService permissions;
    private final RecipeWriteSwitchPolicy policy;
    private final ContentSecurityAppService security;

    @Transactional(rollbackFor = Exception.class)
    public Long save(String title, List<String> ingredients, List<String> steps) {
        return save(title, ingredients, steps, null, () -> {});
    }

    @Transactional(rollbackFor = Exception.class)
    public Long save(String title, List<String> ingredients, List<String> steps,
                     List<Long> expectedIds, Runnable checkWrite) {
        Long family = TenantContextHolder.requireFamilyId();
        Long account = TenantContextHolder.get().accountId();
        if (account == null || TenantContextHolder.isSystem() || TenantSession.isAdminScope()
                || !permissions.hasPermission(account, "dish.create")) {
            throw BizException.forbidden("无权创建家庭菜谱");
        }
        policy.requireEnabled(Platform.MP);
        if (ingredients == null || ingredients.isEmpty() || ingredients.size() > 30
                || steps == null || steps.isEmpty() || steps.size() > 30) {
            throw new BizException("食材和步骤各需 1 至 30 项");
        }
        DishSaveDTO dto = new DishSaveDTO();
        Dish dish = new Dish();
        dish.setName(text(title, 128));
        dto.setDish(dish);
        var ids = new HashSet<Long>();
        var rows = new ArrayList<DishIngredient>();
        for (String item : ingredients) {
            DishIngredient row = ingredient(text(item, 256));
            if (!ids.add(row.getIngredientId())) throw new BizException("请合并重复食材");
            rows.add(row);
        }
        if (expectedIds != null && !expectedIds.equals(rows.stream().map(DishIngredient::getIngredientId).toList())) {
            throw new BizException("食材目录已变化，请重新编辑确认");
        }
        dto.setIngredients(rows);
        var instructions = new ArrayList<DishStep>();
        for (String step : steps) {
            DishStep row = new DishStep();
            row.setText(text(step, 256));
            row.setSeq(instructions.size() + 1);
            row.setSortOrder(row.getSeq());
            instructions.add(row);
        }
        dto.setSteps(instructions);
        DishTextScreen.check(security, dto);
        policy.requireEnabled(Platform.MP);
        checkWrite.run();
        dishes.saveFull(dto);
        checkWrite.run();
        if (!family.equals(dish.getFamilyId()) || dish.getId() == null || dish.getId() <= 0) {
            throw new BizException("家庭菜谱保存失败");
        }
        return dish.getId();
    }

    private DishIngredient ingredient(String item) {
        int colon = item.indexOf(':');
        if (colon <= 0) throw new BizException("食材须按名称:数量单位填写");
        var match = AMOUNT.matcher(item.substring(colon + 1).strip());
        if (!match.matches()) throw new BizException("请输入数量和单位，最多保留两位小数");
        BigDecimal amount = new BigDecimal(match.group(1));
        if (amount.signum() <= 0) throw new BizException("食材用量须大于零");
        var food = catalog.findPublicByNameOrAlias(item.substring(0, colon).strip());
        if (food == null || !item.substring(0, colon).strip().equals(food.getName()) || !Integer.valueOf(1).equals(food.getEdible()) || food.getFamilyId() != null || food.getId() == null || food.getId() <= 0) {
            throw new BizException("请核对公共食材名称");
        }
        String name = match.group(2);
        var units = dictionary.idsByName("unit",name);
        if (units.isEmpty() && ("克".equals(name) || "毫升".equals(name))) {
            units = dictionary.idsByName("unit","克".equals(name) ? "g" : "ml");
        }
        if (units.size()!=1 || units.iterator().next() <= 0) throw new BizException("请使用唯一有效的食材单位");
        DishIngredient row = new DishIngredient();
        row.setIngredientId(food.getId());
        row.setAmount(amount);
        row.setUnitId(units.iterator().next());
        return row;
    }

    private static String text(String value, int limit) {
        if (value == null || value.isBlank() || value.length() > limit) {
            throw new BizException("请核对草稿内容和长度");
        }
        return value.strip();
    }
}

final class DishTextScreen {
    private DishTextScreen() {}

    static void check(ContentSecurityAppService contentSecurity, DishSaveDTO dto) {
        if (dto == null) return;
        java.util.List<String> texts = new java.util.ArrayList<>();
        if (dto.getDish() != null) {
            texts.add(dto.getDish().getName());
            texts.add(dto.getDish().getNote());
        }
        if (dto.getSteps() != null) dto.getSteps().forEach(s -> texts.add(s.getText()));
        contentSecurity.assertUserText(com.gudu.xsd.modules.contentsecurity.domain.model.ContentPurpose.DISH_TEXT, texts.toArray(new String[0]));
    }
}
