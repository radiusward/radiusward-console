/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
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

    @Inject
    AuditLog audit;

    /** A form sent from an address of its own: wrong passwords from one make it wait. */
    private static Response post(String cookie, String path, String... form) {
        RequestSpecification f = TestForms.form().header("X-Forwarded-For", "198.51.113." + NEXT.incrementAndGet())
                .cookie(SessionTokens.COOKIE, cookie);
        for (int i = 0; i < form.length; i += 2) {
            f = f.formParam(form[i], form[i + 1]);
        }
        return f.when().post(path);
    }

    private static String[] with(String[] form, String... more) {
        String[] out = java.util.Arrays.copyOf(form, form.length + more.length);
        System.arraycopy(more, 0, out, form.length, more.length);
        return out;
    }

    @Test
    void everyVirtualServersClientsAreListedWithTheirVirtualServer() {
        FakeNasClients.NAS.put("pier-sw", new FakeNasClients.NasRow(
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
        FakeNasClients.NAS.put("dock-ap", new FakeNasClients.NasRow(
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
        assertTrue(shown.contains("href=\"/nas?vs=harbour\" class=\"close-x\""),
                "closing keeps the filters");

        String file = get(ada, "/nas?selected=hotel");
        assertTrue(file.contains("nas.hotel.*") && !file.contains("/vservers/harbour/nas/hotel/edit"),
                "the file's: changed there");
    }

    @Test
    void theTickedAreGivenAVendorOrDeletedEachOnItsOwn() {
        for (String n : new String[] {"bulk-a", "bulk-b", "bulk-c"}) {
            FakeNasClients.NAS.put(n, new FakeNasClients.NasRow(n.equals("bulk-b")
                    ? Map.of("address", "10.9.0.2", "vendor", "aruba", "idle.timeout", "2h")
                    : Map.of("address", "10.9.0.1", "virtual-server", "harbour", "radsec", "true"),
                    java.util.Set.of("secret"), 7));
        }
        String ada = session("ada");
        String list = get(ada, "/nas?q=10.9.0");
        assertTrue(list.contains("name=\"nas\" value=\"bulk-a\"") && list.contains("name=\"back\" value=\"&amp;q=10.9.0\""), list);
        String all = get(ada, "/nas");
        assertFalse(all.contains("name=\"nas\" value=\"hotel\"") || all.contains("name=\"nas\" value=\"core\""), "the file's");
        assertFalse(get(session("otto"), "/nas").contains("data-picks"), "a viewer ticks nothing");
        post(session("otto"), "/nas-selected/delete", "nas", "bulk-a").then().statusCode(403);
        assertFalse(get(ada, "/nas?source=file").contains("data-picks"), "nothing to tick");

        assertTrue(all.contains("data-most=\"100\""), "more than that turns the buttons off");
        String[] three = {"nas", "bulk-a", "nas", "bulk-b", "nas", "bulk-c", "back", "&q=10.9.0"};
        String ask = post(ada, "/nas-selected/vendor", with(three, "nas", "hotel")).asString();
        assertTrue(ask.contains("Change the vendor of 3 NAS clients</button>") && ask.contains("not in the database: hotel.")
                && ask.contains("name=\"version.bulk-a\" value=\"7\"") && ask.contains("href=\"/nas?q=10.9.0\""), ask);
        String[] shown = with(three, "version.bulk-a", "7", "version.bulk-b", "7", "version.bulk-c", "6",
                "confirmPassword", "ada");
        int writes = FakeNasClients.NAS_WRITES.size();
        assertTrue(post(ada, "/nas-selected/vendor/run", shown).asString().contains("Choose a vendor."));
        assertEquals(writes, FakeNasClients.NAS_WRITES.size());
        String done = post(ada, "/nas-selected/vendor/run", with(shown, "vendor", "aruba")).asString();
        assertTrue(done.contains("<b>1</b> changed to aruba") && done.contains("1 had it already")
                && done.contains("<b>1 not changed</b>") && done.contains("Someone changed it meanwhile"), done);
        assertEquals(writes + 1, FakeNasClients.NAS_WRITES.size());
        FakeNasClients.NasRow a = FakeNasClients.NAS.get("bulk-a");
        assertEquals(Map.of("address", "10.9.0.1", "virtual-server", "harbour", "radsec", "true", "vendor", "aruba"), a.settings());
        assertEquals(java.util.Set.of("secret"), a.secrets(), "its secret stays");
        assertEquals(1, audit.recent(20).stream().filter(e -> e.sentence().equals("Changed NAS client bulk-a: vendor default → aruba")).count());
        String back = post(ada, "/nas-selected/vendor/run", "nas", "bulk-b", "version.bulk-b", "7", "vendor", "default",
                "confirmPassword", "ada").asString();
        assertTrue(back.contains("changed to the default vendor"), back);
        assertEquals(Map.of("address", "10.9.0.2", "idle.timeout", "2h"), FakeNasClients.NAS.get("bulk-b").settings());

        String[] two = {"nas", "bulk-a", "nas", "bulk-c", "version.bulk-a", Long.toString(a.version()), "version.bulk-c", "7"};
        String delete = post(ada, "/nas-selected/delete", two).asString();
        assertTrue(delete.contains("Delete 2 NAS clients</button>") && delete.contains("name=\"confirmPassword\""), "every time: " + delete);
        post(ada, "/nas-selected/delete/run", two);
        post(ada, "/nas-selected/delete/run", with(two, "confirmPassword", "wrong"));
        assertTrue(FakeNasClients.NAS.containsKey("bulk-a") && FakeNasClients.NAS.containsKey("bulk-c"), "not without the password");
        String gone = post(ada, "/nas-selected/delete/run", with(two, "confirmPassword", "ada", "nas", "hotel")).asString();
        assertTrue(gone.contains("<b>2</b> deleted: the servers stop answering them") && gone.contains("<b>1 not deleted</b>"), gone);
        assertFalse(FakeNasClients.NAS.containsKey("bulk-a") || FakeNasClients.NAS.containsKey("bulk-c"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted NAS client bulk-a of harbour")));
    }

    @Test
    void afterServersThatDoNotAnswerTheOthersAreNotTried() {
        for (String n : new String[] {"mute", "bulk-last"}) {
            FakeNasClients.NAS.put(n, new FakeNasClients.NasRow(Map.of("address", "10.9.1.1"), java.util.Set.of("secret"), 1));
        }
        String done = post(session("ada"), "/nas-selected/delete/run", "nas", "mute", "nas", "bulk-last", "version.mute", "1",
                "version.bulk-last", "1", "confirmPassword", "ada").asString();
        FakeNasClients.NAS.remove("mute");
        assertTrue(done.contains("management API does not answer") && done.contains("The change may have been made all the same")
                && done.contains("Not tried:")
                && done.contains("<b>2 not deleted</b>"), done);
        assertTrue(FakeNasClients.NAS.remove("bulk-last") != null, "left as it was");
    }

    @Test
    void thoseInUseAreSaidBeforeTheyAreDeletedAndWhatTheServersDidNotApplyAfter() {
        for (String n : new String[] {"busy-1", "busy-2", "quiet"}) {
            FakeNasClients.NAS.put(n, new FakeNasClients.NasRow(Map.of("address", "10.9.2.1"), java.util.Set.of("secret"), 1));
        }
        String ada = session("ada");
        String two = post(ada, "/nas-selected/delete", "nas", "busy-1", "nas", "busy-2", "nas", "quiet").asString();
        assertTrue(two.contains("2 of them sent a request within the last hour: they are in use."), two);
        assertTrue(post(ada, "/nas-selected/delete", "nas", "busy-1", "nas", "quiet").asString()
                .contains("1 of them sent a request within the last hour: it is in use."));
        assertFalse(post(ada, "/nas-selected/delete", "nas", "quiet").asString().contains("in use."));
        String stored = post(ada, "/nas-selected/vendor/run", "nas", "busy-1", "version.busy-1", "1", "vendor", "cisco",
                "confirmPassword", "ada").asString();
        assertTrue(stored.contains("Stored, but the RADIUS servers did not apply it: another entry has this address"), stored);
        String none = post(ada, "/nas-selected/delete", "nas", "never-was").asString();
        assertTrue(none.contains("None of the selected NAS clients is in the database any more."), none);
        FakeNasClients.NAS.keySet().removeAll(java.util.Set.of("busy-1", "busy-2", "quiet"));
    }

    @Test
    void moreThanCanBeChangedAtOnceIsSaidAndNothingIsWritten() {
        String[] many = new String[602];
        for (int i = 0; i < 301; i++) {
            many[2 * i] = "nas";
            many[2 * i + 1] = "sw-" + i;
        }
        int writes = FakeNasClients.NAS_WRITES.size();
        for (String step : new String[] {"delete", "delete/run"}) {
            Response r = post(session("ada"), "/nas-selected/" + step, many);
            assertEquals(200, r.statusCode());
            assertTrue(r.asString().contains("301 NAS clients are selected, and 100 can be changed at once"), r.asString());
        }
        assertTrue(post(session("ada"), "/nas-selected/delete", "back", "&q=x").asString().contains("No NAS client is selected."));
        assertEquals(writes, FakeNasClients.NAS_WRITES.size());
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
        FakeVirtualServers.put("lido", Map.of("accounting.port", "22241", "auth.port", "22240", "listen.host", "127.0.0.1"));
        String form = get(session("ada"), "/vservers/lido/nas/new");
        assertTrue(form.contains("lido listens on 127.0.0.1, a loopback address"), "said before adding: " + form);
        String device = form.substring(form.indexOf("id=\"nas-device\""));
        assertTrue(device.contains("&lt;radius server&gt;") && !device.contains("127.0.0.1"),
                "the device is not told to send to its own loopback: " + device);
        assertTrue(form.contains("Stale session timeout") && form.contains("Not the Idle-Timeout sent to devices"),
                "not mistaken for RFC 2865's Idle-Timeout");
    }
}
