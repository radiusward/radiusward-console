/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The usage counters and rules form: read from settings, checked, and written back with every other key kept. */
class LimitsFormTest {

    private static final Map<String, String> BEFORE = Map.of(
            "accounting.port", "21813",
            "auth.stores", "staff",
            "auth.store.staff.type", "file",
            "auth.counters", "daily,monthly",
            "auth.counter.daily.check", "Max-Daily-Session",
            "auth.counter.daily.kind", "time",
            "auth.counter.daily.reset", "daily",
            "auth.counter.daily.reply", "Session-Timeout",
            "auth.counter.monthly.check", "Max-Monthly-Octets",
            "auth.counter.first.query", "SELECT min(started_at) FROM s WHERE user_name = ?");

    private static Map<String, List<String>> posted(String... pairs) {
        Map<String, List<String>> f = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            f.put(pairs[i], List.of(pairs[i + 1]));
        }
        return f;
    }

    @Test
    void readsItsCountersFromTheSettingsWithTheDefaultsFilledIn() {
        LimitsForm f = LimitsForm.of(BEFORE, Set.of());
        assertEquals(2, f.counters().size());
        assertEquals(new LimitsForm.Counter("daily", "Max-Daily-Session", "time", "daily", "Session-Timeout", ""),
                f.counters().get(0));
        assertEquals(new LimitsForm.Counter("monthly", "Max-Monthly-Octets", "time", "daily", "", ""), f.counters().get(1),
                "kind and reset as the servers default them");
        assertEquals(1, LimitsForm.of(Map.of(), Set.of()).rows().size(), "an empty row to type a first one in");
    }

    @Test
    void writesBackOnlyItsOwnKeys() {
        LimitsForm f = LimitsForm.from(posted("counter0.name", "weekly", "counter0.check", "Max-Weekly-Session",
                "counter0.kind", "time", "counter0.reset", "weekly", "counter0.reply", "", "counter0.query", "",
                "counter1.name", "", "counter1.check", "", "counter1.kind", "time", "counter1.reset", "daily",
                "counter1.reply", "", "counter1.query", "", "rules", "/etc/radiusward/rules/lab.rules",
                "rulesReload", "10s", "sqlUrl", "", "sqlUser", "", "sqlPassword", ""), false);
        assertTrue(f.check().isEmpty(), f.check().toString());
        Map<String, String> after = f.settings(BEFORE);
        assertEquals("weekly", after.get("auth.counters"), "the blank row dropped");
        assertEquals("Max-Weekly-Session", after.get("auth.counter.weekly.check"));
        assertFalse(after.keySet().stream().anyMatch(k -> k.startsWith("auth.counter.daily.")
                || k.startsWith("auth.counter.monthly.")), "the counters taken away are gone: " + after);
        assertEquals(BEFORE.get("auth.counter.first.query"), after.get("auth.counter.first.query"),
                "the first-login query is no counter: kept");
        assertEquals("staff", after.get("auth.stores"), "who may log in is kept");
        assertEquals("21813", after.get("accounting.port"));
        assertEquals("/etc/radiusward/rules/lab.rules", after.get("auth.rules"));
        assertEquals("10s", after.get("auth.rules.reload.interval"));
    }

    @Test
    void namesWhatIsWrongByField() {
        LimitsForm f = LimitsForm.from(posted("counter0.name", "Daily Limit", "counter0.check", "", "counter0.kind",
                "minutes", "counter0.reset", "hourly", "counter0.reply", "not an attribute", "counter0.query",
                "DELETE FROM x", "counter1.name", "sql", "counter1.check", "Max-Daily-Session", "counter1.kind", "time",
                "counter1.reset", "daily", "counter1.reply", "", "counter1.query", "", "rules", "rules/lab.rules",
                "rulesReload", "soon", "sqlUrl", "", "sqlUser", "counter", "sqlPassword", ""), false);
        Map<String, String> byField = new HashMap<>();
        f.check().forEach(p -> byField.put(p.field(), p.message()));
        assertEquals(Set.of("counter0.name", "counter0.check", "counter0.kind", "counter0.reset", "counter0.reply",
                "counter0.query", "counter1.name", "rules", "rulesReload", "sqlUrl"), byField.keySet(), byField.toString());
        assertTrue(byField.get("counter1.name").contains("taken by the counters' own settings"),
                "sql is the connection's prefix, no counter's name");
        LimitsForm twice = LimitsForm.from(posted("counter0.name", "daily", "counter0.check", "Max-Daily-Session",
                "counter1.name", "daily", "counter1.check", "Max-Daily-Session"), false);
        assertTrue(twice.check().stream().anyMatch(p -> p.message().equals("two counters are called daily")));
    }

    @Test
    void thePasswordIsSentOnlyWhenTypedAndRemovedWithItsDatabase() {
        LimitsForm typed = LimitsForm.from(posted("sqlUrl", "jdbc:postgresql://db/radius", "sqlPassword", "s3cret"), false);
        assertEquals(Map.of(LimitsForm.SQL_PASSWORD, "s3cret"), typed.secrets());
        assertFalse(typed.settings(BEFORE).containsValue("s3cret"), "never among the settings");
        LimitsForm kept = LimitsForm.from(posted("sqlUrl", "jdbc:postgresql://db/radius"), true);
        assertTrue(kept.secrets().isEmpty(), "empty keeps the one it has");
        Map<String, String> gone = LimitsForm.from(posted("sqlUrl", ""), true).secrets();
        assertTrue(gone.containsKey(LimitsForm.SQL_PASSWORD), "no database any more: its password goes too");
        assertNull(gone.get(LimitsForm.SQL_PASSWORD));
    }
}
