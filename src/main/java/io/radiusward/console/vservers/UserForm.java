/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A user as the forms edit it, in the API's fields (ADR 0083): groups as a comma-separated list in their order, reply
 * items one per line. A password is typed or generated only on Add and on Reset password; the drawer's Save keeps it.
 */
public record UserForm(String name, String fullName, String groups, String logsInWith, String passwordWorksWith,
        String password, boolean generate, boolean disabled, String expiration, String loginTime,
        String simultaneousUse, String poolName, String replies) {

    public UserForm {
        name = trim(name);
        fullName = trim(fullName);
        groups = String.join(", ", List.of(trim(groups).split("\\s*,\\s*")).stream().filter(g -> !g.isBlank()).toList());
        logsInWith = "certificate".equals(trim(logsInWith)) || "mac".equals(trim(logsInWith)) ? trim(logsInWith)
                : "password";
        passwordWorksWith = "pap".equals(trim(passwordWorksWith)) ? "pap" : "peap";
        password = password == null ? "" : password;
        expiration = trim(expiration);
        loginTime = trim(loginTime);
        simultaneousUse = trim(simultaneousUse);
        poolName = trim(poolName);
        replies = replies == null ? "" : replies.strip().replace("\r\n", "\n");
    }

    /** A new user's form: a generated password that works with PEAP. */
    static UserForm fresh() {
        return new UserForm("", "", "", "password", "peap", "", true, false, "", "", "", "", "");
    }

    /** {@code u} as the drawer edits it. */
    static UserForm of(Users.User u) {
        return new UserForm(u.name(), u.fullName(), String.join(", ", u.groups()),
                u.device() && (u.logsInWith().equals("mac") || u.password().equals("none")) ? "mac"
                        : u.password().equals("none") ? "certificate" : "password",
                u.password().equals("bcrypt") ? "pap" : "peap",
                "", false, u.disabled(), u.expiration(), u.loginTime(), u.simultaneousUse(), u.poolName(), u.replies());
    }

    /** This form without the password typed: never sent back into a page. */
    UserForm withoutPassword() {
        return new UserForm(name, fullName, groups, logsInWith, passwordWorksWith, "", generate, disabled, expiration,
                loginTime, simultaneousUse, poolName, replies);
    }

    /** The groups, in order. */
    public List<String> groupList() {
        return groups.isEmpty() ? List.of() : List.of(groups.split(", "));
    }

    /**
     * The body the API takes; {@code withPassword}: the password typed or one to generate (Add, Reset), else none, so
     * the one the user has stays.
     */
    String json(boolean withPassword) {
        JsonObject o = new JsonObject().put("fullName", fullName).put("groups", groups).put("logsInWith", logsInWith)
                .put("disabled", Boolean.toString(disabled)).put("expiration", expiration).put("loginTime", loginTime)
                .put("simultaneousUse", simultaneousUse).put("poolName", poolName).put("replies", replies);
        if (!name.isEmpty()) {
            o.put("name", name);
        }
        if (withPassword && logsInWith.equals("password")) {
            o.put("passwordWorksWith", passwordWorksWith);
            if (generate || password.isEmpty()) {
                o.put("generatePassword", "true");
            } else {
                o.put("password", password);
            }
        }
        return o.encode();
    }

    /** What differs from {@code before}, in the form's words, for the audit log and the save bar; never a password. */
    static Map<String, String> changes(UserForm before, UserForm after) {
        Map<String, String> out = new LinkedHashMap<>();
        String[][] rows = {
            {after.logsInWith().equals("mac") ? "name" : "full name", before == null ? null : before.fullName(), after.fullName()},
            {"groups", before == null ? null : before.groups(), after.groups()},
            {"logs in with", before == null ? null : before.logsInWith(), after.logsInWith()},
            {"status", before == null ? null : before.disabled() ? "disabled" : "active",
                    after.disabled() ? "disabled" : "active"},
            {"expires", before == null ? null : before.expiration(), after.expiration()},
            {"allowed hours", before == null ? null : before.loginTime(), after.loginTime()},
            {"devices at once", before == null ? null : before.simultaneousUse(), after.simultaneousUse()},
            {"address pool", before == null ? null : before.poolName(), after.poolName()},
            {"sent on accept", before == null ? null : before.replies().replace("\n", "; "),
                    after.replies().replace("\n", "; ")}};
        for (String[] r : rows) {
            if (r[1] == null) {
                if (!r[2].isEmpty() && !r[2].equals("active")) {
                    out.put(r[0], r[2]);
                }
            } else if (!Objects.equals(r[1], r[2])) {
                out.put(r[0], or(r[1]) + " → " + or(r[2]));
            }
        }
        return out;
    }

    private static String or(String s) {
        return s == null || s.isEmpty() ? "none" : s;
    }

    private static String trim(String s) {
        return s == null ? "" : s.strip();
    }
}
