package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.common.domain.DomainException;
import com.gudu.xsd.modules.dish.knowledge.RecipeAnswers;
import com.gudu.xsd.modules.mealplan.application.DayPlanner;
import com.gudu.xsd.modules.mealplan.application.DayPlanner.*;
import com.gudu.xsd.modules.mealplan.application.DaySource;
import com.gudu.xsd.modules.pantry.application.DayStockSource;
import java.util.*;
import static com.gudu.xsd.modules.agent.recipe.RecipeRouter.Role.*;
import static com.gudu.xsd.modules.agent.recipe.RecipeRouter.Status.*;

/** Internal, typed application boundary. No prompt, role plan or principal is accepted from a client. */
public final class RecipeAgent {
    public record Answer<T>(long task, T value, List<RecipeRouter.Role> roles, TaskMeter.Stats stats) {}
    private final RecipeRouter.Strategy strategy;
    private final RecipeGate gate;
    private final TaskMeter meter;
    private final DaySource source;
    private final DayActions actions;
    private final RecipeAnswers answers;
    private final DayStockSource stock;
    private final RecipeRouter router=new RecipeRouter();
    private final DayPlanner planner=new DayPlanner();

    RecipeAgent(RecipeRouter.Strategy strategy, RecipeGate gate, TaskMeter meter, DaySource source,
                DayActions actions, RecipeAnswers answers, DayStockSource stock) {
        this.strategy=strategy;
        this.gate=gate;
        this.meter=meter;
        this.source=source;
        this.actions=actions;
        this.answers=answers;
        this.stock=stock;
    }

    public DayActions actions() { return actions; }

    private TaskMeter.Task start(String key,Object goal,TaskMeter.Budget budget) {
        var t=RecipeGate.actor();
        var task=meter.open(new TaskMeter.Key(t.familyId(),t.accountId(),t.profileId(),key),
                actions.hash(goal),strategy.name(),budget);
        if (!task.fresh()) throw new DomainException("请求已受理，请查询原操作回执");
        return task;
    }

    public Answer<RecipeAnswers.Result> ask(RecipeAnswers.Request question) {
        long version=gate.check(false,false,false);
        var task=start(question.task(),question,TaskMeter.Budget.DIRECT);
        return direct(task,version,SEARCH,() -> answers.answer(question));
    }

    public Answer<Map<Long,String>> pantry(String key,List<Long> ingredientIds) {
        if (ingredientIds==null || ingredientIds.isEmpty() || ingredientIds.size()>20
                || ingredientIds.stream().anyMatch(id -> id==null || id<=0)) throw new DomainException("请明确要核对的食材");
        var ids=List.copyOf(ingredientIds);
        long version=gate.check(false,false,false);
        return direct(start(key,List.of("stock",ids),TaskMeter.Budget.DIRECT),version,STOCK,
                () -> stock.read(ids,false));
    }

    private <T> Answer<T> direct(TaskMeter.Task task,long epoch, RecipeRouter.Role role,
                                 java.util.function.Supplier<T> read) {
        List<T> out=new ArrayList<>(1);
        router.run(new RecipeRouter.Request(strategy,RecipeRouter.Kind.DIRECT,"facts",List.of(),role),
                (r,g,h) -> {
                    gate.require(epoch,false,false,false);
                    meter.tool(task);
                    out.add(read.get());
                    return new RecipeRouter.Step(SATISFIED,null);
                });
        var stats=meter.stats(task);
        gate.require(epoch,false,false,false);
        return new Answer<>(task.id(),out.get(0),List.of(role),stats);
    }

    public Answer<DayActions.Preview> plan(String key,Request q,boolean shopping) {
        DayPlanner.validate(q);
        boolean buy=shopping && !q.noPurchase();
        long epoch=gate.check(true,buy,false);
        var task=start(key,List.of(q,buy),TaskMeter.Budget.COMPLEX);
        var kind=buy ? RecipeRouter.Kind.COMBINED : RecipeRouter.Kind.PLANNING;
        var context=new Work(q,buy,epoch,task);
        boolean review=requiresReview(q);
        var roles=new ArrayList<>(List.of(SEARCH,PLAN));
        if (review) roles.add(REVIEW);
        if (buy) roles.add(STOCK);
        var route=router.run(new RecipeRouter.Request(strategy,kind,"day",
                strategy==RecipeRouter.Strategy.DEMAND?roles:List.of()),context::execute);
        if (!route.satisfied() || context.plan==null) throw new DomainException("请重新核对排餐限制");
        var preview=actions.create(task.id(),epoch,q,context.snapshot,context.plan,context.needs,buy);
        var stats=meter.stats(task);
        gate.require(epoch,true,buy,false);
        return new Answer<>(task.id(),preview,route.trace().stream().map(RecipeRouter.Trace::role).toList(),stats);
    }

    private static boolean requiresReview(Request q) {
        return !q.forbidden().isEmpty() || !q.memberIds().isEmpty()
                || !q.requirements().isEmpty() || q.noPurchase();
    }

    private final class Work {
        private final Request q;
        private final boolean buy;
        private final long epoch;
        private final TaskMeter.Task task;
        private Snapshot snapshot;
        private Plan plan;
        private List<Need> needs=List.of();

        Work(Request q,boolean buy,long epoch,TaskMeter.Task task) {
            this.q=q; this.buy=buy; this.epoch=epoch; this.task=task;
        }

        private void check() { gate.require(epoch,true,buy,false); }

        private void search() {
            meter.tool(task);
            snapshot=source.load(q,false,buy);
        }

        private void inventory() {
            meter.tool(task);
            needs=planner.needs(plan,snapshot);
        }

        RecipeRouter.Step execute(RecipeRouter.Role role,String goal,List<RecipeRouter.Trace> trace) {
            check();
            if (!trace.isEmpty()) meter.handoff(task);
            switch (role) {
                case SEARCH -> search();
                case PLAN -> {
                    if (snapshot==null) search();
                    meter.tool(task);
                    plan=planner.plan(q,snapshot);
                    if (strategy==RecipeRouter.Strategy.SINGLE && buy) inventory();
                }
                case REVIEW, VERIFY -> {
                    meter.tool(task);
                    if (!snapshot.equals(source.load(q,false,buy)) || !plan.equals(planner.plan(q,snapshot)))
                        return new RecipeRouter.Step(FAILED,null);
                }
                case STOCK -> inventory();
            }
            // The mandatory commit-side check is independent of optional review roles.
            boolean done=strategy==RecipeRouter.Strategy.SINGLE || role==STOCK || role==VERIFY
                    || (!buy && role==REVIEW) || (!buy && role==PLAN && !requiresReview(q));
            return new RecipeRouter.Step(done?SATISFIED:CONTINUE,null);
        }
    }
}
