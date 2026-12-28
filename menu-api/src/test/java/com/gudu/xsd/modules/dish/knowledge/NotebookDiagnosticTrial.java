package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookDiagnosticTrial {
    static final String BATCH = "notebook-diagnose-38-04";
    static final List<Sample> INPUTS = List.of(
            new Sample("D01",new NotebookGeneration.Options(List.of("番茄","白糖"),"家常","凉拌",2,10)),
            new Sample("D02",new NotebookGeneration.Options(List.of("黄瓜","胡萝卜","食盐"),"清淡","凉拌",2,15)),
            new Sample("D03",new NotebookGeneration.Options(List.of("青椒","鸡蛋","食用油","食盐"),"家常","炒",2,20)));

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (2_931_800L + CAP > 18_983_000L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(CAP).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
