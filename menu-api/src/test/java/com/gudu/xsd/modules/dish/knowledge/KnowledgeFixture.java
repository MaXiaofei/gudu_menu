package com.gudu.xsd.modules.dish.knowledge;

import static org.mockito.Mockito.*;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository;

import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;

class KnowledgeFixture {
    final DriverManagerDataSource ds =
            new DriverManagerDataSource(
                    "jdbc:h2:mem:"
                            + UUID.randomUUID()
                            + "_recipe_eval;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
    final RecipeDatabase db = new RecipeDatabase(ds);
    final RecipeOptions options = new RecipeOptions();
    final RecipeCatalog catalog = new RecipeCatalog(db);
    final RecipeState state = new RecipeState(db);
    final AiGuardConfigRepository guard = mock(AiGuardConfigRepository.class);
    final Clock clock = Clock.systemUTC();
    final com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi consentService =
            new com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi(ds);
    final RecipeBudget budget =
            new RecipeBudget(db, options, clock, guard, t -> BigDecimal.ZERO, consentService);
    final RecipeBudget.Permit permit = new RecipeBudget.Permit(RecipeBudget.Purpose.PUBLIC, 0);
    final BailianClient client = mock(BailianClient.class);
    final CloudVectors gateway = new CloudVectors(budget, options, client);
    final ResourceDatabasePopulator migration =
            new ResourceDatabasePopulator(new FileSystemResource("sql/V102__recipe_knowledge.sql"));

    KnowledgeFixture() {
        migration.execute(ds);
        // V105 uses MySQL prepared DDL. H2 uses the equivalent columns.
        db.sql.execute(
                "alter table recipe_charge add (batch_id varchar(36),target_rev"
                    + " bigint,consent_version bigint,input_hash char(64),cancelled boolean default"
                    + " false not null)");
        options.key = "mock";
        options.monthly = BigDecimal.valueOf(20);
        options.daily = BigDecimal.valueOf(20);
        options.enabled = true;
        options.read = true;
        options.maxChunks = 100;
        options.rate = 150;
        db.sql.execute("create table sys_switch(switch_key varchar primary key,enabled int)");
        db.sql.execute("create table sys_switch_log(id bigint auto_increment primary key,switch_key varchar(96),enabled int)");
        db.sql.update("insert into sys_switch values('agent.chat.enabled.mp',1)");
        db.sql.update(
                "insert into recipe_cloud_grant values"
                        + " ('PUBLIC',0,?),('QUERY',0,?),('FAMILY',1,?),('EVAL',0,?)",
                Long.MAX_VALUE,
                Long.MAX_VALUE,
                Long.MAX_VALUE,
                Long.MAX_VALUE);
        db.sql.execute("create table family_membership(account_id bigint, family_id bigint)");
        db.sql.execute(
                "create table dish(id bigint primary key, name varchar, family_id bigint, deleted"
                    + " int default 0,offline_at timestamp,difficulty int default 1,cook_time int"
                    + " default 10)");
        db.sql.execute(
                "create table dish_step(id bigint primary key,dish_id bigint,sort_order int,seq"
                        + " int,text varchar)");
        db.sql.execute(
                "create table sys_dict(id bigint primary key,dict_group varchar,name varchar)");
        db.sql.execute("create table dish_dict(dish_id bigint,dict_id bigint)");
        db.sql.execute(
                "create table dish_ingredient(dish_id bigint,ingredient_id bigint,amount"
                        + " decimal(10,3),unit_id bigint)");
        db.sql.execute(
                "create table ingredient(id bigint primary key,name varchar,deleted int default"
                        + " 0,family_id bigint)");
        db.sql.execute("create table ingredient_alias(ingredient_id bigint,alias varchar)");
        db.sql.update("insert into family_membership values(3,1)");
        db.sql.update(
                "insert into dish(id,name,family_id)"
                        + " values(42,'番茄炒蛋',null),(43,'番茄炒蛋',1),(44,'番茄炒蛋',2)");
        db.sql.update("insert into ingredient(id,name) values(1,'番茄'),(2,'盐'),(3,'酱油')");
        db.sql.update("insert into ingredient_alias values(1,'西红柿')");
        db.sql.update("insert into sys_dict values(1,'unit','个'),(2,'unit','少许'),(3,'tag','快手')");
        db.sql.update("insert into dish_dict values(42,3)");
        db.sql.update("insert into dish_ingredient values(42,1,2,1),(42,2,null,2),(42,3,123,99)");
        for (int i = 1; i <= 12; i++)
            db.sql.update(
                    "insert into dish_step values(?,42,?,?,?)",
                    i,
                    i,
                    i,
                    i == 12 ? "切".repeat(64) + "关火收汁" : "步骤" + i);
    }

    void family(Runnable body) {
        TenantContextHolder.runAs(new TenantContext(1L, 3L, 4L, "MEMBER"), body);
    }

    static float[] unit(int i) {
        float[] v = new float[Recipe.DIM];
        v[i] = 1;
        return v;
    }

    long sum(String col) {
        return db.sql.queryForObject(
                "select coalesce(sum(" + col + "),0) from recipe_month", Long.class);
    }
}
