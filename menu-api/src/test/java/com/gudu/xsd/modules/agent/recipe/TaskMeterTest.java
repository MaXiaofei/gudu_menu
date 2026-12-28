package com.gudu.xsd.modules.agent.recipe;

import com.gudu.xsd.common.tenant.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.agent.recipe.TaskMeter.*;

class TaskMeterTest {
    static final TenantContext USER=new TenantContext(1L,2L,3L,"OWNER");
    final DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
    final TaskMeter meter=new TaskMeter(ds);
    final Key key=new Key(1,2,3,"request");
    @BeforeEach void setup() {
        var schema=new ResourceDatabasePopulator(new FileSystemResource("sql/V107__recipe_task.sql"));
        schema.execute(ds);
        schema.execute(ds);
        TenantContextHolder.set(USER);
    }
    @AfterEach void clear() { TenantContextHolder.clear(); }
    private Task start(Budget budget) { return meter.open(key,"0".repeat(64),"DEMAND",budget); }
    private Claim reserve(Task t,int input,int output,boolean retry,String id) {
        return meter.claim(t,ModelKind.GENERATION,"qwen3.8-flash",input,output,800,2700,retry,id);
    }
    private Claim send(Task t,int input,int output,String id) {
        Claim c=reserve(t,input,output,false,id);
        assertTrue(meter.sent(c,()->{}));
        assertFalse(meter.sent(c,()->fail("重复发送")));
        meter.settle(c,input,output);
        return c;
    }
    @Test void onlyDispatchOwnerCanCancelBeforeTransport() {
        var task=start(Budget.SINGLE_ACTION);
        var claim=reserve(task,10,10,false,"once");
        var cancellations=new AtomicInteger();
        Runnable cancel=()->cancellations.incrementAndGet();
        assertTrue(meter.authorizeDispatch(claim,()->{},()->{},cancel));
        assertFalse(meter.authorizeDispatch(claim,()->fail("repeat"),()->fail("repeat"),cancel));
        meter.unknown(claim);
        assertThrows(Denied.class,()->meter.authorizeDispatch(claim,()->{},()->{},cancel));
        assertEquals(0,cancellations.get());
        assertEquals(1,meter.stats(task).pending());
        assertEquals(35000,meter.stats(task).reservedCost());
    }

    @Test void failedCancellationRollsBackBothRecords() {
        var task=start(Budget.SINGLE_ACTION);
        var claim=reserve(task,10,10,false,"rollback");
        var db=new org.springframework.jdbc.core.JdbcTemplate(ds);
        db.execute("create table simulated_hold(amount bigint)");
        var denied=assertThrows(Denied.class,()->meter.authorizeDispatch(claim,
                ()->db.update("insert into simulated_hold values (35000)"),
                ()->{throw new Denied("closed");},
                ()->{db.update("update simulated_hold set amount=0"); throw new IllegalStateException("failed");}));
        assertEquals(1,denied.getSuppressed().length);
        assertEquals(35000L,db.queryForObject("select amount from simulated_hold",Long.class));
        assertEquals(35000L,meter.stats(task).reservedCost());
        assertFalse(meter.authorizeDispatch(claim,()->fail("repeat"),()->fail("repeat"),()->fail("repeat")));
    }

    @Test void exactTokenBoundariesAndAttemptReplay() {
        var t=start(Budget.COMPLEX);
        var c=send(t,15000,1800,"a");
        meter.settle(c,15000,1800);
        assertThrows(Denied.class,()->reserve(t,1001,200,false,"b"));
        assertThrows(Denied.class,()->reserve(t,1000,201,false,"c"));
        assertThrows(Denied.class,()->reserve(t,1,1,false,"a"));
        send(t,1000,200,"d");
        var s=meter.stats(t);
        assertEquals(16000,s.input()); assertEquals(2000,s.output());
        assertEquals(18_200_000,s.cost()); assertEquals(0,s.reservedCost());
        assertEquals(2,s.generations());
    }
    @Test void twoProcessesCannotBothTakeLastSlot() throws Exception {
        var t=start(Budget.COMPLEX);
        for(int i=0;i<3;i++) send(t,1,1,"first"+i);
        var pool=Executors.newFixedThreadPool(2);
        var ready=new CyclicBarrier(2);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(int i=0;i<2;i++) {
                String name="concurrent"+i;
                results.add(pool.submit(()->{
                    ready.await(5,TimeUnit.SECONDS);
                    return TenantContextHolder.callAs(USER,()->{
                        try {
                            new TaskMeter(ds).claim(t,ModelKind.GENERATION,"qwen3.8-flash",1,1,800,2700,false,name);
                            return 1;
                        } catch(Denied limit) { return 0; }
                    });
                }));
            }
            assertEquals(1,results.get(0).get()+results.get(1).get());
            assertEquals(1,meter.stats(t).pending());
        } finally { pool.shutdownNow(); }
    }
    @Test void normalRetryAndRoleCaps() {
        var t=start(Budget.NORMAL);
        for(int i=0;i<3;i++) meter.handoff(t);
        assertThrows(Denied.class,()->meter.handoff(t));
        for(int i=0;i<12;i++) meter.tool(t);
        assertThrows(Denied.class,()->meter.tool(t));
        var c=send(t,10,3,"a");
        assertThrows(Denied.class,()->reserve(t,1,1,true,"bad"));
        meter.markTemporaryFailure(c);
        var retry=reserve(t,3,1,true,"retry");
        assertTrue(meter.sent(retry,()->{}));
        meter.settle(retry,3,1);
        assertThrows(Denied.class,()->reserve(t,1,1,true,"b"));
        assertThrows(Denied.class,()->reserve(start(Budget.NORMAL),1,1,false,"c"));
        assertEquals(1,meter.stats(t).retries());
    }
    @Test void switchFailureBeforeOrAfterSend() {
        var t=start(Budget.NORMAL);
        var before=reserve(t,64,4,false,"a");
        assertThrows(IllegalStateException.class,()->meter.sent(before,()->{throw new IllegalStateException();}));
        assertEquals(0,meter.stats(t).pending());
        var after=reserve(t,64,4,false,"b");
        assertTrue(meter.sent(after,()->{}));
        var restart=new TaskMeter(ds);
        assertFalse(restart.resume(t));
        assertEquals(62000,restart.stats(t).reservedCost());
        assertThrows(Denied.class,()->reserve(t,1,1,false,"c"));
        restart.settle(after,20,2);
        assertEquals(21400,restart.stats(t).cost());
        assertEquals(0,meter.stats(t).pending());
    }
    @Test void identityAndSeparateVectorCharges() {
        var t=start(Budget.SINGLE_ACTION);
        assertFalse(start(Budget.SINGLE_ACTION).fresh());
        assertThrows(Denied.class,()->start(Budget.COMPLEX));
        var c=meter.claim(t,ModelKind.EMBEDDING,"test",10,0,150,0,false,"e");
        assertTrue(meter.sent(c,()->{}));
        meter.settle(c,10,0);
        assertEquals(0,meter.stats(t).generations());
        assertEquals(1500,meter.stats(t).cost());
        send(t,10,2,"a");
        assertThrows(Denied.class,()->reserve(t,1,1,false,"b"));
        TenantContextHolder.runAs(new TenantContext(2L,2L,3L,"OWNER"),()->assertThrows(Denied.class,()->meter.stats(t)));
        TenantContextHolder.callAsSystem(()->assertThrows(Denied.class,()->meter.stats(t)));
    }

    @Test void unknownUsageReleasesOnlyUnsentSiblingsAndNeverResumes() {
        var task=start(Budget.COMPLEX);
        var pending=reserve(task,120,10,false,"pending");
        var inflight=reserve(task,70,4,false,"inflight");
        var failed=reserve(task,100,10,false,"lost");
        var other=meter.open(new Key(1,2,3,"independent"),"1".repeat(64),"FIXED",Budget.NORMAL);
        var untouched=reserve(other,50,5,false,"pending");
        assertTrue(meter.sent(inflight,()->{}));
        assertTrue(meter.sent(failed,()->{}));
        meter.unknown(failed);
        meter.unknown(failed);
        var stats=new TaskMeter(ds).stats(task);
        assertEquals("UNKNOWN",stats.state());
        assertEquals(2,stats.pending());
        assertEquals(170L*800+14L*2700,stats.reservedCost());
        assertEquals(2,stats.generations());
        assertEquals(1,meter.stats(other).pending());
        assertThrows(Denied.class,()->meter.sent(pending,()->fail("冻结后发送")));
        meter.settle(inflight,50,3);
        meter.settle(failed,45,5);
        assertEquals(0,meter.stats(task).pending());
        assertEquals(95L*800+8L*2700,meter.stats(task).cost());
        assertThrows(Denied.class,()->reserve(task,2,1,false,"again"));
        assertTrue(meter.sent(untouched,()->{}));
        meter.settle(untouched,2,1);
    }

    @Test void overageSettlesOnceAndCancelsOutstandingClaimsInEveryModelKind() {
        var task=start(Budget.COMPLEX);
        var sent=reserve(task,20,3,false,"call");
        meter.claim(task,ModelKind.EMBEDDING,"test",100,0,150,0,false,"vector");
        meter.claim(task,ModelKind.RERANK,"test",100,0,150,0,false,"rank");
        assertTrue(meter.sent(sent,()->{}));
        meter.settle(sent,21,3);
        meter.settle(sent,21,3);
        var stats=meter.stats(task);
        assertEquals("STOPPED",stats.state());
        assertEquals("USAGE_EXCEEDED",stats.reason());
        assertEquals(0,stats.pending());
        assertEquals(0,stats.reservedCost());
        assertEquals(21L*800+3L*2700,stats.cost());
        assertEquals(0,stats.embeddings()+stats.reranks());
        assertThrows(Denied.class,()->reserve(task,1,1,false,"again"));
    }
}
