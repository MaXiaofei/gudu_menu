package com.gudu.xsd.modules.dict;

import com.gudu.xsd.modules.dict.mapper.DictMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 校验采购单位字典。 */
@Service
@RequiredArgsConstructor
public class DayPurchaseUnits {
    private final DictMapper mapper;

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean valid(java.util.Set<Long> ids) {
        if (ids.isEmpty()) return true;
        var rows = mapper.selectList(new QueryWrapper<SysDict>().in("id", ids).orderByAsc("id").last("FOR UPDATE"));
        return rows.size() == ids.size() && rows.stream().allMatch(unit -> "purchase_unit".equals(unit.getDictGroup()));
    }
}
