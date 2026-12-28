package com.gudu.xsd.modules.menu;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.gudu.xsd.modules.menu.mapper.DayMenuUsageMapper;
import com.gudu.xsd.modules.menu.prep.MenuPrepStatus;
import com.gudu.xsd.modules.menu.prep.mapper.MenuPrepStatusMapper;
import com.gudu.xsd.modules.menu.together.MenuActivity;
import com.gudu.xsd.modules.menu.together.MenuInvite;
import com.gudu.xsd.modules.menu.together.MenuJoin;
import com.gudu.xsd.modules.menu.together.mapper.MenuActivityMapper;
import com.gudu.xsd.modules.menu.together.mapper.MenuInviteMapper;
import com.gudu.xsd.modules.menu.together.mapper.MenuJoinMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 锁定食集内的备料与聚餐记录范围。 */
@Service
@RequiredArgsConstructor
public class DayMenuReferences {
    private final MenuPrepStatusMapper prep;
    private final MenuInviteMapper invites;
    private final MenuJoinMapper joins;
    private final MenuActivityMapper activities;
    private final DayMenuUsageMapper usage;

    public boolean exists(Long menuId) {
        return !prep.selectList(new QueryWrapper<MenuPrepStatus>().eq("menu_id", menuId).last("FOR UPDATE")).isEmpty()
                || !invites.selectList(new QueryWrapper<MenuInvite>().eq("menu_id", menuId).last("FOR UPDATE")).isEmpty()
                || !joins.selectList(new QueryWrapper<MenuJoin>().eq("menu_id", menuId).last("FOR UPDATE")).isEmpty()
                || !activities.selectList(new QueryWrapper<MenuActivity>().eq("menu_id", menuId).last("FOR UPDATE")).isEmpty()
                || !usage.selectList(new QueryWrapper<DayMenuUsage>().eq("menu_id", menuId).last("FOR UPDATE")).isEmpty();
    }
}
