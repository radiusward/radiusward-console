/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What the accounting and login pages say of a record, a login and their counts, with values missing or at their edges. */
class RecordWordsTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");

    private static AccountingRecords.Record record(int type, Long seconds, Integer cause) {
        return new AccountingRecords.Record(1, AT, type, "u", "n", null, "default", seconds, 1000, 2000, cause, "k",
                LocalDate.of(2026, 12, 1), "e");
    }

    @Test
    void aRecordsTypeTimeAndTraffic() {
        Map<Integer, String> types = Map.of(1, "Start", 2, "Stop", 3, "Interim", 7, "Accounting-On", 8, "Accounting-Off",
                15, "type 15");
        types.forEach((type, text) -> assertEquals(text, record(type, null, null).typeText()));
        assertEquals("—", record(1, 60L, null).timeText(), "a Start has no session time, whatever it says");
        assertEquals("—", record(2, null, null).timeText());
        assertEquals("—", record(8, null, null).dataText());
        assertEquals(Sessions.bytes(3000), record(2, 60L, 1).dataText());
        assertNull(record(2, 60L, null).causeText());
        assertEquals("", record(2, 60L, null).causeTone());
        assertEquals("bad", record(2, 60L, 2).causeTone(), "Lost-Carrier");
        assertEquals("", record(2, 60L, 1).causeTone(), "User-Request");
        Map.of(1, "Start", 2, "Stop", 3, "Interim-Update", 7, "Accounting-On", 8, "Accounting-Off", 15, "15")
                .forEach((type, text) -> assertEquals(text, AccountingRecords.statusName(type)));
    }

    private static String delay(long millis) {
        return new AccountingRecords.RecordDetail(record(2, 1L, 1), AT.minusMillis(millis), null, 1, null, List.of())
                .delayText();
    }

    @Test
    void howLongARecordTook() {
        assertEquals("999 ms later", delay(999));
        assertEquals("1.0 s later", delay(1000));
        assertEquals(Sessions.duration(Duration.ofMinutes(1)) + " later", delay(60_000));
        assertTrue(delay(-1).contains("the clocks differ"));
        AccountingRecords.RecordDetail unsaid = new AccountingRecords.RecordDetail(record(2, 1L, 1), null, null, 1, null,
                List.of());
        assertNull(unsaid.delayText());
        assertNull(unsaid.sentText());
    }

    @Test
    void theCardsNeverDivideByNothing() {
        AccountingRecords.Cards none = new AccountingRecords.Cards(0, null, 0, 0, 0, 0, null, 0);
        assertEquals(List.of("0.0", "0", "0", ""), List.of(none.perSecondText(), none.share(0), none.idleTopShare(),
                none.idleWasText()));
        assertEquals(0, none.idleSharePercent());
        assertNull(none.newestText());
        AccountingRecords.Cards some = new AccountingRecords.Cards(1234.4, Instant.now().minusSeconds(120), 200, 150, 30, 20,
                "ap", 5, 100, 9);
        assertEquals(List.of("1,234", "75", "25", "was 9 % yesterday"), List.of(some.perSecondText(), some.share(150),
                some.idleTopShare(), some.idleWasText()));
        assertEquals(10, some.idleSharePercent());
        assertEquals("2 min ago", some.newestText());
        assertTrue(new AccountingRecords.Cards(1, Instant.now().plusSeconds(60), 0, 0, 0, 0, null, 0).newestText()
                .startsWith("0 s"), "a clock ahead of ours");
    }

    @Test
    void countsAreSaidUpToTheirCap() {
        assertEquals("", new AccountingRecords.Records(List.of(), false, null, false, null).totalText());
        assertEquals("1 record", new AccountingRecords.Records(List.of(), false, null, false, null, 1).totalText());
        assertEquals("10,000+ records", new AccountingRecords.Records(List.of(), false, null, false, null, 10_001)
                .totalText());
        assertEquals(List.of("", ""), List.of(logins(-1).totalText(), logins(-1).totalCount()));
        assertEquals("1 entry", logins(1).totalText());
        assertEquals("10,000 entries", logins(10_000).totalText());
        assertEquals("10,000+ entries", logins(10_001).totalText());
        assertEquals("10,000+", logins(10_001).totalCount());
    }

    private static LoginLog.Page logins(long total) {
        return new LoginLog.Page(List.of(), false, null, List.of(), List.of(), false, null, total);
    }

    @Test
    void attributesThatAreNoListOrNoJson() {
        assertEquals(List.of(), AccountingRecords.attributes(null));
        assertEquals(List.of(), AccountingRecords.attributes(" "));
        assertEquals(List.of(new AccountingRecords.Attribute("(not readable)", "not json")),
                AccountingRecords.attributes("not json"), "shown as it is, not hidden");
        assertEquals(List.of(new AccountingRecords.Attribute("Class", "7")), AccountingRecords.attributes("{\"Class\":7}"));
        assertNull(AccountingRecords.ipv6Prefix("2001:db8::"));
        assertNull(AccountingRecords.ipv6Prefix(new io.vertx.core.json.JsonObject().put("base64", "***")));
        assertNull(AccountingRecords.ipv6Prefix(new io.vertx.core.json.JsonObject().put("base64", "AIE=")), "129 bits");
    }

    private static LoginFilter window(String window, Instant from, Instant to) {
        return new LoginFilter("", "", "", "", "", "", window, from, to, null);
    }

    @Test
    void theLoginLogsWindows() {
        Instant now = Instant.parse("2026-12-28T00:30:00Z");
        assertEquals(Instant.parse("2026-12-28T00:00:00Z"), window("today", null, null).since(now, ZoneOffset.UTC));
        assertEquals(Instant.parse("2026-12-27T05:00:00Z"), window("today", null, null).since(now, ZoneOffset.ofHours(-5)),
                "the viewer's day, not the server's");
        LoginFilter undated = window("custom", null, null);
        assertTrue(undated.customWithoutDates());
        assertEquals(now.minusSeconds(3600), undated.since(now, ZoneOffset.UTC));
        assertEquals(now, undated.until(now));
        LoginFilter dated = window("custom", AT, AT.plusSeconds(60));
        assertEquals(AT, dated.since(now, ZoneOffset.UTC));
        assertEquals(AT.plusSeconds(60), dated.until(now));
        assertEquals("in the chosen time", dated.windowText());
        assertEquals("the same time before", dated.previousText());
        assertEquals("today", window("today", null, null).windowLong());
        assertEquals("last hour", window("year", null, null).windowText(), "not a window it knows");
    }

    @Test
    void theLoginCountsAgainstTheWindowBefore() {
        LoginStatistics.Counts none = new LoginStatistics.Counts(0, 0, 0, null, 0);
        assertEquals(List.of("", "", "", ""), List.of(none.rejectedShare(), none.acceptedShare(), none.trend(),
                none.wasText("before")));
        assertEquals(0, none.rejectedPercent());
        LoginStatistics.Counts up = new LoginStatistics.Counts(100, 30, 20, "x", 3, 80);
        assertEquals("▲ 50 % on the hour before", up.trend());
        assertEquals("was 25 % before", up.wasText("before"));
        assertEquals("70.0 %", up.acceptedShare());
        assertEquals("▼ 50 % on the hour before", new LoginStatistics.Counts(100, 10, 20, "x", 3).trend());
        assertEquals("as the hour before", new LoginStatistics.Counts(100, 20, 20, "x", 3).trend());
        assertEquals("", new LoginLog.Before(0, null).lastAcceptText());
    }

    @Test
    void theOtherRejectsHints() {
        for (String reason : List.of("expired", "Auth-Type := Reject", "rejected by a rule", "realm not known here: x",
                "EAP method failed: tls")) {
            assertNotNull(LoginHints.hintFor(reason), reason);
        }
    }

    /** The reasons RADIUS servers give for a refused EAP login since 0.6.1: a hint of its own for each, and TLS's stop. */
    @Test
    void whyAnEapLoginFailedHasAHintAndIsFiledUnderTls() {
        for (String reason : List.of("client certificate revoked", "client certificate expired",
                "client certificate not valid yet", "client certificate's revocation status unknown",
                "client certificate of an unknown CA", "client certificate not accepted", "no client certificate",
                "identity is not a name of the client certificate", "server certificate refused by the device",
                "TLS handshake failed")) {
            assertNotNull(LoginHints.hintFor(reason), reason);
            assertEquals(TraceView.Stop.TLS, TraceView.Stop.of(reason), reason);
        }
        assertTrue(LoginHints.hintFor("client certificate revoked").contains("revocation list"));
        assertTrue(LoginHints.hintFor("client certificate's revocation status unknown").contains("could not tell"));
        assertTrue(LoginHints.hintFor("server certificate refused by the device").contains("on the device"));
    }

    private static EndedSessions.Ended ended(Instant started, Instant stopped, Long seconds, int cause) {
        return new EndedSessions.Ended("k", "u", null, null, "n", null, "default", started, stopped, seconds, 0, 0, cause,
                null);
    }

    @Test
    void anEndedSessionsTimes() {
        Instant stop = AT.plusSeconds(3 * 86_400);
        assertEquals(AT.plusSeconds(60), ended(AT, stop, 60L, 1).endedAt(), "its own time, not when the record arrived");
        assertEquals(stop, ended(AT, stop, null, 1).endedAt());
        assertEquals(stop, ended(null, stop, 60L, 1).endedAt());
        assertTrue(ended(null, stop, null, 1).fromToText().startsWith("– "));
        assertTrue(ended(AT, stop, null, 1).fromToText().matches("1 Dec \\d\\d:\\d\\d–4 Dec \\d\\d:\\d\\d"),
                ended(AT, stop, null, 1).fromToText());
        assertTrue(ended(AT, AT.plusSeconds(60), null, 1).fromToText().matches("1 Dec \\d\\d:\\d\\d–\\d\\d:\\d\\d"));
        assertTrue(ended(AT, stop, null, VirtualServerAccounting.IDLE_TIMEOUT).fromToText().contains(" – last seen "));
        assertEquals(Sessions.duration(Duration.ZERO), ended(null, stop, null, 1).timeText());
        assertEquals(Sessions.duration(Duration.ZERO), ended(stop, AT, null, 1).timeText(), "never negative");
    }
}
