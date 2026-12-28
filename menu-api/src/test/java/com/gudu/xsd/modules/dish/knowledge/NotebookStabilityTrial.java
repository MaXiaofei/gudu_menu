package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookStabilityTrial {
    static final String BATCH = "notebook-stability-38-05";
    static final long LIMIT = 107_008_000L;
    static final List<Sample> INPUTS = List.of(
            new Sample("S01",new NotebookGeneration.Options(List.of("番茄","白糖"),"家常","凉拌",2,10)),
            new Sample("S02",new NotebookGeneration.Options(List.of("青椒","鸡蛋","食用油","食盐"),"家常","炒",2,20)),
            new Sample("S03",new NotebookGeneration.Options(List.of("西蓝花","胡萝卜"),"清淡","蒸",1,20)),
            new Sample("S04",new NotebookGeneration.Options(List.of("大白菜","土豆","食盐"),"家常","煮",3,30)),
            new Sample("S05",new NotebookGeneration.Options(List.of("黄瓜","胡萝卜","食盐"),"清淡","凉拌",2,15)),
            new Sample("S06",new NotebookGeneration.Options(List.of("米饭","鸡蛋","胡萝卜","食用油","食盐"),"家常","炒",3,20)),
            new Sample("S07",new NotebookGeneration.Options(List.of("鸡蛋","虾仁","食盐"),"清淡","蒸",2,25)),
            new Sample("S08",new NotebookGeneration.Options(List.of("番茄","鸡蛋","食盐"),"清淡","煮",2,20)),
            new Sample("S09",new NotebookGeneration.Options(List.of("黄瓜","番茄","白糖"),"家常","凉拌",3,10)),
            new Sample("S10",new NotebookGeneration.Options(List.of("鸡胸肉","西蓝花","食用油","食盐"),"清淡","炒",2,25)),
            new Sample("S11",new NotebookGeneration.Options(List.of("土豆","胡萝卜","食盐"),"家常","蒸",4,35)),
            new Sample("S12",new NotebookGeneration.Options(List.of("大白菜","虾仁","食盐"),"清淡","煮",2,25)),
            new Sample("S13",new NotebookGeneration.Options(List.of("西蓝花","食盐"),"清淡","凉拌",1,20)),
            new Sample("S14",new NotebookGeneration.Options(List.of("土豆","青椒","食用油","食盐"),"微辣","炒",2,20)),
            new Sample("S15",new NotebookGeneration.Options(List.of("草鱼","食盐"),"清淡","蒸",3,35)),
            new Sample("S16",new NotebookGeneration.Options(List.of("鸡胸肉","胡萝卜","土豆","食盐"),"家常","煮",4,50)),
            new Sample("S17",new NotebookGeneration.Options(List.of("大白菜","胡萝卜","食盐"),"清淡","凉拌",2,20)),
            new Sample("S18",new NotebookGeneration.Options(List.of("牛肉(瘦)","青椒","食用油","食盐"),"家常","炒",3,30)),
            new Sample("S19",new NotebookGeneration.Options(List.of("豆腐(北)","鸡蛋","食盐"),"清淡","蒸",2,30)),
            new Sample("S20",new NotebookGeneration.Options(List.of("猪肉(瘦)","大白菜","食盐"),"家常","煮",3,35)));

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (4_285_700L + LIMIT > 111_293_700L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(LIMIT).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
