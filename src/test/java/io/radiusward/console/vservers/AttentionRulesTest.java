/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.vservers.Attention.Severity;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What the Overview calls critical, a warning or a note, and what it leaves out. */
class AttentionRulesTest {

    static final Instant NOW = Instant.now();

    private static Realms.Home home(int server, boolean alive, long millis, boolean drained) {
        return new Realms.Home(server, "10.0.0.9:1812", "10.0.0.9", 1812, "udp", false, false, alive, millis, NOW,
                Map.of("accepted", 5L), drained);
    }

    private static List<Attention> homes(Realms.Home... byServer) {
        Realms.HomeRow row = new Realms.HomeRow("10.0.0.9:1812", "10.0.0.9", 1812, "udp", "", false, 0,
                List.of(byServer), List.of());
        return AttentionRules.homeServers(new Realms.Page(List.of(), List.of(row), List.of(), List.of(), null, null,
                NOW));
    }

    @Test
    void aHomeServerDeadOnOneServerOnlyNamesThatServer() {
        assertEquals(List.of(), homes(home(1, true, 4, false), home(2, true, 4, false)));
        Attention one = homes(home(1, true, 4, false), home(2, false, -1, false)).getFirst();
        assertEquals(Severity.BAD, one.severity());
        assertEquals("server 2 gets no answer from home server 10.0.0.9:1812", one.title());
        assertTrue(one.detail().contains("firewall"));
        Attention all = homes(home(1, false, -1, false), home(2, false, -1, false)).getFirst();
        assertEquals("Home server 10.0.0.9:1812 does not answer", all.title());
    }

    @Test
    void aDrainedHomeServerIsANoteAndASlowOneAWarning() {
        assertEquals(Severity.INFO, homes(home(1, false, -1, true)).getFirst().severity());
        Attention slow = homes(home(1, true, 480, false)).getFirst();
        assertEquals(Severity.WARN, slow.severity());
        assertTrue(slow.detail().startsWith("480 ms"));
    }

    private static NasClients.Entry nas(String name, String source, Map<String, String> settings, boolean applied,
            NasClients.Activity activity) {
        return new NasClients.Entry(name, source, "default", settings, Set.of("secret"), 1, applied,
                applied ? null : "nas." + name + ".address is taken", activity);
    }

    private static final Map<String, String> REQUIRED = Map.of("address", "10.0.0.1",
            "access.message-authenticator", "required");

    @Test
    void nasClientsAreNamedByWhatIsWrongWithThem() {
        NasClients.Activity silent = new NasClients.Activity(true, 5, 0, 5, 0, NOW.minusSeconds(7200), "10.0.0.1");
        List<Attention> found = AttentionRules.nasClients(List.of(
                nas("fine", "database", REQUIRED, true, NasClients.Activity.UNKNOWN),
                nas("taken", "database", REQUIRED, false, NasClients.Activity.UNKNOWN),
                nas("quiet", "database", REQUIRED, true, silent)), List.of(), NOW);
        assertEquals(List.of("1 NAS client stored, but not applied", "quiet has been silent for 2 hours"),
                found.stream().map(Attention::title).toList());
        assertEquals("/nas?selected=taken", found.getFirst().href());
    }

    @Test
    void silentClientsAreNamedWithTheirTimeAndARangeIsNoDevice() {
        NasClients.Activity five = new NasClients.Activity(true, 5, 0, 5, 0, NOW.minusSeconds(5 * 86_400), "10.0.0.1");
        NasClients.Activity seven = new NasClients.Activity(true, 5, 0, 5, 0, NOW.minusSeconds(7 * 86_400), "10.0.0.2");
        NasClients.Entry range = nas("vs-catch-all", "catch-all", REQUIRED, true, seven);
        List<Attention> two = AttentionRules.nasClients(List.of(nas("a", "database", REQUIRED, true, five),
                nas("b", "database", REQUIRED, true, seven), range), List.of(), NOW);
        assertEquals("2 NAS clients are silent, the longest for 7 days", two.getFirst().title());
        assertEquals("b (7 days), a (5 days) · without 1 quiet catch-all range", two.getFirst().detail());
        assertEquals(List.of(), AttentionRules.nasClients(List.of(range), List.of(), NOW));
    }

    private static Overview.Now now(String name, boolean asked, long sessions) {
        return new Overview.Now(name, "0.0", asked, sessions);
    }

    @Test
    void theBusiestServersComeFirstAndTheQuietAreCounted() {
        Overview.Reading r = new Overview.Reading(NOW, List.of(), List.of(), 3, "1.0", List.of(now("a", false, 0),
                now("b", false, 3), now("c", true, 0), now("d", false, 0), now("e", false, 0)), false, List.of());
        LoginBreakdown logins = new LoginBreakdown(LoginBreakdown.NONE.counts(), List.of(), List.of(), 0,
                LoginBreakdown.NONE.strip(), Map.of("d", new LoginBreakdown.OfServer(20, 5)));
        Overview.Servers s = Overview.servers(r, logins);
        assertEquals(List.of("d", "b", "c"), s.rows().stream().map(x -> x.now().name()).toList());
        assertEquals(1, s.withLogins());
        assertEquals(2, s.quiet());
        assertTrue(s.rows().getFirst().logins().high());
    }

    @Test
    void homeServersSayHowManyAnswer() {
        Realms.HomeRow up = new Realms.HomeRow("a", "a", 1, "udp", "", false, 0, List.of(home(1, true, 3, false)), List.of());
        Realms.HomeRow down = new Realms.HomeRow("b", "b", 1, "udp", "", false, 0, List.of(home(1, false, 3, false)), List.of());
        Realms.HomeRow out = new Realms.HomeRow("c", "c", 1, "udp", "", false, 0, List.of(home(1, false, 3, true)), List.of());
        assertEquals(new Overview.Part("Home servers", "/realms", "ok", "1 of 1"), Overview.homeServers(List.of(up)));
        assertEquals(new Overview.Part("Home servers", "/realms", "bad", "1 of 3, 1 drained"),
                Overview.homeServers(List.of(up, down, out)));
    }

    @Test
    void aClientOfTheFileIsShownWithItsLinesAndOneOfTheDatabaseWithAButton() {
        Map<String, String> open = Map.of("address", "10.0.0.1", "access.message-authenticator", "optional");
        List<Attention> found = AttentionRules.nasClients(List.of(
                nas("old-ap", "file", open, true, NasClients.Activity.UNKNOWN),
                nas("new-ap", "database", open, true, NasClients.Activity.UNKNOWN)), List.of(), NOW);
        assertEquals(2, found.size());
        Attention file = found.getFirst();
        assertTrue(file.how().startsWith("nas.old-ap.access.message-authenticator = required\n"), file.how());
        assertNull(file.button(true));
        assertEquals("Require it", found.getLast().button(true));
        assertEquals("See NAS clients", found.getLast().button(false));
    }

    @Test
    void onlyUnknownAddressesOfTheLastHourCountAndEachOnce() {
        List<NasClients.Unknown> all = List.of(
                new NasClients.Unknown("10.9.0.1", "default", "login", 4, NOW.minusSeconds(60), ""),
                new NasClients.Unknown("10.9.0.1", "default", "accounting", 4, NOW.minusSeconds(60), ""),
                new NasClients.Unknown("10.9.0.2", "default", "login", 4, NOW.minusSeconds(4000), ""));
        List<Attention> found = AttentionRules.nasClients(List.of(), all, NOW);
        assertEquals("Requests from an unknown address in the last hour", found.getFirst().title());
        assertTrue(found.getFirst().detail().startsWith("10.9.0.1 ·"));
        assertEquals(List.of(), AttentionRules.nasClients(List.of(), all.subList(2, 3), NOW));
    }

    @Test
    void lostStopsCountFromATenthOfEnoughSessions() {
        assertEquals(List.of(), AttentionRules.lostStops(List.of(new AttentionRules.LostStops("few", 19, 19),
                new AttentionRules.LostStops("good", 100, 9))));
        List<Attention> found = AttentionRules.lostStops(List.of(new AttentionRules.LostStops("a&b", 100, 10),
                new AttentionRules.LostStops("bad", 20, 10)));
        assertEquals(List.of(Severity.WARN, Severity.BAD), found.stream().map(Attention::severity).toList());
        assertEquals("/accounting/sessions?how=idle&nas=a%26b", found.getFirst().href());
    }

    private static Severity sink(boolean required, boolean detached, boolean resync, long behind, boolean caughtUp) {
        return AttentionRules.sinkSeverity(new SinkHealth.Sink("pg", required, detached, resync, behind, caughtUp, true));
    }

    @Test
    void aSinkALittleBehindIsNoProblem() {
        assertNull(sink(true, false, false, 0, true));
        assertNull(sink(true, false, false, AttentionRules.BEHIND_BYTES - 1, false));
        assertEquals(Severity.BAD, sink(true, false, false, AttentionRules.BEHIND_BYTES, false));
        assertEquals(Severity.WARN, sink(false, false, false, AttentionRules.BEHIND_BYTES, false));
        assertEquals(Severity.BAD, sink(false, true, false, 0, false));
        assertEquals(Severity.INFO, sink(true, false, true, AttentionRules.BEHIND_BYTES, false));
    }

    @Test
    void aClusterThatDoesNotAnswerIsCritical() {
        List<Attention> found = AttentionRules.sinks(new SinkHealth.Health(List.of(), SinkHealth.NO_CLUSTER, List.of(),
                null));
        assertEquals(Severity.BAD, found.getFirst().severity());
        assertEquals(List.of(), AttentionRules.sinks(new SinkHealth.Health(List.of(), "another", List.of(), null)));
    }

    private static Tacacs.Server rules(int id, String sha, String refused) {
        return new Tacacs.Server(id, id == 1, false, NOW, true, "/etc/rules", 3, sha, NOW, refused, null, 0, "n");
    }

    @Test
    void differentRulesAreNamedOnceAndNotNextToTheServerThatRefusedThem() {
        List<Tacacs.Server> two = List.of(rules(1, "aa", null), rules(2, "bb", null));
        assertEquals(1, AttentionRules.tacacs(new Tacacs.Page(two, false, true, null, NOW)).size());
        assertEquals(List.of(), AttentionRules.tacacs(new Tacacs.Page(two, null, null, "no answer", NOW)));
        List<Tacacs.Server> refusing = List.of(rules(1, "aa", null), rules(2, "bb", "line 7"));
        assertEquals(List.of("server 2 refused the changed TACACS+ rules"),
                AttentionRules.tacacs(new Tacacs.Page(refusing, false, true, null, NOW)).stream()
                        .map(Attention::title).toList());
    }

    private static Attention some(Severity s, int i) {
        return Attention.see(s, s + " " + i, "", "/", "See");
    }

    private static Overview.Reading reading(int bad, int warnings) {
        List<Attention> all = new ArrayList<>();
        for (int i = 0; i < bad; i++) {
            all.add(some(Severity.BAD, i));
        }
        for (int i = 0; i < warnings; i++) {
            all.add(some(Severity.WARN, i));
        }
        return new Overview.Reading(NOW, all, List.of(), 0, "—", List.of(), false, List.of());
    }

    @Test
    void sixAreShownEveryCriticalOneAlwaysAndNeverASingleOneFolded() {
        assertEquals(6, reading(1, 9).first().size());
        assertEquals(4, reading(1, 9).more().size());
        assertEquals(9, reading(9, 3).first().size());
        assertTrue(reading(9, 3).more().stream().noneMatch(a -> a.severity() == Severity.BAD));
        assertTrue(reading(1, 6).more().isEmpty());
        assertTrue(reading(0, 0).first().isEmpty());
    }

    @Test
    void longListsOfNamesAreCut() {
        assertEquals("a, b, c, d", AttentionRules.some(List.of("a", "b", "c", "d")));
        assertEquals("a, b, c and 2 more", AttentionRules.some(List.of("a", "b", "c", "d", "e")));
        assertFalse(AttentionRules.some(List.of("a")).contains(","));
    }
}
