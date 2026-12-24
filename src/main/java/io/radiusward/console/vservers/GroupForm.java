/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A group as its form edits it (ADR 0083): the VLAN, allowed hours, devices at once, session time ({@code 8h},
 * {@code 90m} or seconds), address pool, conditions and other reply items one a line.
 */
public record GroupForm(String name, String vlan, String loginTime, String simultaneousUse, String sessionTime,
        String poolName, String onlyWhen, String replies) {

    public GroupForm {
        name = trim(name);
        vlan = trim(vlan);
        loginTime = trim(loginTime);
        simultaneousUse = trim(simultaneousUse);
        sessionTime = trim(sessionTime).replace(" ", "");
        poolName = trim(poolName);
        onlyWhen = onlyWhen == null ? "" : onlyWhen.strip().replace("\r\n", "\n");
        replies = replies == null ? "" : replies.strip().replace("\r\n", "\n");
    }

    static GroupForm fresh() {
        return new GroupForm("", "", "", "", "", "", "", "");
    }

    static GroupForm of(Users.Group g) {
        return new GroupForm(g.name(), g.vlan(), g.loginTime(), g.simultaneousUse(), duration(g.sessionTimeout())
                .replace(" ", "").replace("min", "m"), g.poolName(), g.onlyWhen(), g.replies());
    }

    /** {@code 8h}, {@code 90m}, {@code 3600} or {@code 3600s} in seconds; as typed when it is none of these. */
    static String seconds(String text) {
        String t = text.toLowerCase(java.util.Locale.ROOT);
        if (t.matches("\\d+h")) {
            return Long.toString(Long.parseLong(t.substring(0, t.length() - 1)) * 3600);
        }
        if (t.matches("\\d+m(in)?")) {
            return Long.toString(Long.parseLong(t.replaceAll("\\D", "")) * 60);
        }
        if (t.matches("\\d+s?")) {
            return t.replace("s", "");
        }
        return text;
    }

    /** Seconds in words: {@code 8 h}, {@code 90 min}, {@code 45 s}; empty for none. */
    static String duration(String seconds) {
        if (seconds == null || !seconds.matches("\\d+")) {
            return seconds == null ? "" : seconds;
        }
        long s = Long.parseLong(seconds);
        return s % 3600 == 0 ? s / 3600 + " h" : s % 60 == 0 ? s / 60 + " min" : s + " s";
    }

    String json() {
        JsonObject o = new JsonObject().put("vlan", vlan).put("loginTime", loginTime)
                .put("simultaneousUse", simultaneousUse).put("sessionTimeout", seconds(sessionTime))
                .put("poolName", poolName).put("onlyWhen", onlyWhen).put("replies", replies);
        if (!name.isEmpty()) {
            o.put("name", name);
        }
        return o.encode();
    }

    /** What differs from {@code before}, in the form's words. */
    static Map<String, String> changes(GroupForm before, GroupForm after) {
        Map<String, String> out = new LinkedHashMap<>();
        String[][] rows = {
            {"VLAN", before == null ? null : before.vlan(), after.vlan()},
            {"allowed hours", before == null ? null : before.loginTime(), after.loginTime()},
            {"devices at once", before == null ? null : before.simultaneousUse(), after.simultaneousUse()},
            {"session time", before == null ? null : duration(seconds(before.sessionTime())),
                    duration(seconds(after.sessionTime()))},
            {"address pool", before == null ? null : before.poolName(), after.poolName()},
            {"only when", before == null ? null : before.onlyWhen().replace("\n", "; "),
                    after.onlyWhen().replace("\n", "; ")},
            {"also sends", before == null ? null : before.replies().replace("\n", "; "),
                    after.replies().replace("\n", "; ")}};
        for (String[] r : rows) {
            if (r[1] == null) {
                if (!r[2].isEmpty()) {
                    out.put(r[0], r[2]);
                }
            } else if (!Objects.equals(r[1], r[2])) {
                out.put(r[0], (r[1].isEmpty() ? "none" : r[1]) + " → " + (r[2].isEmpty() ? "none" : r[2]));
            }
        }
        return out;
    }

    private static String trim(String s) {
        return s == null ? "" : s.strip();
    }
}
