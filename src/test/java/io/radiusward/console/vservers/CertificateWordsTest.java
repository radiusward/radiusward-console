/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Certificates in words: their expiry, key and uses, how the servers stand with them, and revocation. */
class CertificateWordsTest {

    private static final long HOUR = 3600;

    private static Certificates.Cert cert(String sha, long hoursLeft, String keyType, int bits, List<String> uses) {
        Instant now = Instant.now();
        return new Certificates.Cert("CN=radius.example, O=X", "CN=Issuing CA", List.of("DNS:radius.example"), keyType,
                bits, false, uses, "1", sha, now.minusSeconds(24 * HOUR), now.plusSeconds(hoursLeft * HOUR + 60));
    }

    private static Certificates.Cert expiring(long hoursLeft) {
        return cert("AA", hoursLeft, "EC", 256, List.of());
    }

    @Test
    void expiryIsCountedInWholeDays() {
        Map.of(5 * 24L, "5 days left", 24L, "1 day left", 3L, "expires today", -3L, "expired yesterday", -72L,
                "expired 3 days ago", 90 * 24L, "90 days")
                .forEach((hours, text) -> assertEquals(text, expiring(hours).validText(), hours + " h"));
        assertEquals("bad", expiring(14 * 24).tone());
        assertEquals("warn", expiring(15 * 24).tone());
        assertEquals("warn", expiring(30 * 24).tone());
        assertEquals("ok", expiring(31 * 24).tone());
        assertTrue(expiring(500 * 24).overApple() && !expiring(100 * 24).overApple());
    }

    @Test
    void keysAndUsesReadAsPeopleSayThem() {
        assertEquals("ECDSA P-256", expiring(1).keyText());
        Certificates.Cert weak = cert("AA", 1, "RSA", 1024, List.of("1.3.6.1.5.5.7.3.2", "1.2.3"));
        assertEquals("RSA 1024", weak.keyText());
        assertTrue(weak.weakKey() && !cert("AA", 1, "RSA", 2048, List.of()).weakKey() && !expiring(1).weakKey());
        assertEquals("Ed25519", cert("AA", 1, "Ed25519", 0, List.of()).keyText());
        assertEquals("XYZ 512", cert("AA", 1, "XYZ", 512, List.of()).keyText());
        assertTrue(weak.usesText().endsWith(", 1.2.3"), "one without a name by its number: " + weak.usesText());
        assertFalse(weak.serverAuth(), "for clients only");
        assertTrue(expiring(1).serverAuth(), "no list allows every use");
        assertTrue(cert("AA", 1, "EC", 256, List.of("2.5.29.37.0")).serverAuth(), "any extended key use");
        assertEquals("AA", expiring(1).shortSha256());
        assertEquals("a name without CN", Certificates.commonName("a name without CN"));
        assertEquals("\"X, Y\"", Certificates.commonName("O=\"A, CN=no\", CN=\"X, Y\""), "a comma inside quotes");
    }

    private static Certificates.Context context(int server, String sha, String error, String revocation, boolean soft,
            String ocsp, Instant crlNext) {
        return new Certificates.Context(server, "eap", "eap", "default", "db:radius", "", null, revocation, soft, ocsp,
                crlNext, null, 0, 0, error, null, sha == null ? List.of() : List.of(cert(sha, 900, "EC", 256, List.of())),
                List.of());
    }

    private static Certificates.Context serving(int server, String sha, String error) {
        return context(server, sha, error, "none", false, null, null);
    }

    private static Certificates.Server server(int id, boolean stale) {
        return new Certificates.Server(id, id == 1, stale, null, List.of());
    }

    private static Certificates.State state(List<Certificates.Server> servers, Certificates.Context... contexts) {
        Certificates.Stored stored = new Certificates.Stored("radius", "server", 1, null, "", List.of(), List.of(), true,
                List.of(cert("AA", 900, "EC", 256, List.of())), List.of(), List.of());
        return Certificates.state(new Certificates.ServerRow("db:radius", stored, stored.certificates(),
                List.of(contexts), servers, Instant.now(), Set.of(), List.of()));
    }

    @Test
    void howItStandsOnTheServersIsSaidOnceAndTheWorstFirst() {
        List<Certificates.Server> two = List.of(server(1, false), server(2, false));
        assertEquals("not in use", state(two).text());
        assertEquals("loaded", state(List.of(server(1, false)), serving(1, "AA", null)).text());
        assertEquals("on this RADIUS server", state(List.of(server(1, false)), serving(1, "AA", null)).detail());
        assertEquals("same on all 2", state(two, serving(1, "AA", null), serving(2, "AA", null)).text());
        Certificates.State differs = state(two, serving(1, "AA", null), serving(2, "BB", null));
        assertEquals("warn differs server 2 serves another one", differs.tone() + " " + differs.text() + " " + differs.detail());
        assertEquals("server 1, server 2 serve another one",
                state(two, serving(1, "BB", null), serving(2, null, null)).detail(), "one that loaded none differs too");
        assertEquals("server 1, server 2 still serve the previous one",
                state(two, serving(1, "BB", "x"), serving(2, "BB", "x")).detail(), "a failed renewal before a difference");
        Certificates.State silent = state(List.of(server(1, false), server(2, true)), serving(1, "AA", null),
                serving(2, "BB", "x"));
        assertEquals("ok", silent.tone(), "what a silent server said last is not held against it");
        assertTrue(silent.detail().endsWith("; server 2 not heard from"), silent.detail());
    }

    private static Certificates.CaRow ca(Certificates.Context... contexts) {
        return new Certificates.CaRow("/etc/tls/ca.pem", null, List.of(), List.of(contexts), List.of());
    }

    @Test
    void revocationSaysWhereItAsksAndWhatHappensWithoutAnAnswer() {
        assertEquals("", ca().revocationText() + ca().failText() + ca().revocationTone());
        assertFalse(ca().hardFail());
        Certificates.CaRow none = ca(context(1, null, null, "none", false, null, null));
        assertEquals("not checked", none.revocationText() + none.failText());
        assertFalse(none.hardFail());
        Certificates.CaRow crl = ca(context(1, null, null, "crl", false, null, null));
        assertEquals("CRL", crl.revocationText());
        assertTrue(crl.hardFail() && crl.failText().contains("logins refused"));
        assertEquals("", crl.revocationTone(), "its next update is not known");
        Certificates.CaRow soft = ca(context(1, null, null, "ocsp", true, null, null));
        assertEquals("OCSP from each certificate's responder", soft.revocationText());
        assertTrue(!soft.hardFail() && soft.failText().contains("logins go on"));
        assertEquals("OCSP · http://ocsp", ca(context(1, null, null, "ocsp", true, "http://ocsp", null)).revocationText());
        Map.of(-1L, "bad", 5L, "warn", 48L, "").forEach((hours, tone) -> assertEquals(tone, ca(context(1, null, null,
                "crl", false, null, Instant.now().plusSeconds(hours * HOUR + 60))).revocationTone(), hours + " h"));
    }

    @Test
    void aCaWithoutCertificatesReadStillHasAName() {
        assertEquals("ca.pem", ca().title());
        assertEquals("", ca().issuer());
        assertNull(ca().first());
        assertEquals("file", ca().keptIn());
        Certificates.Cert one = cert("AA", 1, "EC", 256, List.of());
        Certificates.CaRow two = new Certificates.CaRow("/ca.pem", null, List.of(one, one), List.of(), List.of());
        assertEquals("radius.example and 1 more", two.title());
        assertEquals("issued by Issuing CA", two.issuer());
    }

    @Test
    void manyInheritingVirtualServersAreCounted() {
        assertEquals("", Certificates.inheritedWords(List.of()));
        assertEquals("a, b, c", Certificates.inheritedWords(List.of("a", "b", "c")));
        assertEquals("a, b and 2 more", Certificates.inheritedWords(List.of("a", "b", "c", "d")));
        assertEquals("other", Certificates.devices("other"));
        assertEquals("TACACS+ over TLS devices", Certificates.devices("tacacs"));
    }
}
