package com.gudu.xsd.modules.agent.application.notebook;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.contentsecurity.application.ContentSecurityAppService;
import com.gudu.xsd.modules.dict.DictService;
import com.gudu.xsd.modules.dish.*;
import com.gudu.xsd.modules.dish.application.RecipeWriteSwitchPolicy;
import com.gudu.xsd.modules.featureswitch.application.FeatureSwitchAppService;
import com.gudu.xsd.modules.featureswitch.domain.model.*;
import com.gudu.xsd.modules.nutrition.Ingredient;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 第四期回归用例，断言期望的安全行为。 */
class NotebookReviewTest {
    RecipeNotebookTest env;
    @BeforeEach void open() { env = new RecipeNotebookTest(); env.setup(); }
    @AfterEach void close() { env.close(); }

    @Test void familyDoesNotMeanSavedPersonally() {
        var id = env.book.propose("x","不吃香菜",true).id();
        TenantContextHolder.set(env.owner);
        env.book.decide(id,1,true);
        TenantContextHolder.set(env.alice);
        assertThat(env.book.list(RecipeNotebook.Kind.PERSONAL,0,10,false)).isEmpty();
        assertThat(env.book.advise("我不吃香菜",MemoryAdvice.Audience.SELF).candidate().status()).isEqualTo("NEW");
        var candidate = env.book.advise("我不吃香菜",MemoryAdvice.Audience.SELF).candidate();
        env.book.remember("mine",candidate.category(),candidate.text(),true);
        env.book.delete(RecipeNotebook.Kind.FAMILY,id,2);
        assertThat(env.book.advise("我不吃香菜",MemoryAdvice.Audience.SELF).candidate().status())
                .isEqualTo("DUPLICATE");
    }

    @Test void oldDraftNeedsExplicitEditBeforeSave() throws Exception {
        long id = env.book.create("old",true,"黄瓜",List.of()).id();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var old = mapper.valueToTree(env.book.draft(id));
        ((com.fasterxml.jackson.databind.node.ObjectNode)old).remove("ingredientIds");
        env.db.update("update recipe_creation_draft set body=? where id=?",old.toString(),id);
        assertThatThrownBy(() -> env.book.saveDish(id,1,()->{},value -> {throw new AssertionError();}))
                .isInstanceOf(RecipeNotebook.IngredientChanged.class).hasMessageContaining("旧草稿");
        env.book.edit(id,1,env.book.draft(id));
        assertThat(env.book.saveDish(id,2,()->{},value -> 43L)).isEqualTo(43L);
    }

    @Test void sameNameNewIdNeedsFreshRevision() {
        long id = env.book.create("same",true,"黄瓜",List.of()).id();
        var changed = new Ingredient();
        changed.setName("黄瓜"); changed.setEdible(1); changed.setId(8L);
        when(env.catalog.findPublicByNameOrAlias("黄瓜")).thenReturn(changed);
        assertThatThrownBy(() -> env.book.saveDish(id,1,()->{},value -> {throw new AssertionError();}))
                .isInstanceOf(IllegalArgumentException.class);
        env.book.edit(id,1,env.book.draft(id));
        assertThat(env.book.saveDish(id,2,()->{},value -> {
            assertThat(value.ingredientIds().get(0)).isEqualTo(8L);
            return 42L;
        })).isEqualTo(42);
    }

    @Test void mappingDriftRequiresNewConfirmation() {
        long d = env.book.create("x",true,"黄瓜",List.of("黄瓜")).id();
        Ingredient changed = new Ingredient();
        changed.setName("苦瓜");
        changed.setEdible(1);
        changed.setId(8L);
        when(env.catalog.findPublicByNameOrAlias("黄瓜")).thenReturn(changed);
        var writes = new ArrayList<String>();
        try {
            env.book.saveDish(d,1,()->{},value -> {writes.addAll(value.ingredients()); return 42L;});
        } catch (IllegalArgumentException rejected) { /* 允许安全拒绝 */ }
        assertThat(writes).isEmpty();
    }

    @Test void suspensionDuringModerationPreventsInsert() {
        var switches = mock(FeatureSwitchAppService.class);
        var enabled = new AtomicBoolean(true);
        when(switches.isEnabled(FeatureKey.RECIPE_WRITE,Platform.MP)).thenAnswer(inv -> enabled.get());
        var security = mock(ContentSecurityAppService.class);
        doAnswer(inv -> { enabled.set(false); return null; }).when(security).assertUserText(any(),any(String[].class));
        var dict = mock(DictService.class);
        when(dict.idsByName("unit","根")).thenReturn(Set.of(5L));
        var food = new Ingredient();
        food.setId(4L); food.setName("黄瓜"); food.setEdible(1);
        when(env.catalog.findPublicByNameOrAlias("黄瓜")).thenReturn(food);
        when(env.permissions.hasPermission(11L,"dish.create")).thenReturn(true);
        var dishes = mock(DishService.class);
        doAnswer(inv -> {
            var dish = inv.getArgument(0,DishSaveDTO.class).getDish();
            dish.setId(12L); dish.setFamilyId(1L); return null;
        }).when(dishes).saveFull(any());
        var writer = new NotebookDishWriter(dishes,env.catalog,dict,env.permissions,
                new RecipeWriteSwitchPolicy(switches),security);
        try { writer.save("黄瓜",List.of("黄瓜:1根"),List.of("洗净切片")); }
        catch (com.gudu.xsd.common.BizException denied) { /* 关闭后应拒绝 */ }
        assertThat(enabled.get()).isFalse();
        verify(dishes,never()).saveFull(any());
    }
}
