package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;
import com.gudu.xsd.modules.member.AdminChecker;

import org.junit.jupiter.api.*;

import java.util.*;

class RecipeMigrationTest extends KnowledgeFixture {
    RecipeIndex index = mock(RecipeIndex.class);
    RecipeWorker worker = mock(RecipeWorker.class);
    AdminChecker admins = mock(AdminChecker.class);
    FamilyRecipeConsentApi consent = mock(FamilyRecipeConsentApi.class);
    RecipeMigration api;

    @BeforeEach
    void setup() {
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                        new org.springframework.core.io.FileSystemResource(
                                "sql/V104__recipe_migration.sql"))
                .execute(ds);
        when(admins.isAdmin(1L)).thenReturn(true);
        when(index.databaseIdentity()).thenReturn("local");
        when(index.snapshot(anyLong())).thenReturn(new RecipeIndex.Snapshot(null, Map.of()));
        when(worker.acquire()).thenReturn("owner");
        when(worker.renew("owner")).thenReturn(true);
        options.capacityIdentity = "local";
        options.businessIdentity = db.identity();
        options.capacityFree = 1_000_000_000;
        options.businessFree = 1_000_000_000;
        options.capacityExpires = Long.MAX_VALUE;
        api =
                new RecipeMigration(
                        db,
                        state,
                        catalog,
                        index,
                        budget,
                        options,
                        mock(RecipeAccess.class),
                        consent,
                        admins,
                        clock,
                        worker,
                        gateway);
    }

    @Test
    void releaseAllowlistIsExplicitAndFailsClosed() {
        String first = "11111111-1111-1111-1111-111111111111";
        String second = "22222222-2222-2222-2222-222222222222";
        options.releaseBatch = first + ", " + second;
        assertTrue(options.approved(first));
        assertTrue(options.approved(second));
        options.releaseBatch = first + ",invalid";
        assertFalse(options.approved(first));
        options.releaseBatch = "";
        assertFalse(options.approved(first));
    }

    @Test
    void onlyVerifiedAndInvalidatedItemsCanFinish() {
        assertTrue(RecipeMigration.finished(2, 1, 1, 0, 0, 0));
        assertFalse(RecipeMigration.finished(2, 1, 0, 0, 0, 0));
        assertFalse(RecipeMigration.finished(2, 1, 0, 0, 1, 0));
        assertFalse(RecipeMigration.finished(0, 0, 0, 0, 0, 0));
    }

    @Test
    void confirmationRejectsChangedSourceAndDoesNotSend() {
        String id = api.scopes(1).get(0);
        var plan = api.plan(1, id);
        assertEquals(true, plan.get("complete"));
        String token = (String) plan.get("token");
        int attempts = ((Number) plan.get("maxAttempts")).intValue();
        long nano = ((Number) plan.get("maxNano")).longValue();
        db.sql.update("update dish set name='修改' where id=42");
        assertThrows(
                IllegalArgumentException.class, () -> api.confirm(1, id, token, attempts, nano));
        verifyNoInteractions(client);
    }

    @Test
    void confirmationIsBoundToOperatorAndExactBudget() {
        String id = api.scopes(1).get(0);
        var plan = api.plan(1, id);
        String token = (String) plan.get("token");
        int attempts = ((Number) plan.get("maxAttempts")).intValue();
        long nano = ((Number) plan.get("maxNano")).longValue();
        assertThrows(
                IllegalArgumentException.class,
                () -> api.confirm(1, id, token, attempts + 1, nano));
        assertThrows(
                IllegalArgumentException.class,
                () -> api.confirm(1, id, token, attempts, nano + 1));
        assertEquals("RUNNING", api.confirm(1, id, token, attempts, nano).get("status"));
        assertEquals("RUNNING", api.confirm(1, id, token, attempts, nano).get("status"));
        verifyNoInteractions(client);
    }

    @Test
    void priceAndNewScopeChangesInvalidateConfirmation() {
        String id = api.scopes(1).get(0);
        var plan = api.plan(1, id);
        String token = (String) plan.get("token");
        int attempts = ((Number) plan.get("maxAttempts")).intValue();
        long nano = ((Number) plan.get("maxNano")).longValue();
        options.rate++;
        assertThrows(
                IllegalArgumentException.class, () -> api.confirm(1, id, token, attempts, nano));
        options.rate--;
        db.sql.update("insert into dish(id,name,family_id) values(41,'新增',null)");
        assertThrows(
                IllegalArgumentException.class, () -> api.confirm(1, id, token, attempts, nano));
        verifyNoInteractions(client);
    }

    @Test
    void aNewBatchSupersedesAnOldCompleteAndReleaseRechecksEvidence() {
        String old = api.scopes(1).get(0);
        var first = api.plan(1, old);
        api.confirm(
                1,
                old,
                (String) first.get("token"),
                ((Number) first.get("maxAttempts")).intValue(),
                ((Number) first.get("maxNano")).longValue());
        db.sql.update("update recipe_migration set status='COMPLETE',round_no=2 where id=?", old);
        String next = api.scopes(1).get(0);
        var second = api.plan(1, next);
        api.confirm(
                1,
                next,
                (String) second.get("token"),
                ((Number) second.get("maxAttempts")).intValue(),
                ((Number) second.get("maxNano")).longValue());
        options.releaseBatch = old;
        assertThrows(IllegalArgumentException.class, () -> api.release(1, old));
        db.sql.update("update recipe_migration set status='COMPLETE',round_no=2 where id=?", next);
        options.releaseBatch = next;
        assertThrows(IllegalArgumentException.class, () -> api.release(1, next));
        verifyNoInteractions(client);
    }

    @Test
    void catchUpRequiresThePreviouslyVerifiedManifestAndActiveRevision() {
        String batch = api.scopes(1).get(0);
        api.plan(1, batch);
        Recipe old =
                com.gudu.xsd.common.tenant.TenantContextHolder.callAsSystem(
                        () -> catalog.maintenance(42));
        Map<String, String> inputs = new HashMap<>();
        for (var c : old.chunksV2(0)) inputs.put(c.key(), Recipe.inputHashV2(c.text(), null, 0));
        var snapshot =
                new RecipeIndex.Snapshot(
                        new RecipeIndex.Mark(
                                1, old.digestV2(0), Recipe.spaceV2(), inputs.size(), null, 0),
                        inputs);
        var revision = new RecipeState.Revision(42, 2, 1, old.digest(), "PENDING");
        db.sql.update(
                "update recipe_migration_item set status='VERIFIED' where batch_id=? and"
                    + " dish_id=42",
                batch);
        db.sql.update("update dish set name='改版' where id=42");
        Recipe changed =
                com.gudu.xsd.common.tenant.TenantContextHolder.callAsSystem(
                        () -> catalog.maintenance(42));
        assertTrue(api.known(changed, 0, snapshot, revision));
        assertFalse(api.known(changed, 0, new RecipeIndex.Snapshot(null, Map.of()), revision));
        var altered = new HashMap<>(inputs);
        altered.put(altered.keySet().iterator().next(), "corrupt");
        assertFalse(
                api.known(
                        changed, 0, new RecipeIndex.Snapshot(snapshot.mark(), altered), revision));
        db.sql.update("update recipe_migration_item set status='PENDING' where batch_id=?", batch);
        assertFalse(api.known(changed, 0, snapshot, revision));
    }

    @Test
    void noCapacityEvidenceCannotConfirm() {
        options.capacityExpires = 0;
        var plan = api.plan(1, api.scopes(1).get(0));
        assertFalse(plan.containsKey("token"));
        verifyNoInteractions(client);
    }
}
