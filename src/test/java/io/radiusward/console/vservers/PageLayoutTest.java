/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.Cookie;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.session.SessionTokens;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The pages as a browser lays them out (headless Chromium, through Playwright): at 1024, 1280 and 1440 px, with a panel
 * open and without, no table may be wider than its card and nothing may reach past the page's edge. Run with
 * {@code -Playout}: what the reviews measured by hand ("the table is 786 px in a 754 px box"), measured here.
 */
@Tag("layout")
@QuarkusTest
@TestProfile(PageLayoutTest.WithLongData.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class PageLayoutTest {

    static final String SCHEMA = "page_layout_it";

    static final int[] WIDTHS = {1024, 1280, 1440};

    /** The longest values the pages show, in the sink's and the servers' own tables. */
    public static class WithLongData implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("CONSOLE_TEST_DB_URL");
            if (url == null || url.isBlank()) {
                return Map.of();
            }
            try (Connection c = connect(url, "");
                    Statement s = c.createStatement()) {
                String data = new String(PageLayoutTest.class.getResourceAsStream("/layout-data.sql").readAllBytes(),
                        StandardCharsets.UTF_8).replace("{nas}", Integer.toString(TacacsLog.fnv1a("ap-hall-03")));
                s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA + "; SET search_path TO "
                        + SCHEMA + "; " + data);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return Map.of(
                    "quarkus.datasource.accounting.active", "true",
                    "quarkus.datasource.accounting.jdbc.url", url + "?currentSchema=" + SCHEMA,
                    "quarkus.datasource.accounting.username", System.getenv("CONSOLE_TEST_DB_USER"),
                    "quarkus.datasource.accounting.password", System.getenv("CONSOLE_TEST_DB_PASSWORD"));
        }
    }

    static Connection connect(String url, String schema) throws Exception {
        return DriverManager.getConnection(url + schema, System.getenv("CONSOLE_TEST_DB_USER"),
                System.getenv("CONSOLE_TEST_DB_PASSWORD"));
    }

    @TestHTTPResource("/")
    URL base;

    /**
     * What does not fit on the page as it is drawn: the page wider than the window, a table wider than its card, a
     * cell's text cut; empty when everything fits.
     */
    static final String MEASURE = """
            () => {
              const out = [];
              const page = document.documentElement;
              if (page.scrollWidth > page.clientWidth + 1) {
                // and what makes it so: the outermost element reaching past the window
                let culprit = null;
                document.querySelectorAll('body *').forEach((el) => {
                  if (!culprit && el.getBoundingClientRect().right > page.clientWidth + 1
                      && !(el.parentElement && el.parentElement.getBoundingClientRect().right > page.clientWidth + 1
                           && el.parentElement !== document.body)) {
                    culprit = el;
                  }
                });
                if (!culprit) { // nothing reaches past by its box: the innermost element whose content is wider
                  [...document.querySelectorAll('body *')].forEach((el) => {
                    if (el.scrollWidth > page.clientWidth + 1 && ![...el.children].some((c) => c.scrollWidth > page.clientWidth + 1)) {
                      culprit = culprit || el;
                    }
                  });
                }
                const what = culprit ? ' (' + culprit.tagName.toLowerCase() + (culprit.className ? '.' + String(culprit.className)
                    .split(' ').join('.') : '') + ', ' + Math.round(culprit.getBoundingClientRect().width) + ' px)' : '';
                out.push('the page is ' + page.scrollWidth + ' px wide in a ' + page.clientWidth + ' px window' + what);
              }
              document.querySelectorAll('.nas-scroll').forEach((box) => {
                if (box.scrollWidth > box.clientWidth + 1) {
                  const heads = [...box.querySelectorAll('th')].map((th) => th.textContent.trim()).join(', ');
                  out.push('a table is ' + box.scrollWidth + ' px wide in a ' + box.clientWidth + ' px card (' + heads + ')');
                }
              });
              // any other table wider than its card: the card clips it, so the page itself does not grow
              document.querySelectorAll('.card table').forEach((table) => {
                const card = table.closest('.nas-scroll') || table.closest('.card');
                if (!card.classList.contains('nas-scroll') && table.offsetWidth > card.clientWidth + 1) {
                  const heads = [...table.querySelectorAll('th')].map((th) => th.textContent.trim()).join(', ');
                  out.push('a table is ' + table.offsetWidth + ' px wide in a ' + card.clientWidth + ' px card (' + heads + ')');
                }
              });
              // a list's time stays on one line, beside a panel too
              document.querySelectorAll('td.mono a').forEach((a) => {
                if (/^[0-9:]{8}$/.test(a.textContent.trim()) && a.getClientRects().length > 1) {
                  out.push('the time ' + a.textContent.trim() + ' is broken over ' + a.getClientRects().length + ' lines');
                }
              });
              // a long form's aids: the section list visible, and the panel or its line in the save bar
              const nav = document.querySelector('.section-nav');
              if (nav && nav.offsetParent === null) {
                out.push('the section list is hidden');
              }
              const panel = document.querySelector('.vs-preview, .vs-device');
              const strip = document.querySelector('.vs-preview-strip');
              if (panel && panel.offsetParent === null && (!strip || strip.offsetParent === null)) {
                out.push('neither the panel beside the form nor its line in the save bar is shown');
              }
              // a long form's save bar: in view without scrolling
              const bar = document.querySelector('.save-bar');
              if (bar) {
                const r = bar.getBoundingClientRect();
                if (r.bottom > window.innerHeight + 1 || r.top < 0) {
                  out.push('the save bar is out of view: ' + Math.round(r.top) + '–' + Math.round(r.bottom)
                      + ' px in a ' + window.innerHeight + ' px window');
                }
              }
              return out;
            }
            """;

    private static String one(String sql) throws Exception {
        try (Connection c = connect(System.getenv("CONSOLE_TEST_DB_URL"), "?currentSchema=" + SCHEMA);
                Statement st = c.createStatement();
                ResultSet r = st.executeQuery(sql)) {
            r.next();
            return r.getString(1);
        }
    }

    /**
     * Chromium only (once; then it is there), not every browser Playwright would fetch on its own: the pages are
     * measured in one engine, the one most browsers share.
     */
    static synchronized void installChromium() throws Exception {
        ProcessBuilder install = com.microsoft.playwright.impl.driver.Driver.ensureDriverInstalled(Map.of(), false)
                .createProcessBuilder();
        install.command().addAll(List.of("install", "chromium"));
        install.inheritIO();
        int code = install.start().waitFor();
        assertTrue(code == 0, "Chromium installed for the layout tests (exit " + code + ")");
    }

    @Test
    void everyPageFitsItsWidthWithAPanelOpenOrNot() throws Exception {
        String quiet = one("SELECT session_key FROM accounting_session WHERE stopped_at IS NULL"
                + " AND last_received_at < now() - interval '10 minutes' LIMIT 1");
        String ended = one("SELECT session_key FROM accounting_session WHERE stopped_at IS NOT NULL LIMIT 1");
        String record = one("SELECT commit_day || '_' || event_id FROM accounting_event ORDER BY log_position LIMIT 1");
        String rejected = one("SELECT id FROM auth_log WHERE reply = 'Access-Reject' AND protocol = 'radius'"
                + " ORDER BY id LIMIT 1");
        String loginTraced = one("SELECT id FROM auth_log l WHERE EXISTS (SELECT 1 FROM auth_trace t WHERE t.username ="
                + " l.username AND t.nas = l.nas) ORDER BY id DESC LIMIT 1"); // with traces in the panel
        String denied = one("SELECT id FROM auth_log WHERE command IS NOT NULL AND reply = 'Access-Reject' LIMIT 1");
        // the Users pages with a user whose names and groups are long
        FakeUsers.USERS.put("harbour.long-name.contractor-17", new io.vertx.core.json.JsonObject()
                .put("name", "harbour.long-name.contractor-17").put("fullName", "Maximiliane Eberhardt-Schönfeld")
                .put("groups", "contractors, building-access, network-admins").put("password", "bcrypt")
                .put("disabled", false).put("expiration", "2027-03-31").put("loginTime", "Wk0800-1800,Sa0900-1300")
                .put("replies", "Framed-IP-Address = 10.21.14.42\nCisco-AVPair += \"ip:inacl#101=permit ip any any\"")
                .put("version", 1L));
        FakeUsers.USERS.put("001ba944207f", new io.vertx.core.json.JsonObject().put("name", "001ba944207f")
                .put("fullName", "harbour-lobby-colour-printer-2nd-floor").put("groups", "building-access")
                .put("password", "none").put("disabled", false).put("replies", "").put("device", true)
                .put("logsInWith", "mac").put("version", 1L));
        FakeUsers.GROUPS.put("building-access", new io.vertx.core.json.JsonObject().put("name", "building-access")
                .put("vlan", "150").put("loginTime", "Wk0800-1800,Sa0900-1300").put("simultaneousUse", "2")
                .put("sessionTimeout", "14400").put("poolName", "building").put("onlyWhen", "NAS-Port-Type == Ethernet")
                .put("replies", "Aruba-User-Role = building-access-role").put("members", 31L).put("version", 1L));
        FakeUsers.WITH_DIRECTORY.set(true); // the directory's pages too
        // the TACACS+ page with rules beside its check, as the reviewer saw it
        FakeServerApi.TACACS_RULES.set(TacacsPageTest.RULES);
        FakeServerApi.LOADED.set("{\"servers\":[" + TacacsPageTest.server(1, true, false, TacacsPageTest.SHA, null)
                + "],\"same\":{\"tacacs\":true}}");
        String traced = one("SELECT id FROM auth_trace WHERE decision = 'Access-Reject' AND protocol = 'radius'");
        FakeServerApi.TRACES.clear();
        for (String t : List.of("\"user\":\"harbour.long-name.contractor-17@corp.example.org\"",
                "\"nas\":\"harbour-core-distribution-switch-07\"", "\"station\":\"001ba944207f\"")) {
            FakeServerApi.TRACES.add("{\"id\":\"t" + (FakeServerApi.TRACES.size() + 1) + "\",\"by\":\"otto\",\"reason\":"
                    + "\"handshakes break off since the update, ticket 4711\"," + t + ",\"until\":\""
                    + java.time.Instant.now().plusSeconds(5000) + "\"}");
        }
        List<String> pages = List.of(
                "/",
                "/?window=7d&paused=true",
                "/?window=today",
                "/traces",
                "/traces?selected=" + traced,
                "/traces/" + traced,
                "/traces/new",
                "/traces/new?kind=device",
                "/traces/new?kind=nas&name=harbour-core-distribution-switch-07",
                "/sessions",
                "/sessions?selected=" + quiet,
                "/sessions?quiet=true",
                "/accounting/sessions",
                "/accounting/sessions?how=idle",
                "/accounting?window=today",
                "/accounting?window=today&selected=" + record,
                "/accounting?session=" + ended,
                "/accounting/usage",
                "/logins?window=7d",
                "/logins?window=7d&selected=" + rejected,
                "/logins?window=7d&kind=commands",
                "/logins?window=7d&kind=commands&selected=" + denied,
                "/logins?window=7d&selected=" + loginTraced,
                "/logins?window=7d&group=true",
                "/logins?window=7d&group=true&selected=" + rejected,
                "/vservers",
                "/vservers/harbour",
                "/vservers/harbour/nas",
                "/vservers/harbour/auth",
                "/vservers/harbour/authz",
                "/vservers/harbour/acct",
                "/vservers/default",
                "/vservers/default/auth",
                "/vservers/default/authz",
                "/vservers/new",
                "/vservers/layoutvs/edit",
                "/vservers/layoutvs/delete",
                "/vservers/layoutvs/authz/edit",
                "/vservers/layoutvs/auth/edit",
                "/vservers/layoutvs/nas/new",
                "/nas",
                "/nas?selected=harbour-core-distribution-switch-07",
                "/nas/new",
                "/certs",
                "/certs?selected=db:guest.harbour",
                "/certs/new",
                "/realms",
                "/realms?selected=realm:partner.example",
                "/realms?selected=pool:vpn",
                "/realms/pools/new",
                "/realms/new",
                "/realms/pools/vpn/edit?vs=harbour",
                "/tacacs",
                "/users",
                "/users?store=staff&selected=harbour.long-name.contractor-17",
                "/users?store=staff&selected=harbour.long-name.contractor-17&edit=true",
                "/users/new",
                "/users/harbour.long-name.contractor-17/password?store=staff",
                "/users/harbour.long-name.contractor-17/disable?store=staff",
                "/users/devices?store=staff",
                "/users/devices?store=staff&selected=001ba944207f",
                "/users/devices/new?store=staff&mac=00:1b:a9:44:20:7f",
                "/users?store=ad",
                "/users?store=ad&selected=c.dupont",
                "/users/c.dupont/block?store=ad",
                "/users/import?store=staff",
                "/users/import?store=staff&kind=devices",
                "/users/groups?store=staff",
                "/users/groups?store=staff&selected=building-access",
                "/users/groups?store=staff&selected=building-access&edit=true",
                "/users?store=staff&q=c",
                "/users?store=staff&sort=expires",
                "/users?store=ad&q=c",
                "/users/groups/new?store=staff",
                "/certs/guest.harbour/renew",
                "/certs/guest.harbour/delete",
                "/audit",
                "/audit?quiet=true");
        String cookie = session("ada");
        // a stored virtual server with its own settings and many transports: its Edit and Delete measured
        FakeVirtualServers.put("layoutvs", Map.of("accounting.port", "22601", "auth.port", "22600", "radsec.port", "22602",
                "dtls.port", "22603", "tcp.auth.port", "22604", "tcp.accounting.port", "22605", "auth.stores", "staff",
                "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        // a NAS client with long values, as the reviewers' servers have them
        FakeNasClients.NAS.put("harbour-core-distribution-switch-07", new FakeNasClients.NasRow(Map.of("address",
                "2001:db8:4400:1200::/64", "virtual-server", "harbour", "vendor", "juniper-erx",
                "identity", "nas-identifier", "transports", "udp,radsec,tcp,tacacs-tls"), java.util.Set.of("secret"), 3));
        List<String> faults = new ArrayList<>();
        installChromium();
        try (Playwright playwright = Playwright.create(
                        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
                Browser browser = playwright.chromium().launch()) {
            for (int width : WIDTHS) {
                try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(width, 900))) {
                    context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost())
                            .setPath("/")));
                    Page page = context.newPage();
                    for (String path : pages) {
                        page.navigate(base.toString().replaceAll("/$", "") + path);
                        assertTrue(!page.url().matches(".*/login(\\?.*)?$"), "signed in: " + page.url());
                        @SuppressWarnings("unchecked")
                        List<String> found = (List<String>) page.evaluate(MEASURE);
                        found.forEach(f -> faults.add(path + " at " + width + " px: " + f));
                    }
                }
            }
        }
        assertTrue(faults.isEmpty(), "what does not fit:\n" + String.join("\n", faults));
    }

    /** In a browser: typing a port on New refreshes "what you will get" beside the form, without saving. */
    @Test
    void thePanelFollowsTheFormInABrowser() throws Exception {
        String cookie = session("ada");
        installChromium();
        try (Playwright playwright = Playwright.create(
                        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
                Browser browser = playwright.chromium().launch();
                BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost()).setPath("/")));
            Page page = context.newPage();
            page.navigate(base.toString().replaceAll("/$", "") + "/vservers/new");
            page.fill("input[name=accountingPort]", "22999");
            page.waitForFunction("() => document.querySelector('#vs-preview').textContent.includes('22999')", null,
                    new Page.WaitForFunctionOptions().setTimeout(10_000));
            assertTrue(page.textContent("#vs-preview").contains("22999"), "the panel shows the typed port");
            // Edit: a transport ticked there for the first time is in the panel too (its ports enabled before it is sent)
            FakeVirtualServers.put("layoutudp", Map.of("accounting.port", "22901", "auth.port", "22900"));
            page.navigate(base.toString().replaceAll("/$", "") + "/vservers/layoutudp/edit");
            page.check("input[name=dtls]"); // DTLS: on in the test servers, its port field disabled until ticked
            page.waitForFunction("() => document.querySelector('#vs-preview').textContent.includes('RADIUS over DTLS')",
                    null, new Page.WaitForFunctionOptions().setTimeout(10_000));
            page.navigate(base.toString().replaceAll("/$", "") + "/vservers/new");
            // the section whose heading is nearest above the top of the view is the one marked
            page.evaluate("() => { document.getElementById('certificates').scrollIntoView(); window.scrollBy(0, -20); }");
            page.waitForFunction("() => document.querySelector('.section-nav a[aria-current=\"true\"]')"
                    + " .getAttribute('href') === '#certificates'", null, new Page.WaitForFunctionOptions().setTimeout(5_000));
            assertTrue(page.getAttribute(".section-nav a[href='#transports']", "aria-current") == null,
                    "Transports, scrolled past, is no longer marked");
        }
    }

    /** In a browser: a user's groups are chips in order, moved, taken out and added; the form sends them in order. */
    @Test
    void whatIsUnfoldedOnTheOverviewStaysSoAfterARefresh() throws Exception {
        String cookie = session("ada");
        installChromium();
        try (com.microsoft.playwright.Playwright playwright = com.microsoft.playwright.Playwright.create();
                com.microsoft.playwright.Browser browser = playwright.chromium().launch()) {
            com.microsoft.playwright.Page page = browser.newContext(new com.microsoft.playwright.Browser
                    .NewContextOptions().setViewportSize(1280, 1000)).newPage();
            page.context().addCookies(List.of(new com.microsoft.playwright.options.Cookie(
                    io.radiusward.console.session.SessionTokens.COOKIE, cookie).setUrl(base.toString())));
            page.navigate(base.toString());
            // the fake servers have no problem with lines to fix: one stands in for it, in the page and its refresh
            String fold = "<details data-keep=\"fold\" id=\"fold\"><summary>How to fix</summary>lines</details>";
            page.route("**/overview?**", route -> {
                com.microsoft.playwright.APIResponse real = route.fetch();
                route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setResponse(real)
                        .setBody(real.text().replaceFirst("<div class=\"page-head\">", fold
                                + "<div class=\"page-head\" id=\"refreshed\">")));
            });
            page.evaluate("fold => document.getElementById('overview').insertAdjacentHTML('afterbegin', fold)", fold);
            page.click("#fold summary");
            page.waitForSelector("#refreshed", new com.microsoft.playwright.Page.WaitForSelectorOptions()
                    .setTimeout(20_000));
            page.waitForSelector("#fold[open]", new com.microsoft.playwright.Page.WaitForSelectorOptions()
                    .setTimeout(3_000));
            page.waitForSelector("#refreshed", new com.microsoft.playwright.Page.WaitForSelectorOptions());
            String to = System.getProperty("overview.picture");
            if (to != null) {
                page.navigate(base.toString() + "?paused=true");
                page.screenshot(new com.microsoft.playwright.Page.ScreenshotOptions().setFullPage(true)
                        .setPath(java.nio.file.Path.of(to)));
                page.setViewportSize(1024, 900);
                page.navigate(base.toString() + "?paused=true&window=7d");
                page.screenshot(new com.microsoft.playwright.Page.ScreenshotOptions().setFullPage(true)
                        .setPath(java.nio.file.Path.of(to.replace(".png", "-1024.png"))));
            }
        }
    }

    @Test
    void groupChipsKeepTheOrderTheFormSends() throws Exception {
        FakeUsers.USERS.put("chip.user", new io.vertx.core.json.JsonObject().put("name", "chip.user")
                .put("fullName", "").put("groups", "staff, building, vpn").put("password", "nt").put("disabled", false)
                .put("replies", "").put("version", 1L));
        String cookie = session("ada");
        installChromium();
        try (Playwright playwright = Playwright.create(
                        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
                Browser browser = playwright.chromium().launch();
                BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost()).setPath("/")));
            Page page = context.newPage();
            page.navigate(base.toString().replaceAll("/$", "") + "/users?store=staff&selected=chip.user&edit=true");
            assertEquals(3, page.locator("aside .chip").count(), "one chip a group");
            assertTrue(page.textContent("aside .chip").startsWith("1 staff"), "with its place");
            page.click("button[aria-label='Move staff down']");
            assertEquals("building, staff, vpn", page.inputValue("input[name=groups]"));
            page.click("button[aria-label='Remove vpn']");
            page.fill(".chip-add", "contractors");
            page.press(".chip-add", "Enter");
            assertEquals("building, staff, contractors", page.inputValue("input[name=groups]"));
            assertEquals(3, page.locator("aside .chip").count());
        } finally {
            FakeUsers.USERS.remove("chip.user");
        }
    }

    /** In a browser: "What you will get" follows the form, and the password typed is not sent for it. */
    @Test
    void thePreviewOfANewUserFollowsWithoutThePassword() throws Exception {
        String cookie = session("ada");
        installChromium();
        try (Playwright playwright = Playwright.create(
                        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
                Browser browser = playwright.chromium().launch();
                BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost()).setPath("/")));
            Page page = context.newPage();
            List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
            page.onRequest(r -> {
                if (r.url().endsWith("/users/preview")) {
                    sent.add(String.valueOf(r.postData()));
                }
            });
            page.navigate(base.toString().replaceAll("/$", "") + "/users/new");
            assertTrue(page.locator(".save-bar").boundingBox().y < 900, "the save bar is in view");
            page.check("input[name=passwordFrom][value=typed]");
            page.fill("input[name=password]", "Typed-Secret-1");
            page.fill("input[name=name]", "l.holm");
            page.waitForFunction("() => document.getElementById('user-preview').textContent.includes('l.holm')", null,
                    new Page.WaitForFunctionOptions().setTimeout(5_000));
            assertTrue(!sent.isEmpty() && sent.stream().noneMatch(b -> b.contains("Typed-Secret-1")), sent.toString());
            assertEquals("Typed-Secret-1", page.inputValue("input[name=password]"), "still in the form");
        }
    }

    /** In a browser: a CSV file chosen on Import fills the text the form sends. */
    @Test
    void aChosenFileFillsTheImportText() throws Exception {
        String cookie = session("ada");
        installChromium();
        try (Playwright playwright = Playwright.create(
                        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
                Browser browser = playwright.chromium().launch();
                BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900))) {
            context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost()).setPath("/")));
            Page page = context.newPage();
            page.navigate(base.toString().replaceAll("/$", "") + "/users/import?store=staff");
            page.setInputFiles("input[type=file]", new com.microsoft.playwright.options.FilePayload("people.csv",
                    "text/csv", "name,full_name\nl.holm,Lars Holm\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            page.waitForFunction("() => document.getElementById('import-csv').value.includes('l.holm')", null,
                    new Page.WaitForFunctionOptions().setTimeout(5_000));
            assertEquals("name,full_name\nl.holm,Lars Holm\n", page.inputValue("#import-csv"));
        }
    }
}
