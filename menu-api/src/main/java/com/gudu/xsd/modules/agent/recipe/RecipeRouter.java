package com.gudu.xsd.modules.agent.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Bounded, non-recursive role dispatch. The caller owns tool execution and final verification. */
public final class RecipeRouter {
    public enum Strategy { SINGLE, FIXED, DEMAND }
    public enum Role { SEARCH, PLAN, REVIEW, STOCK, VERIFY }
    public enum Kind { DIRECT, SINGLE_ACTION, SINGLE_ROLE, PLANNING, STOCK, COMBINED }
    public enum Status { CONTINUE, SATISFIED, FAILED, SKIP }
    public record Request(Strategy strategy, Kind kind, String goal, List<Role> modelPlan, Role directRole) {
        public Request(Strategy strategy, Kind kind, String goal, List<Role> modelPlan) {
            this(strategy, kind, goal, modelPlan, Role.SEARCH);
        }
        public Request {
            Objects.requireNonNull(strategy);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(goal);
            modelPlan = modelPlan == null ? List.of() : List.copyOf(modelPlan);
            if (directRole != Role.SEARCH && (kind != Kind.DIRECT || directRole != Role.STOCK))
                throw new IllegalArgumentException("INVALID_DIRECT_ROLE");
        }
    }
    public record Step(Status status, Object value) {
        public Step { Objects.requireNonNull(status); }
    }
    public record Trace(Role role, Status status, Object value) {}
    public record Result(List<Trace> trace, boolean satisfied, String reason) {
        public Result { trace = List.copyOf(trace); }
    }
    @FunctionalInterface
    public interface Handler {
        Step execute(Role role, String goal, List<Trace> trace);
    }

    public Result run(Request request, Handler handler) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(handler);
        List<Role> roles = roles(request);
        List<Trace> trace = new ArrayList<>();
        boolean satisfied = false;
        int skipped = 0;
        for (Role role : roles) {
            Step step = Objects.requireNonNull(handler.execute(role, request.goal(), List.copyOf(trace)));
            trace.add(new Trace(role, step.status(), step.value()));
            if (step.status() == Status.FAILED) return new Result(trace, false, "ROLE_FAILED");
            skipped = step.status() == Status.SKIP ? skipped + 1 : 0;
            if (request.strategy() == Strategy.DEMAND && skipped >= 2)
                return new Result(trace, false, "NO_PROGRESS");
            if (step.status() == Status.SATISFIED) {
                satisfied = true;
                if (request.strategy() == Strategy.DEMAND || request.kind() == Kind.DIRECT)
                    return new Result(trace, true, "SATISFIED");
            }
        }
        return new Result(trace, satisfied, satisfied ? "SATISFIED" : "INCOMPLETE");
    }

    private List<Role> roles(Request r) {
        if (r.kind() == Kind.DIRECT) {
            if (!r.modelPlan().isEmpty()) throw new IllegalArgumentException("INVALID_PLAN");
            return List.of(r.directRole());
        }
        List<Role> canonical;
        if (r.strategy() == Strategy.SINGLE) {
            canonical = switch (r.kind()) {
                case PLANNING, COMBINED -> List.of(Role.PLAN);
                case STOCK -> List.of(Role.STOCK);
                default -> List.of(Role.SEARCH);
            };
        } else if (r.strategy() == Strategy.FIXED) {
            canonical = switch (r.kind()) {
                case PLANNING -> List.of(Role.SEARCH, Role.PLAN, Role.REVIEW, Role.VERIFY);
                case STOCK -> List.of(Role.SEARCH, Role.STOCK, Role.VERIFY);
                case COMBINED -> List.of(Role.SEARCH, Role.PLAN, Role.REVIEW, Role.STOCK);
                default -> List.of(Role.SEARCH, Role.VERIFY);
            };
        } else {
            canonical = switch (r.kind()) {
                case PLANNING -> List.of(Role.SEARCH, Role.PLAN, Role.REVIEW);
                case STOCK -> List.of(Role.STOCK);
                case COMBINED -> List.of(Role.SEARCH, Role.PLAN, Role.REVIEW, Role.STOCK);
                default -> List.of(Role.SEARCH);
            };
        }
        if (r.modelPlan().isEmpty()) return canonical;
        if (r.strategy() != Strategy.DEMAND) throw new IllegalArgumentException("INVALID_PLAN");
        if (r.kind() == Kind.SINGLE_ROLE) {
            if (!r.modelPlan().equals(List.of(Role.SEARCH))) throw new IllegalArgumentException("INVALID_PLAN");
            return r.modelPlan();
        }
        int previous = -1;
        for (Role role : r.modelPlan()) {
            int index = canonical.indexOf(role);
            if (index <= previous) throw new IllegalArgumentException("INVALID_PLAN");
            previous = index;
        }
        // A plan or stock preview for a combined request depends on the preceding plan.
        if (r.kind() == Kind.COMBINED &&
                !(r.modelPlan().contains(Role.SEARCH) && r.modelPlan().contains(Role.PLAN)
                        && r.modelPlan().contains(Role.STOCK)))
            throw new IllegalArgumentException("INVALID_PLAN");
        if (r.kind() == Kind.PLANNING && !(r.modelPlan().contains(Role.SEARCH) && r.modelPlan().contains(Role.PLAN)))
            throw new IllegalArgumentException("INVALID_PLAN");
        return r.modelPlan();
    }
}
