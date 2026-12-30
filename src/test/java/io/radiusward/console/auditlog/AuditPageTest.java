/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operators.Purge;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The audit log screen as an admin uses it. Each test tags its own entries with a unique object. */
@QuarkusTest
class AuditPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    AuditLog audit;

    @Inject
    Purge purge;

    @Inject
    io.radiusward.console.operator.ConsoleUsers users;

    private static String admin() {
        return session("ada");
    }

    private static String page(String session, String query) {
        return given().cookie(SessionTokens.COOKIE, session).when().get("/audit" + query).then().statusCode(200).extract().asString();
    }

    private void entry(String actor, AuditEntry.Kind kind, String area, String object, String sentence, Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor, "10.8.0." + (actor == null ? 77 : 11), kind, area, "operator", object, null,
                sentence, details));
    }

    @Test
    void onlyAdminsOpenTheAuditLog() {
        String viewer = session("vera");
        given().cookie(SessionTokens.COOKIE, viewer).when().get("/audit").then().statusCode(403);
        given().cookie(SessionTokens.COOKIE, admin()).when().get("/").then().body(containsString("href=\"/audit\""));
    }

    @Test
    void filtersByKindWhoAreaTextAndObject() {
        String tag = "obj" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "Changed " + tag + ": role viewer → operator",
                Map.of("roleBefore", "viewer", "roleAfter", "operator"));
        entry(null, AuditEntry.Kind.SECURITY, "Sign-in", tag, "Wrong password for " + tag + " (1st try)", Map.of("try", "1"));
        entry("system", AuditEntry.Kind.DELETE, "Operators", tag, "Purged " + tag, Map.of());
        String s = admin();
        assertEquals(3, count(page(s, "?object=" + tag), tag));
        assertEquals(1, count(page(s, "?object=" + tag + "&kind=security"), tag));
        assertEquals(1, count(page(s, "?object=" + tag + "&who=-"), tag), "failed sign-ins have no actor");
        assertEquals(1, count(page(s, "?object=" + tag + "&who=system"), tag));
        assertEquals(1, count(page(s, "?object=" + tag + "&area=Sign-in"), tag));
        assertEquals(1, count(page(s, "?q=" + tag + "&kind=deletes"), tag));
        String today = Instant.now().atZone(java.time.ZoneOffset.UTC).toLocalDate().toString();
        assertEquals(3, count(page(s, "?object=" + tag + "&period=range&from=" + today + "&to=" + today), tag));
        assertEquals(0, count(page(s, "?object=" + tag + "&period=range&from=2020-01-01&to=2020-01-02"), tag));
    }

    private static int count(String html, String tag) {
        // the "What happened" cell: the kind's badge, then the sentence
        Matcher m = Pattern.compile("<td class=\"wrap\"><span class=\"badge [^\"]*\">[^<]*</span> [^<]*" + tag + "[^<]*")
                .matcher(html);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    @Test
    void pagingByEntryStaysStableWhileNewEntriesArrive() {
        String tag = "page" + NEXT.incrementAndGet();
        for (int i = 0; i < 60; i++) {
            entry("ada", AuditEntry.Kind.ACTION, "Operators", tag, "Step " + i + " of " + tag, Map.of());
        }
        String s = admin();
        String first = page(s, "?object=" + tag);
        assertEquals(50, count(first, tag));
        Matcher older = Pattern.compile("before=(\\d+)&(?:amp;)?n=51\">Older").matcher(first);
        assertTrue(older.find() && first.contains("1–50 of 60 entries"), "numbered, the next page's start carried: " + first);
        entry("ada", AuditEntry.Kind.ACTION, "Operators", tag, "Step new of " + tag, Map.of());
        String second = page(s, "?object=" + tag + "&before=" + older.group(1) + "&n=51");
        assertTrue(second.contains("51–60 of 61 entries"), "the second page's numbers: " + second);
        assertEquals(10, count(second, tag), "the new entry does not shift the older page");
        assertTrue(second.contains("Step 0 of " + tag) && !second.contains("Step new"));
    }

    @Test
    void anEntryShowsBeforeAndAfterAndLinksToItsObjectOrSaysItIsGone() {
        String tag = "gone" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "Changed " + tag + ": role viewer → admin",
                Map.of("roleBefore", "viewer", "roleAfter", "admin"));
        long id = audit.search(new AuditLog.Query(java.util.Set.of(), null, null, tag, null, null, null, null, null, 1)).getFirst().id();
        String html = page(admin(), "?entry=" + id);
        assertTrue(html.contains("Before and after"), html);
        assertTrue(html.contains(">All about this operator</a>"), "the object's whole kind, not its first word: " + html);
        assertTrue(html.contains("<span class=\"was\">viewer</span>") && html.contains("<span class=\"now\">admin</span>"));
        assertTrue(html.contains("member " + tag + " (gone)"), "not a team member any more");
        assertTrue(html.contains("href=\"/team?selected=ada\">ada</a>"), "the actor links to the Team page");
        assertTrue(html.contains("All from 10.8.0.11"));
    }

    @Test
    void exportGivesTheFilteredEntriesAsCsvAndIsItselfRecorded() {
        String tag = "csv" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "=HYPERLINK(\"x\") " + tag, Map.of());
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "Plain, with a comma " + tag, Map.of());
        String s = admin();
        String csv = TestForms.form().cookie(SessionTokens.COOKIE, s).formParam("object", tag)
                .when().post("/audit/export").then().statusCode(200)
                .header("Content-Disposition", containsString("attachment; filename=\"audit-"))
                .extract().asString();
        List<String> lines = csv.lines().toList();
        assertEquals("id,at_utc,actor,address,kind,area,object_type,object_id,sentence", lines.getFirst());
        assertEquals(3, lines.size());
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"x\"\") " + tag + "\""), "a formula is defused: " + csv);
        assertTrue(csv.contains("\"Plain, with a comma " + tag + "\""));
        AuditEntry exported = audit.recent(5).stream().filter(e -> e.sentence().startsWith("Exported")).findFirst().orElseThrow();
        assertEquals("Exported 2 audit entries as CSV (filter: " + tag + ")", exported.sentence());
        assertEquals(Map.of("about", tag), exported.details(), "plain words, only the filters that were set");
        assertEquals("ada", exported.actor());
        given().cookie(SessionTokens.COOKIE, s).formParam("object", tag).when().post("/audit/export").then().statusCode(400);
    }

    @Test
    void entriesPastTheirTimeArePurgedAndThePurgeIsRecorded() {
        String tag = "old" + NEXT.incrementAndGet();
        audit.record(new AuditEntry(Instant.now().minus(Duration.ofDays(401)), "ada", null, AuditEntry.Kind.ACTION, "Operators",
                "operator", tag, null, "An old one " + tag, Map.of()));
        assertTrue(purge.purgeAudit(Instant.now()) >= 1);
        assertTrue(audit.search(new AuditLog.Query(java.util.Set.of(), null, null, tag, null, null, null, null, null, 5)).isEmpty());
        assertTrue(audit.recent(5).stream().anyMatch(e -> e.sentence().matches("Purged \\d+ audit entries older than 400 days")));
    }

    @Test
    void cellsAreQuotedAndFormulasDefused() {
        assertEquals("plain", AuditResource.cell("plain"));
        assertEquals("\"a, b\"", AuditResource.cell("a, b"));
        assertEquals("\"a\nb\nc\"", AuditResource.cell("a\nb\nc"), "more than one line");
        assertEquals("\"say \"\"hi\"\"\n\"", AuditResource.cell("say \"hi\"\n"));
        assertEquals("'=1+1", AuditResource.cell("=1+1"));
        assertEquals("'@cmd", AuditResource.cell("@cmd"));
        assertEquals("\"say \"\"hi\"\"\"", AuditResource.cell("say \"hi\""));
        assertEquals("", AuditResource.cell(null));
        assertEquals("locked until", AuditResource.words("lockedUntil"));
        assertEquals("318", AuditResource.totalLabel(318));
        assertEquals("10,000", AuditResource.totalLabel(10_000));
        assertEquals("10,000+", AuditResource.totalLabel(10_001));
    }

    @Test
    void theFilterFormShowsWhatWasChosenAndNothingElse() {
        String s = admin();
        String plain = page(s, "");
        assertTrue(plain.contains("name=\"q\" value=\"\""), "an empty search box");
        assertTrue(!plain.contains("class=\"badge accent\" href=\"/audit\""), "no filter badges when nothing is chosen");
        String chosen = page(s, "?q=otto&object=otto&period=7d");
        assertTrue(chosen.contains("name=\"q\" value=\"otto\""));
        assertTrue(chosen.contains(">about otto ✕</a>"));
        assertTrue(chosen.contains("<option value=\"7d\" selected>7 days</option>"));
        assertTrue(!chosen.contains("AuditResource$Filters"), "never the filter object itself");
    }

    @Test
    void kindTabsSwitchFromOneToAnotherAndBackToAll() {
        String tag = "tabs" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "A change " + tag, Map.of());
        entry("ada", AuditEntry.Kind.SECURITY, "Operators", tag, "A security one " + tag, Map.of());
        String s = admin();
        String html = page(s, "?object=" + tag);
        for (String[] step : new String[][] {{"Security", "1"}, {"Changes", "1"}, {"Deletes", "0"}, {"All", "2"}}) {
            Matcher tab = Pattern.compile("<a href=\"/audit\\?([^\"]*)\"[^>]*>" + step[0] + "</a>").matcher(html);
            assertTrue(tab.find(), step[0] + " tab in " + html);
            String query = tab.group(1).replace("&amp;", "&");
            assertEquals(1, query.split("kind=", -1).length - 1, "one kind in " + query);
            html = page(s, "?" + query);
            assertEquals(Integer.parseInt(step[1]), count(html, tag), step[0] + " via " + query);
        }
    }

    @Test
    void deletedAndGoneOperatorsAreToldApartInTheWhoList() {
        String deleted = "del" + NEXT.incrementAndGet();
        String gone = "gone" + NEXT.incrementAndGet();
        var memory = (io.radiusward.console.operator.MemoryConsoleUsers) io.quarkus.arc.ClientProxy.unwrap(users);
        memory.create(new io.radiusward.console.operator.NewOperator(deleted, "", "viewer", "x", false, null, "t"), Instant.now());
        memory.markDeleted(deleted, "ada", Instant.now());
        entry(deleted, AuditEntry.Kind.ACTION, "Operators", deleted, "By a deleted one", Map.of());
        entry(gone, AuditEntry.Kind.ACTION, "Operators", gone, "By one that is gone", Map.of());
        String html = page(admin(), "");
        assertTrue(html.contains(">" + deleted + " (deleted)</option>"), "restorable in Operators");
        assertTrue(html.contains(">" + gone + " (gone)</option>"), "not an operator any more");
        assertTrue(html.contains(">ada</option>"), "an existing one has no mark");
    }

    @Test
    void anExportSaysItsFiltersInPlainWords() {
        String tag = "words" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.SECURITY, "Operators", tag, "Something " + tag, Map.of());
        TestForms.form().cookie(SessionTokens.COOKIE, admin()).cookie("tz", "Europe/Prague")
                .formParam("kind", "security").formParam("period", "range").formParam("from", "2026-12-14T09:30")
                .formParam("to", "2026-12-14T21:00").formParam("q", " otto ").formParam("who", "-")
                .when().post("/audit/export").then().statusCode(200);
        AuditEntry exported = audit.recent(5).stream().filter(e -> e.sentence().startsWith("Exported")).findFirst().orElseThrow();
        assertEquals("Exported 0 audit entries as CSV (filter: Security, from 14 Dec 2026, 09:30 to 14 Dec 2026, 21:00"
                + " (Europe/Prague), failed sign-ins, \"otto\")", exported.sentence());
        assertEquals("from 14 Dec 2026, 09:30 to 14 Dec 2026, 21:00 (Europe/Prague)", exported.details().get("period"));
        assertEquals("Security", exported.details().get("kind"));
        assertEquals(java.util.List.of("kind", "period", "who", "search"), java.util.List.copyOf(exported.details().keySet()),
                "the details keep the order of the sentence");
        assertEquals("failed sign-ins", exported.details().get("who"));
        assertTrue(exported.details().values().stream().noneMatch(v -> v.contains("=") || v.contains("&")), "no query strings");
    }

    @Test
    void oneEntryIsSaidInTheSingular() {
        String tag = "one" + NEXT.incrementAndGet();
        entry("ada", AuditEntry.Kind.CHANGE, "Operators", tag, "Only one " + tag, Map.of());
        given().cookie(SessionTokens.COOKIE, admin()).when().get("/audit?object=" + tag).then()
                .body(containsString("1 of 1 entry ·"));
        TestForms.form().cookie(SessionTokens.COOKIE, admin()).formParam("object", tag)
                .when().post("/audit/export").then().statusCode(200);
        AuditEntry exported = audit.recent(5).stream().filter(e -> e.sentence().startsWith("Exported")).findFirst().orElseThrow();
        assertEquals("Exported 1 audit entry as CSV (filter: " + tag + ")", exported.sentence());
    }

    /** The log by day: a line per day with its count, the confirmation on the row of its action, the undo found. */
    @Test
    void readsAsAStoryPerDay() {
        String tag = "story" + NEXT.incrementAndGet();
        Instant t = Instant.now();
        audit.record(new AuditEntry(t.minusSeconds(30), "ada", "10.8.0.11", AuditEntry.Kind.SECURITY, "Sign-in", "operator",
                "ada", null, "Confirmed the password to delete virtual server " + tag, Map.of()));
        audit.record(new AuditEntry(t.minusSeconds(20), "ada", "10.8.0.11", AuditEntry.Kind.DELETE, "Virtual servers",
                "virtual server", tag, tag, "Deleted virtual server " + tag, Map.of()));
        String page = page(admin(), "?q=" + tag);
        assertTrue(page.contains("<tr class=\"day-row\"><td colspan=\"4\">Today, "), "a line for the day: " + page);
        assertTrue(page.contains("Deleted virtual server " + tag + " <span class=\"muted\" title=\"The password was asked"
                + " again for this, and given\">· password confirmed</span>"), "the confirmation on its action's row");
        assertEquals(1, count(page, tag), "not a row of its own");
        assertTrue(page.contains("<div class=\"table-head-line\">"), "the count and paging above the list");

        String obj = "undo" + NEXT.incrementAndGet();
        audit.record(new AuditEntry(t.minusSeconds(10), "ada", "10.8.0.11", AuditEntry.Kind.CHANGE, "Virtual servers",
                "virtual server", obj, obj, "Changed virtual server " + obj + ": TCP port none → 21936",
                Map.of("TCP port", "none → 21936")));
        audit.record(new AuditEntry(t, "ada", "10.8.0.11", AuditEntry.Kind.CHANGE, "Virtual servers", "virtual server", obj,
                obj, "Changed virtual server " + obj + ": TCP port 21936 → none", Map.of("TCP port", "21936 → none")));
        java.util.List<AuditLog.Stored> both = audit.search(new AuditLog.Query(java.util.Set.of(), null, null, obj, null,
                null, null, null, null, 5));
        String first = page(admin(), "?object=" + obj + "&entry=" + both.getLast().id());
        assertTrue(first.contains("<dt>Undone</dt>") && first.contains("entry=" + both.getFirst().id()),
                "the change links its undo: " + first);
        assertTrue(!page(admin(), "?object=" + obj + "&entry=" + both.getFirst().id()).contains("<dt>Undone</dt>"),
                "the undo itself was not undone");
        assertTrue(first.contains("<a class=\"mono\" href=\"/vservers/" + obj + "\">" + obj + "</a>"),
                "the object column links the server");
        String quiet = page(admin(), "?quiet=true");
        assertTrue(quiet.contains("chip on") && quiet.contains(">Hide sign-ins ✕</a>"), "sign-ins hidden, to show again");
    }

    /** The review's sequence: a confirmation marks the action right after it, about what it names, and no other. */
    @Test
    void aConfirmationMarksOnlyTheActionItGuarded() {
        String tag = "rvt" + NEXT.incrementAndGet();
        String a = tag + "c";
        String b = tag + "m";
        Instant t = Instant.now();
        java.util.function.BiConsumer<Integer, String[]> at = (sec, x) -> audit.record(new AuditEntry(t.minusSeconds(sec),
                "ada", "10.8.0.11", AuditEntry.Kind.valueOf(x[0]), "Virtual servers", x[1], x[2], x[2], x[3], Map.of()));
        at.accept(60, new String[] {"SECURITY", "operator", "ada", "Confirmed the password to change who may log in on"
                + " virtual server " + a});
        at.accept(55, new String[] {"SECURITY", "virtual server", a, "Changed who may log in on virtual server " + a
                + ": changed identity store local: CHAP added"});
        at.accept(40, new String[] {"CHANGE", "virtual server", b, "Changed virtual server " + b
                + ": accounting port (UDP) 21953 → 21959"});
        at.accept(30, new String[] {"SECURITY", "operator", "ada", "Confirmed the password to delete virtual server " + b});
        at.accept(25, new String[] {"DELETE", "virtual server", b, "Deleted virtual server " + b});
        String page = page(admin(), "?q=" + tag);
        String chap = row(page, "CHAP added");
        String move = row(page, "21953 → 21959");
        String delete = row(page, "Deleted virtual server " + b);
        assertTrue(chap.contains("password confirmed"), "the change it guarded: " + chap);
        assertTrue(!move.contains("password confirmed"), "the port move asked for none: " + move);
        assertTrue(delete.contains("password confirmed"), "the delete it guarded: " + delete);
    }

    private static String row(String html, String text) {
        int i = html.indexOf(text);
        assertTrue(i >= 0, "a row with " + text + ": " + html);
        return html.substring(i, html.indexOf("</tr>", i));
    }

    /** One object's history folds its confirmation too, though the confirmation itself is about the person. */
    @Test
    void anObjectsHistoryKeepsThePasswordMark() {
        String nas = "rvn" + NEXT.incrementAndGet();
        Instant t = Instant.now();
        audit.record(new AuditEntry(t.minusSeconds(10), "ada", "10.8.0.11", AuditEntry.Kind.SECURITY, "Sign-in", "operator",
                "ada", null, "Confirmed the password to delete NAS client " + nas + " of virtual server rv-e2e", Map.of()));
        audit.record(new AuditEntry(t, "ada", "10.8.0.11", AuditEntry.Kind.DELETE, "NAS clients", "NAS client", nas,
                "rv-e2e", "Deleted NAS client " + nas + " of rv-e2e", Map.of()));
        String history = page(admin(), "?object=" + nas);
        assertTrue(history.contains("Deleted NAS client " + nas + " of rv-e2e <span class=\"muted\" title=\"The password"),
                "marked on its own history: " + history);
        assertTrue(!history.contains("Confirmed the password to delete NAS client"), "the confirmation not a row of it");
        String server = page(admin(), "?vs=rv-e2e");
        assertTrue(server.contains("Deleted NAS client " + nas) && server.contains("virtual server rv-e2e and its NAS clients ✕"),
                "a virtual server's history has its NAS clients: " + server);
    }

    /** The panel of an entry of {@code type} {@code id} by {@code who}, as the page shows it. */
    private String panel(String who, AuditEntry.Kind kind, String type, String id, Map<String, String> details) {
        String said = "panel" + NEXT.incrementAndGet();
        audit.record(new AuditEntry(Instant.now(), who, null, kind, "Area", type, id, null, said, details));
        long entry = audit.search(new AuditLog.Query(java.util.Set.of(), null, null, null, null, said, null, null, null, 1))
                .getFirst().id();
        return page(admin(), "?entry=" + entry);
    }

    @Test
    void theEntryOpensWhoDidItAndWhatItIsAbout() {
        String member = panel("ada", AuditEntry.Kind.CHANGE, "operator", "otto", Map.of());
        assertTrue(member.contains("<dt>By</dt><dd><a href=\"/team?selected=ada\">ada</a>"), member);
        assertTrue(member.contains("<dt>Object</dt><dd><a href=\"/team?selected=otto\">member otto"), member);
        String gone = panel("nobody-here", AuditEntry.Kind.CHANGE, "operator", "left-long-ago", Map.of());
        assertTrue(gone.contains("<dt>By</dt><dd>nobody-here"), gone);
        assertTrue(gone.contains("<dt>Object</dt><dd>member left-long-ago"), gone);
        String nothing = panel(null, AuditEntry.Kind.SECURITY, null, null, Map.of("try", "1"));
        assertTrue(nothing.contains("<dt>By</dt><dd>— failed sign-in"), nothing);
        assertTrue(nothing.contains("<dt>Object</dt><dd>—"), nothing);
        String system = panel(AuditLog.Query.SYSTEM, AuditEntry.Kind.ACTION, null, "a b", Map.of());
        assertTrue(system.contains("<dt>By</dt><dd>system"), system);
        assertTrue(system.contains("<dt>Object</dt><dd>a b"), system);
    }

    @Test
    void anEntryPutBackLaterSaysWhen() {
        String id = "back" + NEXT.incrementAndGet();
        audit.record(new AuditEntry(Instant.now().minusSeconds(60), "ada", null, AuditEntry.Kind.CHANGE, "Area", "realm", id,
                null, "First " + id, Map.of("port", "1 → 2")));
        long first = audit.search(new AuditLog.Query(java.util.Set.of(), null, null, id, null, null, null, null, null, 1))
                .getFirst().id();
        assertFalse(page(admin(), "?entry=" + first).contains("<dt>Undone</dt>"));
        audit.record(new AuditEntry(Instant.now(), "ada", null, AuditEntry.Kind.CHANGE, "Area", "realm", id, null,
                "Back " + id, Map.of("port", "2 → 1")));
        assertTrue(page(admin(), "?entry=" + first).contains("<dt>Undone</dt>"));
    }

    @Test
    void everyPeriodOpensAndAWrongDateIsLeftOut() {
        for (String period : java.util.List.of("today", "7d", "30d", "90d", "400d")) {
            page(admin(), "?period=" + period);
        }
        page(admin(), "?period=custom&from=nonsense&to=");
    }

    @Test
    void theOverviewsLinkOpensOnlyTheEntriesOfItsTime() {
        Instant now = Instant.now();
        for (int i = 0; i < 3; i++) {
            Instant at = i == 2 ? now.minusSeconds(7200) : now.minusSeconds(i); // the third two hours before the others
            audit.record(new AuditEntry(at, "linkadmin", null, AuditEntry.Kind.DELETE, "Users", "device",
                    "02abcd0600" + i + "0", null, "Deleted device 02abcd0600" + i + "0 of store staff", Map.of()));
        }
        RecentChanges.Change bulk = new RecentChanges.Change(now.minusSeconds(1), now, "linkadmin",
                AuditEntry.Kind.DELETE, "Deleted 2 devices");
        String page = page(admin(), bulk.link(java.time.ZoneOffset.UTC).substring("/audit".length()));
        assertTrue(page.contains("02:ab:cd:06:00:00") && page.contains("02:ab:cd:06:00:10"), page);
        assertFalse(page.contains("02:ab:cd:06:00:20"), page);
    }
}
