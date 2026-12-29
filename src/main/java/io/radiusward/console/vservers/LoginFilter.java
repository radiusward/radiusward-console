/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/**
 * What the Login log shows: a search, filters, a time window, and where the page starts ({@code before}: an id, older
 * rows). {@code why}: a kind of reject; {@code ssid}: the SSID itself, not a word that a user's name may hold too.
 */
public record LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
        Instant from, Instant to, Long before, String why, String ssid, String user, boolean group, String device,
        String groupSort, int groupPage, String inGroup, String gave) {

    /**
     * The kinds a filter offers: by protocol, by how the device connected (the NAS-Port-Type it sent), devices that log
     * in with their MAC as user name, and TACACS+ authorizations of a command.
     */
    static final List<String> KINDS = List.of("radius", "wifi", "wired", "virtual", "mac", "tacacs", "commands");

    /** The kinds of reject for the quick filters: a wrong password, a user no store knows. */
    static final List<String> WHYS = List.of("password", "unknown");

    /** No group's: the Authorization tab's "in no group", and a reply of none. */
    static final String NONE = "-";

    public LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before, String why, String ssid, String user, boolean group,
            String device, String groupSort, int groupPage) {
        this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, user, group, device, groupSort,
                groupPage, "", "");
    }

    public LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before, String why, String ssid, String user, boolean group) {
        this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, user, group, "", "", 0);
    }

    public LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before, String why, String ssid) {
        this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, "", false);
    }

    /** The same filter without the result and reason: what the counts and the strip over time count. */
    LoginFilter anyResult() {
        return new LoginFilter(q, vs, nas, kind, "", "", window, from, to, null, "", ssid, user, false, device, "", 0,
                inGroup, gave);
    }

    public LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before) {
        this(q, vs, nas, kind, result, reason, window, from, to, before, "");
    }

    public LoginFilter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before, String why) {
        this(q, vs, nas, kind, result, reason, window, from, to, before, why, "");
    }

    public LoginFilter {
        inGroup = inGroup == null ? "" : inGroup.trim();
        gave = gave == null ? "" : gave.trim();
        device = device == null ? "" : device.trim();
        groupSort = "last".equals(groupSort) ? groupSort : ""; // most repeats first, unless the newest asked
        groupPage = Math.max(0, Math.min(groupPage, 10_000));
        user = user == null ? "" : user.trim();
        ssid = ssid == null ? "" : ssid.trim();
        why = why != null && WHYS.contains(why) ? why : "";
        q = q == null ? "" : q.trim();
        vs = vs == null ? "" : vs.trim();
        nas = nas == null ? "" : nas.trim();
        kind = kind != null && KINDS.contains(kind) ? kind : "";
        result = "rejected".equals(result) || "accepted".equals(result) || "without-code".equals(result) ? result
                : "";
        reason = reason == null ? "" : reason.trim();
        window = switch (window == null ? "" : window) {
            case "today", "7d", "custom" -> window;
            default -> "hour";
        };
    }

    /** From when, where the viewer is. */
    Instant since(Instant now, ZoneId zone) {
        return switch (window) {
            case "today" -> now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
            case "7d" -> now.minus(Duration.ofDays(7));
            case "custom" -> from != null ? from : now.minus(Duration.ofHours(1));
            default -> now.minus(Duration.ofHours(1));
        };
    }

    Instant until(Instant now) {
        return "custom".equals(window) && to != null ? to : now;
    }

    /** The window in words, for the tiles and the footer. */
    public String windowText() {
        return switch (window) {
            case "today" -> "today";
            case "7d" -> "in 7 days";
            case "custom" -> from == null && to == null ? "last hour (no dates chosen)" : "in the chosen time";
            default -> "last hour";
        };
    }

    /** The window in a sentence: "in the last 7 days", "in the last hour", "today". */
    public String windowLong() {
        return switch (window) {
            case "today" -> "today";
            case "7d" -> "in the last 7 days";
            case "custom" -> from == null && to == null ? "in the last hour (no dates chosen)" : "in the chosen time";
            default -> "in the last hour";
        };
    }

    /** The window before this one, as long, in words: what the trend compares with. */
    public String previousText() {
        return switch (window) {
            case "7d" -> "the 7 days before";
            case "hour" -> "the hour before";
            case "today" -> "by this time yesterday";
            default -> "the same time before";
        };
    }

    /** Custom, but no start given: the page asks for one. */
    public boolean customWithoutDates() {
        return "custom".equals(window) && from == null && to == null;
    }
}
