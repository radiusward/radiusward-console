/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Realms, home servers and pools in words: the worst state first, and nothing called healthy before it answered. */
class RealmWordsTest {

    private static Realms.Home home(int server, boolean alive, boolean drained, long millis, boolean answered) {
        return new Realms.Home(server, "rad1", "192.0.2.1", 1812, "udp", false, false, alive, millis,
                answered ? Instant.now() : null, Map.of("requests", 10L, "accepted", 3L, "rejected", 1L), drained);
    }

    private static final Realms.Home GOOD = home(1, true, false, 12, true);
    private static final Realms.Home DEAD = home(2, false, false, 0, true);

    private static Realms.RealmRow realm(boolean discover, Realms.Lookup lookup, List<String> vs, Realms.Home... homes) {
        Realms.Realm r = new Realms.Realm("partner.example", discover ? null : "p", discover, !discover, List.of(), "",
                List.of());
        Realms.Proxy proxy = new Realms.Proxy(1, vs, 3000, 1, 0, 0, List.of(r),
                List.of(new Realms.HomePool("p", "load-balance", List.of("rad1"))), List.of(homes), List.of(), true,
                List.of("example.org"));
        return new Realms.RealmRow(r, proxy, List.of(homes), lookup);
    }

    private static String state(Realms.Home... homes) {
        Realms.State s = realm(false, null, List.of("default"), homes).state();
        return s.tone() + "/" + s.text();
    }

    @Test
    void aRealmIsAsGoodAsItsHomeServers() {
        assertEquals("ok/healthy", state(GOOD));
        assertEquals("/no home servers", state());
        assertEquals("bad/every home server drained: nothing is forwarded", state(home(1, true, true, 1, true)));
        assertEquals("bad/no home server answers", state(DEAD, DEAD));
        assertEquals("warn/one home server down", state(GOOD, DEAD));
        assertEquals("/no answer yet", state(home(1, true, false, 0, false)));
        assertTrue(state(GOOD, home(2, true, false, Realms.SLOW_MILLIS, true)).startsWith("warn/slow"));
        Realms.RealmRow r = realm(false, null, List.of("a", "b", "c", "default"), GOOD, DEAD);
        assertEquals("load-balance by device · UDP", r.how());
        assertTrue(r.loadBalance() && r.userName().equals("user (realm removed)") && r.goesTo().equals("p"));
        assertEquals("75.0 %", r.acceptedShare());
        assertEquals("", realm(false, null, List.of()).acceptedShare(), "none answered: no share");
        assertEquals(List.of("default"), r.shownVirtualServers());
        assertEquals(3, r.moreVirtualServers());
        assertEquals(List.of("a"), Realms.shown(List.of("a", "b", "c", "d")));
    }

    @Test
    void aRealmFoundInDnsSaysWhatWasFound() {
        List<String> vs = List.of("default");
        Realms.RealmRow never = realm(true, null, vs);
        assertEquals("not looked up yet", never.state().text());
        assertEquals("RadSec · not looked up yet", never.how());
        assertTrue(never.goesTo().contains("RFC 7585") && !never.loadBalance() && never.userName().equals("user@realm"));
        Realms.RealmRow none = realm(true, new Realms.Lookup("partner.example", List.of(), 60), vs);
        assertEquals("bad", none.state().tone());
        assertEquals("RadSec · none found", none.how());
        assertEquals("RadSec · 1 server found", realm(true, new Realms.Lookup("x", List.of("a"), 60), vs, GOOD).how());
        assertEquals("RadSec · 2 servers found", realm(true, new Realms.Lookup("x", List.of("a", "b"), 60), vs, GOOD).how());
        assertEquals(List.of("discovered:a:2083"), new Realms.Proxy(1, vs, 0, 0, 0, 0, List.of(), List.of(), List.of(),
                List.of(new Realms.Lookup("PARTNER.example", List.of("a:2083"), 1)), false, List.of())
                .homesOf(never.realm()), "a realm's case does not matter");
    }

    private static Realms.HomeRow row(boolean discovered, long kept, Realms.Home... by) {
        return new Realms.HomeRow("rad1", "192.0.2.1", 1812, "dtls", "p", discovered, kept, List.of(by),
                List.of(new Realms.Server(1, true, false, null, List.of()),
                        new Realms.Server(2, false, true, Instant.parse("2026-12-20T10:01:30Z"), List.of())));
    }

    @Test
    void aHomeServerIsSeenByEveryRadiusServer() {
        assertEquals("alive", row(false, 0, GOOD).state().text());
        assertEquals("drained", row(false, 0, home(1, true, true, 1, true)).state().text());
        assertEquals("dead", row(false, 0, DEAD).state().text());
        assertEquals("dead on server 2", row(false, 0, GOOD, DEAD).state().text());
        assertEquals("no answer yet", row(false, 0, home(1, true, false, 0, false)).state().text());
        assertEquals("slow", row(false, 0, home(1, true, false, Realms.SLOW_MILLIS, true)).state().text());
        List<Realms.OnServer> on = row(false, 0, GOOD, DEAD, home(3, true, false, 0, false)).onServers();
        assertEquals("✓ answers, 12 ms", on.getFirst().text());
        assertTrue(on.get(1).text().startsWith("✗ no answer (not heard from since "), on.get(1).text());
        assertEquals("no answer yet", on.get(2).text());
        assertEquals("", row(false, 0, GOOD).keptText());
        assertEquals("found in DNS: NAPTR → SRV · kept 5 min more", row(true, 300, GOOD).keptText());
        assertEquals("DTLS", row(false, 0, GOOD).transportText());
    }

    @Test
    void durationsAndTransports() {
        assertEquals("59 s", Realms.minutes(59));
        assertEquals("1 min", Realms.minutes(60));
        assertEquals("119 min", Realms.minutes(7199));
        assertEquals("2 h", Realms.minutes(7200));
        Map.of("tls", "RadSec", "dtls", "DTLS", "tcp", "TCP", "udp", "UDP", "?", "UDP")
                .forEach((t, text) -> assertEquals(text, Realms.transport(t)));
    }

    private static Realms.PoolRow pool(Long inUse, long size, String prefix, List<String> vs) {
        return new Realms.PoolRow("vpn", vs, List.of("10.0.0.1-10.0.0.9", "10.1.0.1-10.1.0.9"), prefix, 56, "", size, 60,
                prefix.isEmpty() ? "reject" : "accept", inUse, null);
    }

    @Test
    void aPoolsFill() {
        assertEquals("ok 79", pool(79L, 100, "", List.of()).tone() + " " + pool(79L, 100, "", List.of()).percent());
        assertEquals("warn", pool(80L, 100, "", List.of()).tone());
        assertEquals("bad", pool(95L, 100, "", List.of()).tone());
        assertEquals("meter-w-100", pool(120L, 100, "", List.of()).widthClass(), "more than it has after it shrank");
        assertEquals(0, pool(null, 100, "", List.of()).percent());
        assertEquals(0, pool(1L, 0, "", List.of()).percent());
        assertEquals("", pool(1L, 1, "", List.of()).firstVirtualServer());
        assertEquals("10.0.0.1-10.0.0.9, 10.1.0.1-10.1.0.9 reject", pool(1L, 1, "", List.of()).addresses() + " "
                + pool(1L, 1, "", List.of()).whenEmptyText());
        assertEquals("2001:db8::/48 as /56s accept without one", pool(1L, 1, "2001:db8::/48", List.of()).addresses()
                + " " + pool(1L, 1, "2001:db8::/48", List.of()).whenEmptyText());
    }

    @Test
    void aLeaseIsHeldOrOfASession() {
        Instant at = Instant.parse("2026-12-20T10:01:30Z");
        Realms.Lease held = new Realms.Lease("10.0.0.1", "bob", "", "", null, at, "default");
        assertTrue(held.held() && !held.disconnectable() && held.sinceText().startsWith("held until "));
        Realms.Lease open = new Realms.Lease("10.0.0.1", "bob", "", "", at, null, "default");
        assertTrue(!open.held() && open.disconnectable() && open.heldText().isEmpty());
        assertFalse(new Realms.Lease("10.0.0.1", "", "", "", at, null, "default").disconnectable(), "nobody to name");
        assertFalse(new Realms.Lease("10.0.0.1", "bob", "", "", at, null, null).disconnectable());
        assertEquals("", new Realms.Lease("10.0.0.1", "bob", "", "", null, null, "").sinceText());
    }

    private static Realms.Page page(boolean self, List<String> vs, long timeout, int retries, boolean rejects,
            List<String> local) {
        Realms.Proxy p = new Realms.Proxy(1, vs, timeout, retries, 0, 0, List.of(), List.of(), List.of(), List.of(),
                rejects, local);
        return new Realms.Page(List.of(), List.of(), List.of(), List.of(new Realms.Server(1, self, !self, null,
                List.of(p))), null, null, Instant.now());
    }

    @Test
    void defaultsProxyDecidesTheTimeoutAndUnknownRealms() {
        List<String> def = List.of("default");
        assertEquals("3 s and 1 more try", page(true, def, 3000, 1, false, List.of()).timeoutText());
        assertEquals("1.5 s and 2 more tries", page(true, def, 1500, 2, false, List.of()).timeoutText());
        assertEquals("", page(false, def, 3000, 1, false, List.of()).timeoutText(), "another server's is not this one's");
        assertEquals("", page(true, List.of("x"), 3000, 1, false, List.of()).timeoutText());
        assertNull(page(true, def, 1, 1, false, List.of()).unknownRealms());
        assertNull(page(false, def, 1, 1, true, List.of()).unknownRealms());
        assertEquals("rejected here, before any identity store is asked",
                page(true, def, 1, 1, true, List.of()).unknownRealms());
        assertTrue(page(true, def, 1, 1, true, List.of("example.org")).unknownRealms().endsWith("decided here: example.org"));
        assertEquals(1, page(false, def, 1, 1, true, List.of()).staleServers().size());
    }

    @Test
    void whatTheNasesAnsweredToADisconnect() {
        assertEquals("no active session of this user any more", Realms.disconnectText(Map.of()));
        assertEquals("1 session ended; their Stops free the addresses", Realms.disconnectText(Map.of("ack", 1)));
        assertEquals("2 refused by the NAS, 1 odd, 1 unanswered by the NAS, 3 on a NAS that cannot be reached",
                Realms.disconnectText(new java.util.TreeMap<>(Map.of("nak", 2, "timeout", 1, "unreachable", 3, "odd", 1))));
    }
}
