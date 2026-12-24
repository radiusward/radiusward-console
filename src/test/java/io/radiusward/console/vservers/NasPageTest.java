/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The NAS clients page (the mockup's nas.html): every virtual server's clients in one list, each shown with its
 * virtual server, and changed on that virtual server's pages.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class NasPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract().asString();
    }

    @Test
    void everyVirtualServersClientsAreListedWithTheirVirtualServer() {
        FakeServerApi.NAS.put("pier-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.0.7.2", "vendor", "cisco", "virtual-server", "harbour", "tcp", "true"),
                java.util.Set.of("secret"), 3));
        String otto = session("otto");
        String page = get(otto, "/nas");
        assertTrue(page.contains(">core</a>") && page.contains(">hotel</a>") && page.contains(">pier-sw</a>"),
                "the file's and the database's, of every virtual server: " + page);
        assertTrue(page.contains("<a href=\"/vservers/harbour/nas\">harbour</a>")
                && page.contains("<a href=\"/vservers/default/nas\">default</a>"), "each with its virtual server");
        assertTrue(page.contains("href=\"/nas\" aria-current") || page.contains("NAS clients"), "in the navigation");
        assertFalse(page.contains("+ Add NAS client"), "a viewer adds nothing");

        String harbour = get(otto, "/nas?vs=harbour");
        assertTrue(harbour.contains(">hotel</a>") && harbour.contains(">pier-sw</a>") && !harbour.contains(">core</a>"),
                "filtered by virtual server: " + harbour);
        String tcp = get(otto, "/nas?transport=TCP");
        assertTrue(tcp.contains(">pier-sw</a>") && !tcp.contains("selected=hotel&amp;transport=TCP"),
                "filtered by transport: hotel's row gone (the Silent card still names it)");
        assertTrue(get(otto, "/nas?q=10.0.7").contains(">pier-sw</a>"), "found by address");
    }

    @Test
    void oneShownBesideTheListIsChangedInItsVirtualServer() {
        FakeServerApi.NAS.put("dock-ap", new FakeServerApi.NasRow(
                Map.of("address", "10.0.8.4", "virtual-server", "harbour", "access.message-authenticator", "optional"),
                java.util.Set.of("secret"), 2));
        String ada = session("ada");
        String shown = get(ada, "/nas?selected=dock-ap&vs=harbour");
        assertTrue(shown.contains("<h2>dock-ap</h2>") && shown.contains("class=\"selected\""), shown);
        assertTrue(shown.contains("href=\"/vservers/harbour/nas/dock-ap/edit?from=nas\"")
                && shown.contains("href=\"/vservers/harbour/nas/dock-ap/delete?from=nas\""), "changed in its virtual server");
        assertTrue(shown.contains("shared secret <span class=\"note\">· set, never shown") && !shown.contains(">secret<"),
                "secrets in words: " + shown);
        assertTrue(shown.contains("NAS clients shown <span class=\"muted\">of "), "the status line follows the filter");
        assertTrue(shown.contains("optional on logins") && shown.contains("without Message-Authenticator</a>")
                && shown.contains("BlastRADIUS (CVE-2024-3596)"), "the BlastRADIUS risk is named");
        assertTrue(shown.contains("href=\"/nas?&amp;vs=harbour\"") || shown.contains("href=\"/nas?&vs=harbour\""),
                "closing keeps the filters");

        String file = get(ada, "/nas?selected=hotel");
        assertTrue(file.contains("nas.hotel.*") && !file.contains("/vservers/harbour/nas/hotel/edit"),
                "the file's: changed there");
    }

    @Test
    void addingAsksForTheVirtualServerFirst() {
        String ada = session("ada");
        String choose = get(ada, "/nas/new");
        assertTrue(choose.contains("href=\"/vservers/harbour/nas/new?from=nas\"")
                && choose.contains("href=\"/vservers/default/nas/new?from=nas\"")
                && choose.contains("21812 / 21813</span> <span class=\"note\">UDP authentication / accounting"),
                "ports in the list's compact form: " + choose);
        String form = get(ada, "/vservers/harbour/nas/new?from=nas");
        assertTrue(form.contains("data-nav-section=\"/nas\"") && form.contains("href=\"/nas?vs=harbour\">Cancel</a>")
                && form.contains("action=\"/vservers/harbour/nas/new?from=nas\""), "stays in NAS clients: " + form);
        assertTrue(form.contains("default (standard attributes)"), "the vendor's words");
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when().get("/nas/new?vs=harbour").then()
                .statusCode(303).header("Location", org.hamcrest.Matchers.endsWith("/vservers/harbour/nas/new"));
        given().cookie(SessionTokens.COOKIE, session("otto")).when().get("/nas/new").then().statusCode(403);
    }

    @Test
    void whatEachSentAndTheUnknownSendersAreShownAndOneIsAddedFromThere() {
        String ada = session("ada");
        String page = get(ada, "/nas");
        assertTrue(page.contains("420 requests</div>") && page.contains("16.7 % of its logins rejected")
                && page.contains("30 s ago"), "core: its requests, rejected share and last request: " + page);
        assertTrue(page.contains("<a class=\"badge bad\" href=\"/nas?activity=silent\">1 silent for over an hour</a>")
                && page.contains("never heard from</a>"), "hotel went silent three hours ago; the database's never sent: apart");
        assertTrue(page.contains("<th>Name</th><th>Address</th><th>Last request</th>")
                && page.contains(">Silent 1</a>") && page.contains("<summary>More filters</summary>"),
                "address and last request as columns; quick chips, the other filters folded: " + page);
        String silent = get(ada, "/nas?activity=silent");
        assertTrue(silent.contains("selected=hotel&amp;activity=silent") && !silent.contains("selected=core&amp;"),
                "the silent ones only: " + silent);
        assertTrue(page.contains("10.0.6.33") && page.contains("NAS-Identifier <span class=\"mono\">access-sw-15</span>")
                && page.contains("href=\"/vservers/harbour/nas/new?from=nas&amp;address=10.0.6.33&amp;entry=access-sw-15\"")
                && page.contains("3 requests came from IPv6 addresses"), "the unknown senders: " + page);
        assertTrue(page.contains("href=\"/vservers/default/nas/new?from=nas&amp;address=198.51.100.77\""),
                "without a NAS-Identifier, no name suggested");
        String core = get(ada, "/nas?selected=core");
        assertTrue(core.contains("href=\"/logins?nas=core&amp;window=7d\">Its logins →</a>")
                && core.contains("href=\"/sessions?nas=core\">Its sessions online →</a>")
                && core.contains("href=\"/audit?object=core\">History of changes →</a>"), "the panel's way to its traffic");
        assertTrue(core.contains("Since the RADIUS servers started") && core.contains("from <span class=\"mono\">10.8.0.12</span>"),
                core);
        String add = get(ada, "/vservers/harbour/nas/new?address=10.0.6.33&entry=access-sw-15");
        assertTrue(add.contains("name=\"entry\" value=\"access-sw-15\"") && add.contains("value=\"10.0.6.33\""),
                "the Add form starts with them: " + add);
    }

    @Test
    void aVirtualServerOnLoopbackIsNeverGivenToADeviceAsItsAddress() {
        FakeServerApi.put("lido", Map.of("accounting.port", "22241", "auth.port", "22240", "listen.host", "127.0.0.1"));
        String form = get(session("ada"), "/vservers/lido/nas/new");
        assertTrue(form.contains("lido listens on 127.0.0.1, a loopback address"), "said before adding: " + form);
        String device = form.substring(form.indexOf("id=\"nas-device\""));
        assertTrue(device.contains("&lt;radius server&gt;") && !device.contains("127.0.0.1"),
                "the device is not told to send to its own loopback: " + device);
        assertTrue(form.contains("Stale session timeout") && form.contains("Not the Idle-Timeout sent to devices"),
                "not mistaken for RFC 2865's Idle-Timeout");
    }
}
