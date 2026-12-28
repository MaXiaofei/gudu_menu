package com.gudu.xsd.modules.agent.recipe;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.gudu.xsd.common.tenant.*;
import com.gudu.xsd.config.MybatisPlusConfig;
import com.gudu.xsd.modules.cookbook.DayCookbookReferences;
import com.gudu.xsd.modules.cookbook.mapper.CookingRecordMapper;
import com.gudu.xsd.modules.dict.DayPurchaseUnits;
import com.gudu.xsd.modules.dict.mapper.DictMapper;
import com.gudu.xsd.modules.dish.DishVisibilityGuard;
import com.gudu.xsd.modules.dish.mapper.DishMapper;
import com.gudu.xsd.modules.mealplan.application.DayPlanner.Request;
import com.gudu.xsd.modules.member.*;
import com.gudu.xsd.modules.member.mapper.MemberMapper;
import com.gudu.xsd.modules.menu.*;
import com.gudu.xsd.modules.menu.mapper.*;
import com.gudu.xsd.modules.menu.prep.mapper.MenuPrepStatusMapper;
import com.gudu.xsd.modules.menu.together.mapper.*;
import com.gudu.xsd.modules.nutrition.DayIngredientLookup;
import com.gudu.xsd.modules.nutrition.mapper.IngredientMapper;
import com.gudu.xsd.modules.pantry.DayPurchaseHistory;
import com.gudu.xsd.modules.pantry.mapper.StockLogMapper;
import com.gudu.xsd.modules.review.DayReviewReferences;
import com.gudu.xsd.modules.review.mapper.ReviewMapper;
import com.gudu.xsd.modules.shopping.*;
import com.gudu.xsd.modules.shopping.mapper.*;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** A fresh synthetic business schema. Mapper metadata supplies uninteresting nullable columns only.
 * Never reset a shared database. The optional MySQL run requires an empty disposable schema.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DayFlowTest {
    private static final TenantContext OWNER=new TenantContext(1L,2L,3L,"OWNER");
    private final DriverManagerDataSource ds=new DriverManagerDataSource();
    final JdbcTemplate db=new JdbcTemplate(ds);
    private SqlSessionTemplate session;
    private RecipeAgent agent;
    private final LocalDate date=LocalDate.of(2027,1,4);
    private int serial;

    @BeforeAll void setup() throws Exception {
        String url=System.getenv("GUDU_DAY_TEST_URL");
        if (url==null) ds.setUrl("jdbc:h2:mem:"+UUID.randomUUID()
                +";MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=MEMBER,LEVEL,VALUE,KEY,RANK,ORDER;DB_CLOSE_DELAY=-1");
        else {
            assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/gudu_recipe_eval"));
            ds.setUrl(url+"?allowPublicKeyRetrieval=true&useSSL=false");
            ds.setUsername("local_trial");
            ds.setPassword(Objects.requireNonNull(System.getenv("GUDU_DAY_LOCAL_PASS")));
            assertEquals(0,db.queryForObject("select count(*) from information_schema.tables where table_schema=database()",Integer.class));
        }
        var schema=new ResourceDatabasePopulator(new FileSystemResource("sql/V107__recipe_task.sql"),
                new FileSystemResource("sql/V108__recipe_day_action.sql"),
                new FileSystemResource("sql/V109__recipe_route_eval.sql"));
        schema.execute(ds);
        schema.execute(ds);
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        var mappers=List.of(MemberMapper.class,DishMapper.class,MenuMapper.class,MenuDishMapper.class,
                MenuInviteMapper.class,MenuJoinMapper.class,MenuActivityMapper.class,DayMenuUsageMapper.class,
                MenuPrepStatusMapper.class,CookingRecordMapper.class,ReviewMapper.class,ShoppingListMapper.class,
                ShoppingItemMapper.class,IngredientMapper.class,DictMapper.class,StockLogMapper.class);
        for (var m:mappers) config.addMapper(m);
        var factory=new MybatisSqlSessionFactoryBean();
        factory.setConfiguration(config);
        factory.setDataSource(ds);
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        session=new SqlSessionTemplate(factory.getObject());
        for (var mapper:mappers) {
            var entity=(Class<?>) ((java.lang.reflect.ParameterizedType)mapper.getGenericInterfaces()[0]).getActualTypeArguments()[0];
            var info=TableInfoHelper.getTableInfo(entity);
            StringBuilder ddl=new StringBuilder("create table "+info.getTableName()+" ("+info.getKeyColumn()+" bigint primary key auto_increment");
            for (var f:info.getFieldList()) {
                Class<?> t=f.getPropertyType();
                String type=t==Long.class?"bigint":t==Integer.class || t==Boolean.class?"int":
                        t==LocalDateTime.class?"datetime":t==LocalDate.class?"date":t==BigDecimal.class?"decimal(10,3)":"text";
                ddl.append(",").append(f.getColumn()).append(" ").append(type);
                if (f.isLogicDelete()) ddl.append(" default 0");
            }
            db.execute(ddl+")");
        }
        for (String def:List.of("family(id bigint primary key,status varchar(20))",
                "account(id bigint primary key,status varchar(20),deleted_at datetime)",
                "family_membership(family_id bigint,account_id bigint,role varchar(20),primary key(family_id,account_id))",
                "sys_switch(switch_key varchar(80) primary key,enabled int)",
                "sys_switch_log(id bigint auto_increment primary key,switch_key varchar(80),enabled int)",
                "ingredient_stock(family_id bigint,ingredient_id bigint,level varchar(20),primary key(family_id,ingredient_id))",
                "dish_dict(dish_id bigint,dict_id bigint,rel_type varchar(20))",
                "ingredient_alias(ingredient_id bigint,alias varchar(30))",
                "dish_step(id bigint primary key,dish_id bigint,sort_order int,seq int,text varchar(200))",
                "dish_ingredient(id bigint primary key,dish_id bigint,ingredient_id bigint,amount decimal(10,3),unit_id bigint)"))
            db.execute("create table "+def);
        db.update("insert into family values (1,'ACTIVE')");
        db.update("insert into account values (2,'ACTIVE',null)");
        db.update("insert into family_membership values (1,2,'OWNER')");
        db.update("insert into member(id,family_id,account_id,role_tags) values(3,1,2,'32')");
        db.update("insert into sys_switch values ('agent.chat.enabled.mp',1),('ai.mealplan.enabled.mp',1),('ai.master.enabled.mp',1)");
        db.update("insert into sys_dict(id,dict_group,name) values(1,'unit','个'),(2,'purchase_unit','斤')");
        db.update("insert into ingredient(id,name) values(10,'山药'),(11,'洋葱'),(12,'鸡蛋')");
        db.update("insert into ingredient_stock values(1,10,'NONE'),(1,11,'LOW'),(2,10,'ENOUGH')");
        db.update("insert into dish(id,name,prep_time,cook_time,family_id) values (5,'山药泥',2,5,null),(6,'炒洋葱',3,5,1),(7,'蒸蛋',2,6,1),(8,'别家菜',1,1,2)");
        db.update("insert into dish_ingredient values (1,5,10,2,1),(2,6,11,1,1),(3,7,12,2,1),(4,8,10,9,1)");
        agent=service();
    }

    private <T> T mapper(Class<T> type) {return session.getMapper(type);}

    private RecipeAgent service() { return service(null); }

    RecipeAgent service(RecipeRouter.Strategy strategy) {
        var dish=mapper(DishMapper.class);
        var md=mapper(MenuDishMapper.class);
        var cooking=mapper(CookingRecordMapper.class);
        var menu=new MenuService(md,dish,null,null,cooking);
        ReflectionTestUtils.setField(menu,"baseMapper",mapper(MenuMapper.class));
        menu.setDishGuard(new DishVisibilityGuard(dish));
        var ing=mapper(IngredientMapper.class);
        var dict=mapper(DictMapper.class);
        var log=mapper(StockLogMapper.class);
        var shop=new ShoppingService(mapper(ShoppingItemMapper.class),null,ing,dict,md,null,null,null,log);
        ReflectionTestUtils.setField(shop,"baseMapper",mapper(ShoppingListMapper.class));
        shop.setMenuService(menu);
        shop.setDayDependencies(new DayIngredientLookup(ing),new DayPurchaseUnits(dict),new DayPurchaseHistory(log));
        var shopping=new DayShopping(shop);
        var refs=new DayMenuReferences(mapper(MenuPrepStatusMapper.class),mapper(MenuInviteMapper.class),
                mapper(MenuJoinMapper.class),mapper(MenuActivityMapper.class),mapper(DayMenuUsageMapper.class));
        var menus=new DayMenus(menu,mapper(MenuMapper.class),md,refs,new DayCookbookReferences(cooking),
                new DayReviewReferences(mapper(ReviewMapper.class)),shopping);
        var members=new MemberService();
        ReflectionTestUtils.setField(members,"baseMapper",mapper(MemberMapper.class));
        var permissions=new MpPermissionService(mapper(MemberMapper.class));
        var answers=com.gudu.xsd.modules.dish.knowledge.DayAnswerFixture.create(ds);
        if (strategy==null) return new RecipeAgentConfiguration().dayAgent(ds,permissions,
                members,menus,shopping,answers,Clock.systemUTC());
        var gate=new RecipeGate(ds,permissions);
        var stock=new com.gudu.xsd.modules.pantry.application.DayStockSource(db);
        var source=new com.gudu.xsd.modules.mealplan.application.DaySource(
                new com.gudu.xsd.modules.dish.knowledge.DayRecipeSource(db),new DayMemberSource(members,db),stock,shopping);
        return new RecipeAgent(strategy,gate,new TaskMeter(ds),source,
                new DayActions(ds,gate,Clock.systemUTC(),source,menus,shopping),answers,stock);
    }

    @BeforeEach void seed() {
        TenantContextHolder.set(OWNER);
        for (String table:List.of("shopping_item","shopping_list","menu_dish","menu","sys_switch_log"))
            db.update("delete from "+table);
        db.update("update sys_switch set enabled=1");
        db.update("update ingredient_stock set level='NONE' where family_id=1 and ingredient_id=10");
        db.update("update dish set offline_at=null");
    }
    @AfterEach void cleanup() { TenantContextHolder.clear(); }

    private DayActions.Preview preview() {
        var q=new Request(date,3,Map.of("BREAKFAST",1,"LUNCH",1,"DINNER",1),10,15,Set.of(),
                Set.of(),false,List.of(5L,6L,7L,8L),Map.of(),null,Set.of(),List.of(3L));
        return agent.plan("day-"+(++serial),q,true).value();
    }
    private int count(String where) { return db.queryForObject("select count(*) from "+where,Integer.class); }

    @Test void dayAndPurchaseCanBeSavedAndUndoneIndependently() {
        var p=preview();
        assertEquals(Map.of("BREAKFAST",List.of(5L),"LUNCH",List.of(6L),"DINNER",List.of(7L)),p.plan().meals());
        assertEquals(0,count("menu")+count("shopping_list"));
        assertTrue(p.checked().isEmpty());
        var a=agent.actions();
        assertThrows(RuntimeException.class,()->a.confirm(p.shopping(),"empty"));
        var revised=a.select(p.shopping(),List.of(new DayShopping.Line(10L,new BigDecimal("2.5"),2L)));
        var saved=a.confirm(revised.shopping(),"buy");
        assertEquals(1,count("shopping_list where start_date='2027-01-04' and end_date='2027-01-04'"));
        assertEquals(1,count("shopping_item where ingredient_id=10 and purchase_unit_id=2 and purchase_amount=2.5 and family_id=1"));
        assertEquals(0,count("menu"));
        var menus=a.confirm(p.menu(),"save");
        assertEquals(3,count("menu where deleted=0 and family_id=1"));
        assertEquals(menus,service().actions().confirm(p.menu(),"save"));
        assertThrows(RuntimeException.class,()->a.confirm(p.menu(),"different"));
        var undone=a.undo(p.menu(),menus.undoTicket(),"undo");
        assertEquals(undone,a.undo(p.menu(),menus.undoTicket(),"undo"));
        assertEquals(0,count("menu where deleted=0"));
        assertEquals(1,count("shopping_item"));
        a.undo(revised.shopping(),saved.undoTicket(),"undo2");
        assertEquals(0,count("shopping_item"));
        assertEquals(0,count("shopping_list where deleted=0"));
    }

    @Test void changedInputsAndPermissionsRejectPendingWrites() {
        var a=agent.actions();
        var p=preview();
        TenantContextHolder.runAs(new TenantContext(1L,9L,3L,"OWNER"),
                ()->assertThrows(RuntimeException.class,()->a.confirm(p.menu(),"wrong")));
        db.update("update ingredient_stock set level='ENOUGH' where family_id=1 and ingredient_id=10");
        assertThrows(RuntimeException.class,()->a.confirm(p.menu(),"changed"));
        var v=preview();
        db.update("update dish set offline_at=current_timestamp where id=7");
        assertThrows(RuntimeException.class,()->a.confirm(v.menu(),"stale"));
        var n=preview();
        db.update("update sys_switch set enabled=0 where switch_key='agent.chat.enabled.mp'");
        assertThrows(RuntimeException.class,()->a.confirm(n.menu(),"closed"));
        db.update("insert into sys_switch_log(switch_key,enabled) values('agent.chat.enabled.mp',0)");
        db.update("update sys_switch set enabled=1");
        assertThrows(RuntimeException.class,()->a.confirm(n.menu(),"reopened"));
        assertEquals(0,count("menu")+count("shopping_item"));
    }

    @Test void editCancelAndConcurrentConfirm() throws Exception {
        var p=preview();
        var a=agent.actions();
        var changed=a.editMenu(p.menu(),2,Map.of("BREAKFAST",List.of(5L),"LUNCH",List.of(),"DINNER",List.of(7L)));
        assertThrows(RuntimeException.class,()->a.confirm(p.menu(),"superseded"));
        assertThrows(RuntimeException.class,()->a.select(p.shopping(),List.of()));
        a.cancel(changed.shopping());
        assertThrows(RuntimeException.class,()->a.confirm(changed.shopping(),"cancelled"));
        var pool=Executors.newFixedThreadPool(2);
        try {
            var start=new CyclicBarrier(2);
            Callable<DayActions.Result> call=()->{
                start.await(5,TimeUnit.SECONDS);
                return TenantContextHolder.callAs(OWNER,()->service().actions().confirm(changed.menu(),"same"));
            };
            var saved=pool.invokeAll(List.of(call,call));
            var first=saved.get(0).get();
            assertEquals(first,saved.get(1).get());
            assertEquals(2,count("menu where serving_count=2 and deleted=0"));
            db.update("update menu set name='他人编辑' where id=?",first.ids().get(1));
            assertThrows(RuntimeException.class,()->a.undo(changed.menu(),first.undoTicket(),"conflict"));
            assertEquals(2,count("menu where deleted=0"));
        } finally { pool.shutdownNow(); }
    }
@Test void previewWithoutReliableInventoryDoesNotCreateAnOrder() {
        db.update("update ingredient_stock set level='INVALID' where family_id=1 and ingredient_id=10");
        try {
            var p=preview();
            assertTrue(p.needs().stream().anyMatch(n->n.ingredientId()==10 && !n.selectable()
                    && n.stock().name().equals("UNAVAILABLE")));
            assertNull(p.shopping());
            assertEquals(3,agent.actions().confirm(p.menu(),"menu-only").ids().size());
            assertEquals(0,count("shopping_list"));
        } finally {
            db.update("update ingredient_stock set level='NONE' where family_id=1 and ingredient_id=10");
        }
    }

    @Test void rollbackAfterFirstMealAndRecover() {
        var p=preview();
        var a=agent.actions();
        db.execute("alter table menu_dish add constraint reject_lunch check (dish_id <> 6)");
        try {
            assertThrows(RuntimeException.class,()->a.confirm(p.menu(),"atomic"));
            assertEquals(0,count("menu")+count("menu_dish"));
            assertEquals("PENDING",a.status(p.menu()).state());
        } finally {
            db.execute("alter table menu_dish drop constraint reject_lunch");
        }
        assertEquals(3,a.confirm(p.menu(),"atomic").ids().size());
    }

    @Test void expiredActionsPurgePrivateDataButNotReceiptIds() {
        var p=preview();
        var a=agent.actions();
        var done=a.confirm(p.menu(),"done");
        db.update("update recipe_day_action set expires_ms=0 where task_id=?",p.menu().task());
        assertThrows(RuntimeException.class,()->a.undo(p.menu(),done.undoTicket(),"late"));
        assertThrows(RuntimeException.class,()->a.select(p.shopping(),List.of()));
        preview();
        assertEquals(0,count("recipe_day_action where task_id="+p.menu().task()
                +" and (payload is not null or result_data is not null or undo_ticket is not null)"));
        assertEquals(done.ids(),a.status(p.menu()).ids());
        assertNull(a.confirm(p.menu(),"done").undoTicket());
        assertEquals(3,count("menu where deleted=0"));
    }

    @Test void concurrentCancelAndSubmitHaveOneWinner() throws Exception {
        var p=preview();
        var pool=Executors.newFixedThreadPool(2);
        var start=new CyclicBarrier(2);
        try {
            List<Callable<String>> race=new ArrayList<>();
            for (boolean cancel:List.of(false,true)) race.add(()->{
                start.await(5,TimeUnit.SECONDS);
                return TenantContextHolder.callAs(OWNER,()->{
                    var a=service().actions();
                    try {
                        if (cancel) { a.cancel(p.menu()); return "CANCELLED"; }
                        return a.confirm(p.menu(),"race").state();
                    } catch (com.gudu.xsd.common.domain.DomainException rejected) { return "LOST"; }
                });
            });
            var results=pool.invokeAll(race,15,TimeUnit.SECONDS);
            var state=agent.actions().status(p.menu()).state();
            assertTrue(List.of("DONE","CANCELLED").contains(state));
            assertEquals(Set.of(state,"LOST"),Set.of(results.get(0).get(),results.get(1).get()));
            assertEquals("DONE".equals(state)?3:0,count("menu where deleted=0"));
        } finally { pool.shutdownNow(); }
    }

    @Test void appendNeverTargetsAnotherListAndUndoLeavesOriginal() {
        var a=agent.actions();
        var p=preview();
        var first=a.select(p.shopping(),List.of(new DayShopping.Line(10L,null,null)));
        long list=a.confirm(first.shopping(),"first").ids().get(0);
        var other=preview();
        assertTrue(other.needs().stream().anyMatch(n->n.ingredientId()==10 && n.selectable()
                && n.reason().contains("其他采购单")));
        var q=new Request(date,3,Map.of("DINNER",3),10,null,Set.of(),Set.of(),false,
                List.of(5L,6L,7L),Map.of(),list,Set.of(),List.of(3L));
        var next=agent.plan("append",q,true).value();
        assertTrue(next.needs().stream().anyMatch(n->n.ingredientId()==10 && !n.selectable()));
        assertThrows(RuntimeException.class,()->a.select(next.shopping(),List.of(new DayShopping.Line(10,null,null))));
        var add=a.select(next.shopping(),List.of(new DayShopping.Line(11L,null,null)));
        db.update("insert into shopping_list(family_id,name) values(1,'newest')");
        var saved=a.confirm(add.shopping(),"second");
        assertEquals(List.of(list),saved.ids());
        assertEquals(2,count("shopping_item where list_id="+list));
        a.undo(add.shopping(),saved.undoTicket(),"undo-append");
        assertEquals(1,count("shopping_item where ingredient_id=10 and list_id="+list));
        assertEquals(1,count("shopping_item"));
        assertEquals(2,count("shopping_list where deleted=0"));
    }

    @Test void roleAndMembershipAreRecheckedBeforeEffect() {
        var p=preview();
        db.update("update family_membership set role='MEMBER'");
        try {
            assertThrows(RuntimeException.class,()->agent.actions().confirm(p.menu(),"role"));
            assertThrows(RuntimeException.class,()->agent.actions().status(p.menu()));
        } finally { db.update("update family_membership set role='OWNER'"); }
        db.update("update account set status='DISABLED'");
        try {
            assertThrows(RuntimeException.class,()->agent.actions().confirm(p.menu(),"revoked"));
            assertEquals(0,count("menu"));
        } finally { db.update("update account set status='ACTIVE'"); }
    }
@Test void concurrentAppendsCannotDuplicateAnIngredient() throws Exception {
        var a=agent.actions();
        var original=a.select(preview().shopping(),List.of(new DayShopping.Line(10,null,null)));
        var list=a.confirm(original.shopping(),"first").ids().get(0);
        var q=new Request(date,1,Map.of("LUNCH",1),null,null,Set.of(),Set.of(),false,
                List.of(6L),Map.of(),list,Set.of(),List.of(3L));
        var pool=Executors.newFixedThreadPool(2);
        try {
            var start=new CyclicBarrier(2);
            var race=new ArrayList<Callable<Integer>>();
            for (int i=0;i<2;i++) {
                var ref=agent.plan("attempt-"+i,q,true).value().shopping();
                var picked=a.select(ref,List.of(new DayShopping.Line(11,null,null))).shopping();
                race.add(()->{
                    start.await(5,TimeUnit.SECONDS);
                    return TenantContextHolder.callAs(OWNER,()->{
                        try {service().actions().confirm(picked,"append");return 1;}
                        catch (com.gudu.xsd.common.domain.DomainException stale) {return 0;}
                    });
                });
            }
            var results=pool.invokeAll(race,20,TimeUnit.SECONDS);
            assertEquals(1,results.get(0).get()+results.get(1).get());
            assertEquals(1,count("shopping_item where ingredient_id=11 and list_id="+list));
            assertEquals(2,count("shopping_item"));
        } finally {pool.shutdownNow();}
    }

    @Test void switchClosedOrForeignMemberCannotCreateActions() {
        int before=count("recipe_task");
        db.update("update sys_switch set enabled=0 where switch_key='ai.mealplan.enabled.mp'");
        try {
            assertThrows(RuntimeException.class,this::preview);
            assertEquals(before,count("recipe_task"));
        } finally {db.update("update sys_switch set enabled=1");}
        var q=new Request(date,1,Map.of("DINNER",1),null,null,Set.of(),Set.of(),false,
                List.of(6L),Map.of(),null,Set.of(),List.of(777L));
        int old=count("recipe_day_action");
        assertThrows(RuntimeException.class,()->agent.plan("outsider",q,true));
        assertEquals(old,count("recipe_day_action"));
        assertEquals(0,count("menu")+count("shopping_item"));
    }
@Test void laterUsageBlocksWholeUndoEvenWhenOtherMealsAreUntouched() {
        var p=preview();
        var a=agent.actions();
        var done=a.confirm(p.menu(),"save");
        assertThrows(RuntimeException.class,()->a.undo(p.menu(),"incorrect","wrong-ticket"));
        db.update("insert into menu_cook_usage(family_id,menu_id) values(1,?)",done.ids().get(2));
        assertThrows(RuntimeException.class,()->a.undo(p.menu(),done.undoTicket(),"after-usage"));
        assertEquals(3,count("menu where deleted=0"));
        assertEquals(3,count("menu_dish"));
        var selected=a.select(p.shopping(),List.of(new DayShopping.Line(10,null,null),new DayShopping.Line(11,null,null)));
        var buy=a.confirm(selected.shopping(),"buy");
        db.update("insert into stock_log(family_id,ref_id,action) select 1,id,'purchase' from shopping_item where ingredient_id=11");
        assertThrows(RuntimeException.class,()->a.undo(selected.shopping(),buy.undoTicket(),"after-restock"));
        assertEquals("DONE",a.status(selected.shopping()).state());
        assertEquals(2,count("shopping_item"));
        assertEquals(1,count("shopping_list where deleted=0"));
    }
}
