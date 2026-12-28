/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The Add and Edit form of a NAS client (ADR 0075 on the server): the keys of its {@code nas.<name>.*} settings it
 * shows. Over UDP an entry is known by its address and signed with its shared secret, which the servers make and the
 * console shows once; TACACS+ over TLS or plain (with a key, made the same way); RadSec by certificate, from its
 * address or by the name its certificate carries alone.
 */
public record NasClientForm(
        String name,
        String address,
        String vendor,
        String tacacs,
        boolean radsec,
        String radsecIdentity,
        boolean dtls,
        String dtlsIdentity,
        boolean tcp,
        String tacacsIdentity,
        boolean udp,
        String accessMessageAuthenticator,
        String messageAuthenticator,
        String identity,
        String idleTimeout,
        boolean newSecret,
        boolean newKey) {

    static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,62}");

    /** TACACS+: off, over TLS (a device's certificate), or plain with a key. */
    public static final String OFF = "off";

    public static final String TLS = "tls";
    public static final String PLAIN = "plain";

    /** The settings this form shows and replaces; every other setting of the entry is kept. */
    static final Set<String> OWNED = Set.of(
            "address",
            "vendor",
            "tacacs",
            "radsec",
            "radsec.identity",
            "dtls",
            "dtls.identity",
            "tcp",
            "tacacs.identity",
            "udp",
            "access.message-authenticator",
            "message-authenticator",
            "identity",
            "idle.timeout",
            "virtual-server");

    public NasClientForm {
        name = Texts.strip(name);
        address = Texts.strip(address);
        vendor = Texts.strip(vendor);
        tacacs = PLAIN.equals(Texts.strip(tacacs)) ? PLAIN : TLS.equals(Texts.strip(tacacs)) ? TLS : OFF;
        radsecIdentity = Texts.strip(radsecIdentity);
        dtlsIdentity = Texts.strip(dtlsIdentity);
        tacacsIdentity = Texts.strip(tacacsIdentity);
        accessMessageAuthenticator = Texts.strip(accessMessageAuthenticator);
        messageAuthenticator = Texts.strip(messageAuthenticator);
        identity = Texts.strip(identity);
        idleTimeout = Texts.strip(idleTimeout);
    }

    /** A new one: Message-Authenticator required on logins, as the servers' default and the mockup recommend. */
    static NasClientForm fresh() {
        return new NasClientForm("", "", "", OFF, false, "", false, "", false, "", true, "required", "", "", "", false,
                false);
    }

    /** A new one for a device seen sending: its address, and its NAS-Identifier as the name when it is one. */
    static NasClientForm prefilled(String name, String address) {
        NasClientForm f = fresh();
        return new NasClientForm(name, address, f.vendor(), f.tacacs(), f.radsec(), f.radsecIdentity(), f.dtls(),
                f.dtlsIdentity(), f.tcp(), f.tacacsIdentity(), f.udp(), f.accessMessageAuthenticator(),
                f.messageAuthenticator(), f.identity(), f.idleTimeout(), f.newSecret(), f.newKey());
    }

    /** The form of an entry's settings. */
    static NasClientForm of(String name, Map<String, String> s, Set<String> secrets) {
        // nas.<name>.tacacs = true is TACACS+ over TLS; plain TACACS+ is its key alone (tacacs.key)
        String tacacs = secrets.contains("tacacs.key") ? PLAIN : "true".equals(s.get("tacacs")) ? TLS : OFF;
        return new NasClientForm(name, s.get("address"), s.get("vendor"), tacacs, "true".equals(s.get("radsec")),
                s.get("radsec.identity"), "true".equals(s.get("dtls")), s.get("dtls.identity"),
                "true".equals(s.get("tcp")), s.get("tacacs.identity"), udpOn(s),
                s.get("access.message-authenticator"),
                s.get("message-authenticator"),
                s.get("identity"), s.get("idle.timeout"), false, false);
    }

    /**
     * By its certificate alone, from any address: no address, and RadSec or DTLS with a name its certificate carries.
     */
    public boolean certificateOnly() {
        return address.isEmpty() && (radsec && !radsecIdentity.isEmpty() || dtls && !dtlsIdentity.isEmpty()
                || TLS.equals(tacacs) && !tacacsIdentity.isEmpty());
    }

    /** What the virtual server listens on, so the form offers that and nothing else. */
    public record Offer(boolean udp, boolean radsec, boolean dtls, boolean tcp, boolean tacacsTls,
            boolean tacacsPlain) {

        /** The transports on which a device's certificate can say which one it is. */
        List<String> byCertificate() {
            List<String> out = new ArrayList<>();
            if (radsec) {
                out.add("RadSec");
            }
            if (dtls) {
                out.add("DTLS");
            }
            if (tacacsTls) {
                out.add("TACACS+ over TLS");
            }
            return out;
        }

        static Offer of(VirtualServers.VirtualServer v) {
            return new Offer(v.accountingPort() >= 0, v.port("radsec").isPresent(), v.port("dtls").isPresent(),
                    v.port("tcp-auth").isPresent(), v.port("tacacs-tls").isPresent(),
                    v.port("tacacs-plain").isPresent());
        }

        public boolean tacacs() {
            return tacacsTls || tacacsPlain;
        }
    }

    /** {@code kept} without what this form owns, then what it says, in virtual server {@code virtualServer}. */
    Map<String, String> settings(Map<String, String> kept, String virtualServer) {
        Map<String, String> out = new TreeMap<>(kept);
        out.keySet().removeAll(OWNED);
        Texts.put(out, "address", address);
        Texts.put(out, "vendor", vendor);
        if (TLS.equals(tacacs)) {
            out.put("tacacs", "true"); // over TLS; plain is the key alone, made by the servers
            Texts.put(out, "tacacs.identity", tacacsIdentity);
        }
        if (radsec) {
            out.put("radsec", "true");
            Texts.put(out, "radsec.identity", radsecIdentity);
        }
        if (dtls) {
            out.put("dtls", "true");
            Texts.put(out, "dtls.identity", dtlsIdentity);
        }
        if (tcp) {
            out.put("tcp", "true");
        }
        if (!udp && !address.isEmpty()) {
            out.put("udp", "false"); // reached over its other transports only (nas.<name>.udp)
        }
        Texts.put(out, "access.message-authenticator", accessMessageAuthenticator);
        Texts.put(out, "message-authenticator", messageAuthenticator);
        Texts.put(out, "identity", identity);
        Texts.put(out, "idle.timeout", idleTimeout);
        if (!virtualServer.equals("default")) {
            out.put("virtual-server", virtualServer);
        }
        return out;
    }

    /**
     * The secrets the servers make for this entry: its shared secret (an entry with an address, new or with "new
     * secret"), and a TACACS+ key when it goes plain and has none.
     */
    List<String> generate(boolean creating, Set<String> has, Offer offer) {
        List<String> out = new ArrayList<>();
        if (usesSharedSecret(offer) && (creating || newSecret || !has.contains("secret"))) {
            out.add("secret");
        }
        if (PLAIN.equals(tacacs) && (creating || newKey || !has.contains("tacacs.key"))) {
            out.add("tacacs.key");
        }
        return out;
    }

    /** RADIUS over UDP as the servers apply it: from an address only, unless switched off (nas.<name>.udp). */
    static boolean udpOn(Map<String, String> s) {
        return !s.getOrDefault("address", "").isEmpty() && !"false".equals(s.get("udp"));
    }

    /** Whether it has a TACACS+ key to make anew: plain TACACS+. */
    public boolean usesTacacsKey() {
        return PLAIN.equals(tacacs);
    }

    /** Whether its shared secret is used: over UDP or plain TCP, from its address. */
    boolean usesSharedSecret(Offer offer) {
        return !address.isEmpty() && (offer.udp() && udp || tcp);
    }

    /** The secrets the entry drops: the TACACS+ key once it is no longer plain, the shared secret no longer used. */
    List<String> drop(Set<String> has, Offer offer) {
        List<String> out = new ArrayList<>();
        if (!PLAIN.equals(tacacs) && has.contains("tacacs.key")) {
            out.add("tacacs.key");
        }
        if (!usesSharedSecret(offer) && has.contains("secret")) {
            out.add("secret");
        }
        return out;
    }

    /** What the form can say is wrong before asking a server. */
    List<VirtualServerForm.Problem> check(boolean creating, Offer offer) {
        List<VirtualServerForm.Problem> problems = new ArrayList<>();
        checkTransports(problems, offer);
        if (creating && !NAME.matcher(name).matches()) {
            problems.add(new VirtualServerForm.Problem("name",
                    "letters, digits, - and _, at most 63, starting with a letter or digit"));
        }
        checkAddress(problems, offer);
        if (!idleTimeout.isEmpty() && !idleTimeout.matches("[0-9]+[mh]")) {
            problems.add(new VirtualServerForm.Problem("idleTimeout", "whole minutes or hours, such as 15m"));
        }
        return problems;
    }

    /** At least one transport, and each one its virtual server listens on. */
    private void checkTransports(List<VirtualServerForm.Problem> problems, Offer offer) {
        if (radsec && !offer.radsec() || dtls && !offer.dtls() || tcp && !offer.tcp()
                || TLS.equals(tacacs) && !offer.tacacsTls() || PLAIN.equals(tacacs) && !offer.tacacsPlain()) {
            problems.add(new VirtualServerForm.Problem("transports", "a transport its virtual server does not listen on"));
        }
        boolean another = radsec || dtls || tcp || !OFF.equals(tacacs);
        if (!another && !offer.udp()) {
            problems.add(new VirtualServerForm.Problem("transports",
                    "its virtual server has no UDP: tick a transport it listens on"));
        } else if (!another && !udp) {
            problems.add(new VirtualServerForm.Problem("transports",
                    "without RADIUS over UDP: tick another transport it uses"));
        }
    }

    /** An address, unless a certificate says which device it is; for every address, how each is told apart. */
    private void checkAddress(List<VirtualServerForm.Problem> problems, Offer offer) {
        if (address.isEmpty() && certificateOnly()) {
            if (offer.udp() && udp) {
                problems.add(new VirtualServerForm.Problem("transports", "RADIUS over UDP comes from an address: enter its"
                        + " address, or untick RADIUS over UDP for a device known by its certificate alone"));
            }
        } else if (address.isEmpty()) {
            List<String> byCertificate = offer.byCertificate();
            problems.add(new VirtualServerForm.Problem("address", byCertificate.isEmpty()
                    ? "required: every transport of its virtual server comes from an address"
                    : "required, unless it is known by its certificate alone (" + or(byCertificate)
                            + " with a certificate name)"));
        } else if ((address.equals("0.0.0.0/0") || address.equals("::/0"))
                && (identity.isEmpty() || identity.equals("source-ip"))) {
            problems.add(new VirtualServerForm.Problem("address",
                    "every address: choose below how each device behind it is recognised"));
        }
    }

    private static String or(List<String> words) {
        return words.size() == 1 ? words.getFirst()
                : String.join(", ", words.subList(0, words.size() - 1)) + " or " + words.getLast();
    }

    /** The form field a server's refusal names: its setting, or {@code secrets.<key>} → the form as a whole. */
    static String fieldOf(String setting) {
        return switch (setting) {
            case "name" -> "name";
            case "address" -> "address";
            case "vendor" -> "vendor";
            case "radsec.identity" -> "radsecIdentity";
            case "dtls.identity" -> "dtlsIdentity";
            case "dtls", "tcp", "radsec" -> "transports";
            case "access.message-authenticator" -> "accessMessageAuthenticator";
            case "message-authenticator" -> "messageAuthenticator";
            case "identity" -> "identity";
            case "idle.timeout" -> "idleTimeout";
            case "tacacs.identity" -> "tacacsIdentity";
            case "tacacs", "secrets.tacacs.key" -> "tacacs";
            default -> "";
        };
    }
}
