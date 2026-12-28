/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What each tab of a virtual server adds from elsewhere: its pools' use, its realms' state, its NAS clients. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class VirtualServerTabsPageTest {

    @AfterEach
    void mended() {
        FakeServerApi.BROKEN.clear();
        FakeNetwork.EXTRA_POOLS.clear();
        FakeNetwork.EXTRA_PROXIES.clear();
        List.of("quay", "quay-plain").forEach(FakeVirtualServers.ROWS::remove);
        List.of("quay-a", "quay-b").forEach(FakeNasClients.NAS::remove);
    }

    /** Virtual server quay with settings of its own, and {@code more}. */
    private static void quay(Map<String, String> more) {
        Map<String, String> s = new java.util.HashMap<>(Map.of("accounting.port", "23601", "auth.port", "23600",
                "auth.stores", "users", "auth.store.users.type", "file", "auth.store.users.path", "/etc/users"));
        s.putAll(more);
        FakeVirtualServers.put("quay", s);
    }

    private static void nas(String name, Map<String, String> settings) {
        Map<String, String> s = new java.util.TreeMap<>(settings);
        s.put("virtual-server", "quay");
        FakeNasClients.NAS.put(name, new FakeNasClients.NasRow(s, Set.of("secret"), 1));
    }

    private static String tab(String vs, String tab) {
        return get(session("ada"), "/vservers/" + vs + tab).replace("&#39;", "'");
    }

    private static String pool(String name, String use) {
        return "{\"name\":\"" + name + "\",\"virtualServers\":[\"quay\"],\"ranges\":[\"10.20.64.10-10.20.79.250\"],"
                + "\"attribute\":\"Framed-IP-Address\",\"size\":4081,\"leaseSeconds\":300,\"whenEmpty\":\"reject\","
                + "\"sessions\":true" + use + "}";
    }

    @Test
    void theAuthorizationTabSaysHowFullItsPoolsAre() {
        quay(Map.of("auth.pools", "dock,mast"));
        FakeNetwork.EXTRA_POOLS.add(pool("dock", ",\"inUse\":3500"));
        FakeNetwork.EXTRA_POOLS.add(pool("mast", ""));
        String page = tab("quay", "/authz");
        assertTrue(page.contains("3,500 of 4,081 in use"), page);
        assertEquals(1, page.split(" in use", -1).length - 1, "mast's use is not known, vpn is another's");
        FakeServerApi.BROKEN.put("GET /pools", "500 {}");
        page = tab("quay", "/authz");
        assertTrue(page.contains("pool:dock"), "the names stay without the pools' report");
        assertFalse(page.contains(" in use"), page);
    }

    @Test
    void theAuthenticationTabMarksARealmThatForwardsNothing() {
        quay(Map.of("proxy.enabled", "true", "realm.r1.name", "dead.example", "realm.r2.name", "live.example"));
        FakeNetwork.EXTRA_PROXIES.add("{\"virtualServers\":[\"quay\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"inner\":false,\"unknownRealms\":\"local\","
                + "\"localRealms\":[],\"realms\":["
                + "{\"name\":\"dead.example\",\"discover\":false,\"strip\":false,\"pool\":\"dead-pool\",\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]},"
                + "{\"name\":\"live.example\",\"discover\":false,\"strip\":false,\"pool\":\"live-pool\",\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]}],\"pools\":["
                + "{\"name\":\"dead-pool\",\"type\":\"failover\",\"servers\":[\"gone\"]},"
                + "{\"name\":\"live-pool\",\"type\":\"failover\",\"servers\":[\"here\"]}],\"homes\":["
                + FakeNetwork.home("gone", "gone.example", 1812, "udp", false, 0, 0, 0, 0) + ","
                + FakeNetwork.home("here", "here.example", 1812, "udp", true, 5, 1, 1, 0) + "],\"discovered\":[]}");
        String page = tab("quay", "/auth");
        assertTrue(page.contains("dead.example</a> <span class=\"badge bad\">no home server answers</span>"), page);
        assertTrue(page.contains("live.example</a>") && !page.contains("live.example</a> <span"), page);
        assertTrue(tab("default", "/auth").contains("none: it answers every login itself"));
    }

    @Test
    void theAuthenticationTabOfDefaultNamesThoseThatUseIt() {
        quay(Map.of());
        FakeVirtualServers.put("quay-plain", Map.of("accounting.port", "23611", "auth.port", "23610"));
        String page = tab("default", "/auth");
        assertTrue(page.contains("<a href=\"/vservers/quay-plain/auth\">quay-plain</a>"), "it has no settings of its own: " + page);
        assertFalse(page.contains("<a href=\"/vservers/quay/auth\">quay</a>"), "it has its own: " + page);
        // default does not answer: quay's own settings are shown without the comparison
        FakeServerApi.BROKEN.put("GET /virtual-servers/default", "500 {}");
        assertTrue(tab("quay", "/auth").contains("its own: it decides with those only"));
    }

    @Test
    void theAccountingTabCountsWhatItsNasClientsAreSetTo() {
        quay(Map.of());
        assertFalse(tab("quay", "/acct").contains("<dt>Message-Authenticator</dt>"), "it has no NAS client");
        nas("quay-a", Map.of("address", "10.6.0.1", "message-authenticator", "required", "idle.timeout", "15m"));
        assertTrue(tab("quay", "/acct").contains("required on its NAS client"));
        nas("quay-b", Map.of("address", "10.6.0.2", "idle.timeout", " "));
        String page = tab("quay", "/acct");
        assertTrue(page.contains("required on 1 of 2 NAS clients"), page);
        assertTrue(page.contains("NAS clients with their own: <span class=\"mono\">quay-a 15m</span> ·"), page);
        assertTrue(page.contains("Answering the NAS clients"), page);
        nas("quay-b", Map.of("address", "10.6.0.2", "identity", "called-station-id"));
        assertTrue(tab("quay", "/acct").contains("Answering the APs"), "one of them is a site of access points");
        List.of("quay-a", "quay-b").forEach(FakeNasClients.NAS::remove);
        quay(Map.of("catch-all.address", "198.51.100.16/28", "catch-all.identity", "called-station-id"));
        assertTrue(tab("quay", "/acct").contains("Answering the APs"), "its catch-all is");
    }

    @Test
    void theHeaderNamesTheFirstPortOfOneWithoutUdp() {
        Map<String, String> one = Map.of("radsec", "RadSec 2083", "dtls", "DTLS 2083", "tacacs/tls", "TACACS+ over TLS 2083",
                "tacacs/tcp", "TACACS+ 2083", "auth/tcp", "RADIUS/TCP 2083", "accounting/tcp", "RADIUS/TCP 2083",
                "other/tcp", "TCP 2083", "other/udp", "UDP 2083");
        one.forEach((port, words) -> {
            String[] p = port.split("/");
            assertEquals(words, VirtualServerTabs.mainPorts(with(List.of(new VirtualServers.Port(p[0],
                    p.length > 1 ? p[1] : "tls", 2083, "listening", 0, 0, null, 0, List.of())))), port);
        });
        assertEquals("", VirtualServerTabs.mainPorts(with(List.of())), "it listens on nothing");
    }

    private static VirtualServers.VirtualServer with(List<VirtualServers.Port> ports) {
        return new VirtualServers.VirtualServer("rv", "file", "", ports, 0, List.of(), true, List.of(), "none", List.of(), 1,
                Map.of(), null, null, List.of(), true, "", List.of(), 0, 0, null, List.of());
    }
}
