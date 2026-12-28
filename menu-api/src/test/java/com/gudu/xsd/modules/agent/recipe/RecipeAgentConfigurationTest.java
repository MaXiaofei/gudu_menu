package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.modules.dish.knowledge.RecipeAnswers;
import com.gudu.xsd.modules.member.MemberService;
import com.gudu.xsd.modules.member.MpPermissionService;
import com.gudu.xsd.modules.menu.DayMenus;
import com.gudu.xsd.modules.shopping.DayShopping;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import javax.sql.DataSource;
import java.time.Clock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RecipeAgentConfigurationTest {
    @Test void noActivationOrSideEffectByDefault() {
        var context=new ApplicationContextRunner().withUserConfiguration(RecipeAgentConfiguration.class);
        context.run(c->assertThat(c).hasNotFailed().doesNotHaveBean(RecipeAgent.class).doesNotHaveBean(DayUndoGuard.class));
        context.withPropertyValues("gudu.recipe.day-agent=false")
                .run(c->assertThat(c).hasNotFailed().doesNotHaveBean(RecipeAgent.class).doesNotHaveBean(DayUndoGuard.class));
        var source=mock(DataSource.class);
        var answers=mock(RecipeAnswers.class);
        context.withPropertyValues("gudu.recipe.day-agent=true")
                .withInitializer(c->{
                    // These are prebuilt collaborator doubles. Bean post-processing them would
                    // also wire ORM fields inherited from their concrete service superclasses.
                    var beans=c.getBeanFactory();
                    beans.registerSingleton("dataSource",source);
                    beans.registerSingleton("members",mock(MemberService.class));
                    beans.registerSingleton("permissions",mock(MpPermissionService.class));
                    beans.registerSingleton("menus",mock(DayMenus.class));
                    beans.registerSingleton("shopping",mock(DayShopping.class));
                    beans.registerSingleton("answers",answers);
                    beans.registerSingleton("clock",Clock.systemUTC());
                })
                .run(c->assertThat(c).hasNotFailed().hasSingleBean(RecipeAgent.class)
                        .hasSingleBean(com.gudu.xsd.modules.menu.MenuService.EditListener.class)
                        .hasSingleBean(com.gudu.xsd.modules.shopping.ShoppingService.EditListener.class));
        verifyNoInteractions(source,answers);
    }
}
