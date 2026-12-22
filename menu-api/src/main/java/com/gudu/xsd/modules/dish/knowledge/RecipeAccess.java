package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;

import org.springframework.stereotype.Component;

/** 当前家庭同意、平台许可和索引放行互不替代。负数始终表示不可用。 */
@Component
class RecipeAccess {
    private final RecipeDatabase db;
    private final RecipeBudget budget;
    private final RecipeOptions options;
    private final FamilyRecipeConsentApi consent;

    RecipeAccess(
            RecipeDatabase db,
            RecipeBudget budget,
            FamilyRecipeConsentApi consent,
            RecipeOptions options) {
        this.options = options;
        this.db = db;
        this.budget = budget;
        this.consent = consent;
    }

    long activeVersion(Long family) {
        try {
            if (family == null)
                return budget.allowed(new RecipeBudget.Permit(RecipeBudget.Purpose.PUBLIC, 0))
                        ? 0
                        : -1;
            if (family <= 0
                    || !budget.allowed(
                            new RecipeBudget.Permit(RecipeBudget.Purpose.FAMILY, family)))
                return -1;
            long version = db.fresh(() -> consent.activeVersion(family));
            return version > 0 ? version : -1;
        } catch (RuntimeException unavailable) {
            return -1;
        }
    }

    boolean member(Long family, long account) {
        if (family == null || family <= 0 || account <= 0) return false;
        try {
            return db.fresh(
                    () ->
                            db.sql.queryForObject(
                                            """
select count(*) from family_membership m
join family f on f.id=m.family_id and f.status='ACTIVE'
join account a on a.id=m.account_id and a.status='ACTIVE' and a.deleted_at is null
where m.family_id=? and m.account_id=?
""",
                                            Integer.class,
                                            family,
                                            account)
                                    == 1);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    boolean released(Long family, long version) {
        if (version < 0 || activeVersion(family) != version) return false;
        try {
            return db.fresh(
                    () -> {
                        var ids =
                                db.sql.queryForList(
                                        """
select id from recipe_migration where status='RELEASED'
and space_id=? and consent_version=? and total>0 and round_no>=2
and (family_id=? or (family_id is null and ? is null))
""",
                                        String.class,
                                        Recipe.spaceV2(),
                                        version,
                                        family,
                                        family);
                        return ids.size() == 1 && options.approved(ids.get(0));
                    });
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
