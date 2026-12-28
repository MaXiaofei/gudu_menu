package com.gudu.xsd.modules.menu;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 食集用材记录的引用检查字段。 */
@Data
@TableName("menu_cook_usage")
public class DayMenuUsage {
    @TableId
    private Long id;
    private Long familyId;
    private Long menuId;
}
