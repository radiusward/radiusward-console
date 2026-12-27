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
}
