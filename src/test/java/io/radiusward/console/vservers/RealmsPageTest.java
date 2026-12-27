/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The Realms and pools page (the mockups realms.html and realms-pool.html, S13): proxy realms and how they stand on
 * every RADIUS server, their home servers, the IP pools and their leases; read-only.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class RealmsPageTest {

    @Test
    void realmsHomeServersAndPoolsAreListedWithHowTheyStandOnEveryServer() {
        String otto = session("otto");
        String page = get(otto, "/realms");
        assertTrue(page.contains("href=\"/realms\"") && page.contains("Realms and pools"), "in the navigation");
        assertTrue(page.contains(">partner.example</a>") && page.contains("load-balance by device · RadSec")
                && page.contains("User-Name sent as <span class=\"mono\">user@realm</span>"), "where it goes: " + page);
        assertTrue(page.contains("<span class=\"badge warn\">one home server down</span>"),
                "rad2 does not answer server 2: the realm says so");
        assertTrue(page.contains("<span class=\"badge warn\">slow · 212 ms</span>"), "uni is slow");
        assertTrue(page.contains("found in DNS <span class=\"muted\">(RFC 7585)</span>")
                && page.contains("RadSec · 1 server found"), "roaming.example found in DNS");
        assertTrue(page.contains("User-Name sent as <span class=\"mono\">user (realm removed)</span>"), "uni strips");
        assertTrue(page.contains("40000") && page.contains("98.0 % accepted · 800 rejected"),
                "partner's logins over both servers and both home servers: 4 × 10,000");
        assertTrue(page.contains("<span class=\"mono\">radsec-eu.roaming.example:2083</span><div class=\"muted cert-sub\">"
                + "found in DNS: NAPTR → SRV · kept 18 min more</div>"), "the discovered home server, and how long kept");
        assertTrue(page.contains("<span class=\"badge warn\">dead on server 2</span>"), "rad2 by server");
        assertTrue(page.contains("<span class=\"mono\">10.20.64.10-10.20.79.250</span>")
                && page.contains("sends <span class=\"mono\">Framed-IP-Address</span>")
                && page.contains("3500 <span class=\"muted\">of 4081 · 86 %</span> <span class=\"badge warn\">nearly full</span>")
                && page.contains("meter-fill warn meter-w-80"), "the pool, what it sends, its fill in amber");

        assertTrue(page.contains("Found in DNS: the server&#39;s certificate") || page.contains("Found in DNS: the server's"
                + " certificate"), "the note on servers found in DNS, as one is");

        String filtered = get(otto, "/realms?vs=harbour");
        assertTrue(filtered.contains("harbour forwards nothing and hands out no addresses"),
                "a virtual server without them: said why: " + filtered);
    }

    @Test
    void aRealmOrAPoolOpensBesideTheListsWithItsLeasesFoundThere() {
        String otto = session("otto");
        String realm = get(otto, "/realms?selected=realm:partner.example");
        assertTrue(realm.contains("<h2>partner.example</h2>") && realm.contains("<b>load-balance by device</b>"),
                realm);
        assertTrue(realm.contains("left out before they reach the NAS: <span class=\"mono\">Tunnel-Type, Tunnel-Medium-Type,"
                + " Tunnel-Private-Group-Id, Filter-Id</span>") && realm.contains("cannot put its users on one of our VLANs"),
                "what it takes out of the answers");
        assertTrue(realm.contains("adds <span class=\"mono\">Operator-Name = &quot;1example.org&quot;</span>"),
                "what it adds to requests");
        assertTrue(realm.contains("server 2: ✗ no answer"), "each server's view of its home servers");
        String uni = get(otto, "/realms?selected=realm:uni.example.edu");
        assertTrue(uni.contains("its home servers can set the VLAN"), "a realm that passes VLANs on is warned of");
        assertFalse(uni.contains("cannot put its users"), uni);

        String pool = get(otto, "/realms?selected=pool:vpn");
        assertTrue(pool.contains("<h2>vpn</h2>") && pool.contains("86 % in use: once it is full, logins that need an"
                + " address are refused"), "its fill and what follows: " + pool);
        assertTrue(pool.contains("<span class=\"mono\">10.20.64.17</span>") && pool.contains("<td class=\"cert-wrap\">d.silva<div") && pool.contains("until 09:45, no Start yet"),
                "its leases: an open session and a lease waiting for its Start");
        String found = get(otto, "/realms?selected=pool:vpn&q=novak");
        assertTrue(found.contains("i.novak") && !found.contains("d.silva"), "found by user");
        assertTrue(FakeNetwork.LEASE_SEARCHES.contains("novak"), "asked of the servers");
    }

    @Inject
    AuditLog audit;

    private static String lastWrite() {
        return FakeVirtualServers.WRITES.getLast();
    }

    @Test
    void anAdminAddsAPoolToAVirtualServerWithItsOwnAuthenticationSettings() {
        long version = FakeVirtualServers.put("quay", Map.of("accounting.port", "21991", "auth.port", "21990",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        FakeVirtualServers.put("dune", Map.of("accounting.port", "21993")); // default's authentication: no pool of its own
        String ada = session("ada");
        String page = get(ada, "/realms");
        assertTrue(page.contains("href=\"/realms/pools/new\"") && page.contains(">+ New pool</a>")
                && page.contains("title=\"for a virtual server with its own authentication settings\""),
                "an admin may add one, and is told where");
        assertTrue(page.contains("<span class=\"badge\">file</span>"), "the file's pools are marked so");
        assertFalse(get(session("vera"), "/realms").contains("+ New pool"), "a viewer may not");

        String filtered = get(ada, "/realms/pools/new?vs=quay");
        assertTrue(filtered.contains("<input type=\"hidden\" name=\"back\" value=\"quay\">")
                && filtered.contains("href=\"/realms?vs=quay\">Cancel</a>")
                && filtered.contains("10.98.1.0/28 gives 10.98.1.1–10.98.1.14"), "the filter kept, networks explained");
        String form = get(ada, "/realms/pools/new");
        assertTrue(form.contains("<option value=\"quay\"") && !form.contains("<option value=\"dune\"")
                && !form.contains("<option value=\"harbour\""), "only those with their own authentication: " + form);

        post(ada).formParam("virtualServer", "quay").formParam("name", "branch-vpn").formParam("kind", "ipv4")
                .formParam("addresses", "10.30.0.10-10.30.3.250").formParam("lease", "5m")
                .formParam("whenEmpty", "reject").formParam("back", "quay")
                .when().post("/realms/pools/new").then().statusCode(303)
                .header("Location", containsString("/realms?done=pool-added&name=branch-vpn&selected=pool%3Abranch-vpn&vs=quay"));
        String sent = lastWrite();
        assertTrue(sent.startsWith("PUT /virtual-servers/quay " + version + " "), sent);
        assertTrue(sent.contains("\"auth.pools\":\"branch-vpn\"")
                && sent.contains("\"auth.pool.branch-vpn.range\":\"10.30.0.10-10.30.3.250\"")
                && sent.contains("\"auth.pool.branch-vpn.lease\":\"5m\"")
                && sent.contains("\"auth.stores\":\"staff\"") && !sent.contains("exhausted"),
                "added to its own settings, the others kept: " + sent);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Added IP pool branch-vpn to virtual server quay (10.30.0.10-10.30.3.250)")
                && e.area().equals("Realms and pools") && e.objectType().equals("IP pool")
                && e.objectId().equals("branch-vpn") && "quay".equals(e.vserver())
                && e.details().equals(Map.of("gives", "10.30.0.10-10.30.3.250", "held without a session", "5m",
                        "when empty", "refuse the login"))), "filed under the pool, in the form's words");
        assertTrue(get(ada, "/realms?done=pool-added&name=branch-vpn").contains("Pool branch-vpn added. The servers"));

        post(ada).formParam("virtualServer", "quay").formParam("name", "pd").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "56")
                .formParam("attribute", "Framed-IPv6-Prefix").formParam("whenEmpty", "accept")
                .when().post("/realms/pools/new").then().statusCode(303);
        String v6 = lastWrite();
        assertTrue(v6.contains("\"auth.pools\":\"branch-vpn, pd\"") && v6.contains("\"auth.pool.pd.prefix\":"
                + "\"2001:db8:40::/48\"") && v6.contains("\"auth.pool.pd.length\":\"56\"")
                && v6.contains("\"auth.pool.pd.attribute\":\"Framed-IPv6-Prefix\"")
                && v6.contains("\"auth.pool.pd.exhausted\":\"accept\"") && !v6.contains("pd.range"),
                "an IPv6 pool next to the first: " + v6);
    }

    @Test
    void anAdminChangesAndDeletesAPoolMadeHereButNotOneOfTheFile() {
        long version = FakeVirtualServers.put("cove", Map.of("accounting.port", "21995", "auth.port", "21994",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff",
                "auth.pools", "lab, guest", "auth.pool.lab.range", "10.40.0.10-10.40.0.200", "auth.pool.lab.lease", "5m",
                "auth.pool.guest.range", "10.41.0.0/24"));
        FakeNetwork.EXTRA_POOLS.add("{\"name\":\"lab\",\"virtualServers\":[\"cove\"],\"ranges\":"
                + "[\"10.40.0.10-10.40.0.200\"],\"attribute\":\"Framed-IP-Address\",\"size\":191,\"leaseSeconds\":300,"
                + "\"whenEmpty\":\"reject\",\"sessions\":true,\"inUse\":4}");
        String ada = session("ada");
        String panel = get(ada, "/realms?selected=pool:lab");
        assertTrue(panel.contains("<span class=\"badge accent\">console</span>")
                && panel.contains("href=\"/realms/pools/lab/edit?vs=cove\">Edit</a>")
                && panel.contains("href=\"/realms/pools/lab/delete?vs=cove\""), "made here: changed here: " + panel);
        String file = get(ada, "/realms?selected=pool:vpn");
        assertFalse(file.contains("/realms/pools/vpn/edit") || file.contains("/realms/pools/vpn/delete"),
                "the file's pool is changed in the file");
        assertFalse(get(session("vera"), "/realms?selected=pool:lab").contains("/realms/pools/lab/edit"),
                "a viewer may not");

        String tab = get(ada, "/vservers/cove/authz");
        assertTrue(tab.contains(">lab</a> · 10.40.0.10-10.40.0.200 · 4 of 191 in use</div>"),
                "its addresses and use beside its name: " + tab);
        String back = get(ada, "/vservers/cove/auth/edit");
        assertTrue(back.contains("Its own other settings are removed: its IP pool guest, its IP pool lab")
                && !back.contains("auth.pool.lab.range"), "going back to default's: in words: " + back);
        assertTrue(tab.contains("IP pools are changed on <a href=\"/realms?vs=cove\">Realms and pools</a>")
                && !tab.contains("Pools, usage counters and rules are set in the servers' configuration")
                && tab.contains("href=\"/vservers/cove/authz/edit\">Edit counters and rules</a>") && !tab.contains("admin tool"),
                "its Authorization tab points to where its pools are changed");
        String form = get(ada, "/realms/pools/lab/edit?vs=cove");
        assertTrue(form.contains("Pool <span class=\"mono\">lab</span>") && form.contains("value=\"10.40.0.10-10.40.0.200\"")
                && form.contains("action=\"/realms/pools/lab/edit\"") && form.contains(">Save</button>")
                && !form.contains("name=\"name\""), "its settings, its name fixed: " + form);
        post(ada).formParam("virtualServer", "cove").formParam("kind", "ipv4")
                .formParam("addresses", "10.40.0.10-10.40.1.200").formParam("lease", "10m").formParam("whenEmpty", "accept")
                .when().post("/realms/pools/lab/edit").then().statusCode(303)
                .header("Location", containsString("/realms?done=pool-changed&name=lab&selected=pool%3Alab"));
        String sent = lastWrite();
        assertTrue(sent.startsWith("PUT /virtual-servers/cove " + version + " ")
                && sent.contains("\"auth.pools\":\"lab, guest\"")
                && sent.contains("\"auth.pool.lab.range\":\"10.40.0.10-10.40.1.200\"")
                && sent.contains("\"auth.pool.lab.lease\":\"10m\"") && sent.contains("\"auth.pool.lab.exhausted\":\"accept\"")
                && sent.contains("\"auth.pool.guest.range\":\"10.41.0.0/24\"") && sent.contains("\"auth.stores\":\"staff\""),
                "its settings replaced, its place and the rest kept: " + sent);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Changed IP pool lab of virtual server cove (10.40.0.10-10.40.1.200)")
                && e.area().equals("Realms and pools") && e.objectId().equals("lab")
                && e.details().equals(Map.of("gives", "10.40.0.10-10.40.0.200 → 10.40.0.10-10.40.1.200",
                        "held without a session", "5m → 10m",
                        "when empty", "refuse the login → accept it without an address"))),
                "audited in the form's words, not setting names: " + audit.recent(5));

        String confirm = get(ada, "/realms/pools/lab/delete?vs=cove&back=cove");
        assertTrue(confirm.contains("users with Pool-Name := lab get no address from it any more")
                && confirm.contains("name=\"password\" type=\"password\"")
                && confirm.contains("<input type=\"hidden\" name=\"back\" value=\"cove\">")
                && confirm.contains("href=\"/realms?selected=pool%3Alab&amp;vs=cove\">Cancel</a>") && !confirm.contains("data-confirm"),
                "a page, not a browser dialog, and the filter kept: " + confirm);
        int writes = FakeVirtualServers.WRITES.size();
        String wrong = post(ada).formParam("vs", "cove").formParam("password", "nope").when()
                .post("/realms/pools/lab/delete").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeVirtualServers.WRITES.size() == writes,
                "a wrong password deletes nothing");
        post(ada).formParam("vs", "cove").formParam("back", "cove").formParam("password", "ada").when()
                .post("/realms/pools/lab/delete").then()
                .statusCode(303).header("Location", containsString("done=pool-deleted&name=lab"))
                .header("Location", containsString("&vs=cove"));
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.kind() == io.radiusward.console.audit.AuditEntry.Kind.DELETE
                && e.objectId().equals("lab") && e.area().equals("Realms and pools")), "a delete, under the pool");
        String deleted = lastWrite();
        assertTrue(deleted.contains("\"auth.pools\":\"guest\"") && !deleted.contains("auth.pool.lab.")
                && deleted.contains("\"auth.pool.guest.range\""), "out of auth.pools, its settings gone: " + deleted);
        post(ada).formParam("vs", "cove").formParam("password", "ada").when().post("/realms/pools/guest/delete").then()
                .statusCode(303);
        assertFalse(lastWrite().contains("auth.pools"), "the last one: no auth.pools left");

        post(ada).formParam("vs", "cove").formParam("password", "ada").when().post("/realms/pools/lab/delete").then()
                .statusCode(303).header("Location", containsString("problem="));
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when()
                .get("/realms/pools/vpn/edit?vs=cove").then().statusCode(303)
                .header("Location", containsString("problem="));
        FakeNetwork.EXTRA_POOLS.clear();
    }

    @Test
    void anAdminAddsChangesAndDeletesARealmOfADatabaseVirtualServer() {
        FakeVirtualServers.put("pier", Map.of("accounting.port", "21997", "auth.port", "21996"));
        String ada = session("ada");
        String page = get(ada, "/realms");
        assertTrue(page.contains("href=\"/realms/new\"") && page.contains(">+ New realm</a>"), "an admin may add one");
        assertFalse(get(session("vera"), "/realms").contains("+ New realm"), "a viewer may not");
        String form = get(ada, "/realms/new?vs=pier");
        assertTrue(form.contains("<option value=\"pier\" selected>") && !form.contains("<option value=\"harbour-file")
                && form.contains("it uses default's realms now") && form.contains("name=\"stripVlans\" checked")
                && form.contains("placeholder=\"e.g. rad2.partner.example:1812\"")
                && form.contains("placeholder=\"e.g. rad3.partner.example:1812\""),
                "the database's virtual servers; VLANs stripped by default: " + form);

        post(ada).formParam("virtualServer", "pier").formParam("name", "Guests.Example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("home0.transport", "udp")
                .formParam("home0.secret", "guest-secret-1").formParam("stripVlans", "on")
                .formParam("operatorName", "1example.com").formParam("type", "failover")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(303)
                .header("Location", containsString("/realms?done=realm-added&name=guests.example&selected=realm%3Aguests.example"));
        String sent = lastWrite();
        assertTrue(sent.contains("\"proxy.enabled\":\"true\"") && sent.contains("\"realm.guests-example.name\":\"guests.example\"")
                && sent.contains("\"realm.guests-example.pool\":\"guests-example\"")
                && sent.contains("\"pool.guests-example.servers\":\"pier-guests-example-1\"")
                && sent.contains("\"home.pier-guests-example-1.address\":\"rad1.guests.example:1812\"")
                && sent.contains("\"realm.guests-example.post-proxy.remove\":\"Tunnel-Type, Tunnel-Medium-Type,")
                && sent.contains("\"realm.guests-example.pre-proxy.add\":\"Operator-Name = \\\"1example.com\\\"\"")
                && sent.contains("\"secrets\":{\"home.pier-guests-example-1.secret\":\"guest-secret-1\"}")
                && sent.contains("\"auth.port\":\"21996\""), "realm, group, home server and its secret: " + sent);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Added realm guests.example to [rad1.guests.example:1812] of virtual server pier")
                && !e.details().toString().contains("guest-secret-1")), "audited without the secret");

        FakeNetwork.EXTRA_PROXIES.add("{\"virtualServers\":[\"pier\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"realms\":[{\"name\":\"guests.example\","
                + "\"discover\":false,\"strip\":false,\"pool\":\"guests-example\",\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]}],\"pools\":[{\"name\":\"guests-example\",\"type\":\"failover\","
                + "\"servers\":[\"pier-guests-example-1\"]}],\"homes\":[],\"discovered\":[]}");
        try {
            String panel = get(ada, "/realms?selected=realm:guests.example");
            assertTrue(panel.contains("<span class=\"badge accent\">console</span>")
                    && panel.contains("href=\"/realms/edit?vs=pier&id=guests-example\">Edit</a>")
                    && panel.contains("href=\"/realms/delete?vs=pier&id=guests-example\""), "made here: changed here: " + panel);
            assertFalse(get(ada, "/realms?selected=realm:partner.example").contains("/realms/edit?"),
                    "the file's realm is changed in the file");
        } finally {
            FakeNetwork.EXTRA_PROXIES.clear();
        }

        String edit = get(ada, "/realms/edit?vs=pier&id=guests-example");
        assertTrue(edit.contains("value=\"rad1.guests.example:1812\"") && edit.contains("value=\"1example.com\"")
                && edit.contains("placeholder=\"kept: type a new one to change it\"")
                && edit.contains("name=\"replacing\" value=\"guests-example\"") && !edit.contains("guest-secret-1"),
                "its settings, never its secret: " + edit);
        post(ada).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("home0.transport", "udp")
                .formParam("home1.address", "rad2.guests.example").formParam("home1.transport", "udp")
                .formParam("stripVlans", "on").formParam("replacing", "guests-example")
                .formParam("confirmPassword", "ada").when().post("/realms/edit").then().statusCode(200)
                .body(containsString("UDP needs the shared secret agreed with it"));
        post(ada).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("home0.transport", "udp")
                .formParam("home1.address", "rad2.guests.example").formParam("home1.transport", "tls")
                .formParam("home1.ca", "partner-ca").formParam("type", "load-balance")
                .formParam("stripVlans", "on").formParam("replacing", "guests-example")
                .formParam("confirmPassword", "ada").when().post("/realms/edit").then().statusCode(303)
                .header("Location", containsString("done=realm-changed"));
        String changed = lastWrite();
        assertTrue(changed.contains("\"pool.guests-example.servers\":\"pier-guests-example-1, pier-guests-example-2\"")
                && changed.contains("\"pool.guests-example.type\":\"load-balance\"")
                && changed.contains("\"home.pier-guests-example-2.transport\":\"tls\"")
                && changed.contains("\"home.pier-guests-example-2.tls.ca\":\"db:partner-ca\"")
                && !changed.contains("\"secrets\"") && !changed.contains("pre-proxy.add"),
                "a RadSec home server added, the first one's secret kept, the Operator-Name gone: " + changed);

        post(ada).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad3.guests.example").formParam("home0.secret", "x")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200)
                .body(containsString("this virtual server has a realm of this name already"));

        int writes = FakeVirtualServers.WRITES.size();
        String later = session("ada"); // another sign-in: no password confirmed in it yet
        post(later).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("replacing", "guests-example")
                .when().post("/realms/edit").then().statusCode(200)
                .body(containsString("One more step: confirm it's you."))
                .body(containsString("decide who logs in on pier as <span class=\"mono\">user@guests.example</span>, and set"
                        + " our VLANs and filters on the NAS"));
        post(later).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("replacing", "guests-example")
                .formParam("confirmPassword", "wrong")
                .when().post("/realms/edit").then().statusCode(200)
                .body(containsString("That password or code is not right."));
        assertEquals(writes, FakeVirtualServers.WRITES.size(), "nothing written before the password");
        post(later).formParam("virtualServer", "pier").formParam("name", "guests.example")
                .formParam("home0.address", "rad1.guests.example:1812").formParam("replacing", "guests-example")
                .formParam("confirmPassword", "ada")
                .when().post("/realms/edit").then().statusCode(303);
        assertFalse(lastWrite().contains("post-proxy.remove"), "with the password: their VLANs reach the NAS");

        String sure = get(ada, "/realms/delete?vs=pier&id=guests-example");
        assertTrue(sure.contains("with its home servers (rad1.guests.example:1812) and their secrets")
                && sure.contains("it is pier&#39;s only realm: pier goes back to default&#39;s realms")
                && sure.contains("name=\"password\""), "what goes, and back to default's realms: " + sure);
        post(ada).formParam("vs", "pier").formParam("id", "guests-example").formParam("password", "ada").when()
                .post("/realms/delete").then()
                .statusCode(303).header("Location", containsString("done=realm-deleted&name=guests.example"));
        String deleted = lastWrite();
        assertTrue(!deleted.contains("\"realm.") && !deleted.contains("proxy.enabled")
                && deleted.contains("\"home.pier-guests-example-1.secret\":null")
                && deleted.contains("\"auth.port\":\"21996\""), "every proxy setting gone, its secret too: " + deleted);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Deleted realm guests.example of virtual server pier")
                && e.kind() == io.radiusward.console.audit.AuditEntry.Kind.DELETE && e.objectType().equals("realm")
                && e.objectId().equals("guests.example")));
    }

    @Test
    void aRealmNotOfTheConsolesShapeAndEveryOtherRealmAreGuarded() {
        FakeVirtualServers.put("wharf", Map.of("accounting.port", "21999", "auth.port", "21998", "proxy.enabled", "true",
                "realm.x.name", "x.example", "realm.x.pool", "group", "pool.group.servers", "a",
                "home.a.address", "a.example"));
        String ada = session("ada");
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when()
                .get("/realms/edit?vs=wharf&id=x").then().statusCode(303)
                .header("Location", containsString("problem="));
        post(ada).formParam("vs", "wharf").formParam("id", "x").formParam("password", "ada").when().post("/realms/delete")
                .then().statusCode(303)
                .header("Location", containsString("problem="));
        String form = get(ada, "/realms/new?vs=wharf");
        assertFalse(form.contains("it uses default's realms now"), "it has its own already");
        int before = FakeVirtualServers.WRITES.size();
        post(ada).formParam("virtualServer", "wharf").formParam("name", "*")
                .formParam("home0.address", "hub.example").formParam("home0.secret", "hub-secret")
                .formParam("stripVlans", "on")
                .when().post("/realms/new").then().statusCode(200)
                .body(containsString("This forwards every other realm's logins"));
        assertEquals(before, FakeVirtualServers.WRITES.size(), "* asks for the password first");
        post(ada).formParam("virtualServer", "wharf").formParam("name", "bad name!")
                .formParam("home0.address", "rad1 x").formParam("home0.transport", "tls")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200)
                .body(containsString("a realm such as partner.example"))
                .body(containsString("host or host:port"));
        post(ada).formParam("virtualServer", "wharf").formParam("name", "y.example")
                .formParam("home0.address", "rad1.y.example").formParam("home0.transport", "tls")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200)
                .body(containsString("RadSec needs the CA its certificate is signed by"));
        post(ada).formParam("virtualServer", "harbour-file").formParam("name", "y.example")
                .formParam("home0.address", "rad1.y.example").formParam("home0.secret", "s")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200)
                .body(containsString("not a virtual server of the database"));
        post(ada).formParam("virtualServer", "wharf").formParam("name", "y.example")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200).body(containsString("at least one home server"));
    }

    @Test
    void refusalsAreShownByTheFieldTheyConcernAndAllAtOnce() {
        FakeVirtualServers.put("reef", Map.of("accounting.port", "22001", "auth.port", "22000", "auth.stores", "staff",
                "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        String both = post(ada).formParam("virtualServer", "reef").formParam("name", "reef-a").formParam("kind", "ipv4")
                .formParam("addresses", "10.0.9.300").formParam("lease", "abc").formParam("whenEmpty", "reject")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(both.contains("10.0.9.300 is not an IPv4 address") && both.contains("a duration such as 5m, 60m or 1h"),
                "both at once, before asking the servers: " + both);
        assertEquals(writes, FakeVirtualServers.WRITES.size());

        String clash = post(ada).formParam("virtualServer", "reef").formParam("name", "reef-b").formParam("kind", "ipv4")
                .formParam("addresses", "10.20.64.0/24").formParam("lease", "5m").formParam("whenEmpty", "reject")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(clash.contains("<span class=\"field-problem\">10.20.64.10 is in pool vpn of default too")
                && !clash.contains("auth.pool.reef-b.range:") && !clash.contains("notice bad"),
                "under Addresses, in words, not at the top with the setting's name: " + clash);

        post(ada).formParam("virtualServer", "reef").formParam("name", "reef-c").formParam("kind", "ipv4")
                .formParam("addresses", "10.66.0.0/24").formParam("lease", "5m").formParam("whenEmpty", "reject")
                .when().post("/realms/pools/new").then().statusCode(303)
                .header("Location", containsString("problem=Saved+as+version"))
                .header("Location", containsString("did+not+apply"));

        String realm = post(ada).formParam("virtualServer", "reef").formParam("name", "r.example")
                .formParam("home0.address", "bad host").formParam("home0.transport", "udp")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200).extract().asString();
        int address = realm.indexOf("host or host:port");
        int secret = realm.indexOf("UDP needs the shared secret");
        assertTrue(address > 0 && secret > address && realm.indexOf("name=\"home0.secret\"") > address
                && realm.indexOf("name=\"home0.secret\"") < secret,
                "the address's problem under the address, the secret's under the secret, both at once: " + realm);
        String unknown = post(ada).formParam("virtualServer", "reef").formParam("name", "r.example")
                .formParam("home0.address", "rad1.r.invalid").formParam("home0.secret", "s3cret")
                .formParam("stripVlans", "on")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200).extract().asString();
        int field = unknown.indexOf("unknown host rad1.r.invalid");
        assertTrue(field > unknown.indexOf("name=\"home0.address\"") && field < unknown.indexOf("name=\"home0.transport\""),
                "the servers' refusal of the address, under it: " + unknown);
    }

    @Test
    void aHomeServerThatNeverAnsweredIsNotCalledAlive() {
        FakeNetwork.EXTRA_PROXIES.add("{\"virtualServers\":[\"rv-quiet\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"realms\":[{\"name\":\"quiet.example\","
                + "\"discover\":false,\"strip\":false,\"pool\":\"quiet\",\"preProxyRemove\":[],\"postProxyRemove\":[]}],"
                + "\"pools\":[{\"name\":\"quiet\",\"type\":\"failover\",\"servers\":[\"quiet-1\"]}],\"homes\":"
                + "[{\"name\":\"quiet-1\",\"host\":\"192.0.2.10\",\"port\":1812,\"transport\":\"udp\",\"alive\":true,"
                + "\"counts\":{}}],\"discovered\":[]}");
        try {
            String ada = session("ada");
            String page = get(ada, "/realms");
            int row = page.indexOf("192.0.2.10:1812");
            assertTrue(row > 0 && page.indexOf("<span class=\"muted\">no answer yet</span>", row) > row
                    && page.indexOf("<span class=\"muted\">no answer yet</span>", row) < page.indexOf("</tr>", row),
                    "not alive: never heard from: " + page);
            String panel = get(ada, "/realms?selected=realm:quiet.example");
            int realm = panel.indexOf(">quiet.example</a>");
            assertTrue(panel.contains("no answer yet: no request or status check answered")
                    && panel.indexOf("<span class=\"muted\">no answer yet</span>", realm) < panel.indexOf("</tr>", realm),
                    "the realm is not healthy either: " + panel);
        } finally {
            FakeNetwork.EXTRA_PROXIES.clear();
        }
    }

    @Test
    void anAdminDisconnectsALeasesUserAfterTheirPasswordAndSeesWhatTheNasSaid() {
        String vera = session("vera");
        assertFalse(get(vera, "/realms?selected=pool:vpn").contains("Disconnect…"), "a viewer may not");
        assertTrue(get(session("otto"), "/realms?selected=pool:vpn").contains("Disconnect…"),
                "an operator may: ending sessions is what operators do");
        String ada = session("ada");
        String panel = get(ada, "/realms?selected=pool:vpn");
        assertTrue(panel.contains("href=\"/realms/pools/vpn/leases/10.20.64.17/disconnect?user=d.silva&vs=staff-vpn\"")
                && panel.contains("Disconnect ends the session on its NAS"), "on the lease with a session: " + panel);
        assertFalse(panel.contains("/leases/10.20.64.31/disconnect"), "not on a held one: it has no session");

        String page = get(ada, "/realms/pools/vpn/leases/10.20.64.17/disconnect?user=d.silva&vs=staff-vpn");
        assertTrue(page.contains("every active session of <span class=\"mono\">d.silva</span> on virtual server"
                + " <span class=\"mono\">staff-vpn</span>") && page.contains("name=\"confirmPassword\"")
                && !page.contains("data-confirm"), "what it does, your password, no browser dialog: " + page);

        int calls = FakeServerApi.COA_CALLS.size();
        post(ada).formParam("user", "d.silva").formParam("vs", "staff-vpn").formParam("confirmPassword", "wrong")
                .when().post("/realms/pools/vpn/leases/10.20.64.17/disconnect").then().statusCode(200)
                .body(containsString("That password or code is not right."));
        post(ada).formParam("user", "d.silva").formParam("vs", "staff-vpn")
                .when().post("/realms/pools/vpn/leases/10.20.64.17/disconnect").then().statusCode(200)
                .body(containsString("Confirm it's you."));
        assertEquals(calls, FakeServerApi.COA_CALLS.size(), "nothing sent without the password");

        post(ada).formParam("user", "d.silva").formParam("vs", "staff-vpn").formParam("confirmPassword", "ada")
                .when().post("/realms/pools/vpn/leases/10.20.64.17/disconnect").then().statusCode(303)
                .header("Location", containsString("done=disconnected"))
                .header("Location", containsString("note=1+session+ended"));
        assertEquals("POST /coa/disconnect?user=d.silva&virtual-server=staff-vpn", FakeServerApi.COA_CALLS.getLast());
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence().equals("Disconnected d.silva on virtual server"
                + " staff-vpn: 1 session ended; their Stops free the addresses")));
        assertTrue(get(ada, "/realms?selected=pool:vpn&done=disconnected&note=ended").contains("Disconnect sent: ended."));

        post(ada).formParam("user", "stubborn").formParam("vs", "staff-vpn")
                .when().post("/realms/pools/vpn/leases/10.20.64.17/disconnect").then().statusCode(303)
                .header("Location", containsString("problem=1+refused+by+the+NAS"));
        post(ada).formParam("user", "gone").formParam("vs", "staff-vpn")
                .when().post("/realms/pools/vpn/leases/10.20.64.17/disconnect").then().statusCode(303)
                .header("Location", containsString("note=no+active+session"));
        given().cookie(SessionTokens.COOKIE, vera).redirects().follow(false).when()
                .get("/realms/pools/vpn/leases/10.20.64.17/disconnect?user=d.silva&vs=staff-vpn").then().statusCode(403);
    }

    @Test
    void aPoolIsRefusedWhereItWouldClashOrLacksItsAddresses() {
        FakeVirtualServers.put("cove", Map.of("accounting.port", "21995", "auth.port", "21994",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        String taken = post(ada).formParam("virtualServer", "cove").formParam("name", "vpn")
                .formParam("kind", "ipv4").formParam("addresses", "10.40.0.1-10.40.0.9")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(taken.contains("a pool of this name exists already"), "vpn is default's: " + taken);
        String empty = post(ada).formParam("virtualServer", "cove").formParam("name", "Bad Name")
                .formParam("kind", "ipv4").formParam("addresses", "")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(empty.contains("lower-case letters, digits") && empty.contains("required: ranges, networks"), empty);
        String v6 = post(ada).formParam("virtualServer", "cove").formParam("name", "pd2").formParam("kind", "ipv6")
                .formParam("prefix", "").formParam("length", "200")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(v6.contains("required, such as 2001:db8:40::/48") && v6.contains("a prefix length from 1 to 128"), v6);
        String notOwn = post(ada).formParam("virtualServer", "harbour").formParam("name", "x1")
                .formParam("kind", "ipv4").formParam("addresses", "10.50.0.1")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(notOwn.contains("not a virtual server of the database with its own authentication settings"));
        assertEquals(writes, FakeVirtualServers.WRITES.size(), "nothing sent");
        post(session("vera")).formParam("virtualServer", "cove").formParam("name", "x2").formParam("addresses", "10.0.0.1")
                .when().post("/realms/pools/new").then().statusCode(403);
    }

    @Test
    void anAdminDrainsAndResumesAHomeServerSeenWithWhatItAnswered() {
        FakeNetwork.DRAINED.clear();
        String vera = get(session("vera"), "/realms");
        assertTrue(vera.contains("19600 accepted") && vera.contains("<b>82 timeouts</b>"),
                "each home server's answers over every server; uni's timeouts stand out: " + vera);
        assertTrue(vera.contains("after 3 s and 2 more tries"), "the proxy's timers");
        assertFalse(vera.contains("/realms/homes/"), "a viewer drains nothing");
        String ada = session("ada");
        String page = get(ada, "/realms");
        assertTrue(page.contains("href=\"/realms/homes/uni/drain\"") && !page.contains("data-confirm"),
                "drained after a confirm page, no browser dialog");
        String confirm = get(ada, "/realms/homes/uni/drain?back=staff-vpn");
        assertTrue(confirm.contains("<h1>Drain idp-radius.uni.example.edu:1812 (uni)</h1>")
                && confirm.contains("<p class=\"notice warn\">") && confirm.contains("It is the last home server of server"
                        + " group uni-pool in service: the logins of uni.example.edu get no answer until it is resumed.")
                && confirm.contains("action=\"/realms/homes/uni/drain\"")
                && confirm.contains("<input type=\"hidden\" name=\"back\" value=\"staff-vpn\">"), confirm);
        assertFalse(page.contains("/realms/homes/discovered:"), "one found in DNS is not drained");
        String rad1 = get(ada, "/realms/homes/rad1/drain");
        assertTrue(rad1.contains("The other home servers of server group partner-pool take them: rad2.partner.example:2083"
                + " (dead on server 2). None of them is known to answer: check them before you drain this one.")
                && rad1.contains("notice warn") && rad1.contains(">Drain rad1.partner.example:2083</button>"),
                "the one that takes over does not answer everywhere: warned: " + rad1);
        post(ada).formParam("back", "staff-vpn").when().post("/realms/homes/uni/drain").then().statusCode(303)
                .header("Location", containsString("/realms?vs=staff-vpn&name=idp-radius.uni.example.edu%3A1812&done=drained"));
        assertEquals("drain uni", FakeNetwork.NETWORK_CALLS.getLast());
        String drained = get(ada, "/realms?done=drained&name=idp-radius.uni.example.edu:1812");
        assertTrue(drained.contains("<span class=\"badge warn\">drained</span>")
                && drained.contains("action=\"/realms/homes/uni/resume\"")
                && drained.contains("Home server idp-radius.uni.example.edu:1812 drained: no new request"),
                drained);
        String panel = get(ada, "/realms?selected=realm:uni.example.edu");
        assertTrue(panel.contains("<b>drained</b>, out of its server group"), "its panel says so: " + panel);
        FakeVirtualServers.put("staff-vpn", Map.of("accounting.port", "22003", "proxy.enabled", "true",
                "realm.u.name", "uni.example.edu"));
        String tab = get(ada, "/vservers/staff-vpn/auth");
        assertTrue(tab.contains(">uni.example.edu</a> <span class=\"badge bad\">every home server drained: nothing is"
                + " forwarded</span>"), "its virtual server's Authentication tab too: " + tab);
        int realm = drained.indexOf(">uni.example.edu</a>");
        assertTrue(drained.indexOf("every home server drained: nothing is forwarded", realm) > realm
                && drained.indexOf("every home server drained", realm) < drained.indexOf("</tr>", realm),
                "its realm says nothing is forwarded: " + drained);
        assertTrue(get(ada, "/realms?vs=staff-vpn&done=drained").contains("<input type=\"hidden\" name=\"back\""
                + " value=\"staff-vpn\">"), "Resume keeps the filter");
        assertTrue(drained.contains("aria-label=\"Resume home server idp-radius.uni.example.edu:1812 (uni)\""),
                "a screen reader hears the address too");
        post(ada).formParam("back", "staff-vpn").when().post("/realms/homes/uni/resume").then().statusCode(303)
                .header("Location", containsString("done=resumed"));
        assertEquals("resume uni", FakeNetwork.NETWORK_CALLS.getLast());
        String gone = post(ada).when().post("/realms/homes/nope/drain").then().statusCode(303).extract()
                .header("Location");
        assertTrue(gone.contains("problem=No+such+home+server"), gone);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Drained home server idp-radius.uni.example.edu:1812 (uni): no new request goes to it")));
        post(session("vera")).when().post("/realms/homes/uni/drain").then().statusCode(403);
    }

    @Test
    void aHeldLeaseIsReleasedAndOneWithASessionIsNot() {
        String ada = session("ada");
        String pool = get(ada, "/realms?selected=pool:vpn");
        assertTrue(pool.contains("<span class=\"badge warn\">held</span>")
                && pool.contains("href=\"/realms/pools/vpn/leases/10.20.64.31/release?vs=default\""), "the held one: " + pool);
        String confirm = get(ada, "/realms/pools/vpn/leases/10.20.64.31/release?vs=default");
        assertTrue(confirm.contains("<h1>Release 10.20.64.31</h1>") && confirm.contains("the next login may get it")
                && confirm.contains("<input type=\"hidden\" name=\"vs\" value=\"default\">"), confirm);
        assertFalse(pool.contains("/leases/10.20.64.17/release"), "one with a session: no Release");
        assertTrue(pool.contains("Disconnect ends the session on its NAS"), "how a session's address is freed");
        post(ada).formParam("vs", "default").when().post("/realms/pools/vpn/leases/10.20.64.31/release").then()
                .statusCode(303).header("Location", containsString("done=released"));
        assertEquals("release vpn 10.20.64.31 virtual-server=default", FakeNetwork.NETWORK_CALLS.getLast());
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Released the held lease of 10.20.64.31 in pool vpn")));
        String refused = post(ada).when().post("/realms/pools/vpn/leases/10.20.64.17/release").then().statusCode(303)
                .extract().header("Location");
        assertTrue(refused.contains("problem=10.20.64.17+is+in+use+by+an+open+session"), "the servers' words: " + refused);
        assertFalse(get(session("vera"), "/realms?selected=pool:vpn").contains("Release…"), "a viewer releases nothing");
    }

    private static String heldLease(String address, String user) {
        return "{\"address\":\"" + address + "\",\"user\":\"" + user + "\",\"device\":\"aa-bb-cc-00-00-09\","
                + "\"heldUntil\":\"2026-12-20T09:47:00Z\"}";
    }

    @Test
    void severalHeldLeasesAreReleasedAndTheResultSaysWhatBecameOfEach() {
        FakeNetwork.EXTRA_LEASES.add(heldLease("10.20.64.40", "p.held"));
        try {
            String ada = session("ada");
            String pool = get(ada, "/realms?selected=pool:vpn&vs=staff-vpn");
            assertTrue(pool.contains("name=\"address\" value=\"10.20.64.31\"") && pool.contains("name=\"address\" value=\"10.20.64.40\""), pool);
            assertFalse(pool.contains("name=\"address\" value=\"10.20.64.17\""), "one with a session cannot be selected");
            String asked = post(ada).formParam("pool", "vpn").formParam("vs", "default").formParam("back", "staff-vpn")
                    .formParam("address", "10.20.64.31", "10.20.64.40", "10.20.64.17", "../x").when().post("/leases-selected/release").then()
                    .statusCode(200).extract().asString();
            assertTrue(asked.contains("2 held addresses of pool") && asked.contains(">Release 2 addresses</button>")
                    && asked.contains("p.held") && asked.contains("Your password")
                    && asked.contains("asked again for 5 minutes"), asked);
            assertTrue(asked.contains("Left out, not held any more: <span class=\"mono\">10.20.64.17</span>.")
                    && !asked.contains("name=\"address\" value=\"10.20.64.17\"") && !asked.contains("../x"), asked);
            int calls = FakeNetwork.NETWORK_CALLS.size();
            String refused = post(ada).formParam("pool", "vpn").formParam("vs", "default").formParam("address", "10.20.64.31")
                    .formParam("confirmPassword", "wrong").when().post("/leases-selected/release/run").then().statusCode(200)
                    .extract().asString();
            assertTrue(refused.contains("role=\"alert\"") && refused.contains(">Release 1 address</button>"), refused);
            assertEquals(calls, FakeNetwork.NETWORK_CALLS.size(), "nothing without the password");
            // the session of .17 started after the page was shown: the servers refuse it, the others go on
            String result = post(ada).formParam("pool", "vpn").formParam("vs", "default").formParam("back", "staff-vpn")
                    .formParam("address", "10.20.64.31", "10.20.64.17", "10.20.64.40", "10.20.64.40").formParam("confirmPassword", "ada")
                    .when().post("/leases-selected/release/run").then().statusCode(200).extract().asString();
            assertTrue(result.contains("<b>2</b> released") && result.contains("<b>1 not released</b>")
                    && result.contains("is in use by an open session"), result);
            assertTrue(result.contains("href=\"/realms?selected=pool%3Avpn&amp;vs=staff-vpn#leases\""), "back to the pool: " + result);
            assertEquals(java.util.List.of("release vpn 10.20.64.31 virtual-server=default", "release vpn 10.20.64.17 virtual-server=default",
                    "release vpn 10.20.64.40 virtual-server=default"), FakeNetwork.NETWORK_CALLS.subList(calls,
                    FakeNetwork.NETWORK_CALLS.size()));
            assertEquals(1, audit.recent(50).stream().filter(e -> e.sentence()
                    .equals("Released the held lease of 10.20.64.40 in pool vpn")).count());
        } finally {
            FakeNetwork.EXTRA_LEASES.clear();
        }
    }

    @Test
    void aLeaseIsFoundByItsMacInAnyNotationAndTheSearchIsKept() {
        String ada = session("ada");
        for (String mac : new String[] {"aa-bb-cc-00-00-02", "aa:bb:cc:00:00:02", "AABBCC000002", "aabb.cc00.0002"}) {
            String pool = get(ada, "/realms?selected=pool:vpn&q=" + mac);
            assertTrue(pool.contains(">10.20.64.31<") && !pool.contains(">10.20.64.17<"), mac + ": " + pool);
        }
        String none = get(ada, "/realms?selected=pool:vpn&vs=staff-vpn&q=zzz");
        assertTrue(none.contains("No address in use matches zzz. <a href=\"/realms?selected=pool%3Avpn&amp;vs=staff-vpn#leases\">Show them all</a>")
                || none.contains("No address in use matches zzz. <a href=\"/realms?selected=pool%3Avpn&vs=staff-vpn#leases\">Show them all</a>"), none);
        assertTrue(get(ada, "/realms?selected=pool:vpn&q=i.novak").contains("/release?vs=default&amp;q=i.novak\""), "Release… takes it along");
        assertTrue(get(ada, "/realms/pools/vpn/leases/10.20.64.31/release?vs=default&q=i.novak").contains("q=i.novak#leases\""));
        post(ada).formParam("vs", "default").formParam("q", "i.novak").when().post("/realms/pools/vpn/leases/10.20.64.31/release")
                .then().statusCode(303).header("Location", containsString("&q=i.novak&"));
    }

    @Test
    void aReleaseOfSeveralStopsWhenTheServersDoNotAnswer() {
        String ada = session("ada");
        int calls = FakeNetwork.NETWORK_CALLS.size();
        String result = post(ada).formParam("pool", "vpn").formParam("address", "10.20.64.66", "10.20.64.31").formParam(
                "confirmPassword", "ada").when().post("/leases-selected/release/run").then().statusCode(200).extract().asString();
        assertTrue(result.contains("<b>0</b> released") && result.contains("API does not answer")
                && result.contains("Not tried: the servers did not answer for the one before."), result);
        assertEquals(calls + 1, FakeNetwork.NETWORK_CALLS.size(), "the second is not tried");
    }

    @Test
    void nothingIsReleasedWithoutASelectionNorByAViewer() {
        String ada = session("ada");
        String none = post(ada).formParam("pool", "vpn").when().post("/leases-selected/release").then().statusCode(200).extract()
                .asString();
        assertTrue(none.contains("No address is selected.") && !none.contains("/release/run"), none);
        String gone = post(ada).formParam("pool", "vpn").formParam("address", "10.20.64.17").when().post("/leases-selected/release")
                .then().statusCode(200).extract().asString();
        assertTrue(gone.contains("None of the selected addresses is held any more") && !gone.contains("/release/run"), gone);
        assertFalse(get(session("vera"), "/realms?selected=pool:vpn").contains("data-picks"), "a viewer selects nothing");
        post(session("vera")).formParam("pool", "vpn").formParam("address", "10.20.64.31").when().post("/leases-selected/release/run")
                .then().statusCode(403);
    }

    @Test
    void howARealmNoEntryNamesIsDecidedIsShown() {
        FakeNetwork.unknownRealms = "local";
        assertTrue(get(session("vera"), "/realms").contains("decided here, by the identity stores"));
        FakeNetwork.unknownRealms = "reject";
        try {
            assertTrue(get(session("vera"), "/realms").contains("rejected here, before any identity store is asked;"
                    + " decided here: example.org"));
        } finally {
            FakeNetwork.unknownRealms = "local";
        }
    }

    /** A pool that would give out a NAS client's address is refused; the form says what it gives before saving. */
    @Test
    void aPoolMeetingANasClientIsRefusedAndTheFormSaysWhatItGives() {
        FakeVirtualServers.put("quay2", Map.of("accounting.port", "21981", "auth.port", "21980",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        String refused = post(ada).formParam("virtualServer", "quay2").formParam("name", "near-core")
                .formParam("kind", "ipv4").formParam("addresses", "10.8.0.250-10.8.1.20").formParam("lease", "5m")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("10.8.0.250 is in the network of NAS client core (10.8.0.0/24, default)")
                && FakeVirtualServers.WRITES.size() == writes, "refused before the servers are asked: " + refused);

        String clean = post(ada).formParam("virtualServer", "quay2").formParam("name", "branch2")
                .formParam("kind", "ipv4").formParam("addresses", "10.70.0.10-10.70.0.15, 10.70.0.14-10.70.0.20")
                .when().post("/realms/pools/preview").then().statusCode(200).extract().asString();
        assertTrue(clean.contains("<b>11 addresses</b>") && clean.contains("10.70.0.10 to 10.70.0.20")
                && clean.contains("for users with Pool-Name := branch2 on quay2")
                && clean.contains("no NAS client has one of them") && clean.contains("no other pool has these addresses"),
                "counted once where its parts overlap: " + clean);
        String meeting = post(ada).formParam("virtualServer", "quay2").formParam("name", "x").formParam("kind", "ipv4")
                .formParam("addresses", "10.8.0.0/23").when().post("/realms/pools/preview").then().statusCode(200)
                .extract().asString();
        assertTrue(meeting.contains("<b>510 addresses</b>") && meeting.contains("10.8.0.1 is in the network of NAS"
                + " client core"), "a network without its first and last; the conflict shown: " + meeting);

        String form = get(ada, "/realms/pools/new");
        assertTrue(form.contains("id=\"pool-preview\"") && form.contains("hx-post=\"/realms/pools/preview\""),
                "the panel beside the form");
    }

    /** One round of problems, the secret held instead of sent back, a virtual server chosen on purpose. */
    @Test
    void theRealmFormSaysEveryProblemAtOnceAndKeepsTheSecretOutOfThePage() {
        FakeVirtualServers.put("pier2", Map.of("accounting.port", "21971", "auth.port", "21970"));
        FakeVirtualServers.put("pier3", Map.of("accounting.port", "21973", "auth.port", "21972"));
        String ada = session("ada");
        String fresh = get(ada, "/realms/new");
        assertTrue(fresh.contains("<option value=\"\" selected>Choose a virtual server…</option>"),
                "no virtual server chosen for the admin: " + fresh);
        assertTrue(get(ada, "/realms/new?vs=pier3").contains("<option value=\"pier3\" selected"),
                "the list's filter chooses it");

        String first = post(ada).formParam("virtualServer", "pier2").formParam("name", "bad name!")
                .formParam("home0.address", "nowhere.invalid:1812").formParam("home0.transport", "udp")
                .formParam("home0.secret", "s3cret-typed")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200).extract().asString();
        assertTrue(first.contains("a realm such as partner.example") && first.contains("unknown host nowhere.invalid"),
                "the name and the host in one round: " + first);
        assertFalse(first.contains("s3cret-typed"), "the secret is not sent back into the page");
        assertTrue(first.contains("placeholder=\"the one you typed is kept for this step\""), first);

        int writes = FakeVirtualServers.WRITES.size();
        post(ada).formParam("virtualServer", "pier2").formParam("name", "partner2.example")
                .formParam("home0.address", "192.0.2.40:1812").formParam("home0.transport", "udp")
                .formParam("home0.secret", "").formParam("stripVlans", "on").formParam("confirmPassword", "ada").when().post("/realms/new").then()
                .statusCode(200);
        assertEquals(writes, FakeVirtualServers.WRITES.size(), "another realm's name: the held secret is not its");
        // typed with an Operator-Name refused, then saved with it fixed and the secret field left empty
        String again = post(ada).formParam("virtualServer", "pier2").formParam("name", "partner3.example")
                .formParam("home0.address", "192.0.2.40:1812").formParam("home0.transport", "udp")
                .formParam("operatorName", "bad\"quote")
                .formParam("home0.secret", "typed-3").formParam("stripVlans", "on").formParam("confirmPassword", "ada").when().post("/realms/new").then()
                .statusCode(200).extract().asString();
        assertFalse(again.contains("typed-3"));
        post(ada).formParam("virtualServer", "pier2").formParam("name", "partner3.example")
                .formParam("home0.address", "192.0.2.40:1812").formParam("home0.transport", "udp")
                .formParam("home0.secret", "").formParam("stripVlans", "on").formParam("confirmPassword", "ada").when().post("/realms/new").then()
                .statusCode(303);
        assertTrue(lastWrite().contains("\"home.pier2-partner3-example-1.secret\":\"typed-3\""),
                "the held secret is saved: " + lastWrite());
        assertTrue(audit.recent(50).stream().anyMatch(e -> "partner3.example".equals(e.objectId())
                && e.area().equals("Realms and pools") && e.details().equals(Map.of("home servers", "192.0.2.40:1812",
                        "user name sent", "with the realm", "VLAN and filter attributes of their answers", "left out",
                        "shared secret of 192.0.2.40:1812", "set"))), "filed under the realm, in words: "
                + audit.recent(3));
    }

    /** The line on top, and each panel's history. */
    @Test
    void theStatusLineCountsWhatNeedsALookAndPanelsLinkTheirHistory() {
        String otto = session("otto");
        String page = get(otto, "/realms");
        assertTrue(page.contains("class=\"status-strip\"") && page.contains("not answering</span>")
                && page.contains("nearly full</span>") && page.contains("addresses in use"), page);
        assertTrue(get(otto, "/realms?selected=realm:partner.example").contains("href=\"/audit?object=partner.example\""),
                "a realm's history");
        assertTrue(get(otto, "/realms?selected=pool:vpn").contains("href=\"/audit?object=vpn\""), "a pool's history");
    }

    /** An IPv6 pool counted before saving, a length it cannot give refused; an edit lists what it changes. */
    @Test
    void anIpv6PoolIsCountedAndAnEditSaysWhatItChanges() {
        FakeVirtualServers.put("quay6", Map.of("accounting.port", "21961", "auth.port", "21960",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        String ada = session("ada");
        String counted = post(ada).formParam("virtualServer", "quay6").formParam("name", "v6").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "56").when().post("/realms/pools/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(counted.contains("<b>256 prefixes of /56</b>"), counted);
        String tooShort = post(ada).formParam("virtualServer", "quay6").formParam("name", "v6").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "24").when().post("/realms/pools/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(tooShort.contains("each gets a part of the pool&#39;s /48: /48 or longer"), tooShort);
        int writes = FakeVirtualServers.WRITES.size();
        String refused = post(ada).formParam("virtualServer", "quay6").formParam("name", "v6").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "24").formParam("lease", "5m")
                .when().post("/realms/pools/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("each gets a part of the pool") && FakeVirtualServers.WRITES.size() == writes,
                "refused on save too: " + refused);

        post(ada).formParam("virtualServer", "quay6").formParam("name", "v6").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "56").formParam("lease", "5m")
                .when().post("/realms/pools/new").then().statusCode(303);
        String form = get(ada, "/realms/pools/v6/edit?vs=quay6");
        assertTrue(form.contains("hx-post=\"/realms/pools/v6/changes\"") && form.contains("Nothing changes yet."), form);
        String bar = post(ada).formParam("virtualServer", "quay6").formParam("kind", "ipv6")
                .formParam("prefix", "2001:db8:40::/48").formParam("length", "56").formParam("lease", "10m")
                .formParam("whenEmpty", "accept").when().post("/realms/pools/v6/changes").then().statusCode(200)
                .extract().asString();
        assertTrue(bar.contains("What changes when you save") && bar.contains("held without a session: 5m → 10m")
                && bar.contains("when empty: refuse the login → accept it without an address"), bar);
    }

    /** The port as the servers take it, everywhere; an address the servers would refuse said at once. */
    @Test
    void aHomeServersPortIsWrittenAndItsAddressCheckedAtOnce() {
        FakeVirtualServers.put("pier6", Map.of("accounting.port", "21951", "auth.port", "21950"));
        FakeCertificates.CERTS.put("partner-ca", new FakeCertificates.CertRow("ca", FakeCertificates.cert("Partner CA",
                "Partner CA", "AB:66", 300, true), "", 2));
        String ada = session("ada");
        String bad = post(ada).formParam("virtualServer", "pier6").formParam("name", "bad name!")
                .formParam("home0.address", "300.1.2.3").formParam("home0.transport", "udp").formParam("home0.secret", "s")
                .formParam("home1.address", "rad2.example:99999").formParam("home1.transport", "udp")
                .formParam("home1.secret", "s").formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(200).extract().asString();
        assertTrue(bad.contains("300.1.2.3 is not an IPv4 address") && bad.contains("a port from 1 to 65535")
                && bad.contains("a realm such as partner.example"), "all in one round: " + bad);

        post(ada).formParam("virtualServer", "pier6").formParam("name", "tls.example").formParam("stripVlans", "on")
                .formParam("home0.address", "192.0.2.20").formParam("home0.transport", "tls")
                .formParam("home0.ca", "partner-ca").formParam("home1.address", "192.0.2.21")
                .formParam("home1.transport", "udp").formParam("home1.secret", "s2")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(303);
        String sent = lastWrite();
        assertTrue(sent.contains("\"home.pier6-tls-example-1.address\":\"192.0.2.20:2083\"")
                && sent.contains("\"home.pier6-tls-example-2.address\":\"192.0.2.21:1812\""), sent);
        assertTrue(audit.recent(50).stream().anyMatch(e -> "tls.example".equals(e.objectId())
                && e.details().get("home servers").equals("192.0.2.20:2083 (RadSec), 192.0.2.21:1812")),
                "the audit line has the port: " + audit.recent(3));
        // the panel names the RadSec home server's CA; an edit lists what it changes
        FakeNetwork.EXTRA_PROXIES.add("{\"virtualServers\":[\"pier6\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"realms\":[{\"name\":\"tls.example\","
                + "\"discover\":false,\"strip\":false,\"pool\":\"tls-example\",\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]}],\"pools\":[{\"name\":\"tls-example\",\"type\":\"failover\","
                + "\"servers\":[\"pier6-tls-example-1\"]}],\"homes\":["
                + FakeNetwork.home("pier6-tls-example-1", "192.0.2.20", 2083, "tls", true, 5, 10, 10, 0)
                + "],\"discovered\":[]}");
        try {
            String panel = get(ada, "/realms?selected=realm:tls.example");
            assertTrue(panel.contains("RadSec · trusted CA partner-ca"), "its CA: " + panel);
        } finally {
            FakeNetwork.EXTRA_PROXIES.clear();
        }
        String bar = post(ada).formParam("virtualServer", "pier6").formParam("replacing", "tls-example")
                .formParam("name", "tls.example").formParam("stripVlans", "on").formParam("strip", "on")
                .formParam("type", "load-balance")
                .formParam("home0.address", "192.0.2.20:2083").formParam("home0.transport", "tls")
                .formParam("home0.ca", "partner-ca").formParam("home1.address", "192.0.2.21:1812")
                .formParam("home1.transport", "udp").when().post("/realms/changes").then().statusCode(200)
                .extract().asString();
        assertTrue(bar.contains("with more than one: failover → load-balance by device")
                && bar.contains("user name sent: with the realm → without the realm"), bar);
        assertTrue(get(ada, "/realms/edit?vs=pier6&id=tls-example").contains("hx-post=\"/realms/changes\""));
        String sure = get(ada, "/realms/delete?vs=pier6&id=tls-example");
        assertTrue(sure.contains("(192.0.2.20:2083, 192.0.2.21:1812)"), sure);
        post(ada).formParam("vs", "pier6").formParam("id", "tls-example").formParam("password", "ada").when()
                .post("/realms/delete").then().statusCode(303);
        assertTrue(audit.recent(50).stream().anyMatch(e -> e.sentence()
                .equals("Deleted realm tls.example of virtual server pier6")), "said once that it was confirmed");
    }

    /** Every realm save asks for the password outside the 5 minutes: a realm decides who may log in. */
    @Test
    void savingARealmAsksForThePasswordKeepingWhatWasTyped() {
        FakeVirtualServers.put("pier7", Map.of("accounting.port", "21941", "auth.port", "21940"));
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        String ask = post(ada).formParam("virtualServer", "pier7").formParam("name", "plain.example")
                .formParam("stripVlans", "on").formParam("home0.address", "192.0.2.50")
                .formParam("home0.transport", "udp").formParam("home0.secret", "plain-secret")
                .when().post("/realms/new").then().statusCode(200).extract().asString();
        assertTrue(ask.contains("One more step: confirm it&#39;s you.") || ask.contains("One more step: confirm it's you."),
                "an ordinary realm asks too: " + ask);
        assertTrue(ask.contains("decide who logs in on pier7") && ask.contains(">Confirm and save</button>")
                && ask.contains("Saving asks for your password, unless you confirmed it in the last 5 minutes.")
                && !ask.contains("plain-secret"), "why, and the secret kept out of the page: " + ask);
        String wrong = post(ada).formParam("virtualServer", "pier7").formParam("name", "plain.example")
                .formParam("stripVlans", "on").formParam("home0.address", "192.0.2.50:1812")
                .formParam("home0.transport", "udp").formParam("confirmPassword", "nope")
                .when().post("/realms/new").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && wrong.contains("value=\"plain.example\"")
                && FakeVirtualServers.WRITES.size() == writes, "nothing saved, the edits kept: " + wrong);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().startsWith(
                "Wrong password when confirming to add realm plain.example of virtual server pier7")),
                "the wrong try names what it was for: " + audit.recent(3));
        post(ada).formParam("virtualServer", "pier7").formParam("name", "plain.example").formParam("stripVlans", "on")
                .formParam("home0.address", "192.0.2.50:1812").formParam("home0.transport", "udp")
                .formParam("confirmPassword", "ada").when().post("/realms/new").then().statusCode(303);
        assertTrue(lastWrite().contains("\"home.pier7-plain-example-1.secret\":\"plain-secret\""),
                "the secret typed before the step is the one saved: " + lastWrite());
        assertTrue(audit.recent(20).stream().anyMatch(e -> "plain.example".equals(e.objectId())
                && e.kind() == io.radiusward.console.audit.AuditEntry.Kind.SECURITY), "filed as security");
    }
}
