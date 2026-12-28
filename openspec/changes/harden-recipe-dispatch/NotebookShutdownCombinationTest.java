package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.NotebookGenerationTest.*;
import static com.gudu.xsd.modules.dish.knowledge.RouteTrial.*;

/** 只在包含第四期接口的临时组合副本编译。 */
class NotebookShutdownCombinationTest {
    @Test void currentNormal() throws Exception { check(false,false); }
    @Test void currentRevoked() throws Exception { check(true,false); }
    @Test void oldNormalIsRejected() throws Exception { check(false,true); }
    void check(boolean revoked,boolean old) throws Exception {
        TenantContextHolder.set(ACTOR);
        try (var env = new RouteTrial(memory(), ignored -> { throw new AssertionError(); }, () -> {})) {
            var config = settings("synthetic");
            long epoch = env.db.shutdownEpoch();
            var model = new NotebookGeneration(env.db,budget(env,config),TIME,config,body -> {
                if (revoked) env.db.sql.update("insert into sys_switch_log(switch_key,enabled) values ('ai.master.enabled.mp',0),('ai.master.enabled.mp',1)");
                var root = JSON.readTree(response("黄瓜:1根"));
                if (!old) ((com.fasterxml.jackson.databind.node.ObjectNode)root.at("/choices/0/message")).put("content","""
                    {"title":"凉拌黄瓜","ingredients":[{"id":1,"amount":150,"unit":"克"},{"id":2,"amount":1,"unit":"克"}],"steps":["黄瓜切片","放盐拌匀"]}
                    """);
                return new RouteModel.Response(200,root.toString());
            });
            var task = env.meter.open(new com.gudu.xsd.modules.agent.recipe.TaskMeter.Key(1,2,3,"review"),
                    Recipe.hash(NotebookGeneration.body(QUESTION)),"DEMAND",com.gudu.xsd.modules.agent.recipe.TaskMeter.Budget.SINGLE_ACTION);
            Runnable guard = () -> {
                if (env.db.shutdownEpoch()!=epoch) throw new IllegalStateException("旧任务");
            };
            if (revoked || old) {
                var failure = assertThrows(NotebookGeneration.Rejection.class, () -> model.generate(QUESTION,guard,env.meter,task));
                assertEquals(revoked ? NotebookGeneration.Reason.GUARD : NotebookGeneration.Reason.ITEM_FORMAT, failure.reason);
            } else assertEquals(List.of("黄瓜:150克","食盐:1克"),model.generate(QUESTION,guard,env.meter,task).ingredients());
            assertEquals(403000,env.meter.stats(task).cost());
            var business = new KnowledgeFixture();
            business.db.sql.execute("create table ai_call_log(create_time timestamp, capability varchar, cost_fen decimal(12,4))");
            var report = RecipeMonthlyAudit.read(YearMonth.now(TIME),business.db,List.of(env.db));
            assertEquals(403000,report.spentNano());
            assertEquals(403000,report.byPurpose().get("NOTEBOOK_EVAL").spentNano());
            assertEquals(0,report.heldNano());
            assertTrue(report.closed());
        } finally { TenantContextHolder.clear(); }
    }
}
