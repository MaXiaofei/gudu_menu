package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.RecipeBudget.*;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.common.web.ClientSource;

import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.*;
import java.util.regex.Pattern;

@Service
public class RecipeLookup {
    public enum Status {
        FOUND,
        CANDIDATES_ONLY,
        CLARIFY,
        MISSING,
        UNAVAILABLE
    }

    public record Evidence(
            long dishId, String digest, String field, String value, List<Recipe.Span> spans) {}

    public record Result(Status status, List<Evidence> evidence) {}

    /** 相似度只能产生找菜候选。引用原文必须有独立、可复查的证据。 */
    public record Match(Recipe recipe, double score, Optional<Evidence> evidence) {
        private Match(Recipe recipe, double score, Evidence evidence) {
            this(recipe, score, Optional.of(evidence));
        }

        private boolean direct(String query) {
            return evidence.map(
                            e ->
                                    switch (e.field()) {
                                        case "name" -> Recipe.clean(e.value()).equals(query);
                                        case "step" -> true;
                                        default -> e.field().startsWith("ingredient/");
                                    })
                    .orElse(false);
        }
    }

    private final RecipeCatalog catalog;
    private final RecipeState state;
    private final RecipeIndex index;
    private final RecipeBudget budget;
    private final CloudVectors vectors;
    private final RecipeOptions options;
    private RecipeAccess access;

    @org.springframework.beans.factory.annotation.Autowired
    void setAccess(RecipeAccess access) {
        this.access = access;
    }

    RecipeLookup(
            RecipeCatalog catalog,
            RecipeState state,
            RecipeIndex index,
            RecipeBudget budget,
            CloudVectors vectors,
            RecipeOptions options) {
        this.catalog = catalog;
        this.state = state;
        this.index = index;
        this.budget = budget;
        this.vectors = vectors;
        this.options = options;
    }

    /** 字段和步骤始终读授权原件，精确数量不从相似度或文本切片推断。 */
    public Result facts(long id, String ingredient, Integer step) {
        try {
            Recipe r = catalog.visible(List.of(id)).get(id);
            if (r == null) return new Result(Status.MISSING, List.of());
            Result result = extract(r, ingredient, step);
            Recipe current = catalog.visible(List.of(id)).get(id);
            return r.equals(current) ? result : new Result(Status.MISSING, List.of());
        } catch (RuntimeException e) {
            return new Result(Status.UNAVAILABLE, List.of());
        }
    }

    public Result factsByName(String name, String ingredient, Integer step) {
        String q = Recipe.clean(name);
        if (q.isEmpty()) return new Result(Status.CLARIFY, List.of());
        try {
            Long match = null;
            long cursor = 0;
            while (true) {
                List<Long> ids = catalog.page(cursor, 32, null, null, q);
                for (Recipe recipe : catalog.visible(ids).values()) {
                    if (!Recipe.clean(recipe.name()).equals(q)) continue;
                    if (match != null) return new Result(Status.CLARIFY, List.of());
                    match = recipe.id();
                }
                if (ids.size() < 32) break;
                cursor = ids.get(ids.size() - 1);
            }
            if (match == null) return new Result(Status.MISSING, List.of());
            var result = facts(match, ingredient, step);
            var current = catalog.visible(List.of(match)).get(match);
            return current != null
                            && Recipe.clean(current.name()).equals(q)
                            && result.evidence().stream()
                                    .allMatch(e -> current.digest().equals(e.digest()))
                    ? result
                    : new Result(Status.MISSING, List.of());
        } catch (RuntimeException e) {
            return new Result(Status.UNAVAILABLE, List.of());
        }
    }

    static Result extract(Recipe r, String ingredient, Integer step) {
        List<Evidence> facts = new ArrayList<>();
        if (ingredient != null && !ingredient.isBlank()) {
            List<Recipe.Food> selected =
                    r.foods().stream().filter(f -> f.matches(Recipe.clean(ingredient))).toList();
            if (selected.size() > 1) return new Result(Status.CLARIFY, List.of());
            if (selected.size() == 1) {
                var food = selected.get(0);
                facts.add(
                        new Evidence(
                                r.id(),
                                r.digest(),
                                "ingredient/" + food.id(),
                                food.quantity(),
                                List.of()));
            }
        }
        if (step != null && step >= 1 && step <= r.steps().size()) {
            int pos = step - 1;
            var s = r.steps().get(pos);
            if (r.steps().stream().filter(a -> a.order() == s.order() && a.seq() == s.seq()).count()
                    > 1) return new Result(Status.CLARIFY, List.copyOf(facts));
            if (s.raw() != null && !s.raw().isBlank())
                facts.add(
                        new Evidence(
                                r.id(),
                                r.digest(),
                                "step/" + step,
                                s.raw(),
                                List.of(new Recipe.Span(pos, 0, s.raw().length()))));
        }
        return new Result(facts.isEmpty() ? Status.MISSING : Status.FOUND, List.copyOf(facts));
    }

    private boolean online() {
        return options.read
                && !options.isolated
                && options.ready()
                && !TenantContextHolder.isSystem()
                && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                && ClientSource.isMiniProgram(a.getRequest().getHeader(ClientSource.HEADER));
    }

    boolean identityValid(com.gudu.xsd.common.tenant.TenantContext identity) {
        if (!Objects.equals(identity, TenantContextHolder.current().orElse(null))) return false;
        return identity == null
                || identity.familyId() == null
                || identity.accountId() != null
                        && (access == null
                                ? catalog != null
                                        && Objects.equals(catalog.family(), identity.familyId())
                                : access.member(identity.familyId(), identity.accountId()));
    }

    private boolean eligible(Long family, long version) {
        if (!online() || access == null || !Objects.equals(family, catalog.family())) return false;
        var ctx = TenantContextHolder.current().orElse(null);
        if (ctx != null
                && ctx.familyId() != null
                && (!Objects.equals(ctx.familyId(), family)
                        || ctx.accountId() == null
                        || !access.member(family, ctx.accountId()))) return false;
        return family == null
                || access.activeVersion(family) == version
                        && access.released(family, version)
                        && budget.allowed(new Permit(Purpose.FAMILY, family));
    }

    public float[] profile(long id) {
        try {
            if (!online()) return null;
            Recipe r = catalog.visible(List.of(id)).get(id);
            // 家庭单菜画像不得外发。
            if (r == null
                    || r.family() != null
                    || access == null
                    || !access.released(null, 0)
                    || !budget.allowed(Permit.dish(r))) return null;
            return vectors.embed(
                    r.chunks().get(0).text(),
                    Permit.dish(r),
                    () ->
                            online()
                                    && access.released(null, 0)
                                    && budget.allowed(Permit.dish(r))
                                    && r.equals(catalog.visible(List.of(id)).get(id)),
                    new CloudVectors.Usage(Long.MAX_VALUE));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public List<Match> search(String raw, int limit, Integer difficulty, Integer minutes) {
        return find(raw, limit, difficulty, minutes).matches();
    }

    public record Search(Status status, List<Match> matches) {
        public List<Evidence> verifiedEvidence() {
            return matches.stream().flatMap(m -> m.evidence().stream()).toList();
        }
    }

    public Search find(String raw, int limit, Integer difficulty, Integer minutes) {
        String q = Recipe.clean(raw);
        if (q.isEmpty() || Recipe.bytes(q) > Recipe.MAX_BYTES)
            return new Search(Status.CLARIFY, List.of());
        var identity = TenantContextHolder.current().orElse(null);
        boolean unavailable = false;
        int k = limit <= 0 ? 10 : Math.min(limit, 200);
        try {
            var selection = new Selection(q, k);
            if (selection.term.isBlank()) return new Search(Status.CLARIFY, List.of());
            long after = 0;
            // 每次仅在授权范围内读一页，保留前 k 条，不把所有菜谱或向量装入内存。
            while (true) {
                var ids = catalog.page(after, 32, difficulty, minutes, selection.term);
                if (ids.isEmpty()) break;
                catalog.visible(ids).values().forEach(selection::add);
                if (ids.size() < 32) break;
                after = ids.get(ids.size() - 1);
            }
            Long semanticEpoch = null;
            if (online() && selection.needsCandidates()) {
                try {
                    semanticEpoch = budget.shutdownEpoch();
                    semantic(q, k, difficulty, minutes, selection, semanticEpoch);
                } catch (RuntimeException ignored) {
                    unavailable = true;
                }
            }
            if (!Objects.equals(identity, TenantContextHolder.current().orElse(null)))
                return new Search(Status.MISSING, List.of());
            var visible = catalog.visible(selection.best.keySet());
            selection
                    .best
                    .entrySet()
                    .removeIf(
                            e -> {
                                var m = e.getValue();
                                if (m.evidence().isPresent()) return false;
                                var r = m.recipe();
                                if (!identityValid(identity)
                                        || access == null
                                        || !online()
                                        || !budget.allowed(new Permit(Purpose.QUERY, 0)))
                                    return true;
                                long v = r.family() == null ? 0 : access.activeVersion(r.family());
                                var rev = state.get(r.id());
                                return v < 0
                                        || !access.released(r.family(), v)
                                        || !budget.allowed(Permit.dish(r))
                                        || r.family() != null
                                                && !Objects.equals(catalog.family(), r.family())
                                        || rev == null
                                        || !rev.current(r)
                                        || !index.matches(
                                                index.snapshot(r.id()), r, v, rev.active());
                            });
            if (!Objects.equals(identity, TenantContextHolder.current().orElse(null)))
                return new Search(Status.MISSING, List.of());
            if (!identityValid(identity)) return new Search(Status.MISSING, List.of());
            // 保留可直接核对的原文，丢弃分页期间关停过的语义候选。
            if (semanticEpoch != null && !budget.sameEpoch(semanticEpoch)) {
                selection.best.values().removeIf(match -> match.evidence().isEmpty());
                unavailable = true;
            }
            return selection.finish(visible, unavailable);
        } catch (RuntimeException e) {
            return new Search(Status.UNAVAILABLE, List.of());
        }
    }

    private static final Comparator<Match> ORDER =
            Comparator.comparing((Match m) -> m.evidence().isEmpty())
                    .thenComparing(Comparator.comparingDouble(Match::score).reversed())
                    .thenComparingLong(m -> m.recipe().id());

    /** 只接收已授权的快照。隔离评测也走相同的问法解析、证据优先级和返回前复核。 */
    static final class Selection {
        private static final Pattern ACTION =
                Pattern.compile("^(?:哪道菜|哪些菜|什么菜)(?:的)?(?:最后一步|最后|收尾时)(?:需要|要|是)?(.*?)[？?]?$");
        private static final Pattern LAST =
                Pattern.compile("^(.*?)(?:的?最后一步(?:怎么做|是什么)?|怎么收尾|如何收尾)[？?]?$");
        private static final List<Pattern> FOOD =
                List.of(
                        Pattern.compile("^用(.+?)能做什么菜[？?]?$"),
                        Pattern.compile("^有哪些菜会用到(.+?)[？?]?$"),
                        Pattern.compile("^想用(.+?)做点菜[？?]?$"));

        private enum Intent {
            GENERAL,
            FOOD,
            ACTION,
            LAST
        }

        private final Intent intent;
        private final int limit;
        private final String term;
        private final Map<Long, Match> best = new HashMap<>();
        private boolean ambiguous;
        private boolean named;
        private Long matchedFood;

        Selection(String query, int limit) {
            this.limit = limit;
            var action = ACTION.matcher(query);
            if (action.matches()) {
                intent = Intent.ACTION;
                term = action.group(1).trim();
                return;
            }
            var last = LAST.matcher(query);
            if (last.matches()) {
                intent = Intent.LAST;
                term = last.group(1).trim();
                return;
            }
            for (var pattern : FOOD) {
                var food = pattern.matcher(query);
                if (food.matches()) {
                    intent = Intent.FOOD;
                    term = food.group(1).trim();
                    return;
                }
            }
            intent = Intent.GENERAL;
            term = query;
        }

        void add(Recipe r) {
            if (term.isBlank()) return;
            Match m;
            if (intent == Intent.LAST || intent == Intent.ACTION) {
                if (intent == Intent.LAST) {
                    if (!Recipe.clean(r.name()).equals(term)) return;
                    // 即使结果上限为 1，也必须继续检查后续页是否有同名菜。
                    if (named) {
                        ambiguous = true;
                        return;
                    }
                    named = true;
                }
                int n = r.steps().size();
                while (n > 0 && Recipe.clean(r.steps().get(n - 1).raw()).isBlank()) n--;
                if (n == 0) return;
                if (intent == Intent.ACTION && !matchesAction(r.steps().get(n - 1).raw(), term))
                    return;
                var answer = extract(r, null, n);
                if (answer.status() == Status.CLARIFY) ambiguous = true;
                if (answer.status() != Status.FOUND) return;
                m = new Match(r, 1.0, answer.evidence().get(0));
            } else {
                var food = checkIdentity(r);
                if (food != null) {
                    m = ingredient(r, food);
                } else {
                    if (intent == Intent.FOOD || ambiguous) return;
                    m = otherLiteral(r, term);
                }
            }
            if (m != null) best.put(r.id(), m);
            if (best.size() > limit * 2) trim();
        }

        // 只比较当前授权范围内的食材主键。结果截断或跨页不应掩盖歧义。
        Recipe.Food checkIdentity(Recipe r) {
            if (intent != Intent.FOOD && intent != Intent.GENERAL) return null;
            Recipe.Food selected = null;
            for (var f : r.foods()) {
                if (!f.matches(term)) continue;
                if (selected != null || matchedFood != null && matchedFood != f.id())
                    ambiguous = true;
                selected = f;
                matchedFood = f.id();
            }
            return selected;
        }

        private void trim() {
            best.values().stream()
                    .sorted(ORDER)
                    .skip(limit)
                    .map(m -> m.recipe().id())
                    .toList()
                    .forEach(best::remove);
        }

        boolean needsCandidates() {
            trim();
            return !ambiguous
                    && intent == Intent.GENERAL
                    && best.values().stream().noneMatch(m -> m.direct(term));
        }

        void candidate(Recipe recipe, double score) {
            best.putIfAbsent(recipe.id(), new Match(recipe, score, Optional.empty()));
        }

        Search finish(Map<Long, Recipe> verified, boolean unavailable) {
            if (ambiguous || term.isBlank()) return new Search(Status.CLARIFY, List.of());
            var result =
                    best.values().stream()
                            .filter(m -> m.recipe().equals(verified.get(m.recipe().id())))
                            .sorted(ORDER)
                            .limit(limit)
                            .toList();
            if (result.isEmpty())
                return new Search(unavailable ? Status.UNAVAILABLE : Status.MISSING, List.of());
            boolean grounded = result.stream().anyMatch(m -> m.evidence().isPresent());
            return new Search(grounded ? Status.FOUND : Status.CANDIDATES_ONLY, result);
        }
    }

    private static Match ingredient(Recipe r, Recipe.Food f) {
        return new Match(
                r,
                0.93,
                new Evidence(r.id(), r.digest(), "ingredient/" + f.id(), f.name(), List.of()));
    }

    // 仅允许完整动作。含否定或条件的原文仍可按菜名或步号原样读取。
    private static final Pattern QUALIFIED =
            Pattern.compile("不|勿|别|禁止|严禁|无需|无须|避免|切忌|可选|可以|若|如果|除非|视情况|否则|才可|以免|取决于");

    private static boolean matchesAction(String raw, String term) {
        String step = Recipe.clean(raw);
        if (QUALIFIED.matcher(step).find()) return false;
        return Arrays.stream(step.split("[，,。；;！!？?]")).map(String::trim).anyMatch(term::equals);
    }

    static Match literal(Recipe r, String q) {
        var selected = r.foods().stream().filter(f -> f.matches(q)).toList();
        if (selected.size() == 1) return ingredient(r, selected.get(0));
        if (!selected.isEmpty()) return null;
        return otherLiteral(r, q);
    }

    private static Match otherLiteral(Recipe r, String q) {
        String name = Recipe.clean(r.name());
        if (name.equals(q) || name.contains(q))
            return new Match(
                    r,
                    name.equals(q) ? 1.0 : 0.95,
                    new Evidence(r.id(), r.digest(), "name", r.name(), List.of()));
        for (var tag : r.labels())
            if (Recipe.clean(tag).equals(q))
                return new Match(r, 0.9, new Evidence(r.id(), r.digest(), "label", tag, List.of()));
        for (int i = 0; i < r.steps().size(); i++) {
            String raw = r.steps().get(i).raw();
            String step = Recipe.clean(raw);
            if (step.equals(q) || (step.contains(q) && !QUALIFIED.matcher(step).find()))
                return new Match(
                        r,
                        0.86,
                        new Evidence(
                                r.id(),
                                r.digest(),
                                "step",
                                raw,
                                List.of(new Recipe.Span(i, 0, raw.length()))));
        }
        return null;
    }

    private void semantic(
            String q, int k, Integer difficulty, Integer minutes, Selection selection, long epoch) {
        var identity = TenantContextHolder.current().orElse(null);
        Long family = catalog.family();
        long version = family == null || access == null ? -1 : access.activeVersion(family);
        boolean publicReleased =
                access != null
                        && access.released(null, 0)
                        && budget.allowed(new Permit(Purpose.PUBLIC, 0));
        if (!eligible(family, version) || !publicReleased && family == null) return;
        var permit = new Permit(Purpose.QUERY, 0);
        float[] v =
                vectors.embed(
                        q,
                        permit,
                        () ->
                                budget.sameEpoch(epoch) && identityValid(identity)
                                        && eligible(family, version)
                                        && (family != null
                                                || access.released(null, 0)
                                                        && budget.allowed(
                                                                new Permit(Purpose.PUBLIC, 0))),
                        new CloudVectors.Usage(Long.MAX_VALUE));
        Map<Long, Match> matches = new HashMap<>();
        int page = Math.max(16, k);
        for (int skip = 0; matches.size() < k; skip += page) {
            if (!budget.sameEpoch(epoch)) return;
            var hits =
                    index.nearestV2(
                            v, family, version, publicReleased, difficulty, minutes, page, skip);
            if (hits.isEmpty()) break;
            var ids = hits.stream().map(RecipeIndex.Hit::id).toList();
            var sources = catalog.visible(ids);
            var revisions = state.read(ids);
            for (var h : hits) {
                var r = sources.get(h.id());
                var rev = revisions.get(h.id());
                if (!Double.isFinite(h.score())
                        || h.score() < options.minimum
                        || rev == null
                        || rev.active() != h.revision()
                        || !rev.current(r)
                        || r == null) continue;
                long rv = r.family() == null ? 0 : version;
                if (r.family() != null && !Objects.equals(r.family(), family)) continue;
                if (!access.released(r.family(), rv)
                        || !r.digestV2(rv).equals(h.digest())
                        || !budget.allowed(Permit.dish(r))) continue;
                var snapshot = index.snapshot(h.id());
                if (index.matches(snapshot, r, rv, h.revision())
                        && r.chunksV2(rv).stream().anyMatch(c -> c.key().equals(h.key())))
                    matches.put(h.id(), new Match(r, h.score(), Optional.empty()));
            }
            if (hits.size() < page || hits.get(hits.size() - 1).score() < options.minimum) break;
        }
        if (identityValid(identity) && eligible(family, version) && budget.allowed(permit)) {
            for (var m : matches.values()) {
                var r = m.recipe();
                long rv = r.family() == null ? 0 : version;
                var rev = state.get(r.id());
                if (access.released(r.family(), rv)
                        && budget.allowed(Permit.dish(r))
                        && r.equals(catalog.visible(List.of(r.id())).get(r.id()))
                        && rev != null
                        && rev.current(r)
                        && index.matches(index.snapshot(r.id()), r, rv, rev.active()))
                    selection.candidate(r, m.score());
            }
        }
    }
}
