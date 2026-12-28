package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.modules.dish.knowledge.DayRecipeSource;
import com.gudu.xsd.modules.dish.knowledge.RecipeAnswers;
import com.gudu.xsd.modules.mealplan.application.DaySource;
import com.gudu.xsd.modules.member.DayMemberSource;
import com.gudu.xsd.modules.member.MemberService;
import com.gudu.xsd.modules.member.MpPermissionService;
import com.gudu.xsd.modules.menu.DayMenus;
import com.gudu.xsd.modules.pantry.application.DayStockSource;
import com.gudu.xsd.modules.shopping.DayShopping;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import javax.sql.DataSource;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="gudu.recipe.day-agent",havingValue="true",matchIfMissing=false)
class RecipeAgentConfiguration {
    @Bean
    DayUndoGuard dayUndoGuard(@Qualifier("dataSource") DataSource ds) {
        return new DayUndoGuard(ds);
    }

    @Bean
    RecipeAgent dayAgent(@Qualifier("dataSource") DataSource ds, MpPermissionService permissions,
                         MemberService members, DayMenus menus, DayShopping shopping,
                         RecipeAnswers answers, Clock clock, DayUndoGuard guard) {
        var jdbc=new JdbcTemplate(ds);
        var gate=new RecipeGate(ds,permissions);
        var stock=new DayStockSource(jdbc);
        var source=new DaySource(new DayRecipeSource(jdbc),new DayMemberSource(members,jdbc),stock,shopping);
        var actions=new DayActions(ds,gate,clock,source,menus,shopping,guard);
        return new RecipeAgent(RecipeRouter.Strategy.DEMAND,gate,new TaskMeter(ds),source,actions,answers,stock);
    }
}
