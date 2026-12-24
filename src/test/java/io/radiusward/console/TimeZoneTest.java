/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Times are stored as UTC moments and shown in the viewer's zone: chosen, else the browser's, else UTC. */
@QuarkusTest
class TimeZoneTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    AuditLog audit;

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "192.0.2." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name)
                .redirects().follow(false).when().post("/login").getCookie(SessionTokens.COOKIE);
    }

    @Test
    void withoutAChoiceOrABrowserZoneTimesAreUtc() {
        given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/audit").then()
                .body(containsString("times in UTC, +00:00"));
    }

    @Test
    void theBrowsersZoneIsUsedAndAChosenOneWinsOverIt() {
        String s = session("otto");
        given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo").when().get("/account").then()
                .body(containsString("Times are shown in <b>Asia/Tokyo, +09:00</b>"))
                .body(containsString("My browser's time zone (Asia/Tokyo)"));
        TestForms.form().cookie(SessionTokens.COOKIE, s).formParam("zone", "Mars/Olympus").redirects().follow(false)
                .when().post("/account/time-zone").then().statusCode(200).body(containsString("not a time zone"));
        TestForms.form().cookie(SessionTokens.COOKIE, s).formParam("zone", "America/Sao_Paulo").redirects().follow(false)
                .when().post("/account/time-zone").then().statusCode(303);
        given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo").when().get("/account").then()
                .body(containsString("Times are shown in <b>America/Sao_Paulo, -03:00</b>"));
        TestForms.form().cookie(SessionTokens.COOKIE, s).formParam("zone", "").redirects().follow(false)
                .when().post("/account/time-zone").then().statusCode(303);
        given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo").when().get("/account").then()
                .body(containsString("Asia/Tokyo, +09:00"));
    }

    @Test
    void aDayInTheFilterIsTheViewersDayAndTheEntryShowsItsOffset() {
        String tag = "tz" + NEXT.incrementAndGet();
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        LocalDate tokyoToday = LocalDate.now(tokyo);
        Instant justAfterTokyoMidnight = tokyoToday.atStartOfDay(tokyo).plusSeconds(60).toInstant(); // the day before in UTC
        audit.record(new AuditEntry(justAfterTokyoMidnight, "ada", null, AuditEntry.Kind.ACTION, "Operators", "operator", tag,
                null, "Early in Tokyo " + tag, Map.of()));
        String s = session("ada");
        String query = "/audit?object=" + tag + "&period=range&from=" + tokyoToday + "&to=" + tokyoToday;
        given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo").when().get(query).then()
                .body(containsString("Early in Tokyo " + tag));
        given().cookie(SessionTokens.COOKIE, s).when().get(query).then()
                .body(org.hamcrest.Matchers.not(containsString("Early in Tokyo " + tag)));
        long id = audit.search(new AuditLog.Query(java.util.Set.of(), null, null, tag, null, null, null, null, null, 1)).getFirst().id();
        given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo").when().get("/audit?entry=" + id).then()
                .body(containsString(":01:00 +09:00"));
    }

    @Test
    void theBrowsersZoneArrivesUrlEncodedAsTheScriptWritesIt() {
        given().cookie(SessionTokens.COOKIE, session("vera")).cookie(ViewerZone.COOKIE, "America%2FNew_York").when().get("/account")
                .then().body(containsString("My browser's time zone (America/New_York)"));
        given().cookie(SessionTokens.COOKIE, session("vera")).cookie(ViewerZone.COOKIE, "%E0%A4%A").when().get("/account")
                .then().statusCode(200).body(containsString("My browser's time zone (not known yet)"));
    }

    @Test
    void aRangeTakesDatesAndTimesInTheViewersZoneEndIncluded() {
        String tag = "hm" + NEXT.incrementAndGet();
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        java.time.ZonedDateTime at = java.time.ZonedDateTime.of(2026, 12, 14, 9, 30, 20, 0, tokyo);
        audit.record(new AuditEntry(at.toInstant(), "ada", null, AuditEntry.Kind.ACTION, "Operators", "operator", tag, null,
                "At 09:30 in Tokyo " + tag, Map.of()));
        String s = session("ada");
        String base = "/audit?object=" + tag + "&period=range";
        String[][] cases = {
            {"2026-12-14T09:00", "2026-12-14T09:30", "found: the end minute is included"},
            {"2026-12-14T09:31", "2026-12-14T10:00", "not found: starts after it"},
            {"2026-12-14T08:00", "2026-12-14T09:29", "not found: ends before it"},
            {"2026-12-14", "2026-12-14", "found: a date alone means the whole day"}};
        for (String[] c : cases) {
            var body = given().cookie(SessionTokens.COOKIE, s).cookie(ViewerZone.COOKIE, "Asia/Tokyo")
                    .when().get(base + "&from=" + c[0] + "&to=" + c[1]).then();
            if (c[2].startsWith("found")) {
                body.body(containsString("At 09:30 in Tokyo " + tag));
            } else {
                body.body(org.hamcrest.Matchers.not(containsString("At 09:30 in Tokyo " + tag)));
            }
        }
        given().cookie(SessionTokens.COOKIE, s).when().get(base + "&from=2026-12-14T00:30&to=2026-12-14T00:31").then()
                .body(containsString("At 09:30 in Tokyo " + tag)); // 09:30 Tokyo is 00:30 UTC: without a browser zone, UTC
    }

    @Test
    void theExportIsInUtcWhateverTheViewersZone() {
        String tag = "utc" + NEXT.incrementAndGet();
        audit.record(new AuditEntry(Instant.parse("2026-12-14T09:46:12.345Z"), "ada", null, AuditEntry.Kind.ACTION, "Operators",
                "operator", tag, null, "At a known moment " + tag, Map.of()));
        String csv = TestForms.form().cookie(SessionTokens.COOKIE, session("ada")).cookie(ViewerZone.COOKIE, "Asia/Tokyo")
                .formParam("object", tag).when().post("/audit/export").then().statusCode(200).extract().asString();
        assertTrue(csv.contains(",2026-12-14T09:46:12Z,ada,"), csv);
    }

    @Test
    void onlyRealZonesAreTaken() {
        assertEquals(ZoneId.of("Europe/Berlin"), ViewerZone.parse(" Europe/Berlin ").orElseThrow());
        assertTrue(ViewerZone.parse("Mars/Olympus").isEmpty());
        assertTrue(ViewerZone.parse("").isEmpty());
        assertTrue(ViewerZone.parse(null).isEmpty());
        assertTrue(ViewerZone.parse("x".repeat(100)).isEmpty());
    }
}
