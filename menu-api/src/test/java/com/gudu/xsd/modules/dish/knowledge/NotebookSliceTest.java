package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookGenerationTest.*;
import static org.assertj.core.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.RouteTrial.*;

class NotebookSliceTest {
    @Test void cutsAndOverlappingWords() {
        accept("牛肉(瘦)","牛肉丝炒熟后盛出肉丝");
        accept("牛肉(瘦)","牛瘦肉切片，肉片炒熟");
        accept("鸡胸肉","鸡胸肉切丝，将肉丝炒熟");
        accept("猪肉(瘦)","肉片煮至熟透");
        accept("鸡胸肉","鸡胸肉含蛋白质，切块后煮熟");
        accept("西蓝花","西兰花洗净蒸熟");
        reject("鸡胸肉","鸡胸肉片与猪肉丝一起炒熟");
        reject("牛肉(瘦)","牛肉丝加入鸡胸肉片炒熟");
        reject("鸡胸肉","鸡胸肉和羊肉片一起煮熟");
        reject("黄瓜","将黄瓜拌入肉片");
        reject("鸡胸肉","只炒肉片");
        reject("鸡胸肉","鸡胸肉片加油炒熟");
        reject("西蓝花","西兰花加盐水煮熟");
        reject("番茄","番茄加白糖拌匀");
        reject("土豆","土豆加入淀粉拌匀");
        reject("食用油","食用油加酱油拌匀");
    }

    @Test void washingPotatoStarchDoesNotAuthorizeAddingStarch() {
        reject("土豆","洗去土豆表面的淀粉，再加入淀粉");
        reject("土豆","土豆切丝洗净，加入淀粉勾芡");
        reject("土豆","冲洗掉表面的淀粉，放入蒜末炒土豆丝");
        accept("土豆","土豆切丝，用清水冲洗掉表面的淀粉");
        accept("土豆","洗去土豆丝表面多余的淀粉");
    }

    private void accept(String item,String text) {
        LegacyNotebookProtocol.checkSteps(java.util.Set.of(item),java.util.List.of(text));
    }

    private void reject(String item,String text) {
        assertThatThrownBy(() -> accept(item,text)).as(text).isInstanceOf(NotebookGeneration.Rejection.class);
    }



    @Test void chickenSlicesDoNotImplyPork() throws Exception {
        var question = NotebookStabilityTrial.INPUTS.get(9);
        TenantContextHolder.set(ACTOR);
        try {
            for (String cut : java.util.List.of("鸡胸肉丁","鸡胸肉片")) check(question.input(),cut);
        } finally { TenantContextHolder.clear(); }
    }

    private void check(NotebookGeneration.Options input,String cut) throws Exception {
        try (var env = new RouteTrial(memory(),unused -> {throw new AssertionError();},()->{})) {
            var draft = java.util.Map.of("title","鸡胸肉炒西蓝花",
                    "ingredients",java.util.List.of("鸡胸肉:200克","西蓝花:150克","食用油:10毫升","食盐:2克"),
                    "steps",java.util.List.of("西蓝花洗净切小朵","热锅加食用油，放入"+cut+"和西蓝花炒至熟透，加入食盐拌匀"));
            var envelope = JSON.readTree(NotebookGenerationTest.response("黄瓜:1根"));
            ((com.fasterxml.jackson.databind.node.ObjectNode)envelope.at("/choices/0/message"))
                    .put("content",JSON.writeValueAsString(draft));
            var cfg = settings("fake");
            var adapter = new NotebookGeneration(env.db,budget(env,cfg),TIME,cfg,
                    body -> new RouteModel.Response(200,envelope.toString()));
            try {
                assertThat(adapter.evaluate(LegacyNotebookProtocol.INSTANCE,input,()->{},env.meter,open(env,"cut")).title()).isEqualTo("鸡胸肉炒西蓝花");
            } catch (NotebookGeneration.Rejection failure) {
                fail(cut+" "+failure.reason);
            }
        }
    }
}
