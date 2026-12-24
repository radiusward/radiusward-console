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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The TACACS+ page (the mockup tacacs.html, S5): which rules file every server runs, and whether they agree. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class TacacsPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    static final String SHA = "3f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c6b5a4f3e2d1c0b9a8f7e6d5c4b3a2f1e";

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.101." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String page() {
        return given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/tacacs").then().statusCode(200)
                .extract().asString();
    }

    static String server(int id, boolean self, boolean stale, String sha, String refused) {
        return "{\"serverId\":" + id + ",\"self\":" + self + ",\"stale\":" + stale + (self ? "" : ",\"updatedAt\":"
                + "\"2026-12-21T10:00:00Z\"") + ",\"nas\":{\"entries\":12,\"sha256\":\"aa\",\"since\":"
                + "\"2026-12-21T09:00:00Z\"},\"tacacs\":{\"path\":\"/etc/radiusward/tacacs.rules\",\"rules\":4,"
                + "\"sha256\":\"" + sha + "\",\"loadedAt\":\"2026-12-21T10:02:00Z\"" + (refused == null ? ""
                : ",\"refused\":\"" + refused + "\",\"refusedAt\":\"2026-12-21T10:05:00Z\"") + "}}";
    }

    @AfterEach
    void reset() {
        FakeServerApi.LOADED.set("{\"servers\":[],\"same\":{}}");
        FakeServerApi.TACACS_RULES.set(null);
    }

    static final String RULES = "{\"path\":\"/etc/radiusward/tacacs.rules\",\"sha256\":\"" + SHA + "\","
            + "\"loadedAt\":\"2026-12-21T10:02:00Z\",\"deviceGroups\":[{\"name\":\"aps\",\"line\":2,\"members\":"
            + "[\"harbour-*\"],\"devices\":[\"harbour-ap\"]}],\"commandSets\":[{\"name\":\"show-only\",\"line\":4,"
            + "\"entries\":[{\"line\":5,\"result\":\"deny\",\"pattern\":\"show (running-config|tech-support).*\","
            + "\"note\":\"secrets in the configuration\"},"
            + "{\"line\":6,\"result\":\"permit\",\"pattern\":\"show(\\\\s+.*)?\"}]},{\"name\":\"port-ops\",\"line\":20,"
            + "\"entries\":[{\"line\":21,\"result\":\"permit\",\"pattern\":\"interface .*\"}]}],\"rules\":[{\"line\":9,"
            + "\"users\":\"contractor-1\",\"devices\":\"*\",\"result\":\"deny\"},{\"line\":11,\"users\":"
            + "\"group:helpdesk\",\"devices\":\"aps\",\"result\":\"permit\",\"commands\":\"show-only\","
            + "\"priv-lvl\":1,\"timeout\":60}],\"devices\":[{\"name\":\"fw-edge-1\",\"transport\":\"plain\","
            + "\"virtualServer\":\"default\",\"anyonePermitted\":false},{\"name\":\"harbour-ap\",\"transport\":"
            + "\"tls\",\"virtualServer\":\"harbour\",\"anyonePermitted\":true}]}";

    @jakarta.inject.Inject
    io.radiusward.console.audit.AuditLog audit;

    @Test
    void anAdminDownloadsTheRulesFileAndTheAuditLogSaysSo() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, null) + "],\"same\":{\"tacacs\":true}}");
        FakeServerApi.TACACS_RULES.set(RULES);
        String ada = session("ada");
        String page = given().cookie(SessionTokens.COOKIE, ada).when().get("/tacacs").then().statusCode(200).extract()
                .asString();
        assertTrue(page.contains("href=\"/tacacs/rules-file\" download"), "an admin may download it");
        assertFalse(page().contains("/tacacs/rules-file"), "a viewer is not offered it");
        given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/tacacs/rules-file").then().statusCode(403);
        var file = given().cookie(SessionTokens.COOKIE, ada).when().get("/tacacs/rules-file").then().statusCode(200)
                .extract();
        org.junit.jupiter.api.Assertions.assertEquals("contractor-1  deny\n", file.asString());
        assertTrue(file.header("Content-Disposition").contains("attachment; filename=\"tacacs.rules\""));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Downloaded the TACACS+ rules file")
                && e.actor().equals("ada") && "abc123".equals(e.details().get("sha256"))), "recorded, with which file");
    }

    @Test
    void aVirtualServerSeesItsOwnDevicesAndOneWithoutTacacsSaysHowToTurnItOn() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, null) + "],\"same\":{\"tacacs\":true}}");
        FakeServerApi.TACACS_RULES.set(RULES);
        String vera = session("vera");
        String all = given().cookie(SessionTokens.COOKIE, vera).when().get("/tacacs").then().statusCode(200).extract()
                .asString();
        assertTrue(all.contains("<a href=\"/nas?transport=TACACS%2B+(plain)\"><b>1 plain</b></a>"),
                "the plain ones, on the NAS clients page: " + all);
        assertTrue(all.contains("<option value=\"harbour\">harbour</option>")
                && !all.contains("<option value=\"default\">default</option>"),
                "the filter offers only virtual servers with TACACS+ ports: " + all);
        assertTrue(all.contains("One-time codes:</b> an interactive (ASCII) login") && all.contains("a “deny” from"
                + " radiusward is final"), "how codes are entered, and a way back in");
        String harbour = given().cookie(SessionTokens.COOKIE, vera).when().get("/tacacs?vs=harbour").then().statusCode(200)
                .extract().asString();
        assertTrue(harbour.contains("<option value=\"harbour\" selected>") && harbour.contains(
                "<option value=\"harbour-ap\">harbour-ap</option>") && !harbour.contains("<option value=\"fw-edge-1\"")
                && !harbour.contains("<b>fw-edge-1</b> is in no device group"), "its own NAS clients only: " + harbour);
        assertTrue(harbour.contains("<input type=\"hidden\" name=\"vs\" value=\"harbour\">"), "Check keeps the filter");
        FakeServerApi.put("dune", java.util.Map.of("accounting.port", "21993"));
        String dune = given().cookie(SessionTokens.COOKIE, vera).when().get("/tacacs?vs=dune").then().statusCode(200)
                .extract().asString();
        assertTrue(dune.contains("TACACS+ is not on for dune") && dune.contains("<a href=\"/vservers/dune/edit\">Edit"
                + " dune</a>"), "how to turn it on: " + dune);
    }

    private static io.restassured.specification.RequestSpecification post(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.114." + (NEXT.incrementAndGet() % 250 + 1));
    }

    @Test
    void theRulesGroupsAndCommandSetsAreShownAsWrittenWithDevicesNobodyMayUse() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, null) + "],\"same\":{\"nas\":true,"
                + "\"tacacs\":true}}");
        FakeServerApi.TACACS_RULES.set(RULES);
        String page = page();
        assertTrue(page.contains("<td class=\"mono cert-wrap\">group:helpdesk</td><td class=\"mono cert-wrap\">aps</td>")
                && page.contains("· session 60 min</div>")
                && page.contains("<td class=\"muted\">anyone else</td>"), "the rules, top to bottom: " + page);
        assertTrue(page.contains("<td class=\"mono cert-wrap\">harbour-*</td><td><span class=\"mono\">harbour-ap</span><div class=\"muted cert-sub\">"
                + "a single NAS client</div></td>"),
                "a group with the NAS clients it takes in");
        assertTrue(page.contains("<td class=\"mono cert-wrap\">show (running-config|tech-support).*<div class=\"muted"
                + " cert-sub\">secrets in the configuration</div></td>") && page.contains("<h3 class=\"mono\">show-only</h3>"),
                "the first command set's patterns, with the file's comments");
        assertTrue(page.contains("set=port-ops#command-sets\">port-ops</a>") && !page.contains("interface .*"),
                "one set at a time, the others a tab away");
        String other = given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/tacacs?set=port-ops").then()
                .statusCode(200).extract().asString();
        assertTrue(other.contains("<h3 class=\"mono\">port-ops</h3>") && other.contains("interface .*")
                && !other.contains("secrets in the configuration"), "the chosen set");
        assertTrue(page.contains("<b>Users</b>: names") && page.contains("$enab15$"), "what a rule's users can be");
        assertTrue(page.contains("Admins download the rules file"), "who may download it");
        assertTrue(page.contains("Junos users") && page.contains("edit that file on every server"),
                "what is not given yet, and how to change the rules, said first");
        assertTrue(!page.contains("class=\"note table-foot\""), "notes read as text, not as flex columns");
        assertTrue(page.contains("action=\"/tacacs/check#check\"") && page.contains("<aside class=\"card\" id=\"check\">"), "after Check: the form and the answer below it in view");
        assertTrue(page.contains("<span class=\"mono\">fw-edge-1</span><div class=\"muted cert-sub\">in no group"),
                "the devices in no group, as a row of their own");
        assertTrue(page.contains("<div class=\"muted cert-sub\">a single NAS client</div>"), "how many a group takes in");
        assertTrue(page.contains("<b>fw-edge-1</b> is in no device group"), "a device nobody may log in to");
        assertTrue(page.contains("<b>2</b>&nbsp;NAS clients on TACACS+</span> <span class=\"muted\">(1 TLS, </span><a href=\"/nas?"
                + "transport=TACACS%2B+(plain)\"><b>1 plain</b></a>"), "TLS and plain, in the status line: " + page);
        assertTrue(page.contains("<option value=\"harbour-ap\">harbour-ap</option>"), "check picks a TACACS+ device");
        assertTrue(page.contains("<h2>Recent commands</h2>") && page.contains("set <span class=\"mono\">"
                + "RADIUSWARD_ACCOUNTING_DB_URL</span>"), "without the accounting database: how to give it one");
    }

    @Test
    void aCheckSaysWhichRuleDecidesWithTheStoresGroupsAndChangesNothing() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, null) + "],\"same\":{\"tacacs\":true}}");
        FakeServerApi.TACACS_RULES.set(RULES);
        String vera = session("vera");
        String denied = post(vera).formParam("user", "dave").formParam("device", "harbour-ap")
                .formParam("command", "configure terminal").when().post("/tacacs/check").then().statusCode(200)
                .extract().asString();
        assertTrue(denied.contains("<b>Denied</b> — the rule on line 11 matches; its command set <span class=\"mono\">"
                + "show-only</span> denies the command at <span class=\"mono\">.*</span>.")
                && denied.contains(", from store <span class=\"mono\">local</span>, in <span class=\"mono\">group:Helpdesk</span>"),
                "which rule, and the groups used: " + denied);
        assertTrue(denied.contains("<tr class=\"selected\" aria-current=\"true\"><td class=\"muted\">11</td>")
                && denied.contains("<span class=\"badge accent\">this check</span>"), "the rule marked in the table");
        assertTrue(denied.contains("<span class=\"muted\">Rule</span> <a href=\"#rules\">line 11</a> matches"),
                "the path from user to decision: " + denied);
        String unknown = post(vera).formParam("user", "nemo").formParam("device", "fw-edge-1").when()
                .post("/tacacs/check").then().statusCode(200).extract().asString();
        assertTrue(unknown.contains("<b>not found in the identity stores</b>: no groups"), "an unknown user: " + unknown);
        String asked = FakeServerApi.TACACS_CHECKS.get(FakeServerApi.TACACS_CHECKS.size() - 2); // dave's, before nemo's
        assertTrue(asked.contains("\"user\":\"dave\"") && !asked.contains("groups"), "no groups typed: the stores'");
        assertTrue(denied.contains("value=\"configure terminal\""), "the form keeps what was asked");

        String shell = post(vera).formParam("user", "dave").formParam("groups", "helpdesk").formParam("device", "harbour-ap")
                .formParam("command", "").when().post("/tacacs/check").then().statusCode(200).extract().asString();
        assertTrue(shell.contains("<b>Permitted</b> by the rule on line 11.") && shell.contains("A shell starts at privilege 1,"
                + " for at most 60 minutes.") && shell.contains("in <span class=\"mono\">group:helpdesk</span> <span class=\"muted\">"
                + "(as typed)</span>"), shell);
        assertTrue(FakeServerApi.TACACS_CHECKS.getLast().contains("\"groups\":\"helpdesk\""));

        String bySet = post(vera).formParam("user", "bob").formParam("groups", "helpdesk").formParam("device", "harbour-ap")
                .formParam("command", "show version").when().post("/tacacs/check").then().statusCode(200).extract()
                .asString();
        String said = bySet.substring(bySet.indexOf("id=\"check-result\""), bySet.indexOf("</p>",
                bySet.indexOf("id=\"check-result\"")));
        assertTrue(said.contains("<b>Permitted</b>") && !said.contains("denies") && said.contains("permits the command at"
                + " <span class=\"mono\">show(\\s+.*)?</span> (line 6)"), "a permit never says denies: " + said);
        String all = post(vera).formParam("user", "alice").formParam("groups", "netops").formParam("device", "harbour-ap")
                .formParam("command", "reload").when().post("/tacacs/check").then().statusCode(200).extract().asString();
        String allSaid = all.substring(all.indexOf("id=\"check-result\""), all.indexOf("</p>",
                all.indexOf("id=\"check-result\"")));
        assertTrue(allSaid.contains("<b>Permitted</b>") && !allSaid.contains("denies") && !allSaid.contains("(line "),
                "the built-in set all has no line: " + allSaid);
        String none = post(vera).formParam("user", "dave").formParam("device", "fw-edge-1").when()
                .post("/tacacs/check").then().statusCode(200).extract().asString();
        assertTrue(none.contains("no rule matches, so “anyone else” denies it"), none);
        String missing = post(vera).formParam("user", "").formParam("device", "harbour-ap").when()
                .post("/tacacs/check").then().statusCode(200).extract().asString();
        assertTrue(missing.contains("<span class=\"field-problem\">the user&#39;s name</span>"), missing);
    }

    @Test
    void theRulesFileIsTheSameOnEveryServerAndItSaysSo() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, null) + "," + server(2, false, false, SHA,
                null) + "],\"same\":{\"nas\":true,\"tacacs\":true}}");
        String page = page();
        assertTrue(page.contains("href=\"/tacacs\"") && page.contains("TACACS+"), "in the navigation");
        assertTrue(page.contains("<span class=\"u-nowrap\"><b>4</b>&nbsp;rules</span>, loaded") && page.contains("same on server 1 and server 2 ✓")
                && !page.contains("NAS entries differ"), "same everywhere: " + page);
        assertTrue(page.contains(">3f1c2b9e8d7a</td>") && page.contains("title=\"SHA-256 " + SHA + "\""),
                "the checksum, short, the whole one on hover");
        assertFalse(page.contains("notice bad"), "nothing wrong");
    }

    @Test
    void anotherFileOrARefusedChangeIsShownInRed() {
        FakeServerApi.LOADED.set("{\"servers\":[" + server(1, true, false, SHA, "tacacs.rules /etc/radiusward/tacacs.rules"
                + " line 14: unknown command set port-opz") + "," + server(2, false, false, "ffff0000ffff0000", null) + ","
                + server(3, false, true, "0000", null) + "],\"same\":{\"nas\":false,\"tacacs\":false}}");
        String page = page();
        assertTrue(page.contains("<b>server 1 refused a change of the rules file</b>")
                && page.contains("line 14: unknown command set port-opz") && page.contains("It keeps running the rules it"
                        + " had"), "the refusal and its line: " + page);
        assertTrue(page.contains("<b>The servers run different rules files.</b>")
                && page.contains("<span class=\"badge bad\">another file</span>"), "the server with another file");
        assertTrue(page.contains("<span class=\"badge warn\">not heard from since"), "a stale server, shown");
        assertTrue(page.contains("The servers have different NAS entries"), "NAS entries that differ");
    }

    @Test
    void withoutARulesFileOrAnAnswerThePageSaysWhy() {
        FakeServerApi.LOADED.set("{\"servers\":[{\"serverId\":1,\"self\":true,\"stale\":false,\"nas\":{\"entries\":3,"
                + "\"sha256\":\"aa\",\"since\":\"2026-12-21T09:00:00Z\"}}],\"same\":{\"nas\":true}}");
        assertTrue(page().contains("No RADIUS server runs TACACS+ command authorization"));
    }
}
