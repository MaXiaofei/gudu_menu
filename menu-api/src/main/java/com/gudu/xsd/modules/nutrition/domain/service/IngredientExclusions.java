package com.gudu.xsd.modules.nutrition.domain.service;

import java.util.*;
import java.util.regex.Pattern;

/** 硬禁用项的保守原文匹配，不能用于证明食材可用。 */
public final class IngredientExclusions {
    private static final Pattern SPACE = Pattern.compile("(?U)[\\s\u3000]+");
    private static final Map<String,String> NAMES;
    static {
        Map<String,String> names = new HashMap<>();
        IngredientSpellings.NAMES.forEach((alias, name) -> names.put(normalize(alias), normalize(name)));
        NAMES = Map.copyOf(names);
    }
    private final Set<String> terms;
    private IngredientExclusions(Set<String> terms) { this.terms = Set.copyOf(terms); }

    public static String normalize(String text) {
        return text == null ? "" : SPACE.matcher(text).replaceAll("").toLowerCase(Locale.ROOT);
    }

    public static IngredientExclusions of(Collection<String> forbidden) {
        if (forbidden == null || forbidden.isEmpty()) return new IngredientExclusions(Set.of());
        Set<String> canonical = new HashSet<>();
        for (String term : forbidden) {
            String key = normalize(term);
            if (!key.isEmpty()) canonical.add(NAMES.getOrDefault(key, key));
        }
        Set<String> expanded = new HashSet<>(canonical);
        NAMES.forEach((alias, name) -> { if (canonical.contains(name)) expanded.add(alias); });
        return new IngredientExclusions(expanded);
    }

    public boolean isEmpty() { return terms.isEmpty(); }

    public boolean matches(String raw) {
        if (terms.isEmpty() || raw == null) return false;
        String text = normalize(raw);
        return terms.stream().anyMatch(text::contains);
    }
}
