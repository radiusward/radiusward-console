/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Dialog;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.Cookie;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.session.SessionTokens;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * What the pages' script (app.js) does, in a headless Chromium. Pages are opened by a link as well as by their address:
 * a link swaps the page's body only, so what the script sets up once for a page must be set up again.
 */
@Tag("layout")
@QuarkusTest
@TestProfile(PageLayoutTest.WithLongData.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class BrowserScriptTest {

    @TestHTTPResource("/")
    URL base;

    private Playwright playwright;
    private BrowserContext context;
    private Page page;

    @BeforeEach
    void open() throws Exception {
        String cookie = session("ada");
        PageLayoutTest.installChromium();
        playwright = Playwright.create(new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
        context = playwright.chromium().launch().newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        context.setDefaultTimeout(10_000);
        context.addCookies(List.of(new Cookie(SessionTokens.COOKIE, cookie).setDomain(base.getHost()).setPath("/")));
        page = context.newPage();
    }

    @AfterEach
    void close() {
        playwright.close();
    }

    private void go(String path) {
        page.navigate(base.toString().replaceAll("/$", "") + path);
    }

    /** By the menu, as an operator gets there: htmx swaps the body, the script is not loaded again. */
    private void byMenu(String href) {
        page.click(".side nav a[href='" + href + "']");
        page.waitForFunction("href => document.querySelector(`.side nav a[href=\"${href}\"][aria-current=\"page\"]`)", href);
    }

    /** Accounting's Raw records tab, by the menu and the tab. */
    private void rawRecords() {
        page.click(".side nav a:has-text('Accounting')");
        page.waitForURL(u -> u.contains("/accounting/sessions"));
        page.click("a:has-text('Raw records')");
        page.waitForSelector("#acct-live");
    }

    @Test
    void newRecordsAreFollowedHoweverThePageWasOpenedAndOnlyThere() {
        AtomicInteger reads = new AtomicInteger();
        page.onRequest(r -> {
            if ("1".equals(r.headers().get("x-live"))) {
                reads.incrementAndGet();
            }
        });
        page.clock().install();
        go("/sessions");
        page.clock().runFor(11_000);
        assertEquals(0, reads.get(), "nothing to follow there");

        rawRecords();
        page.waitForFunction("() => document.querySelector('[data-live-state]')?.textContent === 'following new records'");
        page.waitForResponse(r -> "1".equals(r.request().headers().get("x-live")), () -> page.clock().runFor(5_100));
        assertEquals(1, reads.get(), "read again after five seconds, once");

        page.click("[data-live-toggle]");
        assertEquals("Resume", page.textContent("[data-live-toggle]"));
        assertEquals("paused", page.textContent("[data-live-state]"));
        page.clock().runFor(11_000);
        assertEquals(1, reads.get(), "not while paused");
        byMenu("/sessions");
        rawRecords();
        page.waitForFunction("() => document.querySelector('[data-live-state]')?.textContent === 'paused'");
        page.waitForResponse(r -> "1".equals(r.request().headers().get("x-live")), () -> {
            page.click("[data-live-toggle]");
            page.clock().runFor(5_100);
        });
        assertEquals(2, reads.get(), "remembered for the tab; one timer, however often the page was opened");

        byMenu("/sessions");
        page.clock().runFor(11_000);
        assertEquals(2, reads.get(), "and none on the page after it");
    }

    @Test
    void nasNamesAreSuggestedOnAPageOpenedByTheMenu() {
        FakeNasClients.NAS.put("quay-ap-1", new FakeNasClients.NasRow(Map.of("address", "10.9.9.9", "virtual-server",
                "harbour"), java.util.Set.of("secret"), 1));
        go("/logins");
        byMenu("/sessions");
        page.waitForResponse(r -> r.url().contains("/sessions/nas-names?q=zzz"),
                () -> page.locator("input[data-suggest]").pressSequentially("zzz"));
        page.waitForFunction("() => document.querySelectorAll('#nas-clients option').length === 0");
        page.waitForResponse(r -> r.url().endsWith("/sessions/nas-names?q=qua"), () -> {
            page.fill("input[data-suggest]", "");
            page.locator("input[data-suggest]").pressSequentially("qua");
        });
        page.waitForFunction("() => [...document.querySelectorAll('#nas-clients option')].some(o => o.value === 'quay-ap-1')");
        assertEquals(1, page.locator("#nas-clients option[value=quay-ap-1]").count(), "once, not once for each page opened");
        FakeNasClients.NAS.remove("quay-ap-1");
    }

    @Test
    void theAuditSearchIsSentAsYouTypeAndKeepsTheCursor() {
        go("/audit");
        page.locator("#audit-search").pressSequentially("ad");
        page.waitForTimeout(500);
        assertFalse(page.url().contains("q="), "two letters are too few: " + page.url());
        page.locator("#audit-search").pressSequentially("a");
        page.waitForURL(u -> u.contains("q=ada"));
        page.waitForFunction("() => document.activeElement.id === 'audit-search' && document.activeElement.selectionStart === 3");
        assertFalse(page.url().contains("area="), "a filter left empty is not in the address: " + page.url());
        page.selectOption("select[name=area]", new com.microsoft.playwright.options.SelectOption().setIndex(1));
        page.waitForURL(u -> u.contains("area=") && u.contains("q=ada")); // a choice applies at once, with the search
        assertFalse(page.locator("button.no-js").first().isVisible(), "Show is only for pages without the script");
    }

    @Test
    void settingsSayWhatIsUnsavedAndAskBeforeLeaving() {
        go("/settings");
        assertTrue(page.locator(".page-head [data-save]").isDisabled() && !page.isVisible("#savebar"), "nothing changed yet");
        String deps = "() => document.getElementById('reset-deps').disabled";
        assertEquals(true, page.evaluate(deps), "its fields wait for the switch");
        page.locator("input[data-controls=reset-deps]").check();
        assertEquals(false, page.evaluate(deps));
        assertFalse(page.locator(".page-head [data-save]").isDisabled());
        assertTrue(page.isVisible("#savebar"));
        assertEquals("in Sign-in and security", page.textContent("[data-dirty-where]"));

        List<String> asked = new java.util.ArrayList<>();
        page.onDialog(d -> {
            asked.add(d.type());
            d.accept();
        });
        page.reload();
        assertEquals(List.of("beforeunload"), asked, "leaving with something unsaved asks");
        page.locator("input[data-controls=reset-deps]").check();
        page.click("#savebar [data-discard]");
        page.waitForFunction("() => document.getElementById('savebar').hidden");
        assertEquals(1, asked.size(), "Discard does not");
        assertFalse(page.locator("input[data-controls=reset-deps]").isChecked(), "as it was saved");
    }

    @Test
    void blockingAnAccessPointAsksFirst() {
        AtomicInteger posts = new AtomicInteger();
        page.onRequest(r -> {
            if (r.method().equals("POST") && r.url().endsWith("/block")) {
                posts.incrementAndGet();
            }
        });
        go("/vservers/harbour/nas");
        List<String> asked = new java.util.ArrayList<>();
        java.util.function.Consumer<Dialog> no = d -> {
            asked.add(d.message());
            d.dismiss();
        };
        page.onDialog(no);
        page.locator("form[data-confirm] button.danger").first().click();
        page.waitForTimeout(300);
        assertTrue(asked.size() == 1 && asked.getFirst().startsWith("Block "), asked.toString());
        assertEquals(0, posts.get(), "Cancel sends nothing");
        page.offDialog(no);
        page.onDialog(Dialog::accept);
        page.waitForRequest(r -> r.url().endsWith("/block"),
                () -> page.locator("form[data-confirm] button.danger").first().click());
        assertEquals(1, posts.get());
    }

    @Test
    void theNasFormFollowsWhatIsChosen() {
        go("/vservers/harbour/nas");
        page.click("a[href='/vservers/harbour/nas/new']");
        page.waitForSelector("input[name=radsecIdentity]");
        assertTrue(page.locator("input[name=radsecIdentity]").isDisabled(), "no RadSec: no certificate name");
        assertTrue(page.isChecked("input[name=udp]"));
        page.check("input[name=radsec]");
        assertFalse(page.locator("input[name=radsecIdentity]").isDisabled());
        page.fill("input[name=radsecIdentity]", "ap-1.example.org");
        assertFalse(page.isChecked("input[name=udp]"), "known by its certificate alone: UDP has no address to come from");
        page.fill("input[name=address]", "10.1.2.3");
        assertTrue(page.isChecked("input[name=udp]"), "an address: UDP again");
        page.fill("input[name=address]", "");
        page.check("input[name=udp]"); // the admin's own choice
        page.fill("input[name=radsecIdentity]", "ap-2.example.org");
        assertTrue(page.isChecked("input[name=udp]"), "is left alone from then on");
    }

    @Test
    void fieldsOfAnotherChoiceAreHiddenAndNotSent() {
        FakeVirtualServers.put("browservs", Map.of("accounting.port", "22701", "auth.port", "22700", "auth.stores", "staff",
                "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff")); // a pool needs its own settings
        go("/realms/pools/new");
        for (String[] k : new String[][] {{"ipv6", "ipv4"}, {"ipv4", "ipv6"}}) {
            page.locator("[name=kind][value=" + k[0] + "]").check();
            assertTrue(page.isVisible("[data-shown-when='kind=" + k[0] + "']"), k[0]);
            assertFalse(page.isVisible("[data-shown-when='kind=" + k[1] + "']"), k[1] + " hidden");
            assertTrue((Boolean) page.evaluate("kind => [...document.querySelectorAll(`[data-shown-when=\"kind=${kind}\"] input`)]"
                    + ".every(i => i.disabled)", k[1]), k[1] + "'s fields not sent");
        }
    }

    @Test
    void aSecretIsCopiedAndTheCodeForTheAppIsDrawnHere() {
        context.grantPermissions(List.of("clipboard-read", "clipboard-write"));
        go("/traces");
        page.evaluate("() => document.body.insertAdjacentHTML('beforeend', '<input id=\"c1\" value=\"s3cret\">"
                + "<button data-copy=\"c1\">Copy</button>')");
        page.click("[data-copy=c1]");
        page.waitForFunction("() => document.querySelector('[data-copy=c1]').textContent === 'Copied'");
        assertEquals("s3cret", page.evaluate("() => navigator.clipboard.readText()"));
        go("/account");
        page.click("a[href='/account/code'], button:has-text('Set up')");
        page.waitForSelector(".qr svg");
    }

    /** The menu over the page closes on Escape and on a click elsewhere. */
    @Test
    void theTestLoginMenuCloses() {
        page.navigate(base + "users");
        String open = "details.test-on[open]";
        page.click(".page-head .test-on > summary");
        assertEquals(1, page.locator(open).count());
        page.keyboard().press("Escape");
        assertEquals(0, page.locator(open).count());
        page.click(".page-head .test-on > summary");
        page.click("h1");
        assertEquals(0, page.locator(open).count());
    }

    /** A comma ends a group's name: the preview has it while the field is still in use. */
    @Test
    void aGroupTypedWithACommaIsInThePreviewAtOnce() {
        FakeUsers.GROUPS.put("floor2", new io.vertx.core.json.JsonObject().put("name", "floor2").put("vlan", "212")
                .put("version", 1L));
        try {
            page.setViewportSize(1024, 700);
            page.navigate(base + "users/new");
            page.click(".chip-add");
            page.keyboard().type("floor2,");
            page.waitForFunction("() => document.querySelector('[data-preview-strip]').textContent === 'VLAN 212'");
            assertEquals("floor2", page.inputValue("input[name=groups]"));
            assertEquals("", page.inputValue(".chip-add"));
            page.click(".vs-preview-strip > summary");
            page.waitForFunction("() => document.querySelector('[data-preview-copy]').textContent.includes('from group floor2')");
            assertTrue(page.locator(".vs-preview-strip").boundingBox().y < 700, "in view");
        } finally {
            FakeUsers.GROUPS.remove("floor2");
        }
    }

    /** The checked rows take the card's whole width: a long group name need not wrap. */
    @Test
    void theImportsCheckedRowsUseTheWholeWidth() {
        page.navigate(base + "users/import?store=staff");
        page.fill("textarea[name=csv]", "name,full_name,groups\nnew.person,New Person,contractors-harbour-building-2\n"
                + "bad name,Someone,_x\n");
        page.click("form[action='/users/import/check'] button[type=submit]");
        page.waitForSelector("form[action='/users/import/run'] table");
        double card = page.locator("form[action='/users/import/run']").boundingBox().width;
        double table = page.locator("form[action='/users/import/run'] table").boundingBox().width;
        assertTrue(table > card - 60, "the table is " + table + " px wide in a card of " + card);
    }

    /** Editing in the panel: Save and what it changes stay in view. */
    @Test
    void thePanelsSaveBarStaysInViewAndSaysWhatChanges() {
        FakeUsers.USERS.put("edit.me", new io.vertx.core.json.JsonObject().put("name", "edit.me").put("fullName", "Old")
                .put("groups", "staff").put("password", "nt").put("version", 1L));
        try {
            page.navigate(base + "users?store=staff&selected=edit.me&edit=true");
            page.fill("input[name=fullName]", "New");
            page.waitForFunction("() => document.getElementById('user-changes').textContent.includes('Old → New')");
            var bar = page.locator("aside .save-bar").boundingBox();
            assertTrue(bar.y + bar.height <= 901, "the save bar ends at " + (bar.y + bar.height));
        } finally {
            FakeUsers.USERS.remove("edit.me");
        }
    }

    @Test
    void theBarForSelectedUsersCountsThem() {
        for (String n : new String[] {"pick.one", "pick.two"}) {
            FakeUsers.USERS.put(n, new io.vertx.core.json.JsonObject().put("name", n).put("groups", "").put("password", "nt")
                    .put("version", 1L));
        }
        try {
            page.navigate(base + "users?store=staff&q=pick.");
            assertFalse(page.isVisible("[data-picked]"));
            page.check("input[value='pick.one']");
            assertEquals("1 selected", page.textContent("[data-picked-count]"));
            page.check("[data-pick-all]");
            assertEquals("2 selected", page.textContent("[data-picked-count]"));
            fits("Users, two selected");
            page.click("button:has-text('Enable…')");
            page.waitForSelector("h1:has-text('Enable users')");
            fits("Enable users");
            go("/users?store=staff&q=pick.");
            page.check("[data-pick-all]");
            page.click("button:has-text('Set expiry…')");
            page.waitForSelector("h1:has-text('Set expiry')");
            page.click("button[data-date]:has-text('+30 days')");
            assertEquals(page.getAttribute("button[data-date] >> nth=0", "data-date"), page.inputValue("input[name=expiration]"));
        } finally {
            FakeUsers.USERS.remove("pick.one");
            FakeUsers.USERS.remove("pick.two");
        }
    }

    @Test
    void aTestLoginStaysInThePanel() {
        FakeUsers.USERS.put("test.here", new io.vertx.core.json.JsonObject().put("name", "test.here").put("groups", "")
                .put("password", "nt").put("version", 1L));
        try {
            page.navigate(base + "users?store=staff&selected=test.here");
            page.fill("input[name=testPassword]", "y");
            page.click(".test-here button");
            page.waitForSelector("#user-tested .notice");
            assertTrue(page.textContent("#user-tested").contains("Would be"), page.textContent("#user-tested"));
            page.waitForFunction("() => document.querySelector('input[name=testPassword]').value === ''");
            assertTrue(page.isVisible("aside h2:has-text('test.here')"), "the panel is still open");
        } finally {
            FakeUsers.USERS.remove("test.here");
        }
    }

    /** The password typed for a change of groups goes with Save only, never with the preview of it. */
    @Test
    void aChangeOfGroupsAsksInTheSaveBar() {
        FakeUsers.USERS.put("ask.me", new io.vertx.core.json.JsonObject().put("name", "ask.me").put("groups", "staff")
                .put("password", "nt").put("version", 1L));
        java.util.List<String> previews = new java.util.concurrent.CopyOnWriteArrayList<>();
        page.onRequest(r -> {
            if (r.url().endsWith("/changes")) {
                previews.add(String.valueOf(r.postData()));
            }
        });
        try {
            page.navigate(base + "users?store=staff&selected=ask.me&edit=true");
            page.fill("input[name=fullName]", "Asked");
            page.waitForFunction("() => document.getElementById('user-changes').textContent.includes('Asked')");
            assertFalse(page.isVisible("input[name=confirmPassword]"), "a name asks for nothing");
            page.click("aside .chip-add");
            page.keyboard().type("lab,");
            page.fill("input[name=confirmPassword]", "ada");
            page.fill("input[name=fullName]", "Asked again");
            page.waitForFunction("() => document.getElementById('user-changes').textContent.includes('Asked again')");
            assertTrue(previews.size() >= 3 && previews.stream().noneMatch(p -> p.contains("confirmPassword")), previews.toString());
            assertEquals("ada", page.inputValue("input[name=confirmPassword]"), "a preview leaves what was typed");
            page.click("aside .save-bar button[type=submit]");
            page.waitForSelector("p.notice.ok:has-text('saved')");
            assertEquals("staff, lab", FakeUsers.USERS.get("ask.me").getString("groups"));
        } finally {
            FakeUsers.USERS.remove("ask.me");
        }
    }

    @Test
    void aDevicesOtherGroupAsksAndItsNameDoesNot() {
        for (String[] d : new String[][] {{"001ba9442093", ""}, {"001ba9442094", "cameras"}}) {
            FakeUsers.USERS.put(d[0], new io.vertx.core.json.JsonObject().put("name", d[0]).put("groups", d[1]).put("device", true)
                    .put("password", "none").put("logsInWith", "mac").put("version", 1L));
        }
        try {
            page.navigate(base + "users/devices?store=staff&selected=001ba9442093");
            page.fill("aside input[name=name]", "camera");
            page.dispatchEvent("aside input[name=name]", "change");
            assertFalse(page.isVisible("input[name=confirmPassword]"));
            page.selectOption("aside select[name=group]", "cameras");
            assertTrue(page.isVisible("input[name=confirmPassword]"));
            page.selectOption("aside select[name=group]", "");
            assertFalse(page.isVisible("input[name=confirmPassword]"), "back as it was");
        } finally {
            FakeUsers.USERS.remove("001ba9442093");
            FakeUsers.USERS.remove("001ba9442094");
        }
    }

    /** Both lists of the Devices tab, each with a bar of its own; every page they lead to fits its width. */
    @Test
    void refusedAndRegisteredDevicesAreSelectedApart() throws Exception {
        sql("INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, nas_port_id) VALUES"
                + " (now(), 'core-switch-building-north-1', '0000bb000001', NULL, 'Access-Reject', 'user not in any store',"
                + " 'GigabitEthernet1/0/12'),"
                + " (now(), 'core-switch-building-north-1', '0000bb000002', NULL, 'Access-Reject', 'user not in any store',"
                + " 'GigabitEthernet1/0/13'),"
                + " (now(), 'ap-hall-03', '0000bb000003', NULL, 'Access-Reject', 'user not in any store', NULL),"
                + " (now(), 'ap-hall-03', 'firstname.lastname7', '00-00-BB-00-00-03', 'Access-Accept', NULL, NULL)");
        for (String mac : new String[] {"001ba9442095", "001ba9442096"}) {
            FakeUsers.USERS.put(mac, new io.vertx.core.json.JsonObject().put("name", mac)
                    .put("fullName", "harbour-lobby-colour-printer-2nd-floor").put("groups", "cameras").put("device", true)
                    .put("password", "none").put("logsInWith", "mac").put("version", 1L));
        }
        String registered = "form[action$='/group'] ";
        String refused = "form[action$='/register'] ";
        try {
            go("/users/devices?store=staff");
            assertEquals(0, page.locator("input[value='00:00:bb:00:00:03']").count(), "a person's phone is not to register");
            page.check(refused + "[data-pick-all]");
            assertTrue(page.isVisible(refused + "[data-picked]") && !page.isVisible(registered + "[data-picked]"));
            assertEquals("2 selected", page.textContent(refused + "[data-picked-count]"));
            fits("Devices, refused ones selected");
            page.click("button:has-text('Register…')");
            page.waitForSelector("h1:has-text('Register devices')");
            fits("Register devices");
            page.fill("input[aria-label='Name of 00:00:bb:00:00:02']", "printer-2");
            page.fill("input[name=confirmPassword]", "ada");
            page.click("button:has-text('Register 2 devices')");
            page.waitForSelector("p.notice.ok:has-text('2 registered')");
            fits("Register devices, done");
            go("/users/devices?store=staff&selected=0000bb000001");
            String row = page.textContent("tr.selected");
            assertTrue(row.contains("last refused"), "where it was refused stays until it is let in: " + row);
            String panel = page.textContent("aside.card");
            assertTrue(panel.contains("not seen yet; last refused"), panel);
            fits("Devices, one registered and not seen yet");
            assertEquals("printer-2", FakeUsers.USERS.get("0000bb000002").getString("fullName"));
            for (String action : new String[] {"Change group", "Block", "Unblock", "Delete"}) {
                go("/users/devices?store=staff&q=001ba944209");
                page.check("input[value='001ba9442095']");
                assertEquals("1 selected", page.textContent("[data-picked-count]"));
                page.check("[data-pick-all]");
                fits("Devices, before " + action);
                page.click("button:has-text('" + action + "…')");
                page.waitForSelector("p:has-text('2 devices selected')");
                fits(action);
            }
        } finally {
            sql("DELETE FROM auth_log WHERE username LIKE '0000bb00%' OR calling_station_id = '00-00-BB-00-00-03'");
            FakeUsers.USERS.keySet().removeIf(n -> n.startsWith("0000bb") || n.startsWith("001ba944209"));
        }
    }

    /** Two long lists in one card: each bar is held as long as its own list, and never covers the other. */
    @Test
    void theBarsOfTheTwoDeviceListsDoNotCoverEachOther() throws Exception {
        try {
            for (int i = 10; i < 22; i++) {
                sql("INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason) VALUES"
                        + " (now(), 'ap-hall-03', '0000bc0000" + i + "', NULL, 'Access-Reject', 'user not in any store')");
                FakeUsers.USERS.put("001ba94430" + i, new io.vertx.core.json.JsonObject().put("name", "001ba94430" + i)
                        .put("groups", "").put("device", true).put("password", "none").put("logsInWith", "mac").put("version", 1L));
            }
            go("/users/devices?store=staff");
            String registered = "form[action$='/group']";
            String refused = "form[action$='/register']";
            page.check(registered + " [data-pick-all]");
            page.check(refused + " [data-pick-all]");
            staysInReach(registered);
            staysInReach(refused);
            page.setViewportSize(1280, 300);
            assertEquals(java.util.List.of(), page.evaluate("() => { const covered = [];"
                    + " for (let y = 0; y < document.documentElement.scrollHeight; y += 15) { scrollTo(0, y);"
                    + " const [a, b] = [...document.querySelectorAll('.picked-bar')].map(x => x.getBoundingClientRect());"
                    + " if (a.bottom > b.top + 1) covered.push(y); } return covered; }"), "scrolled this far, one covers the other");
        } finally {
            sql("DELETE FROM auth_log WHERE username LIKE '0000bc00%'");
            FakeUsers.USERS.keySet().removeIf(n -> n.startsWith("001ba94430"));
        }
    }

    /** A device registered on a later page of the list is not among the refused, whatever notation the store keeps. */
    @Test
    void aDeviceOnALaterPageIsNotShownAsUnregistered() throws Exception {
        for (int i = 0; i < 60; i++) {
            String mac = "00:00:EE:00:00:%02X".formatted(i);
            FakeUsers.USERS.put(mac, new io.vertx.core.json.JsonObject().put("name", mac).put("groups", "").put("device", true)
                    .put("password", "none").put("logsInWith", "mac").put("version", 1L));
        }
        sql("INSERT INTO auth_log (authdate, nas, username, reply, reason) SELECT now() - g * interval '1 second',"
                + " 'ap-hall-03', '0000ee0000' || lpad(to_hex(g), 2, '0'), 'Access-Reject', 'user not in any store'"
                + " FROM generate_series(55, 130) g");
        try {
            go("/users/devices?store=staff");
            assertEquals(0, page.locator("input[value='00:00:ee:00:00:3b']").count(), "registered, on the second page");
            assertEquals(1, page.locator("input[value='00:00:ee:00:00:3c']").count(), "not registered");
            assertEquals(50, page.locator("form[action$='/register'] tbody .pick input").count(), "a full page of them");
            assertTrue(page.textContent("h3.u-bt").contains("the latest 50"), page.textContent("h3.u-bt"));
            fits("Devices, more than one page");
            page.click("a:has-text('Next →')");
            page.waitForSelector("a:has-text('← Previous')");
            assertEquals(0, page.locator("form[action$='/register']").count(), "under the first page only");
            assertTrue(page.isVisible("a:has-text('More than 50 refused MACs are on the first page →')"));
            sql("DELETE FROM auth_log WHERE username LIKE '0000ee00%' AND username > '0000ee00003d'");
            page.reload();
            String others = page.textContent("a[href$='#refused']");
            assertTrue(others.matches("\\d+ refused MACs are on the first page →"), others);
            go("/users/devices?store=staff");
            assertEquals(others.replaceAll("\\D", ""), String.valueOf(page.locator("#refused ~ form tbody tr, #refused ~ .nas-scroll tbody tr")
                    .count()), "the number the first page lists");
            page.click("a:has-text('Next →')");
            page.waitForSelector("a:has-text('← Previous')");
            fits("Devices, the last page");
            page.click("a:has-text('00:00:ee:00:00:3b')");
            page.waitForSelector("aside.card h2:has-text('00:00:ee:00:00:3b')");
            page.click("aside.card a:has-text('Block…')");
            page.waitForSelector("h1:has-text('Block')");
            page.click(".vs-buttons a:has-text('Cancel')");
            page.waitForSelector("aside.card h2:has-text('00:00:ee:00:00:3b')");
            assertTrue(page.textContent(".table-foot").contains("51–60 of 60 devices"), "back on its page");
        } finally {
            sql("DELETE FROM auth_log WHERE username LIKE '0000ee00%'");
            FakeUsers.USERS.keySet().removeIf(n -> n.startsWith("00:00:EE"));
        }
    }

    @Test
    void aFileTooLargeIsSaidBeforeItIsSent() {
        go("/users/import?store=staff&kind=devices");
        page.setInputFiles("input[type=file]", new com.microsoft.playwright.options.FilePayload("big.csv", "text/csv",
                new byte[1_048_577]));
        assertEquals("The file is larger than 1 MiB: split it.", page.evalOnSelector("input[type=file]", "i => i.validationMessage"));
        assertEquals("", page.inputValue("#import-csv"));
        page.setInputFiles("input[type=file]", new com.microsoft.playwright.options.FilePayload("ok.csv", "text/csv",
                ("mac,name,group\n" + "02abcd010001,printer,cameras\n".repeat(200)).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        page.waitForFunction("() => document.querySelector('#import-csv').value.startsWith('mac')");
        page.click("button:has-text('Check the file')");
        page.waitForSelector("button:has-text('Import 1 device')");
    }

    @Test
    void heldAddressesAreSelectedAndReleased() {
        FakeNetwork.EXTRA_LEASES.add("{\"address\":\"10.20.64.41\",\"user\":\"harbour.long-name.contractor-17@partner.example\","
                + "\"device\":\"aa-bb-cc-00-00-09\",\"heldUntil\":\"2026-12-20T09:47:00Z\"}");
        try {
            go("/realms?selected=pool:vpn");
            assertEquals(2, page.locator("aside.card tbody .pick input").count(), "the held ones only");
            assertFalse(page.isVisible("aside.card .picked-bar"));
            page.check("[aria-label='Select every held address listed']");
            assertEquals("2 selected", page.textContent("aside.card [data-picked-count]"));
            fits("A pool, held addresses selected");
            page.click("aside.card .picked-bar button");
            page.waitForSelector("button:has-text('Release 2 addresses')");
            fits("Release addresses");
            if (page.isVisible("input[name=confirmPassword]")) {
                page.fill("input[name=confirmPassword]", "ada");
            }
            page.click("button:has-text('Release 2 addresses')");
            page.waitForSelector("p.notice.ok:has-text('2 released')");
            fits("Addresses released");
            page.click("a:has-text('Done')");
            page.waitForSelector("aside.card h2:has-text('vpn')");
            assertInView("#leases", "Done lands at the addresses");
            page.evaluate("() => window.scrollTo(0, 0)");
            page.fill("#leases input[name=q]", "zzz");
            page.click("#leases button");
            page.waitForSelector("a:has-text('Show them all')");
            assertInView("#leases", "so does a search");
            page.click("a:has-text('Show them all')");
            page.waitForSelector("aside.card tbody .pick input");
            assertInView("#leases", "and its end");
            page.evaluate("() => window.scrollTo(0, 0)");
            page.click("a[href='#leases']");
            assertInView("#leases", "the link at the top of the panel");

            for (int i = 0; i < 98; i++) { // as many as the servers list
                FakeNetwork.EXTRA_LEASES.add("{\"address\":\"10.20.65.%d\",\"user\":\"u%d\",\"device\":\"\",\"heldUntil\":\"2026-12-20T09:47:00Z\"}"
                        .formatted(i, i));
            }
            go("/realms?selected=pool:vpn");
            page.check("[aria-label='Select every held address listed']");
            assertEquals("100 selected", page.textContent("aside.card [data-picked-count]"));
            page.click("aside.card .picked-bar button");
            page.click("button:has-text('Release 100 addresses')");
            page.waitForSelector("p.notice.ok:has-text('100 released')");
        } finally {
            FakeNetwork.EXTRA_LEASES.clear();
        }
    }

    @Test
    void tickedNasClientsAreGivenAVendorAndTheListIsAsItWas() {
        for (int i = 1; i <= 12; i++) {
            FakeNasClients.NAS.put("tick-access-switch-building-" + i, new FakeNasClients.NasRow(
                    java.util.Map.of("address", "10.199.0." + i, "virtual-server", "harbour"), java.util.Set.of("secret"), 1));
        }
        go("/nas?q=tick-access&selected=tick-access-switch-building-1");
        assertFalse(page.isVisible(".picked-bar"));
        page.check("[data-pick-all]");
        assertEquals("12 selected", page.textContent("[data-picked-count]"));
        for (int width : new int[] {1024, 1280, 1440}) {
            page.setViewportSize(width, 900);
            fits("NAS clients, ticked, at " + width);
        }
        staysInReach("form[action^='/nas-selected']");
        page.evaluate("() => { document.querySelector('form[data-picks]').dataset.most = '11'; }");
        page.uncheck("tbody .pick input >> nth=0");
        assertTrue(page.isEnabled(".picked-bar button:has-text('Delete…')"), "as many as are taken at once");
        page.check("tbody .pick input >> nth=0");
        assertEquals("12 selected: at most 11 at once, filter the list first", page.textContent("[data-picked-count]"));
        assertFalse(page.isEnabled(".picked-bar button:has-text('Delete…')")
                || page.isEnabled(".picked-bar button:has-text('Change vendor…')"), "more are not sent");
        for (int width : new int[] {1024, 1280, 1440}) {
            page.setViewportSize(width, 900);
            fits("Too many ticked at " + width);
        }
        page.evaluate("() => { document.querySelector('form[data-picks]').dataset.most = '100'; }");
        page.uncheck("[data-pick-all]");
        page.check("[data-pick-all]");
        for (String action : new String[] {"Delete…", "Change vendor…"}) {
            page.click(".picked-bar button:has-text('" + action + "')");
            page.waitForSelector("button:has-text('12 NAS clients')");
            for (int width : new int[] {1024, 1280, 1440}) {
                page.setViewportSize(width, 900);
                fits(action + " at " + width);
            }
            if (action.equals("Delete…")) {
                page.click("form a:has-text('Cancel')");
                page.waitForSelector("[data-pick-all]");
                page.check("[data-pick-all]");
            }
        }
        page.selectOption("select[name=vendor]", "cisco");
        if (page.isVisible("input[name=confirmPassword]")) {
            page.fill("input[name=confirmPassword]", "ada");
        }
        page.click("button:has-text('Change the vendor of 12 NAS clients')");
        page.waitForSelector("p.notice.ok[role=status]");
        fits("The vendor changed");
        page.click(".actions a:has-text('Done')");
        page.waitForSelector("[data-pick-all]");
        assertEquals("tick-access", page.inputValue("input[name=q]"), "the filter is kept");
        assertEquals(12, page.locator("tbody .pick input").count());
        FakeNasClients.NAS.keySet().removeIf(n -> n.startsWith("tick-"));
    }

    @Test
    void tickedSessionsAreChangedAndTheListIsAsItWas() {
        go("/sessions?sort=traffic");
        int n = page.locator("tbody .pick input").count();
        assertTrue(n > 1, "sessions to tick: " + n);
        assertFalse(page.isVisible(".picked-bar"));
        page.locator("tbody .pick input").first().check();
        assertEquals("1 selected", page.textContent("[data-picked-count]"));
        page.check("[aria-label='Select every session on this page']");
        assertEquals(n + " selected", page.textContent("[data-picked-count]"));
        for (int width : new int[] {1024, 1280, 1440}) {
            page.setViewportSize(width, 900);
            fits("Active sessions, ticked, at " + width);
        }
        staysInReach("form[action^='/sessions-selected']");
        page.uncheck("[aria-label='Select every session on this page']");
        assertTrue(page.isVisible(".sessions-bulk"), "what acts on the whole list");
        page.check("[aria-label='Select every session on this page']");
        assertFalse(page.isVisible(".sessions-bulk"), "gives way to what acts on those ticked");
        page.click(".picked-bar button:has-text('Change…')");
        page.waitForSelector("button:has-text('Show what will be sent')");
        page.fill("input[name=vlan]", "130");
        for (int width : new int[] {1024, 1280, 1440}) {
            page.setViewportSize(width, 900);
            fits("Change selected sessions at " + width);
        }
        page.click("button:has-text('Show what will be sent')");
        page.waitForSelector("button:has-text('Send CoA to " + n + " sessions')");
        fits("Change selected sessions, the review");
        if (page.isVisible("input[name=confirmPassword]")) {
            page.fill("input[name=confirmPassword]", "ada");
        }
        AtomicInteger sent = new AtomicInteger();
        page.route("**/sessions-selected/change/run", route -> { // a NAS slow to answer
            sent.incrementAndGet();
            page.waitForTimeout(700);
            route.resume();
        });
        assertFalse(page.isVisible("[data-wait]"));
        page.evaluate("() => { const b = [...document.querySelectorAll('button')].find(x => x.textContent.startsWith('Send CoA to'));"
                + " b.click(); b.click(); window.waited = [!document.querySelector('[data-wait]').hidden];"
                + " setTimeout(() => { window.waited.push(b.disabled, b.textContent);"
                + " dispatchEvent(new Event('pageshow')); window.waited.push(b.disabled, b.textContent); }, 50); }");
        page.waitForFunction("() => window.waited.length === 5");
        assertEquals(List.of(true, true, "Waiting…", false, "Send CoA to " + n + " sessions"),
                page.evaluate("() => window.waited"), "says that it waits; as it was when the browser comes back to it");
        page.waitForSelector("p.notice[role=status]");
        assertEquals(1, sent.get(), "pressed twice, sent once");
        assertEquals(n, page.locator("tbody tr").count(), "a result for each");
        for (int width : new int[] {1024, 1280, 1440}) {
            page.setViewportSize(width, 900);
            fits("Selected sessions, the results at " + width);
        }
        page.click("a:has-text('Done')");
        page.waitForSelector("th a[aria-current=true]:has-text('Traffic')");
    }

    private void assertInView(String selector, String what) {
        page.waitForFunction("s => { const r = document.querySelector(s)?.getBoundingClientRect();"
                + " return r && r.top >= 0 && r.bottom <= innerHeight; }", selector,
                new com.microsoft.playwright.Page.WaitForFunctionOptions().setTimeout(3_000));
        assertTrue(page.isVisible(selector), what);
    }

    /** In a low window, at the list's last row, its bar is still there to be clicked. */
    private void staysInReach(String form) {
        page.setViewportSize(1280, 200);
        page.locator(form + " tbody tr").last().evaluate("r => r.scrollIntoView({block: 'end'})");
        assertEquals("above the window, bar in reach", page.locator(form).evaluate("f => { const b = f.querySelector('.picked-bar'),"
                + " r = b.getBoundingClientRect(), d = [...b.querySelectorAll('button')].pop().getBoundingClientRect();"
                + " const head = f.querySelector('thead').getBoundingClientRect();"
                + " return (head.bottom < 0 ? 'above the window, ' : 'the list is too short, ')"
                + " + (r.top >= 0 && r.bottom <= innerHeight && b.contains(document.elementFromPoint(d.x + 3, d.y + 3))"
                + " ? 'bar in reach' : 'bar out of reach'); }"), form);
        page.setViewportSize(1280, 900);
    }

    private void fits(String what) {
        for (int width : PageLayoutTest.WIDTHS) {
            page.setViewportSize(width, 900);
            assertEquals(java.util.List.of(), page.evaluate(PageLayoutTest.MEASURE), what + " at " + width + " px");
        }
    }

    private static void sql(String sql) throws Exception {
        try (java.sql.Connection c = PageLayoutTest.connect(System.getenv("CONSOLE_TEST_DB_URL"),
                        "?currentSchema=" + PageLayoutTest.SCHEMA);
                java.sql.Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
