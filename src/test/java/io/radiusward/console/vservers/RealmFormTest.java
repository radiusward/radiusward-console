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

/** A realm the console writes into a virtual server's proxy settings, and reads back (ADR 0078). */
class RealmFormTest {

    private static RealmForm form(String name, RealmForm.Home... homes) {
        return new RealmForm("pier", name, "failover", false, true, "", List.of(homes));
    }

    private static RealmForm.Home udp(String address, String secret) {
        return new RealmForm.Home(address, "udp", secret, "", "");
    }

    @Test
    void aRealmNameBecomesItsSettingsKeyAndItsHomeServersAreNamedByTheVirtualServer() {
        assertEquals("partner-example", RealmForm.idOf("Partner.Example"));
        assertEquals("any", RealmForm.idOf("*"));
        assertEquals(40, RealmForm.idOf("a".repeat(60) + ".example").length(), "kept short");
        assertEquals("pier-partner-example-2", RealmForm.homeId("pier", "partner-example", 2));
    }

    @Test
    void whatItWritesItReadsBack() {
        RealmForm f = new RealmForm("pier", "partner.example", "load-balance", true, true, "1example.com",
                List.of(udp("rad1.partner.example", "s1"),
                        new RealmForm.Home("rad2.partner.example:2083", "tls", "", "client", "partner-ca")));
        Map<String, String> settings = f.settings(Map.of("auth.port", "1"), null);
        assertEquals("db:partner-ca", settings.get("home.pier-partner-example-2.tls.ca"));
        assertEquals("db:client", settings.get("home.pier-partner-example-2.tls.certificate"));
        RealmForm read = RealmForm.of("pier", "partner-example", settings);
        assertEquals(f.withoutSecrets(), read, "the same form, without its secrets");
        assertEquals("partner-ca", read.homes().get(1).caName());
    }

    @Test
    void aRealmOfAnotherShapeIsNotTheConsoles() {
        assertNull(RealmForm.of("pier", "x", Map.of("realm.x.name", "x", "realm.x.pool", "group")), "another group");
        assertNull(RealmForm.of("pier", "x", Map.of("realm.x.name", "x", "realm.x.pool", "x", "pool.x.servers", "a")),
                "home servers named otherwise");
        assertNull(RealmForm.of("pier", "x", Map.of()), "none");
    }

    @Test
    void secretsAreSentOnlyWhenTypedAndTakenAwayWithTheirHomeServers() {
        RealmForm f = form("partner.example", udp("rad1", ""), new RealmForm.Home("rad2", "tls", "", "", "ca"));
        Set<String> had = Set.of("home.pier-partner-example-1.secret", "home.pier-partner-example-2.secret",
                "home.pier-partner-example-3.secret");
        Map<String, String> sent = f.secrets(had, "partner-example");
        assertFalse(sent.containsKey("home.pier-partner-example-1.secret"), "kept as it is: " + sent);
        assertTrue(sent.containsKey("home.pier-partner-example-2.secret")
                && sent.get("home.pier-partner-example-2.secret") == null, "now RadSec: removed");
        assertTrue(sent.containsKey("home.pier-partner-example-3.secret"), "gone with its home server");
        assertEquals("new", form("partner.example", udp("rad1", "new")).secrets(had, "partner-example")
                .get("home.pier-partner-example-1.secret"));
        assertTrue(f.check(Set.of(), Set.of()).stream().anyMatch(p -> p.field().equals("home0.secret")),
                "a new UDP home server needs its secret");
        assertTrue(f.check(Set.of(), had).isEmpty(), "one kept does not");
    }

    @Test
    void theLastRealmTakesTheProxySettingsWithItAndAnotherRealmsAreKept() {
        Map<String, String> two = new HashMap<>(form("a.example", udp("r", "s")).settings(Map.of("auth.port", "1"), null));
        two = new HashMap<>(form("b.example", udp("q", "s")).settings(two, null));
        Map<String, String> one = RealmForm.removed(two, "pier", "a-example");
        assertTrue(one.containsKey("realm.b-example.name") && one.containsKey("proxy.enabled")
                && one.containsKey("home.pier-b-example-1.address") && !one.containsKey("home.pier-a-example-1.address"),
                one.toString());
        Map<String, String> none = RealmForm.removed(one, "pier", "b-example");
        assertEquals(Map.of("auth.port", "1"), none);
    }

    @Test
    void weakeningAsksForThePassword() {
        RealmForm stripping = form("a.example", udp("r", "s"));
        RealmForm passing = new RealmForm("pier", "a.example", "failover", false, false, "", List.of(udp("r", "s")));
        assertTrue(passing.weakens(stripping) && passing.weakens(null));
        assertFalse(stripping.weakens(passing) || stripping.weakens(null) || passing.weakens(passing));
        assertTrue(form("*", udp("r", "s")).weakens(null) && !form("*", udp("r", "s")).weakens(form("*")));
    }

    @Test
    void refusalsGoToTheirFields() {
        assertEquals("home1.secret", RealmForm.fieldOf("home.pier-a-example-2.secret"));
        assertEquals("home1", RealmForm.fieldOf("home.pier-a-example-2.address"));
        assertEquals("home0.ca", RealmForm.fieldOf("home.pier-a-example-1.tls.ca"));
        assertEquals("name", RealmForm.fieldOf("realm.a-example.pool"));
        assertEquals("operatorName", RealmForm.fieldOf("realm.a-example.pre-proxy.add"));
        assertEquals("", RealmForm.fieldOf("proxy.enabled"));
    }
}
