package com.gudu.xsd.modules.nutrition.domain.service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 仅共享同一食材的方言、异写。不得加入食材分类、替代品或不同加工形态。 */
public final class IngredientSpellings {
    private IngredientSpellings() {}

    /** 保留检索分词前的替换顺序。问答只对完整名称查表。 */
    public static final Map<String, String> NAMES;
    static {
        var names = new LinkedHashMap<String, String>();
        names.put("西蓝花", "西兰花");
        names.put("西红柿", "番茄");
        names.put("马铃薯", "土豆");
        names.put("洋芋", "土豆");
        names.put("地蛋", "土豆");
        names.put("豆付", "豆腐");
        names.put("卷心菜", "包菜");
        names.put("圆白菜", "包菜");
        names.put("番薯", "红薯");
        names.put("地瓜", "红薯");
        NAMES = Collections.unmodifiableMap(names);
    }

    public static String exactName(String name) {
        return NAMES.getOrDefault(name, name);
    }
}
