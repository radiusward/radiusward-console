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

/** A virtual server's figures, replies and traces in words, with what is missing or unusual in them. */
class VirtualServerWordsTest {

    private static VirtualServerAccounting.Facts facts(Instant newest, long ended, long idle, LoginStatistics.Counts logins) {
        return new VirtualServerAccounting.Facts(newest, 0, ended, 0, idle, idle, logins, false, null);
    }

    @Test
    void sharesOfNothingAreZeroAndAgesReadShort() {
        assertNull(facts(null, 0, 0, null).newestText());
        Instant now = Instant.now();
        assertEquals("5 min ago", facts(now.minusSeconds(310), 0, 0, null).newestText());
        assertEquals("3 h ago", facts(now.minusSeconds(3 * 3600 + 5), 0, 0, null).newestText());
        assertFalse(facts(now.minusSeconds(3 * 86_400), 0, 0, null).newestText().endsWith("ago"), "older: its day");
        assertEquals("0 s ago", facts(now.plusSeconds(30), 0, 0, null).newestText(), "a clock ahead of ours");
        assertEquals("0 0 0", facts(now, 0, 0, null).idlePercent() + " " + facts(now, 0, 0, null).rejectedPercent() + " "
                + facts(now, 0, 0, null).restartShare());
        assertEquals("33 33", facts(now, 3, 1, null).idlePercent() + " " + facts(now, 3, 1, null).restartShare());
        assertEquals("", new VirtualServerAccounting.Health(1, 0, 0).rejectedText());
        assertEquals("25 % rejected", new VirtualServerAccounting.Health(1, 12, 3).rejectedText());
        assertTrue(new VirtualServerAccounting.Health(1, 12, 3).rejectsHigh());
        assertFalse(new VirtualServerAccounting.Health(1, 9, 9).rejectsHigh(), "too few logins to say");
        assertFalse(new VirtualServerAccounting.Health(1, 100, 24).rejectsHigh());
    }

    private static VirtualServerAccounting.Given given(String summary) {
        return VirtualServerAccounting.given(null, summary, false, 1, Instant.now(), null);
    }

    @Test
    void aReplySummaryIsReadPartByPart() {
        VirtualServerAccounting.Given g = given("VLAN 130 · Session-Timeout 5400 s · Filter-Id x · Speed 2 Mbit/s up · IP 10.0.0.1");
        assertEquals("130 1 h 30 m x 2 Mbit/s up", g.vlan() + " " + g.sessionText() + " " + g.filter() + " " + g.speed());
        assertFalse(g.reply().contains("10.0.0.1"), "each user gets another address: " + g.reply());
        assertEquals("Rate-Limit 2M/10M", given("Rate-Limit 2M/10M").speed());
        Map.of("28800", "8 h", "2700", "45 m", "90", "1 m 30 s", "45", "45 s", "many", "")
                .forEach((s, text) -> assertEquals(text, given("Session-Timeout " + s + " s").sessionText(), s));
        assertEquals("", given(null).sessionText() + given(null).groups() + given(null).reply());
        assertFalse(given("VLAN 1").onePerson(), "one user, but nobody named");
        assertTrue(VirtualServerAccounting.given("staff", "", false, 1, Instant.now(), "bob").loginsQuery("a b")
                .equals("vs=a+b&result=accepted&window=7d&ingroup=staff&gave=" + LoginFilter.NONE + "&user=bob"));
    }

    @Test
    void aTraceNamesWhomAndHowLong() {
        Traces.Running user = new Traces.Running("1", "bob", null, null, "ada", "", null);
        assertEquals("User bob bob always (configured on the servers)", user.kindText() + " " + user.name() + " "
                + user.whom() + " " + user.leftText());
        Traces.Running nas = new Traces.Running("1", null, "ap-1", null, "ada", "", Instant.now().plusSeconds(3900 + 30));
        assertEquals("NAS client ap-1 NAS client ap-1 1 h 5 min left", nas.kindText() + " " + nas.name() + " " + nas.whom()
                + " " + nas.leftText());
        Traces.Running mac = new Traces.Running("1", null, null, "02abcd001231", "", "", Instant.now().minusSeconds(5));
        assertEquals("Device device 02:ab:cd:00:12:31 0 min left", mac.kindText() + " " + mac.whom() + " " + mac.leftText());
        assertEquals("circuit 7", new Traces.Running("1", null, null, "circuit 7", "", "", null).name(), "no MAC: as it is");
        assertEquals("?", new Traces.Running("1", null, null, null, "", "", null).name());
    }

    private static VirtualServers.Port port(String socket, String transport, double perSecond) {
        return new VirtualServers.Port(socket, transport, 1812, "listening", 0, perSecond, null, 0, List.of());
    }

    @Test
    void portsAndStoresReadAsPeopleSayThem() {
        assertEquals("TCP 1812 UDP 1812", port("radsec", "tls", 1).label() + " " + port("dtls", "dtls", 1).label());
        assertEquals("O=Only", VirtualServers.Port.commonName("O=Only"));
        assertEquals("Corp", VirtualServers.Port.commonName("O=X,CN=Corp,C=GB"));
        Map.of("10.0.0.1", "10.0.0.1", "0.0.0.0", "", "::", "", "*", "", "", "").forEach((a, specific) -> assertEquals(
                specific, new VirtualServers.ServerPort("1", "auth", 1, "listening", null, false, a).specificAddress(), a));
        assertEquals("", new VirtualServers.ServerPort("1", "auth", 1, "listening", null, false, null).specificAddress());
        assertEquals("UDP 5 dtls TCP 5 tls", new VirtualServers.ServerPort("1", "dtls", 5, "", null, false).label() + " "
                + new VirtualServers.ServerPort("1", "tls", 5, "", null, false).label());
        Map.of("file", "users file", "sql", "SQL database", "ldap", "LDAP / Active Directory", "http", "HTTP service", "", "",
                "odd", "odd").forEach((type, text) -> assertEquals(text,
                        new VirtualServers.Auth.Store("s", type, false, false, "", "").typeText()));
        assertEquals("PAP, CHAP, MS-CHAP", new VirtualServers.Auth.Store("s", "sql", true, true, "", "").methods());
        VirtualServers.Auth.Eap eap = new VirtualServers.Auth.Eap(List.of("tls", "peap", "ttls"), "", List.of(),
                List.of("mschapv2", "gtc"), List.of("md5"), List.of("TLSv1.2", "TLSv1.3"));
        assertEquals("TLS, PEAP (inside: MS-CHAPv2, GTC), TTLS (inside: MD5; or PAP, CHAP)", eap.detailText());
        assertEquals("TLS 1.2 and 1.3", eap.tlsText());
        assertEquals("", new VirtualServers.Auth.Eap(List.of("md5"), "", List.of()).tlsText());
        assertEquals("TLS 1.3", new VirtualServers.Auth.Eap(List.of(), "", List.of(), List.of(), List.of(),
                List.of("TLSv1.3")).tlsText());
        assertEquals("1 request, 2 requests", VirtualServers.plural(1, "request") + ", " + VirtualServers.plural(2, "request"));
    }

    @Test
    void aCommandIsAChangeUnlessItIsKnownToOnlyLook() {
        for (String look : List.of("show", "SHOW", "ping", "?")) {
            assertFalse(TacacsCommands.changes(look), look);
        }
        assertTrue(TacacsCommands.changes("interface") && !TacacsCommands.changes("") && !TacacsCommands.changes(null));
        Instant now = Instant.parse("2026-12-20T10:00:00Z");
        java.time.ZoneId utc = java.time.ZoneOffset.UTC;
        Instant from = now.minusSeconds(60);
        Map.of("today", "2026-12-20T00:00:00Z", "7d", "2026-12-13T10:00:00Z", "30d", "2026-11-20T10:00:00Z", "all",
                "1970-01-01T00:00:00Z", "odd", "2026-12-20T00:00:00Z", "custom", "2026-12-20T09:59:00Z")
                .forEach((w, since) -> assertEquals(Instant.parse(since), new TacacsCommands.Filter(null, null, null, "odd", w,
                        from, now, null).since(now, utc), w));
        TacacsCommands.Filter open = new TacacsCommands.Filter(" a ", null, null, null, "custom", null, null, null);
        assertEquals(Instant.parse("2026-12-20T00:00:00Z"), open.since(now, utc), "no start given: today");
        assertEquals(now.plusSeconds(1), open.until(now));
        assertEquals("a", open.q());
    }
}
