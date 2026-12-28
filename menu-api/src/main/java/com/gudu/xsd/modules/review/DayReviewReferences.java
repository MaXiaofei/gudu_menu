package com.gudu.xsd.modules.review;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.modules.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 为食集撤销检查评价记录。 */
@Service
@RequiredArgsConstructor
public class DayReviewReferences {
    private final ReviewMapper mapper;

    @Transactional(rollbackFor = Exception.class)
    public boolean referencesMenu(Long menuId) {
        com.gudu.xsd.common.tenant.TenantContextHolder.requireFamilyId();
        return !mapper.selectList(new QueryWrapper<Review>().eq("menu_id", menuId)
                .last("FOR UPDATE")).isEmpty();
    }
}
