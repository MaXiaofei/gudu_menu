package com.gudu.xsd.modules.featureswitch.application;

import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 菜谱授权和外发共用实时判定。沿用显式助手许可，升级前没有总控行时兼容旧配置。 */
public final class MiniRecipeGate {

    private MiniRecipeGate() {}

    public static boolean enabled(JdbcTemplate business) {
        try {
            return business.queryForObject(
                            """
                            select count(*) from sys_switch chat
                            left join sys_switch master_gate on master_gate.switch_key=?
                            where chat.switch_key=? and chat.enabled=1
                                and (master_gate.switch_key is null or master_gate.enabled=1)
                            """,
                            Integer.class,
                            FeatureSwitchAppService.MINI_AI_MASTER,
                            FeatureKey.AGENT_CHAT.key(Platform.MP))
                    == 1;
        } catch (DataAccessException unavailable) {
            // 状态未知时禁止授权和外发，但不影响撤销。
            return false;
        }
    }
}
