package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.modules.agent.application.notebook.DraftRules;
import com.gudu.xsd.modules.agent.application.notebook.MemoryAdvice;
import com.gudu.xsd.modules.agent.application.notebook.RecipeNotebook;
import com.gudu.xsd.modules.dish.NotebookDishWriter;
import com.gudu.xsd.modules.dish.knowledge.NotebookGeneration;
import com.gudu.xsd.modules.member.MpPermissionService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

import static com.gudu.xsd.modules.agent.recipe.RecipeRouter.*;

@Service
public final class NotebookFlow {
    public record StatusView(boolean enabled,boolean cloud,boolean owner,List<String> foods,String family) {}
    public record Create(String request,List<String> foods,String taste,String method,int people,int minutes,
                         boolean cloud,boolean confirmed) {}
    private final RecipeGate gate;
    private final TaskMeter meter;
    private final MpPermissionService permissions;
    private final RecipeNotebook book;
    private final NotebookGeneration model;
    private final NotebookDishWriter writer;
    private final boolean enabled;
    private final boolean cloud;
    private final RecipeRouter router = new RecipeRouter();

    public NotebookFlow(@Qualifier("dataSource") DataSource ds,MpPermissionService permissions,RecipeNotebook book,
                        NotebookGeneration model,NotebookDishWriter writer,
                        @Value("${gudu.recipe.notebook.enabled:false}") boolean enabled,
                        @Value("${gudu.recipe.notebook.cloud:false}") boolean cloud) {
        this.gate = new RecipeGate(ds,permissions);
        this.meter = new TaskMeter(ds);
        this.permissions = permissions;
        this.book = book;
        this.model = model;
        this.writer = writer;
        this.enabled = enabled;
        this.cloud = cloud;
    }

    private static void require(boolean allowed) {
        if (!allowed) throw new IllegalArgumentException("条件无效或服务不可用，请刷新后重试");
    }
    private long check(String family) {
        require(enabled && RecipeGate.actor().familyId().toString().equals(family));
        return gate.check(false,false,false);
    }
    public StatusView status() {
        try {
            var a = RecipeGate.actor();
            String family = a.familyId().toString();
            check(family);
            return new StatusView(true,cloud && model.available(),"OWNER".equals(a.familyRole()),
                    book.publicFoods(NotebookGeneration.FOODS),family);
        } catch (RuntimeException closed) {
            return new StatusView(false,false,false,List.of(),"");
        }
    }

    public List<RecipeNotebook.Listed> list(String family,RecipeNotebook.Kind kind,int offset,int limit) {
        check(family);
        return book.management(Objects.requireNonNull(kind),offset,limit);
    }

    public MemoryAdvice.Advice advise(String family,String input,MemoryAdvice.Audience audience) {
        long epoch = check(family);
        var result = router.run(new Request(Strategy.DEMAND,Kind.DIRECT,"memory",List.of()),
                (role,goal,trace) -> new Step(Status.SATISFIED,book.advise(input,audience)));
        gate.require(epoch,false,false,false);
        return (MemoryAdvice.Advice)result.trace().get(0).value();
    }

    public <T> T change(String family,Supplier<T> action) {
        long epoch = check(family);
        return book.guarded(() -> gate.require(epoch,false,false,true),action);
    }

    public long save(String family,long id,long revision,boolean confirmed) {
        long epoch = check(family);
        require(confirmed);
        long writeEpoch = gate.writeEpoch(false);
        Runnable checkWrite = () -> {
            gate.require(epoch,false,false,true);
            require(writeEpoch == gate.writeEpoch(true));
            require(permissions.hasPermission(RecipeGate.actor().accountId(),"dish.create"));
        };
        return book.saveDish(id,revision,() -> {
            gate.require(epoch,false,false,false);
            require(writeEpoch == gate.writeEpoch(false));
            require(permissions.hasPermission(RecipeGate.actor().accountId(),"dish.create"));
        },draft -> writer.save(draft.title(),draft.ingredients(),draft.steps(),draft.ingredientIds(),checkWrite));
    }

    private static String fingerprint(Create c) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(c.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public RecipeNotebook.Entry create(String family,Create c) {
        long epoch = check(family);
        require(c.confirmed && c.request!=null && c.request.matches("[a-z0-9_-]{1,64}"));
        require(c.foods!=null && !c.foods.isEmpty() && c.foods.size()<=12
                && new HashSet<>(c.foods).size()==c.foods.size() && NotebookGeneration.FOODS.containsAll(c.foods));
        var foods = List.copyOf(c.foods);
        require(book.publicFoods(foods).equals(foods));
        if (!c.cloud) return change(family,() -> book.create(c.request,true,foods.get(0),foods));
        require(cloud && model.available() && List.of("清淡","家常","微辣").contains(c.taste)
                && List.of("炒","蒸","煮","凉拌").contains(c.method)
                && c.people>=1 && c.people<=10 && c.minutes>=10 && c.minutes<=60);
        var a = RecipeGate.actor();
        var task = meter.open(new TaskMeter.Key(a.familyId(),a.accountId(),a.profileId(),"notebook-"+c.request),
                fingerprint(c),Strategy.DEMAND.name(),TaskMeter.Budget.SINGLE_ACTION);
        require(task.fresh());
        Runnable guard = () -> gate.require(epoch,false,false,false);
        try {
            var result = router.run(new Request(Strategy.DEMAND,Kind.PLANNING,"creation",List.of()),
                    (role,goal,trace) -> {
                        guard.run();
                        if (!trace.isEmpty()) meter.handoff(task);
                        meter.tool(task);
                        return switch (role) {
                            case SEARCH -> {
                                require(book.publicFoods(foods).equals(foods));
                                yield new Step(Status.CONTINUE,new NotebookGeneration.Options(foods,c.taste,c.method,c.people,c.minutes));
                            }
                            case PLAN -> new Step(Status.CONTINUE,model.generate(
                                    (NotebookGeneration.Options)trace.get(0).value(),guard,meter,task));
                            case REVIEW -> {
                                var output = (NotebookGeneration.Result)trace.get(1).value();
                                var value = new DraftRules.Draft(output.title(),output.ingredients(),output.steps(),foods,List.of(),List.of());
                                yield new Step(Status.SATISFIED,book.generated(c.request,value,
                                        () -> gate.require(epoch,false,false,true)));
                            }
                            default -> throw new IllegalStateException("不支持的任务");
                        };
                    });
            require(result.satisfied());
            return (RecipeNotebook.Entry)result.trace().get(2).value();
        } catch (RuntimeException failure) {
            if ("ACTIVE".equals(meter.stats(task).state())) meter.stop(task,"CREATION_FAILED");
            throw failure;
        }
    }
}
