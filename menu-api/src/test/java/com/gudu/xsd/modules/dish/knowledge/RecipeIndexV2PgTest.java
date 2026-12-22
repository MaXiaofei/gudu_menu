package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.*;

@EnabledIfEnvironmentVariable(
        named = "GUDU_LOCAL_RECIPE_PG",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/gudu_recipe_eval")
class RecipeIndexV2PgTest {
    JdbcTemplate pg;
    String schema;
    RecipeIndex index;

    @BeforeEach
    void setup() {
        var source =
                new DriverManagerDataSource(
                        System.getenv("GUDU_LOCAL_RECIPE_PG"),
                        "gudutest",
                        System.getenv("GUDU_LOCAL_RECIPE_TEST_PASSWORD"));
        pg = new JdbcTemplate(source);
        schema = "fixture_" + UUID.randomUUID().toString().replace("-", "");
        pg.execute("create schema " + schema);
        source.setUrl(source.getUrl() + "?currentSchema=" + schema + ",public");
        for (String table : List.of("recipe_watermark", "recipe_chunk"))
            pg.execute("create table " + table + " (like public." + table + " including all)");
        index = new RecipeIndex(pg);
    }

    @AfterEach
    void close() {
        pg.execute("drop schema " + schema + " cascade");
    }

    @Test
    void scopeAndWatermarkAreCheckedBeforeReplacement() {
        Recipe r =
                new Recipe(
                        5,
                        71L,
                        "炒蛋",
                        1,
                        10,
                        List.of(),
                        List.of(),
                        List.of(new Recipe.Step(1, 1, "加油")));
        float[] vector = new float[Recipe.DIM];
        vector[0] = 1;
        var entries = r.chunksV2(2).stream().map(c -> new RecipeIndex.Entry(c, vector)).toList();
        var empty = index.snapshot(5);
        index.replace(5, 3, r.digestV2(2), r, 2, entries, empty, () -> true);
        var current = index.snapshot(5);
        assertTrue(index.matches(current, r, 2, 3));
        assertTrue(index.nearestV2(vector, 72L, 2, false, null, null, 5, 0).isEmpty());
        assertTrue(index.nearestV2(vector, 71L, 1, false, null, null, 5, 0).isEmpty());
        assertFalse(index.nearestV2(vector, 71L, 2, false, null, null, 5, 0).isEmpty());
        assertThrows(
                CloudVectors.Failure.class,
                () -> index.replace(5, 4, r.digestV2(2), r, 2, entries, empty, () -> true));
        assertEquals(current, index.snapshot(5));
        index.delete(5, 4, current, () -> true);
        assertTrue(index.nearestV2(vector, 71L, 2, false, null, null, 5, 0).isEmpty());
        assertThrows(
                CloudVectors.Failure.class,
                () -> index.delete(5, 3, index.snapshot(5), () -> true));
    }

    @Test
    void unknownSpaceAndForeignScopeCannotBeOverwritten() {
        var a =
                new Recipe(
                        6,
                        71L,
                        "蒸蛋",
                        1,
                        10,
                        List.of(),
                        List.of(),
                        List.of(new Recipe.Step(1, 1, "蒸熟")));
        var b =
                new Recipe(
                        6,
                        72L,
                        "蒸蛋",
                        1,
                        10,
                        List.of(),
                        List.of(),
                        List.of(new Recipe.Step(1, 1, "蒸熟")));
        float[] v = new float[Recipe.DIM];
        v[0] = 1;
        var rows = a.chunksV2(1).stream().map(c -> new RecipeIndex.Entry(c, v)).toList();
        index.replace(6, 1, a.digestV2(1), a, 1, rows, index.snapshot(6), () -> true);
        var foreign = b.chunksV2(1).stream().map(c -> new RecipeIndex.Entry(c, v)).toList();
        var snap = index.snapshot(6);
        assertThrows(
                CloudVectors.Failure.class,
                () -> index.replace(6, 2, b.digestV2(1), b, 1, foreign, snap, () -> true));
        pg.update("update recipe_watermark set space_id='unknown' where dish_id=6");
        pg.update("update recipe_chunk set space_id='unknown' where dish_id=6");
        var unknown = index.snapshot(6);
        assertThrows(CloudVectors.Failure.class, () -> index.delete(6, 2, unknown, () -> true));
        assertThrows(
                CloudVectors.Failure.class,
                () -> index.replace(6, 2, b.digestV2(1), b, 1, foreign, unknown, () -> true));
        assertEquals(unknown, index.snapshot(6));
    }
}
