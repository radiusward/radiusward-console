/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The Authorization tab's Edit form: a virtual server's usage counters ({@code auth.counters}, {@code
 * auth.counter.<name>.*} and their database) and its rules file ({@code auth.rules}). Only a stored virtual server with
 * authentication of its own has them; every other {@code auth.*} setting is kept as it is.
 */
public record LimitsForm(List<Counter> counters, String rules, String rulesReload, String sqlUrl, String sqlUser,
        String sqlPassword, boolean hasSqlPassword) {

    static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,39}");
    static final Pattern ITEM = Pattern.compile("[A-Za-z][A-Za-z0-9-]{0,63}");
    static final List<String> KINDS = List.of("time", "octets");
    static final List<String> RESETS = List.of("daily", "weekly", "monthly", "never");
    static final String SQL_PASSWORD = "auth.counter.sql.password";
    /** Keys of the counters' connection and the first-login query: not a counter's name. */
    private static final Set<String> NOT_NAMES = Set.of("sql", "first");

    /** A usage counter: the check item with each user's limit, what it counts, when it starts again. */
    public record Counter(String name, String check, String kind, String reset, String reply, String query) {

        public Counter {
            name = trim(name);
            check = trim(check);
            kind = trim(kind).isEmpty() ? "time" : trim(kind);
            reset = trim(reset).isEmpty() ? "daily" : trim(reset);
            reply = trim(reply);
            query = trim(query);
        }

        boolean blank() {
            return name.isEmpty() && check.isEmpty() && reply.isEmpty() && query.isEmpty();
        }

        static Counter empty() {
            return new Counter("", "", "time", "daily", "", "");
        }
    }

    public LimitsForm {
        rules = trim(rules);
        rulesReload = trim(rulesReload);
        sqlUrl = trim(sqlUrl);
        sqlUser = trim(sqlUser);
        sqlPassword = sqlPassword == null ? "" : sqlPassword;
    }

    /** The form as a virtual server's settings have it now. */
    static LimitsForm of(Map<String, String> settings, Set<String> secretNames) {
        List<Counter> counters = new ArrayList<>();
        for (String n : names(settings.get("auth.counters"))) {
            String p = "auth.counter." + n + ".";
            counters.add(new Counter(n, settings.get(p + "check"), settings.get(p + "kind"), settings.get(p + "reset"),
                    settings.get(p + "reply"), settings.get(p + "query")));
        }
        return new LimitsForm(counters, settings.get("auth.rules"), settings.get("auth.rules.reload.interval"),
                settings.get("auth.counter.sql.url"), settings.get("auth.counter.sql.user"), "",
                secretNames.contains(SQL_PASSWORD));
    }

    /** The form as posted: counter rows {@code counter<i>.name}, … until the first missing index. */
    static LimitsForm from(Map<String, List<String>> f, boolean hadPassword) {
        List<Counter> counters = new ArrayList<>();
        for (int i = 0; f.containsKey("counter" + i + ".name"); i++) {
            String p = "counter" + i + ".";
            counters.add(new Counter(first(f, p + "name"), first(f, p + "check"), first(f, p + "kind"),
                    first(f, p + "reset"), first(f, p + "reply"), first(f, p + "query")));
        }
        return new LimitsForm(counters, first(f, "rules"), first(f, "rulesReload"), first(f, "sqlUrl"),
                first(f, "sqlUser"), first(f, "sqlPassword"), hadPassword);
    }

    /** The rows that are filled in, the blank ones dropped. */
    public List<Counter> filled() {
        return counters.stream().filter(c -> !c.blank()).toList();
    }

    /** One more empty row, nothing saved. */
    LimitsForm withRow() {
        List<Counter> more = new ArrayList<>(counters);
        more.add(Counter.empty());
        return new LimitsForm(more, rules, rulesReload, sqlUrl, sqlUser, sqlPassword, hasSqlPassword);
    }

    /** The rows to show: at least one, so a first counter can be typed in. */
    public List<Counter> rows() {
        return counters.isEmpty() ? List.of(Counter.empty()) : counters;
    }

    public List<String> kinds() {
        return KINDS;
    }

    public List<String> resets() {
        return RESETS;
    }

    /** What is wrong, by field ({@code counter0.name}, {@code rules}, …); empty when it can be saved. */
    List<VirtualServerForm.Problem> check() {
        List<VirtualServerForm.Problem> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < counters.size(); i++) {
            Counter c = counters.get(i);
            if (c.blank()) {
                continue;
            }
            String p = "counter" + i + ".";
            if (!NAME.matcher(c.name()).matches() || NOT_NAMES.contains(c.name())) {
                out.add(new VirtualServerForm.Problem(p + "name", NOT_NAMES.contains(c.name())
                        ? "\"" + c.name() + "\" is taken by the counters' own settings: choose another name"
                        : "a name of lower-case letters, digits and dashes, starting with a letter"));
            } else if (!seen.add(c.name())) {
                out.add(new VirtualServerForm.Problem(p + "name", "two counters are called " + c.name()));
            }
            if (!ITEM.matcher(c.check()).matches()) {
                out.add(new VirtualServerForm.Problem(p + "check",
                        "the check item that holds each user's limit, such as Max-Daily-Session"));
            }
            if (!KINDS.contains(c.kind())) {
                out.add(new VirtualServerForm.Problem(p + "kind", "time or octets"));
            }
            if (!RESETS.contains(c.reset())) {
                out.add(new VirtualServerForm.Problem(p + "reset", "daily, weekly, monthly or never"));
            }
            if (!c.reply().isEmpty() && !ITEM.matcher(c.reply()).matches()) {
                out.add(new VirtualServerForm.Problem(p + "reply", "an attribute name, such as Session-Timeout"));
            }
            if (!c.query().isEmpty() && !c.query().regionMatches(true, 0, "select", 0, 6)) {
                out.add(new VirtualServerForm.Problem(p + "query", "a SELECT returning the usage, or empty for the"
                        + " PostgreSQL sink's sessions"));
            }
        }
        if (!rules.isEmpty() && !rules.startsWith("/")) {
            out.add(new VirtualServerForm.Problem("rules", "the rules file's full path on the RADIUS servers"));
        }
        if (!rulesReload.isEmpty() && !rulesReload.matches("\\d+(ms|s|m|h)")) {
            out.add(new VirtualServerForm.Problem("rulesReload", "a duration such as 5s or 1m; 0s never"));
        }
        if (!sqlUrl.isEmpty() && !sqlUrl.startsWith("jdbc:")) {
            out.add(new VirtualServerForm.Problem("sqlUrl", "a JDBC URL, such as jdbc:postgresql://db:5432/radius"));
        }
        if (sqlUrl.isEmpty() && (!sqlUser.isEmpty() || !sqlPassword.isEmpty())) {
            out.add(new VirtualServerForm.Problem("sqlUrl", "the database the user and password are for"));
        }
        return out;
    }

    /** {@code before} with the counters and rules of this form in place of those it had; every other key kept. */
    Map<String, String> settings(Map<String, String> before) {
        Map<String, String> out = new TreeMap<>(before);
        for (String n : names(before.get("auth.counters"))) {
            out.keySet().removeIf(k -> k.startsWith("auth.counter." + n + "."));
        }
        for (String k : List.of("auth.counters", "auth.rules", "auth.rules.reload.interval", "auth.counter.sql.url",
                "auth.counter.sql.user")) {
            out.remove(k);
        }
        List<Counter> filled = filled();
        if (!filled.isEmpty()) {
            out.put("auth.counters", String.join(",", filled.stream().map(Counter::name).toList()));
        }
        for (Counter c : filled) {
            String p = "auth.counter." + c.name() + ".";
            out.put(p + "check", c.check());
            out.put(p + "kind", c.kind());
            out.put(p + "reset", c.reset());
            if (!c.reply().isEmpty()) {
                out.put(p + "reply", c.reply());
            }
            if (!c.query().isEmpty()) {
                out.put(p + "query", c.query());
            }
        }
        put(out, "auth.rules", rules);
        put(out, "auth.rules.reload.interval", rulesReload);
        put(out, "auth.counter.sql.url", sqlUrl);
        put(out, "auth.counter.sql.user", sqlUser);
        return out;
    }

    /** The counters' password: set when typed, removed with their database, else kept by the servers. */
    Map<String, String> secrets() {
        Map<String, String> out = new LinkedHashMap<>();
        if (!sqlPassword.isEmpty()) {
            out.put(SQL_PASSWORD, sqlPassword);
        } else if (sqlUrl.isEmpty() && hasSqlPassword) {
            out.put(SQL_PASSWORD, null);
        }
        return out;
    }

    private static void put(Map<String, String> m, String key, String value) {
        if (!value.isEmpty()) {
            m.put(key, value);
        }
    }

    static List<String> names(String list) {
        List<String> out = new ArrayList<>();
        for (String n : (list == null ? "" : list).split(",")) {
            if (!n.isBlank()) {
                out.add(n.strip());
            }
        }
        return out;
    }

    private static String first(Map<String, List<String>> f, String key) {
        List<String> v = f.get(key);
        return v == null || v.isEmpty() ? "" : v.getFirst();
    }

    private static String trim(String s) {
        return s == null ? "" : s.strip();
    }
}
