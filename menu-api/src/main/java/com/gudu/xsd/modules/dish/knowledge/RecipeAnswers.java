package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContext;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.featureswitch.application.MiniRecipeGate;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.BooleanSupplier;

/** 只读菜谱问答。当前请求的身份来自租户上下文，调用方不能指定家庭或传入证据。 */
@Service
public class RecipeAnswers {
    public enum Status {
        ANSWERED, PARTIAL, MISSING, CLARIFY, UNAVAILABLE, PAUSED
    }

    public record Request(String task, Long dishId, String dishName, String question) {
        @Override
        public String toString() {
            return "RecipeAnswers.Request[已隐藏]";
        }
    }

    public record Item(Status status, String text, RecipeLookup.Evidence evidence) {}

    public record Result(Status status, List<Item> items) {
        public Result {
            items = List.copyOf(items);
        }
    }

    record Candidate(int step, String text) {}

    /** 仅供隔离合成演练。正式入口不装配选择器。 */
    interface Picker {
        List<Integer> choose(String task, String action, List<Candidate> candidates, BooleanSupplier valid);
    }

    /** 隔离语义评测专用。每次请求仅一个动作，允许等义原文和无依据拒答。 */
    interface SemanticPicker extends Picker {}

    private record Snapshot(Status status, Recipe recipe) {
        Snapshot(Status status) {
            this(status, null);
        }
    }

    private final RecipeDatabase db;
    private final RecipeCatalog catalog;
    private final RecipeAccess access;
    private final RecipeOptions options;

    RecipeAnswers(RecipeDatabase db, RecipeCatalog catalog, RecipeAccess access, RecipeOptions options) {
        this.db = db;
        this.catalog = catalog;
        this.access = access;
        this.options = options;
    }

    public Result answer(Request request) {
        return answer(request, null);
    }

    Result answer(Request request, Picker picker) {
        var identity = TenantContextHolder.get();
        try {
            var before = snapshot(identity, request);
            if (before.recipe() == null) return new Result(before.status(), List.of());
            Recipe recipe = before.recipe();
            BooleanSupplier valid = () -> before.equals(snapshot(identity, request));
            var items = RecipeQuestions.answer(recipe, request.question(), picker instanceof SemanticPicker,
                    (action, candidates) -> {
                if (picker == null || !options.isolated || recipe.family() != null || !valid.getAsBoolean())
                    return List.of();
                return picker.choose(request.task(), action, List.copyOf(candidates), valid);
            });
            // 丢弃整份旧答案。即使只有一个字段失效，也不得拼接两个版本。
            var after = snapshot(identity, request);
            if (!before.equals(after)) {
                return new Result(after.recipe() == null ? after.status() : Status.UNAVAILABLE, List.of());
            }
            return new Result(overall(items), items);
        } catch (RuntimeException unavailable) {
            // 不记录原文、模型回复或底层数据库错误，读取故障不得当成没有记录。
            return new Result(Status.UNAVAILABLE, List.of());
        }
    }

    private Snapshot snapshot(TenantContext identity, Request request) {
        if (identity == null || !identity.equals(TenantContextHolder.get()) || TenantContextHolder.isSystem()
                || identity.familyId() == null || identity.accountId() == null
                || !access.member(identity.familyId(), identity.accountId())) {
            return new Snapshot(Status.UNAVAILABLE);
        }
        return db.fresh(() -> {
            if (!MiniRecipeGate.enabled(db.sql)) return new Snapshot(Status.PAUSED);
            if (request == null || request.task() == null || request.task().isBlank()
                    || request.task().length() > 128 || request.question() == null
                    || request.question().isBlank() || request.question().length() > 256
                    || request.dishName() != null && request.dishName().length() > 128)
                return new Snapshot(Status.CLARIFY);
            String name = Recipe.clean(request.dishName());
            Long id = request.dishId();
            if (id == null) {
                if (name.isEmpty()) return new Snapshot(Status.CLARIFY);
                var matches = catalog.matchingTitles(name);
                if (matches.isEmpty()) return new Snapshot(Status.MISSING);
                if (matches.size() > 1) return new Snapshot(Status.CLARIFY);
                id = matches.get(0);
            }
            if (id <= 0) return new Snapshot(Status.CLARIFY);
            Recipe recipe = catalog.visible(List.of(id)).get(id);
            if (recipe == null) return new Snapshot(Status.MISSING);
            if (!name.isEmpty() && !name.equals(Recipe.clean(recipe.name())))
                return new Snapshot(Status.CLARIFY);
            return new Snapshot(Status.ANSWERED, recipe);
        });
    }

    private static Status overall(List<Item> items) {
        if (items.isEmpty()) return Status.CLARIFY;
        if (items.stream().allMatch(i -> i.status() == Status.ANSWERED)) return Status.ANSWERED;
        if (items.stream().anyMatch(i -> i.status() == Status.ANSWERED || i.status() == Status.PARTIAL))
            return Status.PARTIAL;
        return items.stream().anyMatch(i -> i.status() == Status.CLARIFY) ? Status.CLARIFY : Status.MISSING;
    }
}
