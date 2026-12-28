package com.gudu.xsd.modules.cookbook;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.modules.cookbook.mapper.CookingRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 为食集撤销检查做菜记录。 */
@Service
@RequiredArgsConstructor
public class DayCookbookReferences {
    private final CookingRecordMapper mapper;

    @Transactional(rollbackFor = Exception.class)
    public boolean referencesMenu(Long menuId) {
        com.gudu.xsd.common.tenant.TenantContextHolder.requireFamilyId();
        return !mapper.selectList(new QueryWrapper<CookingRecord>().eq("menu_id", menuId)
                .last("FOR UPDATE")).isEmpty();
    }
}
