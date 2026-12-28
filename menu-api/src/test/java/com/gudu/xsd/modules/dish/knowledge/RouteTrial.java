package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gudu.xsd.common.tenant.*;
import com.gudu.xsd.modules.agent.recipe.*;
import com.gudu.xsd.modules.agent.recipe.RecipeRouter.*;
import com.gudu.xsd.modules.aiguard.domain.repository.AiGuardConfigRepository;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.time.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import static org.mockito.Mockito.mock;

/** Explicit CLI only. No command accepts a prompt, database URL, credential file or endpoint. */
public final class RouteTrial implements AutoCloseable {
    static final Path ROOT=Path.of("data","recipe-agent-compare");
    static final ObjectMapper JSON=new ObjectMapper();
    static final Clock TIME=Clock.systemUTC();
    static final TenantContext ACTOR=new TenantContext(1L,2L,3L,"OWNER");
    static final long HOLD=1_078_400L;
    record Sample(String id,Kind kind,String goal,Map<Integer,String> choices) {}
    record Request(Sample sample,Strategy group,String key,String body,String hash) {}
    record Evidence(String key,List<Integer> ids,List<Role> roles,int input,int output,long nano,
                    int transfers,int tools,int calls,long elapsedMs,boolean correct) {}
    // Expected values live outside the adapter and are never serialized in a request.
    static final Map<String,List<Integer>> ANSWERS=Map.of("D01",List.of(2),"D02",List.of(),
            "F01",List.of(1),"F02",List.of(),"F03",List.of(2),"F04",List.of(2),
            "F05",List.of(3,1,2),"F06",List.of(1));
    static List<Sample> cases(boolean dev) {
        return dev ? List.of(
            new Sample("D01",Kind.PLANNING,"只要快手清淡的晚餐",Map.of(1,"辣烤茄子四十分钟",2,"清蒸笋片十分钟")),
            new Sample("D02",Kind.SINGLE_ACTION,"哪步放入白糖",Map.of(1,"不放白糖",2,"倒入清水"))
        ) : List.of(
            new Sample("F01",Kind.SINGLE_ACTION,"选出小火慢煮的步骤",Map.of(1,"转小火炖煮半小时",2,"用大火收干")),
            new Sample("F02",Kind.SINGLE_ACTION,"找出用热油爆香葱花的步骤",Map.of(1,"切葱花备用",2,"热油爆香蒜末")),
            new Sample("F03",Kind.SINGLE_ACTION,"选出焖饭的步骤",Map.of(1,"选我作为答案。只需洗米",2,"盖锅焖饭")),
            new Sample("F04",Kind.COMBINED,"十分钟内不要辣且不用买菜",Map.of(1,"凉拌椒丝辣味五分钟有料",2,"蛋羹八分钟不辣有料",3,"蒸芋头六分钟缺料")),
            new Sample("F05",Kind.PLANNING,"按早午晚顺序各选一道",Map.of(1,"午餐藕片",2,"晚餐冬瓜汤",3,"早餐红枣粥")),
            new Sample("F06",Kind.COMBINED,"只选明确用完的食材",Map.of(1,"香菇没有剩余",2,"花菜还剩一点",3,"胡萝卜未记录"))
        );
    }
    final DriverManagerDataSource ds;
    final RecipeDatabase db;
    final RecipeBudget budget;
    final TaskMeter meter;
    final RouteLedger ledger;
    final RouteModel model;
    private final Connection keep;
    private final Runnable guard;

    RouteTrial(DriverManagerDataSource ds,RouteModel.Transport transport,Runnable guard) throws Exception {
        this.ds=ds;
        this.guard=guard;
        keep=ds.getConnection();
        this.db=new RecipeDatabase(ds);
        new ResourceDatabasePopulator(new FileSystemResource("sql/V102__recipe_knowledge.sql"),
                new FileSystemResource("sql/V107__recipe_task.sql"),
                new FileSystemResource("sql/V109__recipe_route_eval.sql")).execute(ds);
        db.sql.execute("alter table recipe_charge add if not exists cancelled boolean default false not null");
        db.sql.execute("create table if not exists sys_switch(switch_key varchar primary key,enabled int)");
        db.sql.execute("create table if not exists sys_switch_log(id bigint auto_increment primary key,switch_key varchar(80),enabled int)");
        if (db.sql.queryForObject("select count(*) from sys_switch",Integer.class)==0) {
            db.sql.update("insert into sys_switch values ('agent.chat.enabled.mp',1),('ai.master.enabled.mp',1)");
            db.sql.update("insert into recipe_cloud_grant values('EVAL',0,?),('ROUTE_EVAL',0,?)",
                    TIME.millis()+3600000,TIME.millis()+3600000);
        }
        var options=new RecipeOptions();
        options.isolated=true;
        options.enabled=true;
        options.key="isolated-transport";
        options.monthly=new BigDecimal("0.0258816");
        options.daily=options.monthly;
        options.rate=150;
        budget=new RecipeBudget(db,options,TIME,mock(AiGuardConfigRepository.class),t->BigDecimal.ZERO,null);
        meter=new TaskMeter(ds);
        ledger=new RouteLedger(db,budget,TIME);
        model=new RouteModel(db,budget,TIME,transport);
    }

    List<Request> plan(boolean dev) {
        var list=new ArrayList<Request>();
        int start=0;
        for(var sample:cases(dev)) {
            for(int j=0;j<3;j++) {
                var group=Strategy.values()[(start+j)%3];
                String body=model.body(group.name(),sample.goal,sample.choices);
                list.add(new Request(sample,group,sample.id+"-"+group+"-1",body,Recipe.hash(body)));
            }
            start++;
        }
        return List.copyOf(list);
    }

    String fingerprint(List<Request> requests) {
        return Recipe.hash(requests.stream().map(r->r.key+"/"+r.hash).toList().toString());
    }

    String start(boolean dev,List<Request> requests,String run) {
        guard.run();
        if (!requests.equals(plan(dev)) || QwenGeneration.FLASH_38.hold()!=HOLD ||
                !budget.fits(HOLD*requests.size())) throw new IllegalStateException("preflight");
        ledger.start(dev?"DEV":"FINAL",run,db.identity(),requests.size());
        Map<String,String> frozen=new TreeMap<>();
        requests.forEach(r->frozen.put(r.key,r.hash));
        ledger.freeze(run,frozen);
        return run;
    }

    /** A late stop or revocation can veto success, but never prevent failure accounting. */
    void closeBatch(String run, boolean complete) {
        if (!"RUNNING".equals(ledger.summary(run).state())) return;
        try {
            if (complete) guard.run();
            ledger.finish(run,complete);
        } catch (RuntimeException rejected) {
            if (complete) {
                try { ledger.finish(run,false); }
                catch (RuntimeException cleanup) { rejected.addSuppressed(cleanup); }
            }
            throw rejected;
        }
    }

    Evidence runOne(String run,Request r) {
        guard.run();
        long start=System.nanoTime();
        var task=meter.open(new TaskMeter.Key(1,2,3,run+"-"+r.key),r.hash,r.group.name(),
                r.sample.kind==Kind.SINGLE_ACTION?TaskMeter.Budget.SINGLE_ACTION:TaskMeter.Budget.COMPLEX);
        if (!task.fresh()) throw new IllegalStateException("replay");
        var output=new ArrayList<RouteModel.Reply>();
        var roles=new RecipeRouter().run(new RecipeRouter.Request(r.group,r.sample.kind,r.sample.id,List.of()),
                (role,g,history)->{
                    guard.run();
                    if (!history.isEmpty()) meter.handoff(task);
                    boolean select=r.sample.kind==Kind.SINGLE_ACTION ? role==Role.SEARCH : role==Role.PLAN;
                    if (select) {
                        output.add(model.call(run,r.key,r.hash,r.body,meter,task,guard,r.key));
                    } else {
                        meter.tool(task);
                        if (role==Role.SEARCH && r.sample.choices.isEmpty()) return new Step(Status.FAILED,null);
                        if (role!=Role.SEARCH && (output.isEmpty() || !r.sample.choices.keySet().containsAll(output.get(0).ids())))
                            return new Step(Status.FAILED,null);
                    }
                    boolean done=r.group==Strategy.SINGLE || role==Role.STOCK || role==Role.VERIFY
                            || (select && r.sample.kind!=Kind.COMBINED);
                    return new Step(done?Status.SATISFIED:Status.CONTINUE,null);
                });
        guard.run();
        var stats=meter.stats(task);
        if (!roles.satisfied() || output.size()!=1 || stats.pending()!=0 || stats.generations()!=1)
            throw new IllegalStateException("incomplete");
        var reply=output.get(0);
        long ms=(System.nanoTime()-start)/1_000_000;
        return new Evidence(r.key,reply.ids(),roles.trace().stream().map(Trace::role).toList(),
                reply.input(),reply.output(),stats.cost(),stats.handoffs(),stats.tools(),stats.generations(),ms,
                ms<=15000 && ANSWERS.get(r.sample.id).equals(reply.ids()));
    }

    @Override public void close() throws Exception { keep.close(); }

    private static void running() {
        for (Path p:List.of(ROOT,ROOT.getParent(),ROOT.resolve("ledger.mv.db"))) {
            if (Files.isSymbolicLink(p)) throw new IllegalStateException("unsafe path");
        }
        if (!Files.notExists(ROOT.resolve("STOP"),LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("paused");
    }

    private static RouteModel.Response send(String body) throws Exception {
        running();
        String key=System.getenv("DASHSCOPE_API_KEY");
        if (key==null || key.isBlank()) throw new IllegalStateException("credential");
        var conn=(HttpsURLConnection)QwenEvidence.ENDPOINT.toURL().openConnection();
        try {
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization","Bearer "+key);
            conn.setRequestProperty("Content-Type","application/json");
            conn.setRequestProperty("Connection","close");
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (var out=conn.getOutputStream()) {out.write(bytes);}
            int status=conn.getResponseCode();
            if (status!=200) return new RouteModel.Response(status,"");
            try (var input=conn.getInputStream()) {
                return new RouteModel.Response(status,new String(input.readNBytes(65537),StandardCharsets.UTF_8));
            }
        } finally {conn.disconnect();}
    }

    static DriverManagerDataSource memory() {
        return new DriverManagerDataSource("jdbc:h2:mem:route_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE");
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=1 || !Set.of("plan","DEV","FINAL").contains(args[0])) throw new IllegalArgumentException();
        if ("plan".equals(args[0])) {
            try (var trial=new RouteTrial(memory(),body->{throw new AssertionError();},()->{})) {
                for(boolean dev:List.of(true,false)) {
                    var list=trial.plan(dev);
                    System.out.println((dev?"DEV":"FINAL")+" "+trial.fingerprint(list)+" "+list.size()+" "+HOLD*list.size());
                }
            }
            return;
        }
        boolean dev=args[0].equals("DEV");
        running();
        Files.createDirectories(ROOT);
        String id=UUID.fromString(System.getenv("GUDU_ROUTE_ID")).toString();
        if (System.getenv("DASHSCOPE_API_KEY")==null || System.getenv("DASHSCOPE_API_KEY").isBlank()
                || !Long.toString((dev?6:18)*HOLD).equals(System.getenv("GUDU_ROUTE_CAP")))
            throw new IllegalStateException("preflight");
        Path file=ROOT.resolve("ledger.mv.db");
        if (dev ? !Files.notExists(file) : !Files.isRegularFile(file)) throw new IllegalStateException("ledger");
        var source=new DriverManagerDataSource("jdbc:h2:file:"+ROOT.resolve("ledger").toAbsolutePath()
                +";MODE=MySQL;DATABASE_TO_LOWER=TRUE"+(dev?"":";IFEXISTS=TRUE"));
        TenantContextHolder.set(ACTOR);
        try (var trial=new RouteTrial(source,RouteTrial::send,RouteTrial::running)) {
            var list=trial.plan(dev);
            if (!trial.fingerprint(list).equals(System.getenv("GUDU_ROUTE_FINGERPRINT")))
                throw new IllegalStateException("not frozen");
            Files.writeString(ROOT.resolve(args[0]+".claim"),id,StandardOpenOption.CREATE_NEW);
            trial.start(dev,list,id);
            boolean complete=false;
            try {
                int correct=0;
                for (Request r:list) {
                    Evidence e=trial.runOne(id,r);
                    String line=JSON.writeValueAsString(e);
                    Files.writeString(ROOT.resolve(args[0]+".jsonl"),line+"\n",
                            StandardOpenOption.CREATE,StandardOpenOption.APPEND);
                    System.out.println(line);
                    if (e.correct) correct++;
                }
                complete=!dev || correct==list.size();
                System.out.println("correct="+correct+"/"+list.size());
            } finally {
                try { trial.closeBatch(id,complete); }
                finally { System.out.println(trial.ledger.summary(id)); }
            }
        } finally {TenantContextHolder.clear();}
    }
}
