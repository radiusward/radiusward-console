/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import java.util.List;

/** The ways a MAC address is written: a search for one finds it as the store, the NAS or the log keeps it. */
public final class MacText {

    private static final String ANY =
            "[0-9A-Fa-f]{12}|([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|([0-9A-Fa-f]{4}\\.){2}[0-9A-Fa-f]{4}";

    private MacText() {}

    /** What to search for {@code text}: itself, or for a whole MAC address each way of writing it. */
    public static List<String> searches(String text) {
        String t = text == null ? "" : text.strip();
        if (!t.matches(ANY)) {
            return List.of(t);
        }
        String hex = t.replaceAll("[^0-9A-Fa-f]", "");
        String pairs = hex.replaceAll("(..)(?!$)", "$1:");
        return List.of(hex, pairs, pairs.replace(':', '-'), hex.replaceAll("(....)(?!$)", "$1."));
    }

    private static final java.util.regex.Pattern NAMED =
            java.util.regex.Pattern.compile("\\b(device|user) ([0-9A-Fa-f]{12})(?![0-9A-Za-z])");

    /** {@code text} with the MAC of each "device …" or "user …" in it written with its colons, as the pages show it. */
    public static String shown(String text) {
        return text == null ? null : NAMED.matcher(text).replaceAll(m -> m.group(1) + " " + colons(m.group(2)));
    }

    /** A name as the pages show it: 12 hex digits as a MAC with its colons, any other as it is. */
    public static String name(String name) {
        return name != null && name.matches("[0-9A-Fa-f]{12}") ? colons(name) : name;
    }

    private static String colons(String hex) {
        return hex.toLowerCase(java.util.Locale.ROOT).replaceAll("(..)(?!$)", "$1:");
    }
}
