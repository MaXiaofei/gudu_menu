package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookPlainTrial {
    static final String BATCH = "notebook-plain-38-08";
    static final long LIMIT = 107_008_000L;
    static final List<Sample> INPUTS = NotebookStabilityTrial.INPUTS;

    static void verify(Path root,String key,RouteModel.Transport fake) throws Exception {
        if (13_835_300L + LIMIT > 120_843_300L) throw new IllegalStateException("CAP");
        execute(root,key,fake,BATCH,INPUTS);
    }

    @Test void isolated() throws Exception {
        if (!BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))
                || !Long.toString(LIMIT).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("NO_BATCH");
        verify(Path.of("data","recipe-notebook",BATCH),System.getenv("DASHSCOPE_API_KEY"),null);
    }
}
