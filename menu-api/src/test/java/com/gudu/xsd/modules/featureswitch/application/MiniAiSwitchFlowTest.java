package com.gudu.xsd.modules.featureswitch.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;
import com.gudu.xsd.modules.featureswitch.infrastructure.MybatisFeatureSwitchRepository;
import com.gudu.xsd.modules.featureswitch.infrastructure.mapper.FeatureSwitchLogMapper;
import com.gudu.xsd.modules.featureswitch.infrastructure.mapper.FeatureSwitchMapper;
import com.gudu.xsd.modules.featureswitch.interfaces.FeatureSwitchAdminController;
import com.gudu.xsd.modules.featureswitch.interfaces.FeatureSwitchController;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 模拟管理登录，仅用本地业务库验证后台写入、公开状态、菜谱关停与撤销共同生效。 */
class MiniAiSwitchFlowTest {
    @EnableTransactionManagement
    static class Transactions {}

    @Test
    void shutdownVisibleAcrossRequestsBeforeLongTaskCommits() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new FileSystemResource("sql/V85__community_switch.sql"),
                new FileSystemResource("sql/V103__family_recipe_consent.sql")).execute(ds);
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("create table family(id bigint primary key, status varchar(20))");
        jdbc.execute("create table account(id bigint primary key, status varchar(20), deleted_at timestamp)");
        jdbc.execute("create table family_membership(family_id bigint, account_id bigint, role varchar(12))");
        jdbc.update("insert into account values(17,'ACTIVE',null)");
        jdbc.update("insert into family values(31,'ACTIVE')");
        jdbc.update("insert into family_membership values(31,17,'OWNER')");
        jdbc.update("insert into sys_switch(switch_key,enabled) values('agent.chat.enabled.mp',1),('ai.vision.enabled.mp',0)");

        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        var config = new MybatisConfiguration();
        config.addMapper(FeatureSwitchMapper.class);
        config.addMapper(FeatureSwitchLogMapper.class);
        factory.setConfiguration(config);
        var session = new SqlSessionTemplate(factory.getObject());
        var tx = new DataSourceTransactionManager(ds);
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean("dataSource", javax.sql.DataSource.class, () -> ds);
            ctx.registerBean("transactionManager", DataSourceTransactionManager.class, () -> tx);
            ctx.registerBean(Clock.class, Clock::systemUTC);
            ctx.registerBean(FeatureSwitchMapper.class, () -> session.getMapper(FeatureSwitchMapper.class));
            ctx.registerBean(FeatureSwitchLogMapper.class, () -> session.getMapper(FeatureSwitchLogMapper.class));
            ctx.register(Transactions.class, MybatisFeatureSwitchRepository.class, FeatureSwitchAppService.class,
                    FamilyRecipeConsentApi.class, FeatureSwitchAdminController.class, FeatureSwitchController.class);
            ctx.refresh();
            var service = ctx.getBean(FeatureSwitchAppService.class);
            var admin = ctx.getBean(FeatureSwitchAdminController.class);
            var client = ctx.getBean(FeatureSwitchController.class);
            var consent = ctx.getBean(FamilyRecipeConsentApi.class);
            var n = consent.notice(31,17,"session");
            consent.grant(31,17,"session",n.confirmation(),n.noticeVersion(),n.durationDays());
            var renewal = consent.notice(31,17,"session");
            new TransactionTemplate(tx).executeWithoutResult(status -> {
                assertTrue(service.miniAiEnabled());
                CompletableFuture.runAsync(() -> change(admin,false)).orTimeout(5,TimeUnit.SECONDS).join();
                assertFalse(service.miniAiEnabled(), "长事务必须看见已提交的紧急关停");
            });
            var off = client.status("mp-weixin").getData();
            assertFalse(off.aiMaster() || off.agentChat() || off.cookAsk() || off.vision()
                    || off.mealPlan() || off.estimate() || off.postText());
            assertTrue(off.recipeWrite() && off.familyInvite());
            assertFalse(MiniRecipeGate.enabled(jdbc));
            assertThrows(BizException.class, () -> consent.grant(31,17,"session",
                    renewal.confirmation(),renewal.noticeVersion(),renewal.durationDays()));
            consent.revoke(31,17,renewal.version());
            change(admin,true);
            var restored = client.status("mp-weixin").getData();
            assertTrue(restored.aiMaster() && restored.agentChat());
            assertFalse(restored.vision());
            assertTrue(MiniRecipeGate.enabled(jdbc));
            assertEquals(0,consent.activeVersion(31));
            assertEquals(2,jdbc.queryForObject("select count(*) from sys_switch_log where switch_key=? and operator_id=77",
                    Integer.class, FeatureSwitchAppService.MINI_AI_MASTER));
        }
    }

    private void change(FeatureSwitchAdminController admin, boolean enabled) {
        try (var login = mockStatic(StpUtil.class)) {
            login.when(StpUtil::getLoginIdAsLong).thenReturn(77L);
            var req = new FeatureSwitchAdminController.BatchReq();
            req.setPlatform("mp");
            req.setEnabled(enabled);
            if (!enabled) req.setReason("本地演练");
            var receipt = admin.setAll(req).getData();
            assertEquals(1,receipt.size());
            assertEquals("aiMaster",receipt.get(0).category());
            assertEquals(enabled,receipt.get(0).enabled());
        }
    }
}
