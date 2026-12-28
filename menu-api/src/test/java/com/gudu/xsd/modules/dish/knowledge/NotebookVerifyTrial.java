package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookVerifyTrial {
    static final String BATCH = "notebook-verify-38-03";
    static final List<Sample> INPUTS = List.of(
            new Sample("V01",new NotebookGeneration.Options(List.of("大白菜","土豆","食盐"),"家常","煮",3,30)),
            new Sample("V02",new NotebookGeneration.Options(List.of("西蓝花","胡萝卜"),"清淡","蒸",1,20)),
            new Sample("V03",new NotebookGeneration.Options(List.of("番茄","白糖"),"家常","凉拌",2,10)));

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (1_678_600L + CAP > 17_729_800L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(CAP).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
