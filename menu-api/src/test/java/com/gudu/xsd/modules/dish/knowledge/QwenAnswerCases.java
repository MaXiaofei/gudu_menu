package com.gudu.xsd.modules.dish.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** 固定合成样本。期望步号按原文独立定义，仅供评分。 */
final class QwenAnswerCases {
    record Sample(String id, String action, List<String> steps, List<Integer> expected) {
        Sample {
            steps = List.copyOf(steps);
            expected = List.copyOf(expected);
        }
    }

    private QwenAnswerCases() {}

    private static Sample row(String id, String action, List<String> steps, Integer... expected) {
        return new Sample(id, action, steps, List.of(expected));
    }

    static List<Sample> all() {
        return List.of(
                row("D01", "蒸熟", List.of("摆好面团", "上锅蒸熟", "取出放凉"), 2),
                row("D02", "撒葱", List.of("切好葱花", "不要撒葱", "出锅后撒葱"), 3),
                row("H01", "沥水", List.of("洗净青菜", "捞出沥水", "放入盘中"), 2),
                row("H02", "收汁", List.of("大火收汁", "装入碗中", "小火收汁", "关火盛出"), 1, 3),
                row("H03", "焯水", List.of("洗净菌菇", "无需焯水", "直接装盘")),
                row("H04", "切碎", List.of("备好香芹", "将香芹切成碎末", "拌入酱料"), 2),
                row("H05", "翻面", List.of("先煎一面", "不要翻面", "待边缘变金黄再翻面"), 3),
                row("H06", "加盐", List.of("倒入清水", "不加盐", "搅匀后再加盐", "撒入芝麻"), 3),
                row("H07", "搅匀", List.of("将粉料拌至均匀", "加入清水", "静置片刻"), 1),
                row("H08", "焙烤", List.of("压平面饼", "刷上一层油", "放入锅中慢煎")));
    }

    /** 本地基线只匹配原文中的动作字面量，并排除含否定词的步骤。 */
    static List<Integer> baseline(Sample row) {
        var hits = new ArrayList<Integer>();
        for (int i = 0; i < row.steps().size(); i++) {
            String step = row.steps().get(i);
            if (step.contains(row.action())
                    && !step.matches(".*(不要|无需|禁止|不能|不加|不必|不应).*"))
                hits.add(i + 1);
        }
        return List.copyOf(hits);
    }

    // 长度前缀避免分隔符歧义，包含顺序、动作、原文与独立期望。
    static String digest() {
        StringBuilder text = new StringBuilder();
        for (var row : all()) {
            append(text, row.id());
            append(text, row.action());
            append(text, Integer.toString(row.steps().size()));
            row.steps().forEach(s -> append(text, s));
            append(text, Integer.toString(row.expected().size()));
            row.expected().forEach(n -> append(text, n.toString()));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void append(StringBuilder text, String value) {
        text.append(value.length()).append(':').append(value);
    }
}
