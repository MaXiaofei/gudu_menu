package com.gudu.xsd.modules.pantry;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.pantry.mapper.StockLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 检查采购项是否留下入库或撤回流水。 */
@Service
@RequiredArgsConstructor
public class DayPurchaseHistory {
    private final StockLogMapper mapper;

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean exists(Long itemId) {
        TenantContextHolder.requireFamilyId();
        return !mapper.selectList(new QueryWrapper<StockLog>().eq("ref_id", itemId)
                .last("FOR UPDATE")).isEmpty();
    }
}
