package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.modules.mealplan.application.DayPlanner;
import com.gudu.xsd.modules.mealplan.application.DayPlanner.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** The oracle uses explicit ingredients, durations and original amounts only. */
class DayPlannerTest {
    private final DayPlanner planner = new DayPlanner();
    private final LocalDate date=LocalDate.of(2027,1,7);
    private final Food yam=new Food(4,"淮山",BigDecimal.valueOf(120),"克",List.of("山药"));
    private Recipe dish(long id,Integer minutes,Food f,String... labels) {
        return new Recipe(id,"合成菜"+id,minutes,List.of(labels),List.of(f),"rev"+id);
    }
    private Snapshot snap(List<Recipe> dishes,Member... people) {
        return new Snapshot(dishes,Map.of(),List.of(people),null,List.of(),true);
    }
    private Request request(LocalDate when,int people,Integer total,Set<String> hard) {
        return new Request(when,people,Map.of("BREAKFAST",2),12,total,Set.of(),Set.of(),
                false,List.of(),Map.of(),null,Set.of(),List.of(),hard);
    }
    @Test void dateAndServingBoundaries() {
        var s=snap(List.of(dish(1,12,yam),dish(2,8,yam)));
        for (int n:List.of(1,20)) {
            var p=planner.plan(request(date,n,20,Set.of()),s);
            assertEquals(List.of(1L,2L),p.meals().get("BREAKFAST"));
            assertEquals(n,p.people());
            assertTrue(p.gaps().isEmpty());
        }
        for (int n:List.of(0,21))
            assertThrows(IllegalArgumentException.class,()->planner.plan(request(date,n,20,Set.of()),s));
        assertThrows(IllegalArgumentException.class,()->planner.plan(request(null,1,20,Set.of()),s));
    }

    @Test void independentDishAndSerialTimeBudgets() {
        var s=snap(List.of(dish(1,13,yam),dish(2,null,yam),dish(3,12,yam),dish(4,8,yam)));
        var p=planner.plan(request(date,1,19,Set.of()),s);
        assertEquals(List.of(3L),p.meals().get("BREAKFAST"));
        assertFalse(p.gaps().isEmpty());
        assertEquals(List.of(3L,4L),planner.plan(request(date,1,20,Set.of()),s).meals().get("BREAKFAST"));
    }

    @Test void restrictionsCannotBeInferredFromLooseOrNegatedTags() {
        var s=snap(List.of(dish(1,10,yam,"不少油","不宜辅食"),dish(2,10,yam,"低脂"),
                dish(3,8,yam,"少油"),dish(4,8,yam,"宝宝辅食")));
        for (var entry:Map.of("少油",3L,"低脂",2L,"辅食",4L).entrySet()) {
            var p=planner.plan(request(date,1,null,Set.of(entry.getKey())),s);
            assertEquals(List.of(entry.getValue()),p.meals().get("BREAKFAST"));
        }
        var q=request(date,1,null,Set.of());
        for (var member:List.of(new Member(9,Set.of("山药"),Set.of(),null),
                new Member(9,Set.of(),Set.of(),1800),new Member(9,Set.of(),Set.of("高血脂"),null))) {
            var result=planner.plan(q,snap(s.recipes(),member));
            assertTrue(result.sources().isEmpty());
            assertFalse(result.gaps().isEmpty());
        }
        assertFalse(planner.plan(q,s).sources().isEmpty());
    }

    @Test void combineOnlySameUnitsWithExactOriginalQuantities() {
        for (Food extra:List.of(new Food(4,"淮山",BigDecimal.valueOf(50),"克"),
                new Food(4,"淮山",null,"少许"),new Food(4,"淮山",BigDecimal.ONE,"段"))) {
            var ds=List.of(dish(1,4,yam),dish(2,5,extra));
            var plan=new Plan(date,20,Map.of("BREAKFAST",List.of(1L),"DINNER",List.of(2L)),List.of(),ds);
            var item=planner.needs(plan,snap(ds)).get(0);
            assertEquals(2,item.origins().size());
            assertEquals(List.of("BREAKFAST","DINNER"),item.origins().stream().map(Origin::meal).toList());
            assertEquals("克".equals(extra.unit())?BigDecimal.valueOf(170):null,item.quantity());
            assertFalse(item.selected());
        }
    }

    @Test void unavailableNeverMeansEmptyAndAmbiguityNeverAutoSelects() {
        var ds=List.of(dish(1,4,yam));
        var p=new Plan(date,1,Map.of("DINNER",List.of(1L)),List.of(),ds);
        for (var level:List.of(Stock.NONE,Stock.LOW,Stock.ENOUGH)) {
            var items=planner.needs(p,new Snapshot(ds,Map.of(4L,level),List.of(),null,List.of(),true));
            if (level==Stock.ENOUGH) assertTrue(items.isEmpty());
            else {
                assertEquals(level,items.get(0).stock());
                assertTrue(items.get(0).selectable());
                assertFalse(items.get(0).selected());
            }
        }
        assertEquals(Stock.UNKNOWN,planner.needs(p,snap(ds)).get(0).stock());
        var down=planner.needs(p,new Snapshot(ds,Map.of(),List.of(),null,List.of(),false)).get(0);
        assertEquals(Stock.UNAVAILABLE,down.stock());
        assertFalse(down.selectable());
        for (var old:List.of(new Existing(10,4L,null,0,null,null),new Existing(11,null,"淮山",0,null,null),
                new Existing(12,null,"山药",null,null,null),new Existing(13,4L,null,null,null,null))) {
            var existing=planner.needs(p,new Snapshot(ds,Map.of(),List.of(),7L,List.of(old),true)).get(0);
            assertFalse(existing.selectable());
        }
    }
}
