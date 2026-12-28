package com.gudu.xsd.modules.agent.domain.service;

import com.gudu.xsd.modules.nutrition.domain.service.IngredientSpellings;
import java.util.Map;

/**
 * 检索用的食材 / 菜名同义词归一（方言、异写 → 菜谱库里的标准写法）。
 * 检索替换与完整名称查询分开，不改用户原话；评测 recipe_search.synonym、robustness.dialect 覆盖。
 */
public final class IngredientSynonyms {

    private IngredientSynonyms() {}

    public static String canonical(String s) {
        if (s == null || s.isBlank()) return s;
        String out = s;
        for (Map.Entry<String, String> e : IngredientSpellings.NAMES.entrySet()) out = out.replace(e.getKey(), e.getValue());
        return out;
    }
}
