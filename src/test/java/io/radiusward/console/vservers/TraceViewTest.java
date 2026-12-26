/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How far a traced login got, from the servers' own steps, and its rounds folded. */
class TraceViewTest {

    static Traces.Kept round(int round, String decision, String... steps) {
        List<Traces.Step> list = new java.util.ArrayList<>();
        for (int i = 0; i < steps.length; i += 2) {
            list.add(new Traces.Step(steps[i], steps[i + 1]));
        }
        return new Traces.Kept(round, Instant.EPOCH, 1, "default", "alice", "3c:22:fb:91:0e:4a", "ap-hall-03", decision,
                100, null, list, null, "e1", round, "radius", "t1");
    }

    private static final String FOUND = "user found in store local";

    private static List<String> path(TraceView v) {
        return v.path().stream().map(l -> l.state() + " " + l.stageText() + ": " + l.text()).toList();
    }

    @Test
    void aFailedHandshakeStopsThereAndTheRoundsThatOnlyWaitedAreOne() {
        TraceView v = TraceView.of(List.of(
                round(1, "Access-Challenge", "request", "request: …", "store", FOUND, "eap",
                        "EAP identity alice: a new conversation, PEAP offered first", "eap",
                        "EAP round 1 of PEAP: 1 byte to the device, waiting for its answer", "reply", "reply: …"),
                round(2, "Access-Challenge", "store", FOUND, "eap",
                        "EAP Nak: the device does not do PEAP and asks for EAP-TLS; EAP-TLS started"),
                round(3, "Access-Challenge", "store", FOUND, "eap", "EAP round 3 of EAP-TLS: 1 byte to the device"),
                round(4, "Access-Challenge", "store", FOUND, "eap", "EAP round 4 of EAP-TLS: 1029 bytes to the device"),
                round(5, "Access-Challenge", "store", FOUND, "eap", "EAP round 5 of EAP-TLS: 888 bytes to the device"),
                round(6, "Access-Reject", "store", FOUND, "decision",
                        "TLS handshake failed: (certificate_required) Empty client certificate chain", "decision",
                        "EAP method failed", "reply", "reply: EAP-Message = <4 bytes>")));
        assertEquals("TLS handshake", v.stopped());
        assertEquals(List.of(
                "ok Request: from ap-hall-03, device 3c:22:fb:91:0e:4a",
                "ok Store: user found in store local",
                "ok EAP: EAP identity alice: a new conversation, PEAP offered first; EAP Nak: the device does not do PEAP"
                        + " and asks for EAP-TLS; EAP-TLS started",
                "bad TLS handshake: TLS handshake failed: (certificate_required) Empty client certificate chain (round 6)",
                "bad Decision: Access-Reject"), path(v));
        assertEquals(List.of("Round 1", "Round 2", "Rounds 3–5", "Round 6"),
                v.rounds().stream().map(TraceView.Round::label).toList());
        assertNull(v.rounds().get(2).title(), "it only waited");
        assertEquals(6, v.rounds().get(2).steps().size(), "no step lost");
        assertEquals("300 µs", v.rounds().get(2).tookText());
        assertEquals(List.of(false, false, false, true), v.rounds().stream().map(TraceView.Round::open).toList());
        assertEquals(true, v.rounds().getLast().bad());
    }

    @Test
    void anAcceptedLoginAndOneGoingOn() {
        TraceView v = TraceView.of(List.of(round(1, "Access-Accept", "store", FOUND, "group", "group applies: staff",
                "group", "group applies: vpn", "check", "Auth-Type: PAP")));
        assertNull(v.why());
        assertNull(v.stopped());
        assertEquals(List.of("ok Request: from ap-hall-03, device 3c:22:fb:91:0e:4a", "ok Store: " + FOUND,
                "ok Groups: group applies: staff; group applies: vpn", "ok Checks: Auth-Type: PAP",
                "ok Decision: Access-Accept"), path(v));
        TraceView on = TraceView.of(List.of(round(1, "Access-Challenge", "eap", "EAP round 1 of PEAP: …")));
        assertEquals("off Decision: none yet: the server waits for the device's next answer", path(on).getLast());
    }

    @Test
    void everyReasonGoesToItsStepAndAnUnknownOneToTheDecision() {
        for (String[] c : new String[][] {
            {"Store", "user not in any store: bob"},
            {"Store", "identity stores unavailable (down): ERROR, so the device goes on to its next authorization method"},
            {"Password", "wrong password"},
            {"Password", "CHAP not allowed for the user's store"},
            {"Password", "no cleartext password stored, which CHAP needs"},
            {"Password", "TOTP code already used"},
            {"TLS handshake", "TLS could not begin: x"},
            {"EAP", "EAP: PEAP took more than 40 rounds (auth.eap.max.rounds)"},
            {"Checks", "outside Login-Time Wk0800-1800"},
            {"Checks", "Auth-Type := Reject in group blocked"},
            {"Pools", "no such pool: vpn"},
            {"Rule", "denied by show-only of line 15, pattern .*"},
            {"Rule", "rule: none of the TACACS+ rules matches dave on sw-3"}
        }) {
            assertEquals(c[0], TraceView.of(List.of(round(1, "Access-Reject", "decision", c[1]))).stopped(), c[1]);
        }
        TraceView unknown = TraceView.of(List.of(round(1, "Access-Reject", "decision", "something new")));
        assertNull(unknown.stopped());
        assertEquals("bad Decision: Access-Reject: something new", path(unknown).getLast());
    }

    @Test
    void anAbandonedConversationAndARejectWithoutAReasonOfItsOwn() {
        TraceView gone = TraceView.of(List.of(round(1, "Access-Challenge", "eap", "EAP round 1 of PEAP: …"),
                round(2, "abandoned", "eap", "EAP abandoned in the TLS handshake (did the device trust the server"
                        + " certificate?); the device's last answer was 30 s before")));
        assertEquals("TLS handshake", gone.stopped());
        assertEquals("bad Decision: abandoned", path(gone).getLast());
        TraceView plain = TraceView.of(List.of(round(1, "Access-Reject", "store", FOUND, "check",
                "credentials or method rejected")));
        assertEquals("credentials or method rejected", plain.why());
        assertEquals(List.of("ok Request: from ap-hall-03, device 3c:22:fb:91:0e:4a", "ok Store: " + FOUND,
                "bad Checks: credentials or method rejected", "bad Decision: Access-Reject"), path(plain));
    }
}
