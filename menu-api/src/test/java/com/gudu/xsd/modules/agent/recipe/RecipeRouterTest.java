package com.gudu.xsd.modules.agent.recipe;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.agent.recipe.RecipeRouter.*;
import static com.gudu.xsd.modules.agent.recipe.RecipeRouter.Role.*;

class RecipeRouterTest {
    private final RecipeRouter router = new RecipeRouter();

    @Test void modelCannotDropGoalsOrBreakDependencies() {
        for (List<Role> unsafe : List.of(List.of(SEARCH),List.of(PLAN, STOCK),
                List.of(SEARCH, PLAN, PLAN, STOCK),List.of(REVIEW),List.of(SEARCH,STOCK,PLAN),
                List.of(SEARCH,PLAN,VERIFY,STOCK))) {
            assertThrows(IllegalArgumentException.class, () -> router.run(
                new Request(Strategy.DEMAND, Kind.COMBINED, "排餐并核库存", unsafe),
                (r,g,t) -> fail("非法计划执行了角色")));
        }
    }

    @Test void differentPathsAndStopAtFailure() {
        for (Strategy s : Strategy.values()) {
            var seen = new ArrayList<Role>();
            var result = router.run(new Request(s, Kind.COMBINED, "三餐和采购", List.of()),
                    (role,goal,history) -> {
                        seen.add(role);
                        return new Step(role==PLAN ? Status.FAILED : Status.CONTINUE, null);
                    });
            assertFalse(result.satisfied());
            assertEquals(s==Strategy.SINGLE ? List.of(PLAN) : List.of(SEARCH,PLAN),seen);
            var direct = router.run(new Request(s,Kind.DIRECT,"盐多少克",List.of()),
                    (role,goal,trace) -> new Step(Status.SATISFIED,null));
            assertEquals(List.of(SEARCH),direct.trace().stream().map(Trace::role).toList());
        }
    }
@Test void demandCannotSkipTwoDependenciesOrContinuePastSatisfaction() {
        var request=new Request(Strategy.DEMAND,Kind.PLANNING,"排午餐",List.of());
        var skipped=router.run(request,(role,goal,trace)->new Step(Status.SKIP,null));
        assertEquals("NO_PROGRESS",skipped.reason());
        assertFalse(skipped.satisfied());
        assertEquals(2,skipped.trace().size());
        var result=router.run(request,(role,goal,trace)->new Step(
                role==PLAN?Status.SATISFIED:Status.CONTINUE,null));
        assertEquals(List.of(SEARCH,PLAN),result.trace().stream().map(Trace::role).toList());
    }
}
