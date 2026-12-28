package com.gudu.xsd.modules.agent.recipe;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.domain.DomainException;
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
    private MenuService manualMenu;
    private ShoppingService manualShopping;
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
                new FileSystemResource("sql/V109__recipe_route_eval.sql"),
                new FileSystemResource("sql/V110__recipe_day_undo_guard.sql"));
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
        var guard=new RecipeAgentConfiguration().dayUndoGuard(ds);
        menu.setEditListener(guard);
        shop.setEditListener(guard);
        manualMenu=menu;
        manualShopping=shop;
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
                members,menus,shopping,answers,Clock.systemUTC(),guard);
        var gate=new RecipeGate(ds,permissions);
        var stock=new com.gudu.xsd.modules.pantry.application.DayStockSource(db);
        var source=new com.gudu.xsd.modules.mealplan.application.DaySource(
                new com.gudu.xsd.modules.dish.knowledge.DayRecipeSource(db),new DayMemberSource(members,db),stock,shopping);
        return new RecipeAgent(strategy,gate,new TaskMeter(ds),source,
                new DayActions(ds,gate,Clock.systemUTC(),source,menus,shopping,guard),answers,stock);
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

    private DayActions.Preview constrained(Set<String> forbidden, Set<String> requirements, int minutes) {
        var q=new Request(date,2,Map.of("DINNER",1),minutes,null,forbidden,Set.of(),false,
                List.of(5L,6L),Map.of(),null,Set.of(),List.of(3L),requirements);
        return agent.plan("boundary-"+(++serial),q,true).value();
    }

    @Test void invalidDurationCannotCancelPartOfActualCookingTime() {
        db.update("update dish set prep_time=-10,cook_time=25 where id=5");
        try {
            var plan=constrained(Set.of(),Set.of(),20);
            assertEquals(List.of(6L),plan.plan().meals().get("DINNER"));
            db.update("update dish set prep_time=2147483647,cook_time=1 where id=5");
            assertEquals(List.of(6L),constrained(Set.of(),Set.of(),20).plan().meals().get("DINNER"));
            db.update("update dish set prep_time=0,cook_time=20 where id=5");
            assertEquals(List.of(5L),constrained(Set.of(),Set.of(),20).plan().meals().get("DINNER"));
        } finally {db.update("update dish set prep_time=2,cook_time=5 where id=5");}
    }

    @Test void blankFoodNameIsNotUsableEvidence() {
        db.update("update ingredient set name='  ' where id=10");
        try {
            var result=constrained(Set.of("杏仁"),Set.of(),20);
            assertEquals(List.of(6L),result.plan().meals().get("DINNER"));
            assertEquals(List.of(11L),result.needs().stream().map(n->n.ingredientId()).toList());
        } finally {db.update("update ingredient set name='山药' where id=10");}
    }

    @Test void onlyTypedLabelsCanEstablishHardConstraints() {
        db.update("insert into sys_dict(id,dict_group,name) values(45,'purchase_unit','少油'),(46,'tag','少油')");
        db.update("insert into dish_dict values(5,45,'tag'),(6,46,'tag')");
        try {
            var result=constrained(Set.of(),Set.of("少油"),20);
            assertEquals(List.of(6L),result.plan().meals().get("DINNER"));
            db.update("update dish_dict set rel_type='category' where dish_id=6");
            var missing=constrained(Set.of(),Set.of("少油"),20);
            assertTrue(missing.plan().sources().isEmpty());
            assertFalse(missing.plan().gaps().isEmpty());
            assertNull(missing.menu());
            assertNull(missing.shopping());
        } finally {
            db.update("delete from dish_dict where dict_id in (45,46)");
            db.update("delete from sys_dict where id in (45,46)");
        }
    }

    @Test void omittedIngredientInStepCanVetoButNeverAddAnItem() {
        db.update("insert into dish_step values(99,5,1,1,'拌入花生碎后盛出')");
        try {
            var result=constrained(Set.of("花生"),Set.of(),20);
            assertEquals(List.of(6L),result.plan().meals().get("DINNER"));
            assertEquals(List.of(11L),result.needs().stream().map(n->n.ingredientId()).toList());
            assertFalse(result.toString().contains("拌入花生碎"));
            db.update("update dish_step set text='倒入西红柿丁' where id=99");
            assertEquals(List.of(6L),constrained(Set.of("番茄"),Set.of(),20).plan().meals().get("DINNER"));
            db.update("update dish_step set text='加入洋　芋再翻炒' where id=99");
            assertEquals(List.of(6L),constrained(Set.of("马铃薯"),Set.of(),20).plan().meals().get("DINNER"));
            var ok=constrained(Set.of(),Set.of(),20);
            assertEquals(List.of(5L),ok.plan().meals().get("DINNER"));
            assertEquals(List.of(10L),ok.needs().stream().map(n->n.ingredientId()).toList());
        } finally {db.update("delete from dish_step where id=99");}
    }

    private void rejectChange(List<DayShopping.Line> lines) {
        var a=agent.actions();
        var selected=a.select(preview().shopping(),List.of(new DayShopping.Line(10,new BigDecimal("1.20"),2L)));
        var original=selected.shopping();
        var before=a.status(original);
        RuntimeException error=assertThrows(RuntimeException.class,()->a.select(original,lines));
        assertTrue(error instanceof com.gudu.xsd.common.BizException
                || error instanceof com.gudu.xsd.common.domain.DomainException,error.getClass().getName());
        assertEquals(before,a.status(original));
        assertEquals(0,count("shopping_item")+count("shopping_list"));
        a.confirm(original,"preserved");
        assertEquals(1,count("shopping_item where ingredient_id=10 and purchase_unit_id=2 and purchase_amount=1.20"));
    }

    @Test void invalidPurchaseAmountsDoNotReplaceThePreview() {
        assertAll(
                ()->rejectChange(List.of(new DayShopping.Line(10,new BigDecimal("1.001"),2L))),
                ()->{seed();rejectChange(List.of(new DayShopping.Line(10,new BigDecimal("100000000.00"),2L)));});
    }

    @Test void nonexistentOrWrongKindOfUnitDoesNotReplaceThePreview() {
        assertAll(
                ()->rejectChange(List.of(new DayShopping.Line(10,BigDecimal.ONE,999L))),
                ()->{seed();rejectChange(List.of(new DayShopping.Line(10,BigDecimal.ONE,1L)));});
    }

    @Test void nullLineIsRejectedAsABusinessError() {
        rejectChange(Collections.singletonList(null));
    }

    @Test void representableAmountAndConfirmationTimeUnitRecheck() {
        var a=agent.actions();
        var p=a.select(preview().shopping(),List.of(new DayShopping.Line(10,new BigDecimal("99999999.990"),2L)));
        db.update("update sys_dict set dict_group='unit' where id=2");
        try {
            assertThrows(RuntimeException.class,()->a.confirm(p.shopping(),"changed-unit"));
            assertEquals(0,count("shopping_list")+count("shopping_item"));
        } finally {db.update("update sys_dict set dict_group='purchase_unit' where id=2");}
        var revised=a.select(p.shopping(),List.of(new DayShopping.Line(10,new BigDecimal("1.200"),2L)));
        a.confirm(revised.shopping(),"valid");
        assertEquals(1,count("shopping_item where purchase_amount=1.20 and purchase_unit_id=2"));
    }

    @Test void pantryRequiresBothVisibleIngredientAndCurrentHouseholdStock() {
        db.update("insert into ingredient(id,name,family_id,deleted) values (31,'家庭原料',1,0),(32,'外部原料',2,0),(33,'已删除',1,1)");
        db.update("insert into ingredient_stock values (1,31,'LOW'),(1,32,'NONE'),(1,33,'ENOUGH'),(1,34,'LOW')");
        try {
            var query=List.of(10L,31L,32L,33L,34L,35L);
            var answer=agent.pantry("mixed-stock",query);
            assertEquals(Map.of(10L,"NONE",31L,"LOW"),answer.value());
            assertEquals(1,answer.stats().tools());
            assertEquals(0,answer.stats().generations()+answer.stats().embeddings()+answer.stats().reranks());
            db.update("update ingredient_stock set level='INVALID' where family_id=1 and ingredient_id=32");
            assertEquals(answer.value(),agent.pantry("hidden-error",query).value());
            db.update("update ingredient_stock set level='INVALID' where family_id=1 and ingredient_id=31");
            assertThrows(IllegalStateException.class,()->agent.pantry("real-error",query));
            assertEquals(0,count("shopping_item"));
        } finally {
            db.update("delete from ingredient_stock where ingredient_id between 31 and 34");
            db.update("delete from ingredient where id between 31 and 33");
        }
    }

    @Test void unitRenameBlocksStaleAppendUntilReselectedAndDoesNotAffectMenu() {
        var a=agent.actions();
        var initial=a.select(preview().shopping(),List.of(new DayShopping.Line(10L,null,null)));
        long list=a.confirm(initial.shopping(),"create-target").ids().get(0);
        var q=new Request(date,2,Map.of("DINNER",1),null,null,Set.of(),Set.of(),false,
                List.of(6L),Map.of(),list,Set.of(),List.of(3L));
        var p=agent.plan("target-units",q,true).value();
        var lines=List.of(new DayShopping.Line(11L,BigDecimal.ONE,2L));
        assertTrue(p.unitNames().isEmpty());
        var selection=a.select(p.shopping(),lines);
        assertEquals(Map.of(2L,"斤"),selection.unitNames());
        var selected=selection.shopping();
        db.update("update sys_dict set name='箱' where id=2");
        try {
            assertThrows(BizException.class,()->service().actions().confirm(selected,"old-unit"));
            assertEquals("PENDING",a.status(selected).state());
            assertEquals(1,count("shopping_item where list_id="+list));
            assertEquals(0,count("recipe_day_target where list_id="+list+" and revision<>0"));
            assertEquals(1,a.confirm(p.menu(),"independent").ids().size());
            var changed=a.select(selected,lines);
            assertEquals(Map.of(2L,"箱"),changed.unitNames());
            assertEquals(Map.of(2L,"斤"),selection.unitNames());
            a.confirm(changed.shopping(),"new-unit");
            assertEquals(1,count("shopping_item where ingredient_id=11 and purchase_amount=1 and purchase_unit_id=2 and list_id="+list));
        } finally {db.update("update sys_dict set name='斤' where id=2");}
    }

    @Test void blankPurchaseUnitPreservesExistingSelection() {
        var a=agent.actions();
        var lines=List.of(new DayShopping.Line(10L,BigDecimal.ONE,2L));
        var original=a.select(preview().shopping(),lines).shopping();
        db.update("insert into sys_dict(id,dict_group,name) values(49,'purchase_unit','　 ')");
        try {
            assertThrows(BizException.class,()->a.select(original,List.of(new DayShopping.Line(10L,BigDecimal.ONE,49L))));
            assertEquals("PENDING",a.status(original).state());
            assertEquals(0,count("shopping_item")+count("shopping_list"));
            db.update("update sys_dict set name='箱' where id=49");
            a.confirm(original,"unchanged");
            assertEquals(1,count("shopping_item where ingredient_id=10 and purchase_unit_id=2"));
        } finally {db.update("delete from sys_dict where id=49");}
    }

    private void editInTransaction(Runnable edit) {
        var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        tx.executeWithoutResult(status->edit.run());
    }

    @Test void noteChangedAndRestoredBlocksAllMealsAfterRestart() {
        var a=agent.actions();
        var p=preview();
        var saved=a.confirm(p.menu(),"save");
        long lunch=saved.ids().get(1);
        editInTransaction(()->assertTrue(manualMenu.updateDishNote(lunch,6L,"切细")));
        editInTransaction(()->assertTrue(manualMenu.updateDishNote(lunch,6L,null)));
        assertEquals(1,count("menu_dish where menu_id="+lunch+" and note is null"));
        assertThrows(DomainException.class,()->service().actions().undo(p.menu(),saved.undoTicket(),"unsafe"));
        assertEquals("DONE",a.status(p.menu()).state());
        assertEquals(3,count("menu where deleted=0"));
        assertEquals(3,count("menu_dish"));
        assertEquals("PENDING",a.status(p.shopping()).state());
    }

    @Test void purchaseChangedAndRestoredBlocksWholeUndo() {
        var a=agent.actions();
        var selected=a.select(preview().shopping(),List.of(new DayShopping.Line(10L,BigDecimal.ONE,2L),
                new DayShopping.Line(11L,null,null))).shopping();
        var saved=a.confirm(selected,"buy");
        long item=db.queryForObject("select id from shopping_item where ingredient_id=10",Long.class);
        editInTransaction(()->manualShopping.updatePurchase(item,BigDecimal.TEN,2L));
        assertEquals(1,count("shopping_item where purchase_amount=10"));
        editInTransaction(()->manualShopping.updatePurchase(item,BigDecimal.ONE,2L));
        assertEquals(1,count("shopping_item where purchase_amount=1"));
        assertThrows(DomainException.class,()->service().actions().undo(selected,saved.undoTicket(),"unsafe"));
        assertEquals("DONE",a.status(selected).state());
        assertEquals(2,count("shopping_item"));
        assertEquals(1,count("shopping_list where deleted=0"));
    }

    @Test void deletedManualAdditionStillProtectsNewList() {
        var a=agent.actions();
        var selected=a.select(preview().shopping(),List.of(new DayShopping.Line(10L,null,null))).shopping();
        var saved=a.confirm(selected,"buy");
        long list=saved.ids().get(0);
        editInTransaction(()->manualShopping.addItemCustom(list,"临时添加",null,null,null));
        long added=db.queryForObject("select id from shopping_item where custom_name='临时添加'",Long.class);
        editInTransaction(()->manualShopping.deleteItem(added));
        assertEquals(1,count("shopping_item"));
        assertThrows(DomainException.class,()->a.undo(selected,saved.undoTicket(),"after-use"));
        assertEquals(1,count("shopping_item"));
        assertEquals(1,count("shopping_list where deleted=0"));
    }

    @Test void committedEditWinsButRollbackAndEqualValuesPreserveUndo() {
        var a=agent.actions();
        var p=preview();
        var saved=a.confirm(p.menu(),"save");
        long lunch=saved.ids().get(1);
        assertThrows(IllegalStateException.class,()->editInTransaction(()->{
            assertTrue(manualMenu.updateDishNote(lunch,6L,"切细"));
            throw new IllegalStateException("rollback");
        }));
        editInTransaction(()->assertTrue(manualMenu.updateDishNote(lunch,6L,"  ")));
        assertEquals("UNDONE",a.undo(p.menu(),saved.undoTicket(),"undo").state());
        var selected=a.select(p.shopping(),List.of(new DayShopping.Line(10L,BigDecimal.ONE,2L))).shopping();
        var buy=a.confirm(selected,"buy");
        long item=db.queryForObject("select id from shopping_item",Long.class);
        editInTransaction(()->manualShopping.updatePurchase(item,new BigDecimal("1.00"),2L));
        assertEquals("UNDONE",a.undo(selected,buy.undoTicket(),"undo-buy").state());
        assertEquals(0,count("shopping_item")+count("menu where deleted=0"));
    }

    @Test void editOfOriginalItemCannotInvalidateUnrelatedAppendUndo() {
        var a=agent.actions();
        var first=a.select(preview().shopping(),List.of(new DayShopping.Line(10L,BigDecimal.ONE,2L))).shopping();
        var saved=a.confirm(first,"first");
        long list=saved.ids().get(0);
        long original=db.queryForObject("select id from shopping_item",Long.class);
        var q=new Request(date,1,Map.of("LUNCH",1),null,null,Set.of(),Set.of(),false,
                List.of(6L),Map.of(),list,Set.of(),List.of(3L));
        var added=a.select(agent.plan("add-on",q,true).value().shopping(),List.of(new DayShopping.Line(11L,null,null))).shopping();
        var receipt=a.confirm(added,"second");
        editInTransaction(()->manualShopping.updatePurchase(original,BigDecimal.TEN,2L));
        assertEquals("UNDONE",a.undo(added,receipt.undoTicket(),"undo-second").state());
        assertEquals(1,count("shopping_item where id="+original+" and purchase_amount=10"));
        assertEquals(1,count("shopping_item"));
        editInTransaction(()->manualShopping.updatePurchase(original,BigDecimal.ONE,2L));
        assertThrows(DomainException.class,()->a.undo(first,saved.undoTicket(),"undo-first"));
        assertEquals(1,count("shopping_list where deleted=0"));
    }

    @Test void temporaryDishAndMissingGuardCannotAuthorizeWholeMenuUndo() {
        var a=agent.actions();
        var p=preview();
        var saved=a.confirm(p.menu(),"save");
        long breakfast=saved.ids().get(0);
        long task=p.menu().task();
        String guards="recipe_day_undo_guard where family_id=1 and object_kind='MENU' and task_id="+task;
        assertEquals(3,count(guards));
        db.update("insert into recipe_day_undo_guard(family_id,object_kind,object_id,task_id,expires_ms) values(2,'MENU',?,?,?)",
                breakfast,task,saved.expires());
        try {
            editInTransaction(()->assertEquals(List.of(6L),manualMenu.addDishes(breakfast,List.of(6L),3L)));
            editInTransaction(()->assertTrue(manualMenu.removeDish(breakfast,6L)));
            assertEquals(2,count(guards));
            assertThrows(DomainException.class,()->a.undo(p.menu(),saved.undoTicket(),"after-add"));
            assertEquals(2,count(guards));
            assertEquals(1,count("recipe_day_undo_guard where family_id=2 and object_id="+breakfast));
            assertEquals(3,count("menu where deleted=0"));
            assertEquals(3,count("menu_dish"));
        } finally {db.update("delete from recipe_day_undo_guard where family_id=2");}
    }

    @Test void missingOrExpiredGuardFailsClosedAndIsCleanedWithinFamily() {
        var p=preview();
        var a=agent.actions();
        var saved=a.confirm(p.menu(),"save");
        db.update("update recipe_day_undo_guard set expires_ms=0 where family_id=1 and task_id=?",p.menu().task());
        db.update("insert into recipe_day_undo_guard values(2,'MENU',10,4,0)");
        try {
            assertThrows(DomainException.class,()->a.undo(p.menu(),saved.undoTicket(),"expired"));
            preview();
            assertEquals(0,count("recipe_day_undo_guard where family_id=1 and task_id="+p.menu().task()));
            assertEquals(1,count("recipe_day_undo_guard where family_id=2 and expires_ms=0"));
            assertThrows(DomainException.class,()->a.undo(p.menu(),saved.undoTicket(),"missing"));
            assertEquals("DONE",a.status(p.menu()).state());
            assertEquals(3,count("menu where deleted=0"));
        } finally {db.update("delete from recipe_day_undo_guard where family_id=2");}
    }

    @Test void oldPayloadWithQuantityButNoUnitEvidenceRequiresFreshSelection() {
        var a=agent.actions();
        var p=preview();
        var lines=List.of(new DayShopping.Line(10L,BigDecimal.ONE,2L));
        var ref=a.select(p.shopping(),lines).shopping();
        String filter=" where family_id=1 and task_id=? and action_kind='SHOPPING'";
        String raw=db.queryForObject("select payload from recipe_day_action"+filter,String.class,ref.task());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        try {
            var old=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(raw);
            assertNotNull(old.remove("unitNames"));
            db.update("update recipe_day_action set payload=?"+filter,old.toString(),ref.task());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {fail(invalid);}
        assertThrows(BizException.class,()->a.confirm(ref,"old"));
        assertEquals(0,count("shopping_item")+count("shopping_list"));
        assertEquals("DONE",a.confirm(a.select(ref,lines).shopping(),"new").state());
        assertEquals(1,count("shopping_item"));
    }

    @Test void undoCannotOvertakeAnEditThatAlreadyHoldsTheMeal() throws Exception {
        var p=preview();
        var saved=agent.actions().confirm(p.menu(),"save-for-edit");
        var observer=service().actions();
        var editor=manualMenu;
        var entered=new CountDownLatch(1);
        var pool=Executors.newSingleThreadExecutor();
        try {
            var tx=new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
            var attempt=tx.execute(status->{
                assertTrue(editor.updateDishNote(saved.ids().get(0),5L,"切块"));
                var concurrent=pool.submit(()->TenantContextHolder.callAs(OWNER,()->{
                    entered.countDown();
                    return assertThrows(DomainException.class,
                            ()->observer.undo(p.menu(),saved.undoTicket(),"concurrent-undo"));
                }));
                try {
                    assertTrue(entered.await(5,TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    fail(ex);
                }
                assertTrue(editor.updateDishNote(saved.ids().get(0),5L,null));
                return concurrent;
            });
            assertNotNull(attempt);
            assertNotNull(attempt.get(15,TimeUnit.SECONDS));
            assertEquals("DONE",observer.status(p.menu()).state());
            assertEquals(3,count("menu where deleted=0"));
            assertEquals(3,count("menu_dish where note is null"));
        } finally {pool.shutdownNow();}
    }

    @Test void rollbackRestoresListProtectionAndOriginalItems() {
        var a=agent.actions();
        var ref=a.select(preview().shopping(),List.of(new DayShopping.Line(10L,null,null))).shopping();
        var saved=a.confirm(ref,"new-list");
        long id=saved.ids().get(0);
        String filter="recipe_day_undo_guard where family_id=1 and task_id="+ref.task();
        assertEquals(2,count(filter));
        assertThrows(IllegalStateException.class,()->editInTransaction(()->{
            manualShopping.renameList(id,"明天采购");
            assertEquals(1,count(filter));
            throw new IllegalStateException("rollback");
        }));
        assertEquals(2,count(filter));
        assertEquals("UNDONE",a.undo(ref,saved.undoTicket(),"safe").state());
        assertEquals(0,count(filter));
        assertEquals(0,count("shopping_item")+count("shopping_list where deleted=0"));
    }
}
