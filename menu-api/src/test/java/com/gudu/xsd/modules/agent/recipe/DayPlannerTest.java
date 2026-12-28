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

    @Test void fuzzyWordsNeverBecomeNumericalTotalsEvenWithPositivePlaceholders() {
        for (String word : List.of("少许", "适量", "一小把", "一点点", "少量", "若干", "一点", " 适量　")) {
            var original = new Food(4, "山药", BigDecimal.ONE, word);
            var ds = List.of(dish(1, 8, original), dish(2, 8, original));
            var day = new Plan(date, 2, Map.of("BREAKFAST", List.of(1L), "LUNCH", List.of(2L)), List.of(), ds);
            var need = planner.needs(day, snap(ds)).get(0);
            assertNull(need.quantity(), word);
            assertNull(need.unit(), word);
            assertEquals(2, need.origins().size());
            assertTrue(need.origins().stream().allMatch(o -> word.equals(o.unit()) && BigDecimal.ONE.equals(o.amount())));
        }
    }

    @Test void restrictionMatchesEmbeddedSpellingsAcrossRecipeFields() {
        var q = new Request(date, 2, Map.of("DINNER", 6), null, null, Set.of("花生", "番茄", "PINE"),
                Set.of(), false, List.of(), Map.of(), null, Set.of(), List.of());
        var dishes = List.of(
                dish(1, 5, new Food(8, "花　生碎", BigDecimal.ONE, "勺")),
                dish(2, 5, new Food(9, "配料", BigDecimal.ONE, "个", List.of("熟西红柿片"))),
                new Recipe(3, "西 红柿浓汤", 6, List.of(), List.of(yam), "3"),
                dish(4, 5, yam, "西红柿风味"),
                dish(5, 5, new Food(10, "Pi ne nuts", BigDecimal.ONE, "颗")),
                dish(6, 5, yam));
        assertEquals(List.of(6L), planner.plan(q, snap(dishes)).meals().get("DINNER"));
        var family = new Member(7, Set.of("洋芋"), Set.of(), null);
        var memberDishes = List.of(dish(1, 6, new Food(5, "小马铃薯块", BigDecimal.ONE, "个")), dish(2, 8, yam));
        assertEquals(List.of(2L), planner.plan(request(date, 2, null, Set.of()), snap(memberDishes, family))
                .meals().get("BREAKFAST"));
    }

    private Request timedDinner(int count, int minutes, Map<String, List<Long>> explicit) {
        return new Request(date, 2, Map.of("DINNER", count), null, minutes, Set.of(), Set.of(), false,
                List.of(), explicit, null, Set.of("酸甜"), List.of());
    }

    @Test void feasibleDishCountTakesPriorityOverTasteWithoutReplacingAnExplicitChoice() {
        var available = snap(List.of(dish(1, 15, yam, "酸甜"), dish(2, 10, yam), dish(3, 10, yam), dish(4, null, yam)));
        var two = planner.plan(timedDinner(2, 20, Map.of()), available);
        assertEquals(List.of(2L, 3L), two.meals().get("DINNER"));
        assertTrue(two.gaps().isEmpty());
        var partial = planner.plan(timedDinner(3, 20, Map.of()), available);
        assertEquals(List.of(2L, 3L), partial.meals().get("DINNER"));
        assertTrue(partial.gaps().stream().anyMatch(g -> g.contains("缺 1 道")));
        assertEquals(List.of(1L, 2L), planner.plan(timedDinner(2, 25, Map.of()), available).meals().get("DINNER"));
        var explicit = Map.of("DINNER", List.of(1L));
        assertEquals(explicit, planner.plan(timedDinner(2, 20, explicit), available).meals());
        assertTrue(planner.plan(timedDinner(2, 20, Map.of("DINNER", List.of())), available).sources().isEmpty());
    }

    @Test void mealLookaheadDoesNotOverflowOrStealExplicitDinner() {
        var ds = snap(List.of(dish(1, Integer.MAX_VALUE, yam), dish(2, 10, yam), dish(3, 10, yam), dish(4, 8, yam)));
        var q = new Request(date, 1, Map.of("BREAKFAST", 2, "DINNER", 1), null, Integer.MAX_VALUE, Set.of(),
                Set.of(), false, List.of(), Map.of("DINNER", List.of(4L)), null, Set.of(), List.of());
        assertEquals(Map.of("BREAKFAST", List.of(2L, 3L), "DINNER", List.of(4L)), planner.plan(q, ds).meals());
    }
}
