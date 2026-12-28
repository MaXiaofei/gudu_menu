package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.common.tenant.TenantContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.*;
import java.util.List;

import static com.gudu.xsd.modules.dish.knowledge.NotebookGenerationTest.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit, single-use synthetic batch. No user input, provider override or rerun. */
class NotebookCloudTrial {
    static final Path ROOT = Path.of("data","recipe-notebook",BATCH);
    static void running() {
        for (Path path : List.of(ROOT,ROOT.getParent(),ROOT.getParent().getParent(),ROOT.resolve("ledger.mv.db")))
            if (Files.isSymbolicLink(path)) throw new IllegalStateException("unsafe path");
        if (!Files.notExists(ROOT.resolve("STOP"),LinkOption.NOFOLLOW_LINKS)
                || !Long.toString(MAX).equals(System.getenv("GUDU_NOTEBOOK_CAP")))
            throw new IllegalStateException("stopped");
    }

    @Test void oneSyntheticCreation() throws Exception {
        running();
        var cfg = settings(System.getenv("DASHSCOPE_API_KEY"));
        if (!cfg.ready() || !BATCH.equals(System.getenv("GUDU_NOTEBOOK_BATCH"))) throw new IllegalStateException("preflight");
        Files.createDirectories(ROOT);
        Files.writeString(ROOT.resolve("claimed"),BATCH+" "+MAX,StandardOpenOption.CREATE_NEW);
        var source = new DriverManagerDataSource("jdbc:h2:file:"+ROOT.resolve("ledger").toAbsolutePath()
                +";MODE=MySQL;DATABASE_TO_LOWER=TRUE");
        TenantContextHolder.set(RouteTrial.ACTOR);
        try (var trial = new RouteTrial(source,unused -> {throw new AssertionError();},NotebookCloudTrial::running)) {
            var model = NotebookGeneration.isolated(trial.db,budget(trial,cfg),RouteTrial.TIME,cfg);
            var task = open(trial,BATCH);
            try {
                var response = model.evaluate(LegacyNotebookProtocol.INSTANCE,QUESTION,NotebookCloudTrial::running,trial.meter,task);
                Files.writeString(ROOT.resolve("draft.json"),RouteTrial.JSON.writeValueAsString(response),StandardOpenOption.CREATE_NEW);
                assertThat(response.title()).contains("黄瓜");
                assertThat(response.ingredients()).hasSize(2);
                assertThat(String.join("",response.steps())).contains("黄瓜","盐");
            } finally {
                var stats = trial.meter.stats(task);
                var totals = trial.db.sql.queryForList("select spent,reserved,blocked from recipe_month");
                var report = BATCH+" "+stats+" "+totals;
                Files.writeString(ROOT.resolve("report.txt"),report,StandardOpenOption.CREATE_NEW);
                System.out.println(report);
            }
        } finally { TenantContextHolder.clear(); }
    }
}
