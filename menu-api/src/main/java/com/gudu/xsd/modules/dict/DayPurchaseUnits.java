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
    public java.util.Map<Long,String> names(java.util.Set<Long> ids) {
        if (ids.isEmpty()) return java.util.Map.of();
        var rows = mapper.selectList(new QueryWrapper<SysDict>().in("id", ids).orderByAsc("id").last("FOR UPDATE"));
        if (rows.size() != ids.size() || rows.stream().anyMatch(u ->
                !"purchase_unit".equals(u.getDictGroup()) || u.getName() == null || u.getName().isBlank()))
            throw new com.gudu.xsd.common.BizException("采购单位无效");
        var result = new java.util.LinkedHashMap<Long,String>();
        rows.forEach(u -> result.put(u.getId(), u.getName()));
        return java.util.Collections.unmodifiableMap(result);
    }
}
