package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.List;

class RecipeV2Test {
    Recipe sample(Long family, String last) {
        return new Recipe(
                7,
                family,
                "番茄炒蛋",
                1,
                15,
                List.of("私有标签"),
                List.of(new Recipe.Food(2, "鸡蛋", "2", "个", List.of())),
                List.of(
                        new Recipe.Step(1, 1, "洗净"), new Recipe.Step(2, 2, "切块"),
                        new Recipe.Step(3, 3, "加油"), new Recipe.Step(4, 4, last)));
    }

    @Test
    void scopesAndLastStepAreDistinct() {
        Recipe a = sample(1L, "不要加3克盐");
        assertNotEquals(a.digestV2(1), a.digestV2(2));
        assertNotEquals(a.digestV2(1), sample(2L, "不要加3克盐").digestV2(1));
        assertNotEquals(a.digestV2(1), sample(1L, "加入3克盐").digestV2(1));
        assertTrue(a.chunksV2(1).stream().noneMatch(c -> c.text().contains("私有标签")));
        assertTrue(a.chunksV2(1).stream().anyMatch(c -> c.text().contains("不要加3克盐")));
        assertNotEquals(a.chunksV2(1).get(0).key(), a.chunksV2(2).get(0).key());
        assertThrows(IllegalArgumentException.class, () -> a.chunksV2(0));
    }

    @Test
    void longLastAndBlankSteps() {
        String raw = "不要加3克盐。".repeat(200);
        Recipe a = sample(null, raw);
        var spans =
                a.chunksV2(0).stream()
                        .flatMap(c -> c.spans().stream())
                        .filter(s -> s.position() == 3)
                        .toList();
        assertTrue(spans.size() > 1);
        assertEquals(raw.length(), spans.get(spans.size() - 1).end());
        Recipe empty = sample(null, " ");
        assertTrue(
                empty.chunksV2(0).stream()
                        .flatMap(c -> c.spans().stream())
                        .noneMatch(s -> s.position() == 3));
    }

    @Test
    void removedMemberCannotReceiveLatePublicCandidates() {
        var lookup = new RecipeLookup(null, null, null, null, null, null);
        var access = org.mockito.Mockito.mock(RecipeAccess.class);
        lookup.setAccess(access);
        var identity = new com.gudu.xsd.common.tenant.TenantContext(71L, 3L, null, "MEMBER");
        org.mockito.Mockito.when(access.member(71L, 3L)).thenReturn(true, false);
        com.gudu.xsd.common.tenant.TenantContextHolder.runAs(
                identity,
                () -> {
                    assertTrue(lookup.identityValid(identity));
                    assertFalse(lookup.identityValid(identity));
                    assertFalse(lookup.identityValid(null));
                });
    }
}
