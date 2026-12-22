package com.gudu.xsd.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/** 保留独立 PostgreSQL 数据源；向量表按发布脚本显式迁移。 */
@Configuration
public class PgVectorConfig {

    /**
     * 显式声明 MySQL 主数据源（@Primary）：本类同时定义了 PG 向量库数据源，
     * 一旦容器出现第二个 DataSource，Spring Boot 的 DataSourceAutoConfiguration
     * 会因 @ConditionalOnMissingBean 整体退让——不显式建主库，业务 SQL 全打到 PG
     * （2026-08-17 staging 登录 500 根因：relation "member" does not exist）。
     * 属性沿用 spring.datasource.*（各 profile 的 MySQL 连接）。
     */
    @Bean
    @Primary
    public DataSource dataSource(
            org.springframework.boot.autoconfigure.jdbc.DataSourceProperties props) {
        // DataSourceProperties 桥接 spring.datasource.* → Hikari（url→jdbcUrl 等属性名映射）
        return props.initializeDataSourceBuilder().build();
    }

    @Bean
    public DataSource pgVectorDataSource(
            @Value("${spring.ai.vectorstore.pgvector.host:127.0.0.1}") String host,
            @Value("${spring.ai.vectorstore.pgvector.port:5432}") int port,
            @Value("${spring.ai.vectorstore.pgvector.database:gudu}") String database,
            @Value("${spring.ai.vectorstore.pgvector.username:gudu}") String username,
            @Value("${spring.ai.vectorstore.pgvector.password:gudu_vec_2026}") String password) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:postgresql://%s:%d/%s".formatted(host, port, database));
        ds.setUsername(username);
        ds.setPassword(password);
        ds.setMinimumIdle(0);
        ds.setConnectionTimeout(2500);
        ds.setInitializationFailTimeout(-1);
        ds.setMaximumPoolSize(4);
        ds.setPoolName("pgvector-pool");
        return ds;
    }

    @Bean
    public JdbcTemplate pgVectorJdbcTemplate(@Qualifier("pgVectorDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }
}
