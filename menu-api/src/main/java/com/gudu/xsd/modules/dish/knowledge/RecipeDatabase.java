package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.featureswitch.application.FeatureSwitchAppService;
import com.gudu.xsd.modules.featureswitch.domain.model.FeatureKey;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

import javax.sql.DataSource;

/** 业务变更沿用调用方事务；预留、结算和后台登记必须独立提交。 */
@Component
class RecipeDatabase {
    final JdbcTemplate sql;
    final NamedParameterJdbcTemplate named;
    private final TransactionTemplate separate;

    RecipeDatabase(@Qualifier("dataSource") DataSource ds) {
        sql = new JdbcTemplate(ds);
        named = new NamedParameterJdbcTemplate(sql);
        separate = new TransactionTemplate(new DataSourceTransactionManager(ds));
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        separate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 同一请求跨重试沿用首次读取的关闭事件编号。 */
    long shutdownEpoch() {
        var events = sql.queryForList("""
                select id from sys_switch_log where switch_key in (?,?) and enabled=0
                order by id desc limit 1
                """, Long.class, FeatureSwitchAppService.MINI_AI_MASTER,
                FeatureKey.AGENT_CHAT.key(Platform.MP));
        return events.isEmpty() ? 0 : events.get(0);
    }

    String identity() {
        return sql.execute(
                (org.springframework.jdbc.core.ConnectionCallback<String>)
                        c -> Recipe.hash(c.getMetaData().getURL()));
    }

    <T> T fresh(Supplier<T> task) {
        return separate.execute(s -> task.get());
    }
}
