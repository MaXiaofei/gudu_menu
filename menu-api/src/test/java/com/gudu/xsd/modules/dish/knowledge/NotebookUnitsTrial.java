package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookUnitsTrial {
    static final String BATCH = "notebook-units-38-10";
    static final long LIMIT = 16_051_200L;
    static final List<Sample> INPUTS = List.of(
            new Sample("U01", NotebookFinalTrial.INPUTS.get(4).input()),
            new Sample("U02", NotebookFinalTrial.INPUTS.get(5).input()),
            new Sample("U03", new NotebookGeneration.Options(
                    List.of("豆腐(北)","鸡蛋","青椒","胡萝卜","食用油","食盐"),"家常","炒",3,25)));

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (37_619_100L + LIMIT > 53_670_300L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(LIMIT).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
