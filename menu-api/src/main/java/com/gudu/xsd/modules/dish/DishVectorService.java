package com.gudu.xsd.modules.dish;

import com.gudu.xsd.modules.dish.knowledge.RecipeLookup;
import com.gudu.xsd.modules.dish.knowledge.RecipeWorker;
import com.gudu.xsd.modules.dish.mapper.DishMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import java.util.*;

/** 兼容现有调用方。业务事务只登记最新目标，不发起向量请求。 */
@RequiredArgsConstructor
@Service
public class DishVectorService {
    private final DishMapper dishMapper;
    private final RecipeWorker worker;
    private final RecipeLookup lookup;

    public void upsertDish(Long id) { worker.changed(id); }
    public void removeDish(Long id) { worker.changed(id); }
    public record RebuildResult(int total,int ok,String error) {}
    public RecipeWorker.AuditPage reconcile(long after,boolean repair) {return worker.reconcile(after,repair);}
    public RebuildResult rebuildAll(){ return worker.rebuild(); }
    public float[] embeddingOf(Long id){ return lookup.profile(id); }

    public List<Document> semanticSearch(String query,int topK,Integer maxDifficulty,Integer maxMinutes){
        var hits=lookup.search(query,topK,maxDifficulty,maxMinutes).stream().map(hit->{
            var r=hit.recipe();
            Map<String,Object> metadata=new HashMap<>();
            metadata.put("dishId",r.id());
            metadata.put("name",r.name());
            if(r.difficulty()!=null)metadata.put("difficulty",r.difficulty());
            if(r.minutes()!=null)metadata.put("cookTime",r.minutes());
            return Document.builder().id(Long.toString(r.id())).text(r.name()).score(hit.score()).metadata(metadata).build();
        }).toList();
        return visibleOnly(hits);
    }

    // 保留调用方自己的租户拦截与下架复核。
    List<Document> visibleOnly(List<Document> hits) {
        if (hits == null || hits.isEmpty()) return List.of();
        List<Long> ids = hits.stream().map(d -> d.getMetadata().get("dishId"))
                .filter(o -> o instanceof Number).map(o -> ((Number) o).longValue()).distinct().toList();
        if (ids.isEmpty()) return List.of();
        // 已下架的公共菜谱不出现在语义检索结果里（V101，新入口隐藏）
        java.util.Set<Long> visible = dishMapper.selectBatchIds(ids).stream().filter(d -> !d.isOffline()).map(Dish::getId)
                .collect(java.util.stream.Collectors.toSet());
        return hits.stream().filter(d -> d.getMetadata().get("dishId") instanceof Number n
                && visible.contains(n.longValue())).toList();
    }
}
