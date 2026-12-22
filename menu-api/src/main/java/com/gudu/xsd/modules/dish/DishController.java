package com.gudu.xsd.modules.dish;

import com.gudu.xsd.common.security.RequireAdmin;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.R;
import com.gudu.xsd.common.web.ClientSource;
import com.gudu.xsd.modules.dish.application.RecipeWriteSwitchPolicy;
import com.gudu.xsd.modules.dish.DishService.DishDetail;
import com.gudu.xsd.modules.featureswitch.domain.model.Platform;
import com.gudu.xsd.modules.member.MpPerm;
import com.baomidou.mybatisplus.core.metadata.IPage;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/dish")
@RequiredArgsConstructor
@Tag(name = "菜品")
public class DishController {

    private final DishService svc;
    private final DishQueryService querySvc;
    private final RecipeImporter recipeImporter;
    private final DishVectorService vectorSvc;
    private final com.gudu.xsd.modules.dish.application.DishCoverageAppService coverageApp;
    private final com.gudu.xsd.modules.contentsecurity.application.ContentSecurityAppService contentSecurity;
    private final RecipeWriteSwitchPolicy recipeWritePolicy;

    /** 内容安全：菜谱名称、简介、步骤文字（用户可编辑并会展示；微信不可用降级规则）。 */
    private void screen(DishSaveDTO dto) {
        if (dto == null) return;
        java.util.List<String> texts = new java.util.ArrayList<>();
        if (dto.getDish() != null) {
            texts.add(dto.getDish().getName());
            texts.add(dto.getDish().getNote());
        }
        if (dto.getSteps() != null) dto.getSteps().forEach(s -> texts.add(s.getText()));
        contentSecurity.assertUserText(com.gudu.xsd.modules.contentsecurity.domain.model.ContentPurpose.DISH_TEXT, texts.toArray(new String[0]));
    }

    /** 语义找菜请求：自然语言 query + 相似候选数/难度/时长过滤（均可选）。 */
    @lombok.Data
    public static class SemanticSearchReq {
        private String query;
        private Integer topK;
        private Integer maxDifficulty;
        private Integer maxMinutes;
    }

    /** 语义找菜结果项。 */
    public record SemanticHit(Long dishId, String name, Double score,
                              Integer difficulty, Integer cookTime) {}

    /** 语义找菜：自然语言（「清淡下饭」「酸甜口」）→ 向量相似召回菜谱。 */
    @PostMapping("/semantic-search")
    public R<List<SemanticHit>> semanticSearch(@RequestBody SemanticSearchReq req) {
        if (req.getQuery() == null || req.getQuery().isBlank()) {
            throw new BizException("请输入想吃的描述");
        }
        List<SemanticHit> hits = vectorSvc.semanticSearch(
                        req.getQuery().trim(),
                        req.getTopK() == null ? 10 : req.getTopK(),
                        req.getMaxDifficulty(), req.getMaxMinutes())
                .stream()
                .map(d -> new SemanticHit(
                        ((Number) d.getMetadata().get("dishId")).longValue(),
                        (String) d.getMetadata().get("name"),
                        d.getScore(),
                        d.getMetadata().get("difficulty") == null ? null
                                : ((Number) d.getMetadata().get("difficulty")).intValue(),
                        d.getMetadata().get("cookTime") == null ? null
                                : ((Number) d.getMetadata().get("cookTime")).intValue()))
                .toList();
        return R.ok(hits);
    }

    /** 按页对账，默认只在明确指定 repair 时重新登记已知来源。 */
    @PostMapping(value="/vector/rebuild",params="operation")
    @RequireAdmin
    public R<com.gudu.xsd.modules.dish.knowledge.RecipeWorker.AuditPage> reconcile(
            @RequestParam String operation,@RequestParam(defaultValue="0") long after) {
        if(!List.of("audit","repair").contains(operation) || after<0)throw new BizException("对账操作或游标无效");
        return R.ok(vectorSvc.reconcile(after,"repair".equals(operation)));
    }

    /** 兼容原客户端，提交分批重建或读取当前进度。 */
    @PostMapping(value="/vector/rebuild",params="!operation")
    @RequireAdmin
    public R<DishVectorService.RebuildResult> rebuildVectors() {
        return R.ok(vectorSvc.rebuildAll());
    }

    @GetMapping
    public R<List<Dish>> list() {
        return R.ok(svc.listBrowsable());
    }

    /** 多维搜索分页（放在 /{id} 之前，避免被路径变量吞掉）。 */
    @GetMapping("/search")
    public R<IPage<Dish>> search(DishSearchDTO q) {
        return R.ok(coverageApp.search(q, isLogin()));
    }

    /** 营养筛选（POST，@RequestBody 支持 nutritionLimits JSON body；GET 无法绑 Map<Long,BigDecimal>）。 */
    @PostMapping("/search")
    public R<IPage<Dish>> searchByNutrition(@RequestBody DishSearchDTO q) {
        return R.ok(coverageApp.search(q, isLogin()));
    }

    /** 覆盖率只对登录用户计算（游客浏览 coverage=null）。 */
    private static boolean isLogin() {
        try {
            return cn.dev33.satoken.stp.StpUtil.isLogin();
        } catch (Exception e) {
            return false;
        }
    }

    @GetMapping("/{id}")
    public R<DishDetail> detail(@PathVariable Long id) {
        return R.ok(svc.detail(id));
    }

    /** 份数营养：复用 NutritionCalcService。 */
    @GetMapping("/{id}/nutrition")
    public R<Map<Long, BigDecimal>> nutrition(@PathVariable Long id,
                                              @RequestParam(required = false) BigDecimal serving) {
        svc.requireVisible(id);
        return R.ok(querySvc.nutrition(id, serving));
    }

    @GetMapping("/{id}/history")
    public R<List<DishHistory>> history(@PathVariable Long id) {
        svc.requireVisible(id);
        return R.ok(querySvc.history(id));
    }

    @DeleteMapping("/{id}/history/{hid}")
    public R<?> deleteHistory(@PathVariable Long id, @PathVariable Long hid) {
        svc.requireVisible(id);
        querySvc.deleteHistory(id, hid);
        return R.ok(null);
    }

    @DeleteMapping("/{id}/history")
    public R<?> clearHistory(@PathVariable Long id) {
        svc.requireVisible(id);
        querySvc.clearHistory(id);
        return R.ok(null);
    }

    @PostMapping
    @MpPerm("dish.create")
    public R<?> save(@RequestBody DishSaveDTO dto,
                     @RequestHeader(value = ClientSource.HEADER, required = false) String client) {
        recipeWritePolicy.requireEnabled(Platform.fromClientHeader(client)); // 紧急关停：不写库
        screen(dto);
        svc.saveFull(dto);
        return R.ok(dto.getDish().getId());
    }

    /** URL 导入菜谱：抓网页 → 解析 → 落库，返回新菜品 id。 */
    @PostMapping("/import-url")
    @MpPerm("dish.create")
    public R<Long> importUrl(@RequestParam String url,
                             @RequestHeader(value = ClientSource.HEADER, required = false) String client) {
        recipeWritePolicy.requireEnabled(Platform.fromClientHeader(client));
        try {
            DishSaveDTO dto = recipeImporter.importFromUrl(url);
            screen(dto);
            svc.saveFull(dto);
            return R.ok(dto.getDish().getId());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("import-url 失败 url={} err={}", url, e.toString());
            throw new BizException("导入失败，请检查链接是否正确或稍后重试");
        }
    }

    /** 更新：先存历史快照，再保存（Controller 编排，避开 Service 循环依赖）。 */
    @PutMapping
    @MpPerm("dish.edit")
    public R<?> update(@RequestBody DishSaveDTO dto,
                       @RequestHeader(value = ClientSource.HEADER, required = false) String client) {
        recipeWritePolicy.requireEnabled(Platform.fromClientHeader(client));
        screen(dto);
        if (dto.getDish().getId() != null) {
            svc.checkWritable(dto.getDish().getId()); // 先校验写权限（别家 404 / 公共菜谱非运营 403），再写历史快照
            querySvc.snapshotBeforeUpdate(dto.getDish().getId());
        }
        svc.saveFull(dto);
        return R.ok(null);
    }

    /** 复制到我家：公共菜谱（或本家菜谱）复制为当前家庭私有菜谱，记录来源；返回新菜谱 id。 */
    @PostMapping("/{id}/fork")
    public R<Long> fork(@PathVariable Long id) {
        return R.ok(svc.fork(id));
    }

    @DeleteMapping("/{id}")
    public R<?> del(@PathVariable Long id) {
        svc.deleteFull(id);
        return R.ok(null);
    }
}
