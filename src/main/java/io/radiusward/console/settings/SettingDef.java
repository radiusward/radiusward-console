/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import io.quarkus.runtime.configuration.DurationConverter;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * One setting the Settings page edits: the configuration key it overrides, its kind and bounds, and which change of
 * it weakens security (and so asks for the password). Values travel as the text the configuration would hold, so a
 * saved value, a default and a value fixed by the configuration read the same way.
 *
 * @param weakens whether going from the first value to the second (both valid, as text) weakens sign-in security
 */
public record SettingDef(
        String key, Kind kind, String defaultValue, long min, long max, Set<String> choices, boolean restart,
        BiPredicate<String, String> weakens) {

    public enum Kind {
        DURATION,
        INT,
        BOOL,
        TEXT,
        ROLES,
        CHOICE,
        SECRET
    }

    static SettingDef duration(String key, String def, Duration min, Duration max, BiPredicate<String, String> weakens) {
        return new SettingDef(key, Kind.DURATION, def, min.toSeconds(), max.toSeconds(), Set.of(), false, weakens);
    }

    static SettingDef integer(String key, String def, long min, long max, BiPredicate<String, String> weakens) {
        return new SettingDef(key, Kind.INT, def, min, max, Set.of(), false, weakens);
    }

    static SettingDef bool(String key, String def, BiPredicate<String, String> weakens) {
        return new SettingDef(key, Kind.BOOL, def, 0, 0, Set.of(), false, weakens);
    }

    static SettingDef text(String key, String def, long maxLength) {
        return new SettingDef(key, Kind.TEXT, def, 0, maxLength, Set.of(), false, (a, b) -> false);
    }

    static SettingDef roles(String key, String def, Set<String> allowed, BiPredicate<String, String> weakens) {
        return new SettingDef(key, Kind.ROLES, def, 0, 0, allowed, false, weakens);
    }

    static SettingDef choice(String key, String def, Set<String> allowed) {
        return new SettingDef(key, Kind.CHOICE, def, 0, 0, allowed, false, (a, b) -> false);
    }

    static SettingDef secret(String key) {
        return new SettingDef(key, Kind.SECRET, "", 0, 0, Set.of(), false, (a, b) -> false);
    }

    /** The value as stored, or why it can't be: a message for the page, {@code null} when fine. */
    public String problemWith(String value) {
        String v = value == null ? "" : value.strip();
        try {
            return switch (kind) {
                case DURATION -> {
                    if (v.isEmpty()) {
                        yield "enter a time, like 15M or 12H";
                    }
                    long s = parseDuration(v).toSeconds();
                    yield s < min || s > max ? "between " + human(min) + " and " + human(max) : null;
                }
                case INT -> {
                    long n = Long.parseLong(v);
                    yield n < min || n > max ? "between " + min + " and " + max : null;
                }
                case BOOL -> v.equals("true") || v.equals("false") ? null : "on or off";
                case TEXT -> v.length() > max ? "at most " + max + " characters"
                        : v.chars().anyMatch(Character::isISOControl) ? "no line breaks or control characters" : null;
                case ROLES -> roles(v).stream().allMatch(choices::contains) ? null : "only " + String.join(", ", choices);
                case CHOICE -> choices.contains(v) ? null : "one of " + String.join(", ", choices);
                case SECRET -> v.length() > 1024 ? "at most 1024 characters" : null;
            };
        } catch (RuntimeException e) {
            return kind == Kind.DURATION ? "a time like 15M, 12H or 7D" : "a whole number";
        }
    }

    /** {@code 15M}, {@code 12H}, {@code 7D}, or Java's {@code PT15M}. */
    public static Duration parseDuration(String text) {
        return DurationConverter.parseDuration(text.strip().toUpperCase(Locale.ROOT));
    }

    /** A list of roles as stored: {@code admin,operator}; {@code none} or empty for none. */
    public static Set<String> roles(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (String r : Arrays.asList((text == null ? "" : text).split(","))) {
            String s = r.strip();
            if (!s.isEmpty() && !s.equals("none")) {
                out.add(s);
            }
        }
        return out;
    }

    /** "15 min", "12 h", "7 days" for seconds. */
    static String human(long seconds) {
        if (seconds % 86_400 == 0) {
            return seconds / 86_400 + (seconds == 86_400 ? " day" : " days");
        }
        if (seconds % 3_600 == 0) {
            return seconds / 3_600 + " h";
        }
        return seconds / 60 + " min";
    }

    /** How a duration reads in a field: 15M, 12H, 7D (the shortest exact unit). */
    public static String durationText(Duration d) {
        long s = d.toSeconds();
        if (s % 86_400 == 0) {
            return s / 86_400 + "D";
        }
        if (s % 3_600 == 0) {
            return s / 3_600 + "H";
        }
        if (s % 60 == 0) {
            return s / 60 + "M";
        }
        return s + "S";
    }

    static List<String> sortedChoices(Set<String> choices) {
        return choices.stream().sorted().toList();
    }
}
