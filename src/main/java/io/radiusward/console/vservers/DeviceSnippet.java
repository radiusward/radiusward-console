/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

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
                        || VirtualServersResource.loopback(v.host()) != null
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
                            + (form.tacacsIdentity().isEmpty() ? "" : ", carrying " + form.tacacsIdentity()) + "\n");
        }
        return out.toString().strip();
    }

    private static String values(VirtualServers.VirtualServer v, NasClientForm form, boolean udp, String secret,
            String key, boolean messageAuthenticator) {
        // TACACS+ only when it is chosen and no RADIUS transport is: a form not filled in yet is still RADIUS
        boolean radius = udp || form.radsec() || form.dtls() || form.tcp() || NasClientForm.OFF.equals(form.tacacs());
        String host = radius ? server(v) : server(v).replace("<radius server>", "<tacacs server>");
        StringBuilder out = new StringBuilder((radius ? "RADIUS server:       " : "TACACS+ server:      ") + host
                + (host.startsWith("<") ? " (each of them)" : "") + "\n");
        if (udp) {
            if (v.authPort() >= 0) {
                out.append("authentication port: ").append(v.authPort()).append('\n');
            }
            out.append("accounting port:     ").append(v.accountingPort()).append('\n');
        }
        if (form.radsec()) {
            out.append("RadSec:              port ").append(port(v, "radsec")).append(", TLS, shared secret radsec")
                    .append(" (RFC 6614)\n");
        }
        if (form.dtls()) {
            out.append("RADIUS over DTLS:    port ").append(port(v, "dtls")).append(", shared secret radius/dtls")
                    .append(" (RFC 7360)\n");
        }
        if (form.radsec() || form.dtls()) {
            String identity = form.radsec() ? form.radsecIdentity() : form.dtlsIdentity();
            out.append("device certificate:  signed by ").append(cas(v, "radsec"))
                    .append(identity.isEmpty() ? "" : ", carrying " + identity).append('\n');
        }
        if (form.tcp()) {
            out.append("RADIUS over TCP:     ports ").append(port(v, "tcp-auth")).append('/')
                    .append(port(v, "tcp-accounting")).append(" (not encrypted)\n");
        }
        if (udp || form.tcp() && !form.address().isEmpty()) {
            out.append("shared secret:       ").append(secret).append('\n');
        } else if (form.certificateOnly()) {
            out.append("shared secret:       none of its own: known by its certificate alone\n");
        }
        if (messageAuthenticator && (udp || form.tcp())) {
            out.append("Message-Authenticator: send it on every Access-Request\n");
        }
        if (NasClientForm.TLS.equals(form.tacacs())) {
            out.append("TACACS+:             port ").append(port(v, "tacacs-tls"))
                    .append(", TLS; device certificate signed by ").append(cas(v, "tacacs-tls"))
                    .append(form.tacacsIdentity().isEmpty() ? "" : ", carrying " + form.tacacsIdentity()).append('\n');
        } else if (NasClientForm.PLAIN.equals(form.tacacs())) {
            out.append("TACACS+:             port ").append(port(v, "tacacs-plain")).append(", key ").append(key)
                    .append(" (not encrypted)\n");
        }
        if (!radius) {
            return out.toString().stripTrailing(); // TACACS+ alone: no RADIUS accounting, no interim updates
        }
        return out.append("interim updates:     every 5 minutes")
                .append(form.idleTimeout().isEmpty() ? "" : " (sessions silent " + form.idleTimeout() + " are closed)")
                .toString();
    }
}
