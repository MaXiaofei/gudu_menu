package com.gudu.xsd.modules.agent.interfaces;

import com.gudu.xsd.common.R;
import com.gudu.xsd.common.web.ClientSource;
import com.gudu.xsd.modules.agent.application.notebook.DraftRules;
import com.gudu.xsd.modules.agent.application.notebook.MemoryAdvice;
import com.gudu.xsd.modules.agent.application.notebook.RecipeNotebook;
import com.gudu.xsd.modules.agent.recipe.NotebookFlow;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/agent/notebook")
@RequiredArgsConstructor
public class NotebookController {
    private static final String FAMILY = "X-Notebook-Family";
    private final NotebookFlow flow;
    private final RecipeNotebook book;

    public record Suggest(String input,MemoryAdvice.Audience audience) {}
    public record Preference(String request,String category,String text,boolean confirmed) {}
    public record Revision(long id,long version,String text,boolean confirmed) {}
    public record Decision(long id,long version,Boolean approve) {}
    public record Remove(RecipeNotebook.Kind kind,long id,long version) {}
    public record Edit(long id,long version,DraftRules.Draft draft) {}

    @ModelAttribute
    void mini(@RequestHeader(value=ClientSource.HEADER,required=false) String client) {
        if (!ClientSource.isMiniProgram(client)) throw new IllegalArgumentException();
    }

    @GetMapping("/status")
    public R<?> status() { return R.ok(flow.status()); }

    @GetMapping("/list")
    public R<?> list(@RequestHeader(FAMILY) String family,@RequestParam RecipeNotebook.Kind kind,
                     @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit) {
        return R.ok(flow.list(family,kind,offset,limit));
    }

    @PostMapping("/advise")
    public R<?> advise(@RequestHeader(FAMILY) String family,@RequestBody Suggest value) {
        return R.ok(flow.advise(family,value.input,value.audience));
    }

    @PostMapping("/remember")
    public R<?> remember(@RequestHeader(FAMILY) String family,@RequestBody Preference value) {
        return R.ok(flow.change(family,() -> book.remember(value.request,value.category,value.text,value.confirmed)));
    }

    @PostMapping("/propose")
    public R<?> propose(@RequestHeader(FAMILY) String family,@RequestBody Preference value) {
        return R.ok(flow.change(family,() -> book.propose(value.request,value.text,value.confirmed)));
    }

    @PostMapping("/revise")
    public R<?> revise(@RequestHeader(FAMILY) String family,@RequestBody Revision value) {
        return R.ok(flow.change(family,() -> book.revise(value.id,value.version,value.text,value.confirmed)));
    }

    @PostMapping("/decide")
    public R<?> decide(@RequestHeader(FAMILY) String family,@RequestBody Decision value) {
        if (value.approve==null) return R.fail("请选择批准或拒绝");
        return R.ok(flow.change(family,() -> book.decide(value.id,value.version,value.approve)));
    }

    @PostMapping("/delete")
    public R<?> delete(@RequestHeader(FAMILY) String family,@RequestBody Remove value) {
        return R.ok(flow.change(family,() -> { book.delete(value.kind,value.id,value.version); return true; }));
    }

    @PostMapping("/create")
    public R<?> create(@RequestHeader(FAMILY) String family,@RequestBody NotebookFlow.Create value) {
        return R.ok(flow.create(family,value));
    }

    @PostMapping("/edit")
    public R<?> edit(@RequestHeader(FAMILY) String family,@RequestBody Edit value) {
        return R.ok(flow.change(family,() -> book.edit(value.id,value.version,value.draft)));
    }

    @PostMapping("/save")
    public R<?> save(@RequestHeader(FAMILY) String family,@RequestBody Revision value) {
        return R.ok(flow.save(family,value.id,value.version,value.confirmed));
    }

    @ExceptionHandler(RecipeNotebook.IngredientChanged.class)
    public R<?> changed(RecipeNotebook.IngredientChanged error) {
        return R.fail(error.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.bind.MissingRequestHeaderException.class})
    public R<?> rejected() {
        return R.fail("操作未完成，请刷新并检查权限、食材和版本。请勿重复提交云端请求。");
    }
}
