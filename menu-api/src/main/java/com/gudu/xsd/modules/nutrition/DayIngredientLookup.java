package com.gudu.xsd.modules.nutrition;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.nutrition.mapper.IngredientMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 锁定当前家庭可见的采购食材。 */
@Service
@RequiredArgsConstructor
public class DayIngredientLookup {
    private final IngredientMapper mapper;

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public java.util.Map<Long, Ingredient> lockVisible(java.util.Collection<Long> ids) {
        Long familyId = TenantContextHolder.requireFamilyId();
        if (ids.isEmpty()) return java.util.Map.of();
        return mapper.selectList(new QueryWrapper<Ingredient>().in("id", ids)
                .and(q -> q.isNull("family_id").or().eq("family_id", familyId))
                .orderByAsc("id").last("FOR UPDATE")).stream()
                .collect(java.util.stream.Collectors.toMap(Ingredient::getId, i -> i));
    }
}
