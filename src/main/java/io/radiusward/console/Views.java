/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** How pages show times (in the viewer's zone, see {@link ViewerZone}) and browsers. */
public final class Views {

    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);

    private Views() {}

    /** "today 10:02", "yesterday 17:20", "12 Dec 23:58" or "never". */
    /**
     * A link with only the parameters that have a value: {@code link("/team", "selected", "otto", "role", "", "status",
     * null)} is {@code /team?selected=otto}. Values are URL-encoded.
     */
    public static String link(String path, String... namesAndValues) {
        StringBuilder out = new StringBuilder(path);
        char sep = '?';
        for (int i = 0; i + 1 < namesAndValues.length; i += 2) {
            String value = namesAndValues[i + 1];
            if (value != null && !value.isEmpty()) {
                out.append(sep).append(namesAndValues[i]).append('=')
                        .append(java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8));
                sep = '&';
            }
        }
        return out.toString();
    }

    public static String when(Instant t, Instant now, ZoneId zone) {
        if (t == null) {
            return "never";
        }
        var at = t.atZone(zone);
        LocalDate today = now.atZone(zone).toLocalDate();
        if (at.toLocalDate().equals(today)) {
            return "today " + at.format(TIME);
        }
        if (at.toLocalDate().equals(today.minusDays(1))) {
            return "yesterday " + at.format(TIME);
        }
        return at.format(DAY_TIME);
    }

    /** "Firefox · macOS" from a User-Agent. */
    public static String browser(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "unknown browser";
        }
        String b = userAgent.contains("Firefox/") ? "Firefox" : userAgent.contains("Edg/") ? "Edge"
                : userAgent.contains("Chrome/") ? "Chrome" : userAgent.contains("Safari/") ? "Safari"
                : userAgent.contains("curl/") ? "curl" : "another browser";
        String os = userAgent.contains("Mac OS X") ? "macOS" : userAgent.contains("Windows") ? "Windows"
                : userAgent.contains("Android") ? "Android" : userAgent.contains("iPhone") || userAgent.contains("iPad") ? "iOS"
                : userAgent.contains("Linux") ? "Linux" : "";
        return os.isEmpty() ? b : b + " · " + os;
    }

}
