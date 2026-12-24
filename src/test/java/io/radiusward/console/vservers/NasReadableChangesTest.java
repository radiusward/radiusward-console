/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** A NAS client's changes in the pages' words, for the audit log and "What changes when you save". */
class NasReadableChangesTest {

    @Test
    void switchesDefaultsAndChoicesInWords() {
        Map<String, String> changes = NasClients.readableChanges(
                Map.of("address", "10.0.9.94", "virtual-server", "rv-e2e"),
                Map.of("address", "10.0.9.95", "virtual-server", "rv-e2e", "radsec", "true", "identity", "nas-identifier",
                        "message-authenticator", "required", "vendor", "aruba", "idle.timeout", "15m"));
        assertEquals("added", changes.get(VirtualServerForm.words("radsec")), "not none → true: " + changes);
        assertEquals("address → NAS-Identifier", changes.get(VirtualServerForm.words("identity")));
        assertEquals("optional → required", changes.get(VirtualServerForm.words("message-authenticator")));
        assertEquals("default → aruba", changes.get(VirtualServerForm.words("vendor")));
        assertEquals("the cluster's → 15m", changes.get(VirtualServerForm.words("idle.timeout")));
        assertEquals("10.0.9.94 → 10.0.9.95", changes.get(VirtualServerForm.words("address")));
        assertEquals(Map.of(VirtualServerForm.words("udp"), "removed"), NasClients.readableChanges(
                Map.of("address", "10.0.0.1"), Map.of("address", "10.0.0.1", "udp", "false")),
                "UDP is on from an address unless switched off");
    }

    private static final NasClientForm.Offer ALL = new NasClientForm.Offer(true, true, true, true, true, true);

    /** A certificate-only client has no UDP: it opens without it ticked, and an address then adds it. */
    @Test
    void aCertificateOnlyClientHasNoUdpUntilItHasAnAddress() {
        Map<String, String> dtlsOnly = Map.of("dtls", "true", "dtls.identity", "ap-7.example.org", "virtual-server", "rv-e2e");
        assertEquals(false, NasClientForm.of("rv-nas-test", dtlsOnly, java.util.Set.of()).udp(), "DTLS only: UDP not ticked");
        Map<String, String> withAddress = new java.util.HashMap<>(dtlsOnly);
        withAddress.put("address", "10.0.9.94");
        assertEquals("added", NasClients.readableChanges(dtlsOnly, withAddress).get(VirtualServerForm.words("udp")),
                "an address brings RADIUS over UDP: said so, not only \"shared secret made\"");
        assertEquals(true, NasClientForm.of("x", withAddress, java.util.Set.of()).udp());
    }

    /** A TACACS+-only client: its new key is made, the checkbox says so, the device is not told of RADIUS. */
    @Test
    void aTacacsOnlyClientGetsANewKey() {
        Map<String, String> plain = Map.of("address", "10.0.9.96", "udp", "false", "virtual-server", "rv-all");
        NasClientForm kept = NasClientForm.of("rv-nas-tac", plain, java.util.Set.of("tacacs.key"));
        assertEquals("plain", kept.tacacs());
        assertTrue(kept.usesTacacsKey() && !kept.usesSharedSecret(ALL), "a key to make anew, no shared secret");
        NasClientForm renew = new NasClientForm(kept.name(), kept.address(), kept.vendor(), kept.tacacs(), kept.radsec(),
                kept.radsecIdentity(), kept.dtls(), kept.dtlsIdentity(), kept.tcp(), kept.tacacsIdentity(), kept.udp(),
                kept.accessMessageAuthenticator(), kept.messageAuthenticator(), kept.identity(), kept.idleTimeout(), false, true);
        assertEquals(java.util.List.of("tacacs.key"), renew.generate(false, java.util.Set.of("tacacs.key"), ALL),
                "ticked: a new key, not nothing");
        assertEquals(java.util.List.of(), kept.generate(false, java.util.Set.of("tacacs.key"), ALL), "unticked: kept");
    }

    /** A client with both a shared secret and a TACACS+ key gets a new one of either kind alone. */
    @Test
    void eachBoxMakesItsOwnKind() {
        Map<String, String> both = Map.of("address", "10.0.9.94", "tcp", "true", "virtual-server", "rv-all");
        java.util.Set<String> has = java.util.Set.of("secret", "tacacs.key");
        NasClientForm f = NasClientForm.of("rv-nas-test", both, has);
        NasClientForm plain = new NasClientForm(f.name(), f.address(), f.vendor(), "plain", f.radsec(), f.radsecIdentity(),
                f.dtls(), f.dtlsIdentity(), f.tcp(), f.tacacsIdentity(), f.udp(), f.accessMessageAuthenticator(),
                f.messageAuthenticator(), f.identity(), f.idleTimeout(), true, false);
        assertEquals(java.util.List.of("secret"), plain.generate(false, has, ALL), "the shared secret alone");
        NasClientForm key = new NasClientForm(f.name(), f.address(), f.vendor(), "plain", f.radsec(), f.radsecIdentity(),
                f.dtls(), f.dtlsIdentity(), f.tcp(), f.tacacsIdentity(), f.udp(), f.accessMessageAuthenticator(),
                f.messageAuthenticator(), f.identity(), f.idleTimeout(), false, true);
        assertEquals(java.util.List.of("tacacs.key"), key.generate(false, has, ALL), "the TACACS+ key alone");
    }
}
