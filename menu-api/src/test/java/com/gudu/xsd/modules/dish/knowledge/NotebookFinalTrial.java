package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookFinalTrial {
    static final String BATCH = "notebook-final-38-09";
    static final long LIMIT = 53_504_000L;
    static final List<Sample> INPUTS = List.of(
            new Sample("F01",new NotebookGeneration.Options(List.of("牛肉(瘦)","青椒","食用油","食盐"),"家常","炒",3,30)),
            new Sample("F02",new NotebookGeneration.Options(List.of("草鱼","食盐"),"清淡","蒸",3,35)),
            new Sample("F03",new NotebookGeneration.Options(List.of("鸡蛋","虾仁","食盐"),"清淡","蒸",2,25)),
            new Sample("F04",new NotebookGeneration.Options(List.of("米饭","鸡蛋","胡萝卜","食用油","食盐"),"家常","炒",3,20)),
            new Sample("F05",new NotebookGeneration.Options(List.of("鸡胸肉","西蓝花","胡萝卜","青椒","食用油","食盐"),"家常","炒",4,35)),
            new Sample("F06",new NotebookGeneration.Options(List.of("猪肉(瘦)","大白菜","豆腐(北)","土豆","胡萝卜","食盐"),"清淡","煮",5,55)),
            new Sample("F07",new NotebookGeneration.Options(List.of("西蓝花","胡萝卜","土豆"),"清淡","蒸",2,30)),
            new Sample("F08",new NotebookGeneration.Options(List.of("番茄","黄瓜"),"清淡","凉拌",1,10)),
            new Sample("F09",new NotebookGeneration.Options(List.of("米饭","豆腐(北)","青椒","胡萝卜","食用油"),"家常","炒",2,25)),
            new Sample("F10",new NotebookGeneration.Options(List.of("番茄","鸡蛋","大白菜","豆腐(北)"),"清淡","煮",3,25)));

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (28_550_300L + LIMIT > 82_054_300L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(LIMIT).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
