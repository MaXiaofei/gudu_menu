package com.gudu.xsd.modules.dish.knowledge;

import com.gudu.xsd.modules.nutrition.domain.service.IngredientNameNormalizer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** 原文快照，不含图片、来源地址、用户身份或内部备注。 */
public record Recipe(
        long id,
        Long family,
        String name,
        Integer difficulty,
        Integer minutes,
        List<String> labels,
        List<Food> foods,
        List<Step> steps) {
    public Recipe {
        labels = List.copyOf(labels);
        foods = List.copyOf(foods);
        steps = List.copyOf(steps);
    }

    public record Food(long id, String name, String amount, String unit, List<String> aliases) {
        public Food {
            aliases = List.copyOf(aliases);
        }

        public String quantity() {
            return quantityWith(unit);
        }

        private String quantityWith(String label) {
            if (label == null || label.isBlank()) return "用量未知";
            // 历史导入用 0 占位。保留原文量词，不把缺失数量解释为零克。
            if (amount == null || amount.isBlank() || "0".equals(amount)) {
                return Set.of("适量", "少许", "一小把").contains(clean(label)) ? label : "用量未知";
            }
            return amount + label;
        }

        boolean matches(String q) {
            return clean(name).equals(q) || aliases.stream().map(Recipe::clean).anyMatch(q::equals);
        }
    }

    public record Step(int order, int seq, String raw) {}

    public record Span(int position, int start, int end) {}

    public record Chunk(String key, String text, List<Span> spans) {
        public Chunk {
            spans = List.copyOf(spans);
        }

        public String inputHash() {
            return hash(SPACE + "\n" + text);
        }
    }

    static final String MODEL = "tongyi-embedding-vision-flash-2026-03-06";
    static final String SPACE = "cn-beijing/" + MODEL + "/768/v1";

    static String spaceV2() {
        return SPACE.substring(0, SPACE.length() - 1) + "2";
    }

    private static String scope(Long family, long version) {
        if (family == null ? version != 0 : family <= 0 || version <= 0)
            throw new IllegalArgumentException("范围版本无效");
        return family == null ? "public/0" : "family/" + family + "/" + version;
    }

    public String digestV2(long version) {
        return hash(spaceV2() + "/" + scope(family, version) + "/" + digest());
    }

    public List<Chunk> chunksV2(long version) {
        String scope = scope(family, version);
        Recipe copy = this;
        if (family != null) {
            // 私有检索副本只包含经过筛选的必要字段。
            requireSafe(name);
            for (Food f : foods) {
                requireSafe(f.name);
                requireSafe(f.amount);
                requireSafe(f.unit);
                f.aliases.forEach(Recipe::requireSafe);
            }
            steps.forEach(s -> requireSafe(s.raw));
            copy = new Recipe(id, family, name, difficulty, minutes, List.of(), foods, steps);
        }
        return copy.withStandaloneLast().stream()
                .map(
                        c ->
                                new Chunk(
                                        c.key().replace("/v2/", "/v2/" + scope + "/"),
                                        c.text(),
                                        c.spans()))
                .toList();
    }

    private static void requireSafe(String value) {
        if (value == null) return;
        if (value.matches(
                "(?s).*(?:1[3-9][0-9]{9}|[0-9]{17}[0-9Xx]|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}|https?://|微信号|手机号|身份证|家庭地址).*"))
            throw new IllegalArgumentException("私有检索字段需核实");
    }

    public static String inputHashV2(String text, Long family, long version) {
        return hash(spaceV2() + "/" + scope(family, version) + "\n" + text);
    }

    static final int DIM = 768;
    // UTF-8 字节数作保守上界，预留服务端包装空间，无需下载分词模型。
    static final int MAX_BYTES = 960;
    static final int MAX_CHARS = 400;

    static String hash(String s) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    static String clean(String raw) {
        String s = IngredientNameNormalizer.normalize(raw);
        for (int i = 0; i < 10; i++) s = s.replace((char) ('０' + i), (char) ('0' + i));
        return s;
    }

    private static String field(Object x) {
        return x == null ? "-:" : x.toString().length() + ":" + x;
    }

    public String digest() {
        StringBuilder b =
                new StringBuilder(SPACE)
                        .append(field(id))
                        .append(field(family))
                        .append(field(name))
                        .append(field(difficulty))
                        .append(field(minutes));
        labels.forEach(l -> b.append('L').append(field(l)));
        for (Food f : foods) {
            b.append('F')
                    .append(field(f.id))
                    .append(field(f.name))
                    .append(field(f.amount))
                    .append(field(f.unit));
            f.aliases.forEach(a -> b.append('A').append(field(a)));
        }
        steps.forEach(
                s ->
                        b.append('S')
                                .append(field(s.order))
                                .append(field(s.seq))
                                .append(field(s.raw)));
        return hash(b.toString());
    }

    public List<Chunk> chunks() {
        return chunks(3);
    }

    public List<Chunk> chunks(int groupSize) {
        return chunks(groupSize, -1);
    }

    /** 隔离实验候选。旧分组与在线索引保持不变。 */
    List<Chunk> withStandaloneLast() {
        int end = steps.size() - 1;
        while (end >= 0 && clean(steps.get(end).raw).isBlank()) end--;
        return chunks(3, end).stream()
                .map(c -> new Chunk(c.key.replace("/v1/", "/v2/"), c.text, c.spans))
                .toList();
    }

    private List<Chunk> chunks(int groupSize, int standalone) {
        if (groupSize < 1 || groupSize > 3) throw new IllegalArgumentException("步骤组大小越界");
        List<Chunk> out = new ArrayList<>();
        String title = clean(name);
        String prefix = bytes(title) <= 192 ? title + " " : "";
        List<String> fields = new ArrayList<>();
        fields.add("菜名 " + title);
        labels.forEach(s -> fields.add(clean(s)));
        for (Food f : foods) {
            String unit =
                    switch (clean(f.unit)) {
                        case "g", "克" -> "克";
                        case "ml", "毫升" -> "毫升";
                        default -> clean(f.unit);
                    };
            fields.add(
                    clean(f.name)
                            + " "
                            + clean(f.quantityWith(unit))
                            + (f.aliases.isEmpty() ? "" : " 别名 " + String.join("、", f.aliases)));
        }
        String body = "";
        for (String next : fields) {
            String joined = body.isEmpty() ? next : body + "；" + next;
            if (fits(prefix, joined)) {
                body = joined;
                continue;
            }
            if (!body.isEmpty()) overview(out, prefix, body);
            int p = 0;
            while (!fits(prefix, next.substring(p))) {
                int end = cut(next, p, prefix);
                overview(out, prefix, next.substring(p, end));
                p = end;
            }
            body = next.substring(p);
        }
        if (!body.isEmpty()) overview(out, prefix, body);
        List<Span> spans = new ArrayList<>();
        body = "";
        for (int i = 0; i < steps.size(); i++) {
            String raw = steps.get(i).raw;
            if (raw == null || raw.isBlank()) continue;
            if (i == standalone) {
                if (!spans.isEmpty()) {
                    emit(out, prefix + clean(body), spans);
                    spans.clear();
                }
                emitLast(out, raw, i);
                break;
            }
            if (!spans.isEmpty()
                    && (spans.size() == groupSize || !fits(prefix, body + "；" + raw))) {
                emit(out, prefix + clean(body), spans);
                spans.clear();
                body = "";
            }
            int start = 0;
            while (!fits(prefix, raw.substring(start))) {
                int end = cut(raw, start, prefix);
                emit(
                        out,
                        prefix + clean(raw.substring(start, end)),
                        List.of(new Span(i, start, end)));
                start = end;
            }
            body += (body.isEmpty() ? "" : "；") + raw.substring(start);
            spans.add(new Span(i, start, raw.length()));
        }
        if (!spans.isEmpty()) emit(out, prefix + clean(body), spans);
        return List.copyOf(out);
    }

    private void emitLast(List<Chunk> out, String raw, int position) {
        // 空白不单独外发，首尾及片段间的空白仍属于原文证据范围。
        int contentEnd = raw.stripTrailing().length();
        int cursor = 0, start = 0;
        while (cursor < contentEnd) {
            int to = cut(raw, cursor, "");
            if (to >= contentEnd) to = raw.length();
            var text = compactClauses(raw.substring(cursor, to));
            if (!text.isBlank()) {
                emit(out, text, List.of(new Span(position, start, to)));
                start = to;
            }
            cursor = to;
        }
    }

    private static String copies(String clause, int repetitions) {
        // 数量与否定语义不做重复压缩。
        if (repetitions < 3
                || clause.codePoints()
                        .anyMatch(
                                c ->
                                        Character.isDigit(c)
                                                || "一二三四五六七八九十百千万半两少适不勿免无未别禁".indexOf(c) >= 0))
            return clause.repeat(repetitions);
        return clause;
    }

    /** 只压缩检索副本中连续、带相同标点的三次以上重复分句。引用仍按原文区间取值。 */
    static String compactClauses(String raw) {
        String value = clean(raw);
        StringBuilder out = new StringBuilder();
        String previous = null;
        int count = 0, start = 0;
        for (int i = 0; i < value.length(); i++) {
            if ("，,。！？；;".indexOf(value.charAt(i)) < 0) continue;
            String clause = value.substring(start, i + 1);
            if (!clause.equals(previous)) {
                if (count > 0) out.append(copies(previous, count));
                previous = clause;
                count = 0;
            }
            count++;
            start = i + 1;
        }
        if (count > 0) out.append(copies(previous, count));
        return out.append(value, start, value.length()).toString();
    }

    private void overview(List<Chunk> out, String prefix, String body) {
        out.add(new Chunk(id + "/v1/overview/" + out.size(), prefix + body, List.of()));
    }

    private void emit(List<Chunk> out, String text, List<Span> spans) {
        StringBuilder k = new StringBuilder(id + "/v1/steps");
        spans.forEach(
                s ->
                        k.append('/')
                                .append(s.position)
                                .append('-')
                                .append(s.start)
                                .append('-')
                                .append(s.end));
        out.add(new Chunk(k.toString(), text, spans));
    }

    private static boolean fits(String prefix, String s) {
        return s.length() <= MAX_CHARS && bytes(prefix + s) <= MAX_BYTES;
    }

    private static int cut(String s, int start, String prefix) {
        int end = start, last = start, remain = MAX_BYTES - bytes(prefix);
        while (end < s.length()) {
            int cp = s.codePointAt(end), next = end + Character.charCount(cp);
            remain -= bytes(s.substring(end, next));
            if (remain < 0 || next - start > MAX_CHARS) break;
            end = next;
            if ("。！？；\n".indexOf(cp) >= 0) last = end;
        }
        if (end == s.length()) return end;
        return last > start ? last : end;
    }
}
