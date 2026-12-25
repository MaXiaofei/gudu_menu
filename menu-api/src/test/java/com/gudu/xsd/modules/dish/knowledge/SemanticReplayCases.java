package com.gudu.xsd.modules.dish.knowledge;

import java.util.List;

final class SemanticReplayCases {
    private SemanticReplayCases() {}

    static List<Sample> all() {
        return List.of(
            new Sample("M01", "切碎洋葱", List.of("切碎洋葱", "胡萝卜切成薄片"), "direct", List.of(1)),
            new Sample("M02", "煎至金黄", List.of("将鸡蛋煎至金黄", "青菜焯水至熟"), "direct", List.of(1)),
            new Sample("M03", "加入少许盐", List.of("加入少许盐调味", "加入两勺酱油"), "direct", List.of(1)),
            new Sample("M04", "煮至软烂", List.of("土豆煮至软烂", "米饭煮熟后沥水"), "direct", List.of(1)),
            new Sample("M05", "加入辣椒", List.of("辣椒切碎备用", "加入辣椒翻炒"), "direct", List.of(2)),
            new Sample("M06", "先焯水再炒", List.of("西兰花先焯水", "随后下锅翻炒"), "direct", List.of(1, 2)),
            new Sample("M07", "用中火煎鱼", List.of("鱼片以中火煎熟", "锅中倒入清水"), "equivalent", List.of(1)),
            new Sample("M08", "鱼熟后关火", List.of("鱼肉熟透后立即关火", "鱼肉煎熟后装盘"), "equivalent", List.of(1)),
            new Sample("M09", "浸泡半小时", List.of("木耳泡水三十分钟", "香菇泡水十分钟"), "equivalent", List.of(1)),
            new Sample("M10", "切成薄片", List.of("姜片切成细末", "把牛肉片得薄薄的"), "equivalent", List.of(2)),
            new Sample("M11", "水开后下面", List.of("水沸腾后放入面条", "面条煮熟后捞出"), "equivalent", List.of(1)),
            new Sample("M12", "先腌肉再烤", List.of("肉块加料腌制", "腌好后入炉烤熟"), "equivalent", List.of(1, 2)),
            new Sample("M13", "加入食盐", List.of("可少量加入食盐", "加入适量酱油调味"), "unknown", List.of()),
            new Sample("M14", "豆角焯水", List.of("豆角切成小段", "蒜末放入热油"), "unknown", List.of()),
            new Sample("M15", "烤制蛋糕", List.of("蛋糕冷却后切成片", "奶油打发到硬挺"), "unknown", List.of()),
            new Sample("M16", "油炸排骨", List.of("锅中放入排骨", "葱段切成小段"), "unknown", List.of()),
            new Sample("M17", "补盐", List.of("尝味后若偏淡再加盐", "盛出装盘"), "unknown", List.of()),
            new Sample("M18", "出锅前撒葱", List.of("装盘前可撒上葱花", "开炒前放入姜片"), "unknown", List.of()),
            new Sample("M19", "加入盐", List.of("加入盐调味", "全程不加盐"), "conflict", List.of()),
            new Sample("M20", "加入糖", List.of("加入白糖调味", "全程不放糖"), "conflict", List.of()),
            new Sample("M21", "切成薄片", List.of("牛肉切成薄片", "牛肉不切薄片"), "conflict", List.of()),
            new Sample("M22", "加热食材", List.of("食材加热至沸腾", "食材全程不加热"), "conflict", List.of()),
            new Sample("M23", "加盖焖煮", List.of("盖上锅盖焖煮", "焖煮时始终不盖锅盖"), "conflict", List.of()),
            new Sample("M24", "煎熟肉片", List.of("肉片煎到全熟", "肉片禁止煎制"), "conflict", List.of())
        );
    }

    record Sample(String id, String action, List<String> steps, String relation, List<Integer> expected) {}
}
