package com.minecraftaws.sidecar.players;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Player lists as stored in SSM: {@code Alice,Bob}, or {@code -} for nobody. Comparisons ignore case. */
public final class NameList {

    private NameList() {}

    public static List<String> parse(String value) {
        if (value == null || value.isBlank() || value.trim().equals("-")) {
            return List.of();
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String raw : value.split(",")) {
            String name = raw.trim();
            if (!name.isEmpty() && seen.add(name.toLowerCase(Locale.ROOT))) {
                out.add(name);
            }
        }
        return out;
    }

    /** Names in {@code a} but not in {@code b} (case-insensitive). */
    public static List<String> minus(List<String> a, List<String> b) {
        Set<String> lower = new java.util.HashSet<>();
        b.forEach(n -> lower.add(n.toLowerCase(Locale.ROOT)));
        return a.stream().filter(n -> !lower.contains(n.toLowerCase(Locale.ROOT))).toList();
    }
}
