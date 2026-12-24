/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One line of the audit log: who did what, in plain words, and the details behind it.
 *
 * @param actor an operator, {@code system}, or {@code null} for a failed sign-in
 * @param vserver the virtual server the entry belongs to, or {@code null} when it is console-wide
 * @param details flat values only, never secrets (a changed secret is recorded as "changed")
 */
public record AuditEntry(
        Instant at,
        String actor,
        String actorAddress,
        Kind kind,
        String area,
        String objectType,
        String objectId,
        String vserver,
        String sentence,
        Map<String, String> details) {

    public AuditEntry {
        details = details == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(details)); // keeps its order
    }

    /** The kinds the audit log screen filters by. */
    public enum Kind {
        CHANGE,
        ACTION,
        SECURITY,
        DELETE,
        SIGN_IN;

        /** The value in {@code console_audit.kind}. */
        public String column() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /** The details as a JSON object of strings in their order, for {@code console_audit.details}. */
    public String detailsJson() {
        StringBuilder json = new StringBuilder("{");
        details.entrySet().forEach(e -> {
            if (json.length() > 1) {
                json.append(',');
            }
            quote(json, e.getKey()).append(':');
            quote(json, e.getValue());
        });
        return json.append('}').toString();
    }

    private static StringBuilder quote(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"');
    }
}
