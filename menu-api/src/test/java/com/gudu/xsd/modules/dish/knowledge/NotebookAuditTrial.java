package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.agent.recipe.TaskMeter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.*;
import java.util.List;

import static com.gudu.xsd.modules.dish.knowledge.NotebookGenerationTest.*;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** 只由显式选择的验收命令运行。一个标记、各题独立账本；任何异常终止本轮。 */
class NotebookAuditTrial {
    static final String ID = "notebook-audit-38-02";
    static final long CAP = 16_051_200L;
    static final Path ROOT = Path.of("data","recipe-notebook",ID);
    record Sample(String name, NotebookGeneration.Options input) {}
    static final List<Sample> CASES = List.of(
            new Sample("A01",new NotebookGeneration.Options(List.of("番茄","鸡蛋","食用油","食盐"),"家常","炒",2,20)),
            new Sample("A02",new NotebookGeneration.Options(List.of("西蓝花","胡萝卜","食盐"),"清淡","蒸",1,20)),
            new Sample("A03",new NotebookGeneration.Options(List.of("大白菜","土豆","食盐"),"家常","煮",3,30)));

    static void check(Path parent,long remaining) {
        check(parent,remaining,CAP);
    }

    private static void check(Path parent,long remaining,long ceiling) {
        if (MAX!=5_350_400L || CASES.size()!=3 || CAP!=3*MAX || remaining<MAX || remaining>ceiling)
            throw new IllegalStateException("CAP");
        for (var dir = parent;dir!=null;dir=dir.getParent()) {
            if (Files.isSymbolicLink(dir) || !Files.notExists(dir.resolve("STOP"),LinkOption.NOFOLLOW_LINKS))
                throw new IllegalStateException("STOP");
        }
    }

    static void run(Path root,String key,RouteModel.Transport fake) throws Exception {
        execute(root,key,fake,ID,CASES);
    }

    static void execute(Path root,String key,RouteModel.Transport fake,String batch,List<Sample> samples) throws Exception {
        List<Sample> frozen = switch (batch) {
            case NotebookFinalTrial.BATCH -> NotebookFinalTrial.INPUTS;
            case NotebookUnitsTrial.BATCH -> NotebookUnitsTrial.INPUTS;
            case NotebookPlainTrial.BATCH -> NotebookPlainTrial.INPUTS;
            default -> null;
        };
        boolean structured = frozen != null;
        if (structured && !samples.equals(frozen)) throw new IllegalStateException("CAP");
        java.util.function.Function<NotebookGeneration.Options,String> encode = structured
                ? NotebookGeneration::body : LegacyNotebookProtocol.INSTANCE::body;
        long ceiling = switch (batch) {
            case NotebookFinalTrial.BATCH -> NotebookFinalTrial.LIMIT;
            case NotebookUnitsTrial.BATCH -> NotebookUnitsTrial.LIMIT;
            case NotebookPlainTrial.BATCH -> NotebookPlainTrial.LIMIT;
            case NotebookStabilityTrial.BATCH -> NotebookStabilityTrial.LIMIT;
            case NotebookSlicesTrial.BATCH -> NotebookSlicesTrial.LIMIT;
            default -> CAP;
        };
        if (ceiling!=samples.size()*MAX
                || (NotebookStabilityTrial.BATCH.equals(batch) && !samples.equals(NotebookStabilityTrial.INPUTS))
                || (NotebookSlicesTrial.BATCH.equals(batch) && !samples.equals(NotebookSlicesTrial.INPUTS)))
            throw new IllegalStateException("CAP");
        check(root,ceiling,ceiling);
        var cfg = settings(key);
        if (!cfg.ready()) throw new IllegalStateException("CONFIG");
        for (var sample:samples) encode.apply(sample.input);
        Files.createDirectories(root.getParent());
        Files.createDirectory(root);
        Files.writeString(root.resolve("claimed"),batch+" "+ceiling,CREATE_NEW);
        long remaining = ceiling;
        TenantContextHolder.set(RouteTrial.ACTOR);
        try {
            for (var sample:samples) {
                final long before = remaining;
                check(root,before,ceiling);
                Path folder = Files.createDirectory(root.resolve(sample.name));
                Runnable guard = () -> check(folder,before,ceiling);
                guard.run();
                Path ledger = folder.resolve("ledger");
                if (!Files.notExists(folder.resolve("ledger.mv.db"),LinkOption.NOFOLLOW_LINKS))
                    throw new IllegalStateException("USED");
                Files.writeString(folder.resolve("input.json"),encode.apply(sample.input),CREATE_NEW);
                var source = new DriverManagerDataSource("jdbc:h2:file:"+ledger.toAbsolutePath()
                        +";MODE=MySQL;DATABASE_TO_LOWER=TRUE");
                try (var trial = new RouteTrial(source,unused -> {throw new AssertionError();},guard)) {
                    var budget = budget(trial,cfg);
                    var model = fake == null ? NotebookGeneration.isolated(trial.db,budget,RouteTrial.TIME,cfg)
                            : new NotebookGeneration(trial.db,budget,RouteTrial.TIME,cfg,fake);
                    var task = trial.meter.open(new TaskMeter.Key(1,2,3,batch+"-"+sample.name),
                            Recipe.hash(encode.apply(sample.input)),"DEMAND",TaskMeter.Budget.SINGLE_ACTION);
                    try {
                        long start = System.nanoTime();
                        var draft = structured ? model.generate(sample.input,guard,trial.meter,task)
                                : model.evaluate(LegacyNotebookProtocol.INSTANCE,sample.input,guard,trial.meter,task);
                        if (structured) {
                            Files.writeString(folder.resolve("elapsed-ms"),Long.toString((System.nanoTime()-start)/1_000_000),CREATE_NEW);
                            String previous = "ACCEPT";
                            try {
                                LegacyNotebookProtocol.checkSteps(java.util.Set.copyOf(sample.input.foods()),draft.steps());
                            } catch (NotebookGeneration.Rejection e) {
                                previous = e.reason.name();
                            }
                            Files.writeString(folder.resolve("legacy.txt"),previous,CREATE_NEW);
                        }
                        Files.writeString(folder.resolve("result.json"),RouteTrial.JSON.writeValueAsString(draft),CREATE_NEW);
                    } catch (NotebookGeneration.Rejection rejection) {
                        Files.writeString(folder.resolve("reason.txt"),rejection.reason.name(),CREATE_NEW);
                        throw rejection;
                    } finally {
                        var stat = trial.meter.stats(task);
                        var accounts = trial.db.sql.queryForList("select spent,reserved,blocked from recipe_month");
                        String report = batch+"-"+sample.name+" "+stat+" "+accounts;
                        Files.writeString(folder.resolve("report.txt"),report,CREATE_NEW);
                        System.out.println(report);
                    }
                    var stat = trial.meter.stats(task);
                    if (stat.generations()!=1 || stat.retries()!=0 || stat.pending()!=0 || stat.cost()<=0
                            || stat.cost()>MAX || stat.reservedCost()!=0 || trial.db.sql.queryForObject(
                            "select count(*) from recipe_month where spent=? and reserved=0 and blocked=0",
                            Integer.class,stat.cost())!=1) throw new IllegalStateException("UNSETTLED");
                    remaining -= stat.cost();
                }
            }
        } finally { TenantContextHolder.clear(); }
    }

    @Test void syntheticOnly() throws Exception {
        if (!ID.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(CAP).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        run(ROOT,System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
