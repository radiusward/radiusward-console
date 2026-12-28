/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What the NAS client form refuses by itself, and the device's side it writes, transport by transport. */
class NasClientFormTest {

    private static final NasClientForm.Offer ALL = new NasClientForm.Offer(true, true, true, true, true, true);
    private static final NasClientForm.Offer UDP = new NasClientForm.Offer(true, false, false, false, false, false);
    private static final NasClientForm.Offer NO_UDP = new NasClientForm.Offer(false, true, true, true, true, true);

    /** A form of {@code address} with {@code on}: udp, radsec, dtls, tcp, tls, plain, or a name its certificate carries. */
    private static NasClientForm named(String address, String vendor, String certificate, String... on) {
        Set<String> t = Set.of(on);
        return new NasClientForm("sw-1", address, vendor, t.contains("tls") ? "tls" : t.contains("plain") ? "plain" : "off",
                t.contains("radsec"), certificate, t.contains("dtls"), certificate, t.contains("tcp"), certificate,
                t.contains("udp"), "required", "", "", "", false, false);
    }

    private static NasClientForm form(String address, String... on) {
        return named(address, "", "", on);
    }

    private static List<String> refused(NasClientForm f, NasClientForm.Offer offer) {
        return f.check(false, offer).stream().map(VirtualServerForm.Problem::message).toList();
    }

    @Test
    void aTransportTheVirtualServerHasNotIsRefused() {
        for (String t : List.of("radsec", "dtls", "tcp", "tls", "plain")) {
            assertEquals(List.of("a transport its virtual server does not listen on"), refused(form("10.0.0.9", "udp", t), UDP), t);
            assertEquals(List.of(), refused(form("10.0.0.9", "udp", t), ALL), t);
            assertEquals(List.of(), refused(form("10.0.0.9", t), NO_UDP), t + " alone is enough");
        }
    }

    @Test
    void withoutAnyTransportItSaysWhichToTick() {
        assertEquals(List.of("without RADIUS over UDP: tick another transport it uses"), refused(form("10.0.0.9"), ALL));
        assertEquals(List.of("its virtual server has no UDP: tick a transport it listens on"),
                refused(form("10.0.0.9", "udp"), NO_UDP));
    }

    @Test
    void anAddressIsNeededUnlessItsCertificateNamesTheDevice() {
        assertEquals(List.of("required: every transport of its virtual server comes from an address"),
                refused(form("", "udp"), UDP));
        assertEquals(List.of("required, unless it is known by its certificate alone (RadSec, DTLS or TACACS+ over TLS"
                + " with a certificate name)"), refused(form("", "radsec"), ALL), "no name in its certificate");
        for (String t : List.of("radsec", "dtls", "tls")) {
            assertEquals(List.of(), refused(named("", "", "sw-1.example.org", t), ALL), t);
            List<String> withUdp = refused(named("", "", "sw-1.example.org", t, "udp"), ALL);
            assertEquals(1, withUdp.size());
            assertTrue(withUdp.getFirst().startsWith("RADIUS over UDP comes from an address"), withUdp.toString());
            assertEquals(List.of(), refused(named("", "", "sw-1.example.org", t, "udp"), NO_UDP), "no UDP there to use");
        }
    }

    @Test
    void everyAddressNeedsAWayToTellTheDevicesApart() {
        for (String every : List.of("0.0.0.0/0", "::/0")) {
            for (String identity : List.of("", "source-ip", "called-station-id")) {
                NasClientForm f = new NasClientForm("sw-1", every, "", "off", false, "", false, "", false, "", true, "", "",
                        identity, "", false, false);
                assertEquals(!identity.equals("called-station-id"), refused(f, ALL).equals(List.of(
                        "every address: choose below how each device behind it is recognised")), every + " " + identity);
            }
        }
    }

    @Test
    void aRefusalOfTheServersIsShownAtItsField() {
        Map<String, String> fields = Map.ofEntries(Map.entry("name", "name"), Map.entry("vendor", "vendor"),
                Map.entry("radsec.identity", "radsecIdentity"), Map.entry("dtls.identity", "dtlsIdentity"),
                Map.entry("dtls", "transports"), Map.entry("tcp", "transports"), Map.entry("radsec", "transports"),
                Map.entry("access.message-authenticator", "accessMessageAuthenticator"),
                Map.entry("message-authenticator", "messageAuthenticator"), Map.entry("identity", "identity"),
                Map.entry("idle.timeout", "idleTimeout"), Map.entry("tacacs.identity", "tacacsIdentity"),
                Map.entry("tacacs", "tacacs"), Map.entry("secrets.tacacs.key", "tacacs"));
        fields.forEach((setting, field) -> assertEquals(field, NasClientForm.fieldOf(setting), setting));
    }

    private static VirtualServers.VirtualServer server(String host, boolean named) {
        List<VirtualServers.Port> ports = new ArrayList<>();
        String[][] all = {{"auth", "udp", "1812"}, {"accounting", "udp", "1813"}, {"radsec", "tls", "2083"},
            {"dtls", "dtls", "2084"}, {"auth", "tcp", "1912"}, {"accounting", "tcp", "1913"}, {"tacacs", "tls", "300"},
            {"tacacs", "tcp", "49"}};
        for (String[] p : all) {
            ports.add(new VirtualServers.Port(p[0], p[1], Integer.parseInt(p[2]), "listening", 0, 0, null, 0,
                    named ? List.of("CN=Dev CA") : List.of()));
        }
        return new VirtualServers.VirtualServer("rv", "database", host, ports, 0, List.of(), true, List.of(), "none",
                List.of(), 1, Map.of(), null, null, List.of(), true, "", List.of(), 0, 0, null, List.of());
    }

    private static String device(NasClientForm f, boolean named) {
        return DeviceSnippet.of(server("192.0.2.5", named), f);
    }

    @Test
    void theDevicesSideNamesEachTransportsPortAndCertificate() {
        String all = device(named("10.0.0.9", "", "sw-1.example.org", "udp", "radsec", "dtls", "tcp", "tls"), true);
        for (String line : List.of("RADIUS server:       192.0.2.5\n", "authentication port: 1812\n", "accounting port:     1813\n",
                "RadSec:              port 2083, TLS, shared secret radsec (RFC 6614)\n",
                "RADIUS over DTLS:    port 2084, shared secret radius/dtls (RFC 7360)\n", "carrying sw-1.example.org\n",
                "RADIUS over TCP:     ports 1912/1913 (not encrypted)\n", "Message-Authenticator: send it",
                "TACACS+:             port 300, TLS; device certificate signed by ", "interim updates:     every 5 minutes")) {
            assertTrue(all.contains(line), line + " in\n" + all);
        }
        assertTrue(device(form("10.0.0.9", "radsec"), false).contains("signed by the servers' RadSec CA (radsec.ca)\n"));
        String alone = device(named("", "", "sw-1.example.org", "dtls"), true);
        assertTrue(alone.contains("none of its own: known by its certificate alone"), alone);
        assertFalse(alone.contains("Message-Authenticator"), alone);
    }

    @Test
    void tacacsAloneSaysNothingOfRadius() {
        String plain = device(form("10.0.0.9", "plain"), true);
        assertTrue(plain.startsWith("TACACS+ server:      192.0.2.5\nTACACS+:             port 49, key <"), plain);
        assertFalse(plain.contains("interim") || plain.contains("RADIUS"), plain);
    }

    @Test
    void aCiscoSwitchGetsItsOwnCommands() {
        String all = device(named("10.0.0.9", "cisco", "sw-1.example.org", "udp", "radsec", "tcp", "tls"), false);
        for (String line : List.of(" address ipv4 192.0.2.5 auth-port 1812 acct-port 1813\n",
                "radius-server attribute 80 access-request include\n",
                "! RADIUS over TCP on ports 1912/1913: Cisco IOS-XE has no plain TCP RADIUS; use RadSec, or UDP above\n",
                "! RadSec on port 2083: ", " port 300\n tls  ! the device's certificate, signed by the servers' TACACS+ CA"
                        + " (tacacs.tls.ca), carrying sw-1.example.org")) {
            assertTrue(all.contains(line), line + " in\n" + all);
        }
        String tcp = device(named("10.0.0.9", "cisco", "", "tcp"), false);
        assertTrue(tcp.endsWith("use RadSec"), "no UDP to offer: " + tcp);
        assertTrue(device(named("10.0.0.9", "cisco", "", "plain"), false).contains(" port 49\n key <"));
    }
}
