/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What to set on a NAS client, from its form and its virtual server's ports, for exactly the transports it uses: Cisco
 * IOS-XE commands for a Cisco entry, the values to enter for any other. Secrets are placeholders until they are made;
 * the page that shows them once passes them in.
 */
public final class DeviceSnippet {

    private DeviceSnippet() {}

    private static final String LATER = "<shown after adding>";
    /** Editing with a new secret: it is made when the change is saved. */
    private static final String AFTER_SAVING = "<shown after saving>";

    /** While editing: the secrets the device has stay as they are. */
    private static final String KEPT = "<its current secret>";
    private static final String KEPT_KEY = "<its current key>";

    /** The configuration for entry {@code form} of virtual server {@code v}, before its secrets exist. */
    public static String of(VirtualServers.VirtualServer v, NasClientForm form) {
        return of(v, form, Map.of());
    }

    /** As above with the secrets made just now ({@code secret}, {@code tacacs.key}) filled in. */
    public static String of(VirtualServers.VirtualServer v, NasClientForm form, Map<String, String> secrets) {
        return of(v, form, secrets, false);
    }

    /** As above for a client being edited: its secrets are the ones it has, unless a new one is made. */
    public static String of(VirtualServers.VirtualServer v, NasClientForm form, Map<String, String> secrets,
            boolean editing) {
        return of(v, form, secrets, editing, java.util.Set.of("secret", "tacacs.key"));
    }

    /** As above, {@code has} the secrets the client has now: one it gets for the first time is made on saving. */
    public static String of(VirtualServers.VirtualServer v, NasClientForm form, Map<String, String> secrets,
            boolean editing, java.util.Set<String> has) {
        NasClientForm.Offer offer = NasClientForm.Offer.of(v);
        String secret = secrets.getOrDefault("secret", !editing ? LATER
                : form.newSecret() || !has.contains("secret") ? AFTER_SAVING : KEPT);
        String key = secrets.getOrDefault("tacacs.key", !editing ? LATER
                : form.newKey() || !has.contains("tacacs.key") ? AFTER_SAVING : KEPT_KEY);
        boolean udp = offer.udp() && form.udp() && !form.address().isEmpty();
        boolean messageAuthenticator = !"optional".equals(form.accessMessageAuthenticator());
        return "cisco".equals(form.vendor())
                ? cisco(v, form, udp, secret, key, messageAuthenticator)
                : values(v, form, udp, secret, key, messageAuthenticator);
    }

    private static String port(VirtualServers.VirtualServer v, String kind) {
        return v.port(kind).map(p -> Integer.toString(p.port())).orElse("<its port>");
    }

    /** The CA a device's certificate must be signed by: its name as the servers report it, or the setting. */
    private static String cas(VirtualServers.VirtualServer v, String kind) {
        java.util.Optional<VirtualServers.Port> port = kind.startsWith("tacacs")
                ? v.port("tacacs-tls")
                : v.port("radsec").or(() -> v.port("dtls")); // RadSec and DTLS share radsec.*
        return port.map(VirtualServers.Port::trustedCasText).filter(t -> !t.isEmpty())
                .orElse(kind.startsWith("tacacs") ? "the servers' TACACS+ CA (tacacs.tls.ca)"
                        : "the servers' RadSec CA (radsec.ca)");
    }

    /** The virtual server's own address when it listens on one; NAS clients reach "all addresses" on one unknown here. */
    static String server(VirtualServers.VirtualServer v) {
        // all addresses, or a loopback one no device reaches (127.0.0.1 would point the device at itself)
        return v.host().isEmpty() || v.host().equals("0.0.0.0") || v.host().equals("::")
                        || VirtualServerLookup.loopback(v.host()) != null
                ? "<radius server>"
                : v.host();
    }

    private static String cisco(VirtualServers.VirtualServer v, NasClientForm form, boolean udp, String secret,
            String key, boolean messageAuthenticator) {
        String name = form.name().isEmpty() ? "<this NAS client>" : form.name();
        StringBuilder out = new StringBuilder("! on ").append(name).append(", for each RADIUS server\n");
        if (udp) {
            out.append("radius server radiusward-a\n")
                    .append(" address ipv4 " + server(v) + " auth-port ")
                    .append(v.authPort() < 0 ? 1812 : v.authPort())
                    .append(" acct-port ").append(v.accountingPort()).append('\n')
                    .append(" key ").append(secret).append('\n')
                    .append("aaa group server radius RADIUSWARD\n")
                    .append(" server name radiusward-a\n")
                    .append("aaa authentication dot1x default group RADIUSWARD\n")
                    .append("aaa accounting dot1x default start-stop group RADIUSWARD\n")
                    .append("aaa accounting update periodic 5\n");
            if (messageAuthenticator) {
                out.append("radius-server attribute 80 access-request include\n");
            }
        }
        if (form.tcp()) {
            out.append("! RADIUS over TCP on ports ").append(port(v, "tcp-auth")).append('/')
                    .append(port(v, "tcp-accounting"))
                    .append(": Cisco IOS-XE has no plain TCP RADIUS; use RadSec").append(udp ? ", or UDP above" : "")
                    .append('\n');
        }
        if (form.radsec()) {
            out.append("! RadSec on port ").append(port(v, "radsec")).append(": a radius server with tls, its trustpoint")
                    .append(" signed by ").append(cas(v, "radsec")).append(", key radsec\n");
        }
        if (NasClientForm.TLS.equals(form.tacacs()) || NasClientForm.PLAIN.equals(form.tacacs())) {
            boolean plain = NasClientForm.PLAIN.equals(form.tacacs());
            out.append("tacacs server radiusward-a\n")
                    .append(" address ipv4 " + server(v) + "\n")
                    .append(" port ").append(port(v, plain ? "tacacs-plain" : "tacacs-tls")).append('\n')
                    .append(plain ? " key " + key + "\n" : " tls  ! the device's certificate, signed by "
                            + cas(v, "tacacs-tls")
                            + carrying(form.tacacsIdentity()) + "\n");
        }
        return out.toString().strip();
    }

    private static String values(VirtualServers.VirtualServer v, NasClientForm form, boolean udp, String secret,
            String key, boolean messageAuthenticator) {
        // TACACS+ only when it is chosen and no RADIUS transport is: a form not filled in yet is still RADIUS
        boolean radius = udp || form.radsec() || form.dtls() || form.tcp() || NasClientForm.OFF.equals(form.tacacs());
        String host = radius ? server(v) : server(v).replace("<radius server>", "<tacacs server>");
        List<String> lines = new ArrayList<>();
        lines.add((radius ? "RADIUS server:       " : "TACACS+ server:      ") + host
                + (host.startsWith("<") ? " (each of them)" : ""));
        radiusLines(lines, v, form, udp);
        if (udp || form.tcp() && !form.address().isEmpty()) {
            lines.add("shared secret:       " + secret);
        } else if (form.certificateOnly()) {
            lines.add("shared secret:       none of its own: known by its certificate alone");
        }
        if (messageAuthenticator && (udp || form.tcp())) {
            lines.add("Message-Authenticator: send it on every Access-Request");
        }
        if (NasClientForm.TLS.equals(form.tacacs())) {
            lines.add("TACACS+:             port " + port(v, "tacacs-tls") + ", TLS; device certificate signed by "
                    + cas(v, "tacacs-tls") + carrying(form.tacacsIdentity()));
        } else if (NasClientForm.PLAIN.equals(form.tacacs())) {
            lines.add("TACACS+:             port " + port(v, "tacacs-plain") + ", key " + key + " (not encrypted)");
        }
        if (radius) { // TACACS+ alone: no RADIUS accounting, no interim updates
            lines.add("interim updates:     every 5 minutes"
                    + (form.idleTimeout().isEmpty() ? "" : " (sessions silent " + form.idleTimeout() + " are closed)"));
        }
        return String.join("\n", lines);
    }

    /** The ports of each RADIUS transport it uses, and the certificate it shows on RadSec and DTLS. */
    private static void radiusLines(List<String> lines, VirtualServers.VirtualServer v, NasClientForm form, boolean udp) {
        if (udp && v.authPort() >= 0) {
            lines.add("authentication port: " + v.authPort());
        }
        if (udp) {
            lines.add("accounting port:     " + v.accountingPort());
        }
        if (form.radsec()) {
            lines.add("RadSec:              port " + port(v, "radsec") + ", TLS, shared secret radsec (RFC 6614)");
        }
        if (form.dtls()) {
            lines.add("RADIUS over DTLS:    port " + port(v, "dtls") + ", shared secret radius/dtls (RFC 7360)");
        }
        if (form.radsec() || form.dtls()) {
            lines.add("device certificate:  signed by " + cas(v, "radsec")
                    + carrying(form.radsec() ? form.radsecIdentity() : form.dtlsIdentity()));
        }
        if (form.tcp()) {
            lines.add("RADIUS over TCP:     ports " + port(v, "tcp-auth") + "/" + port(v, "tcp-accounting")
                    + " (not encrypted)");
        }
    }

    private static String carrying(String identity) {
        return identity.isEmpty() ? "" : ", carrying " + identity;
    }
}
