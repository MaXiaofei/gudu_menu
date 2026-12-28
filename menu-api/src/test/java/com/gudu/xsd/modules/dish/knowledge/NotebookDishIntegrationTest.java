package com.gudu.xsd.modules.dish.knowledge;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.gudu.xsd.common.tenant.*;
import com.gudu.xsd.modules.contentsecurity.application.ContentSecurityAppService;
import com.gudu.xsd.modules.dict.mapper.DictMapper;
import com.gudu.xsd.modules.dish.*;
import com.gudu.xsd.modules.dish.application.RecipeWriteSwitchPolicy;
import com.gudu.xsd.modules.dish.mapper.*;
import com.gudu.xsd.modules.member.MpPermissionService;
import com.gudu.xsd.modules.nutrition.*;
import com.gudu.xsd.modules.nutrition.application.IngredientCatalogAppService;
import com.gudu.xsd.modules.nutrition.mapper.*;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotebookDishIntegrationTest {
    @Test void formalDishUsesOriginalFamilyAndKnowledgeRegistration() throws Exception {
        try (var fixture = new RouteTrial(RouteTrial.memory(),unused -> {throw new AssertionError();},()->{})) {
            var jdbc = fixture.db.sql;
            jdbc.execute("create table dish(id bigint auto_increment primary key,name varchar(128),family_id bigint,created_by bigint)");
            jdbc.execute("create table dish_step(id bigint auto_increment primary key,dish_id bigint,seq int,text varchar(256),sort_order int)");
            jdbc.execute("create table dish_ingredient(id bigint auto_increment primary key,dish_id bigint,ingredient_id bigint,amount decimal(12,2),unit_id bigint)");
            jdbc.execute("create table dish_dict(dish_id bigint)");
            jdbc.execute("create table sys_dict(id bigint primary key,dict_group varchar(32),name varchar(16),sort int,shelf_life_days int)");
            jdbc.execute("insert into sys_dict values(8,'unit','根',1,null),(9,'unit','克',2,null)");
            jdbc.execute("create table ingredient(id bigint primary key,name varchar(64),family_id bigint,icon_key varchar(20),purchase_category_id bigint,edible int,create_time timestamp,purchase_count int,usage_count int,deleted int)");
            jdbc.execute("insert into ingredient(id,name,edible,deleted) values (33,'黄瓜',1,0),(34,'食盐',1,0)");
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(fixture.ds);
            var cfg = new MybatisConfiguration();
            cfg.addMapper(IngredientMapper.class);
            cfg.addMapper(IngredientAliasMapper.class);
            cfg.addMapper(DishMapper.class);
            cfg.addMapper(DishStepMapper.class);
            cfg.addMapper(DishIngredientMapper.class);
            cfg.addMapper(DishDictMapper.class);
            cfg.addMapper(DictMapper.class);
            factory.setConfiguration(cfg);
            var session = new SqlSessionTemplate(factory.getObject());
            var ingredients = new IngredientService(null,null);
            ReflectionTestUtils.setField(ingredients,"baseMapper",session.getMapper(IngredientMapper.class));
            var catalog = new IngredientCatalogAppService(ingredients,session.getMapper(IngredientAliasMapper.class),null,null,null);
            var worker = new RecipeWorker(fixture.db,new RecipeState(fixture.db),null,null,null,null,null,RouteTrial.TIME);
            var vectors = new DishVectorService(null,worker,null);
            var dishes = new DishService(session.getMapper(DishStepMapper.class),session.getMapper(DishDictMapper.class),
                    session.getMapper(DishIngredientMapper.class),null,null,null,null,null,null,null,vectors);
            ReflectionTestUtils.setField(dishes,"baseMapper",session.getMapper(DishMapper.class));
            dishes.setAccessGuard(new DishAccessGuard(null));
            var perm = mock(MpPermissionService.class);
            var policy = mock(RecipeWriteSwitchPolicy.class);
            var security = mock(ContentSecurityAppService.class);
            var dictionary = new com.gudu.xsd.modules.dict.DictService();
            ReflectionTestUtils.setField(dictionary,"baseMapper",session.getMapper(DictMapper.class));
            var writer = new NotebookDishWriter(dishes,catalog,dictionary,perm,policy,security);
            TenantContextHolder.set(RouteTrial.ACTOR);
            try {
                var items = List.of("黄瓜:2根","食盐:1克");
                var steps = List.of("切片","加盐拌匀");
                assertThatThrownBy(() -> writer.save("黄瓜",items,steps)).isInstanceOf(RuntimeException.class);
                when(perm.hasPermission(2L,"dish.create")).thenReturn(true);
                assertThatThrownBy(() -> writer.save("黄瓜",List.of("黄瓜:2桶"),steps)).isInstanceOf(RuntimeException.class);
                assertThat(jdbc.queryForObject("select count(*) from recipe_sync",Integer.class)).isZero();
                assertThatThrownBy(() -> fixture.db.fresh(() -> writer.save("黄瓜",items,steps,
                        List.of(33L,34L),() -> { throw new IllegalStateException("写入已关停"); })))
                        .hasMessage("写入已关停");
                verify(security).assertUserText(any(),any(String[].class));
                clearInvocations(security);
                assertThatThrownBy(() -> writer.save("黄瓜",items,steps,List.of(99L,34L),()->{}))
                        .hasMessageContaining("食材目录");
                assertThat(jdbc.queryForObject("select count(*) from dish",Integer.class)).isZero();
                assertThat(jdbc.queryForObject("select count(*) from recipe_sync",Integer.class)).isZero();
                long id = fixture.db.fresh(() -> writer.save("凉拌黄瓜",items,steps));
                assertThat(jdbc.queryForObject("select family_id from dish where id=?",Long.class,id)).isOne();
                assertThat(jdbc.queryForObject("select count(*) from dish_step where dish_id=?",Integer.class,id)).isEqualTo(2);
                assertThat(jdbc.queryForObject("select unit_id from dish_ingredient where ingredient_id=33",Long.class)).isEqualTo(8L);
                assertThat(jdbc.queryForObject("select state from recipe_sync where dish_id=?",String.class,id)).isEqualTo("PENDING");
                assertThat(jdbc.queryForObject("select active_rev from recipe_sync where dish_id=?",Long.class,id)).isZero();
                verify(security).assertUserText(any(),any(String[].class));
            } finally { TenantContextHolder.clear(); }
        }
    }
}
