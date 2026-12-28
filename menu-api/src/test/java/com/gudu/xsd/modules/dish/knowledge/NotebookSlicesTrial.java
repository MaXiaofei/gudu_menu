package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookSlicesTrial {
    static final String BATCH = "notebook-slices-38-06";
    static final long LIMIT = 58_854_400L;
    static final List<Sample> INPUTS = NotebookStabilityTrial.INPUTS.subList(9,20);

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (9_090_100L + LIMIT > 67_944_500L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(LIMIT).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
