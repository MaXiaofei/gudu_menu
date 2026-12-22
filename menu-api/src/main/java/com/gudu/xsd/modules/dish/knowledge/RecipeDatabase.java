package com.gudu.xsd.modules.dish.knowledge;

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

    String identity() {
        return sql.execute(
                (org.springframework.jdbc.core.ConnectionCallback<String>)
                        c -> Recipe.hash(c.getMetaData().getURL()));
    }

    <T> T fresh(Supplier<T> task) {
        return separate.execute(s -> task.get());
    }
}
