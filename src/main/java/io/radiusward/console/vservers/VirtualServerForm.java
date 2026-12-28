/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The New and Edit form of a virtual server: its name, address, ports and NAS mode, as the settings of its row in the
 * servers' configuration database ({@code virtual-server.<name>.<key>} without the prefix). The console checks only
 * what the form can (a number, a port twice); the server's answer decides.
 */
public record VirtualServerForm(
        String name,
        String host,
        String authPort,
        String accountingPort,
        String radsecPort,
        String dtlsPort,
        String tcpAuthPort,
        String tcpAccountingPort,
        String tacacsTlsPort,
        String tacacsPlainPort,
        String nasMode,
        String catchAllAddress,
        String catchAllIdentity,
        String catchAllVendor,
        String catchAllUnknown,
        String radsecCertificate,
        String radsecCa,
        String tacacsCertificate,
        String tacacsCa,
        String radsecRevocation,
        String radsecOcspUrl,
        String radsecCrl,
        String radsecSoftFail,
        String tacacsRevocation,
        String tacacsOcspUrl,
        String tacacsCrl,
        String tacacsSoftFail) {

    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,30}");

    public static final String INDIVIDUAL = "individual";
    public static final String CATCH_ALL = "catch-all";

    /** A form field and the setting it is: what the form edits, in the order the page shows them. */
    public record Field(String form, String setting, String label, boolean port) {}

    public static final List<Field> FIELDS = List.of(
            new Field("host", "listen.host", "Listens on", false),
            new Field("authPort", "auth.port", "RADIUS authentication (UDP)", true),
            new Field("accountingPort", "accounting.port", "RADIUS accounting (UDP)", true),
            new Field("radsecPort", "radsec.port", "RadSec (TCP)", true),
            new Field("dtlsPort", "dtls.port", "RADIUS over DTLS (UDP)", true),
            new Field("tcpAuthPort", "tcp.auth.port", "RADIUS over TCP, authentication", true),
            new Field("tcpAccountingPort", "tcp.accounting.port", "RADIUS over TCP, accounting", true),
            new Field("tacacsTlsPort", "tacacs.tls.port", "TACACS+ over TLS", true),
            new Field("tacacsPlainPort", "tacacs.plain.port", "TACACS+, plain", true),
            new Field("catchAllAddress", "catch-all.address", "Catch-all accepts from", false),
            new Field("catchAllIdentity", "catch-all.identity", "Each device is", false),
            new Field("catchAllVendor", "catch-all.vendor", "Vendor", false),
            new Field("catchAllUnknown", "catch-all.unknown", "APs not registered", false),
            new Field("radsecCertificate", "radsec.certificate", "RadSec and DTLS certificate", false),
            new Field("radsecCa", "radsec.ca", "RadSec and DTLS trusted CA", false),
            new Field("tacacsCertificate", "tacacs.tls.certificate", "TACACS+ over TLS certificate", false),
            new Field("tacacsCa", "tacacs.tls.ca", "TACACS+ over TLS trusted CA", false),
            new Field("radsecRevocation", "radsec.revocation", "RadSec and DTLS revocation", false),
            new Field("radsecOcspUrl", "radsec.ocsp.url", "RadSec and DTLS OCSP responder", false),
            new Field("radsecCrl", "radsec.crl", "RadSec and DTLS CRL files", false),
            new Field("radsecSoftFail", "radsec.revocation.soft.fail", "RadSec and DTLS soft-fail", false),
            new Field("tacacsRevocation", "tacacs.tls.revocation", "TACACS+ over TLS revocation", false),
            new Field("tacacsOcspUrl", "tacacs.tls.ocsp.url", "TACACS+ over TLS OCSP responder", false),
            new Field("tacacsCrl", "tacacs.tls.crl", "TACACS+ over TLS CRL files", false),
            new Field("tacacsSoftFail", "tacacs.tls.revocation.soft.fail", "TACACS+ over TLS soft-fail", false));

    /** The settings this form owns; every other setting of the row is kept as it is. */
    static final Set<String> OWNED = FIELDS.stream().map(Field::setting).collect(
            java.util.stream.Collectors.toUnmodifiableSet());

    /** A problem with one field of the form ({@code ""}: the form as a whole). */
    public record Problem(String field, String message) {}

    public VirtualServerForm {
        name = Texts.strip(name);
        host = Texts.strip(host);
        authPort = Texts.strip(authPort);
        accountingPort = Texts.strip(accountingPort);
        radsecPort = Texts.strip(radsecPort);
        dtlsPort = Texts.strip(dtlsPort);
        tcpAuthPort = Texts.strip(tcpAuthPort);
        tcpAccountingPort = Texts.strip(tcpAccountingPort);
        tacacsTlsPort = Texts.strip(tacacsTlsPort);
        tacacsPlainPort = Texts.strip(tacacsPlainPort);
        nasMode = CATCH_ALL.equals(Texts.strip(nasMode)) ? CATCH_ALL : INDIVIDUAL;
        catchAllAddress = Texts.strip(catchAllAddress);
        catchAllIdentity = Texts.strip(catchAllIdentity);
        catchAllVendor = Texts.strip(catchAllVendor);
        catchAllUnknown = "refuse".equals(Texts.strip(catchAllUnknown)) ? "refuse" : ""; // allow is the default: not stored
        radsecCertificate = Texts.strip(radsecCertificate);
        radsecCa = Texts.strip(radsecCa);
        tacacsCertificate = Texts.strip(tacacsCertificate);
        tacacsCa = Texts.strip(tacacsCa);
        radsecRevocation = revocation(radsecRevocation);
        radsecOcspUrl = "ocsp".equals(radsecRevocation) ? Texts.strip(radsecOcspUrl) : "";
        radsecCrl = "crl".equals(radsecRevocation) ? Texts.strip(radsecCrl) : "";
        radsecSoftFail = !radsecRevocation.isEmpty() && on(radsecSoftFail) ? "true" : "";
        tacacsRevocation = revocation(tacacsRevocation);
        tacacsOcspUrl = "ocsp".equals(tacacsRevocation) ? Texts.strip(tacacsOcspUrl) : "";
        tacacsCrl = "crl".equals(tacacsRevocation) ? Texts.strip(tacacsCrl) : "";
        tacacsSoftFail = !tacacsRevocation.isEmpty() && on(tacacsSoftFail) ? "true" : "";
    }

    /** {@code ocsp}, {@code crl}, or empty: not checked ({@code none} as the servers say it). */
    static String revocation(String value) {
        String v = Texts.strip(value).toLowerCase(java.util.Locale.ROOT);
        return v.equals("ocsp") || v.equals("crl") ? v : "";
    }

    private static boolean on(String value) {
        String v = Texts.strip(value);
        return v.equals("true") || v.equals("on");
    }

    /** The port fields in the order of a suggested block: one of ten ports per virtual server. */
    private static final List<String> BLOCK = List.of("authPort", "accountingPort", "radsecPort", "dtlsPort",
            "tcpAuthPort", "tcpAccountingPort", "tacacsPlainPort", "tacacsTlsPort");

    /**
     * Free ports for every transport, by form field: the first block of ten from 21822 none of whose ports {@code taken}
     * uses, so ticking a transport is enough and its port changed only when needed.
     */
    static Map<String, String> suggestions(Set<Integer> taken) {
        int first = 21822;
        while (blocked(first, taken)) {
            first += 10;
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < BLOCK.size(); i++) {
            out.put(BLOCK.get(i), Integer.toString(first + i));
        }
        return out;
    }

    private static boolean blocked(int first, Set<Integer> taken) {
        for (int i = 0; i < BLOCK.size(); i++) {
            if (taken.contains(first + i)) {
                return true;
            }
        }
        return false;
    }

    /** A new one: UDP authentication and accounting on the suggested ports; the other transports off. */
    static VirtualServerForm fresh(Set<Integer> taken) {
        Map<String, String> s = suggestions(taken);
        return new VirtualServerForm("", "", s.get("authPort"), s.get("accountingPort"), "", "", "", "", "", "",
                INDIVIDUAL, "", "", "", "", "", "", "", "", "", "", "", "", "", "", "", "");
    }

    /** What each port field shows: its value, or for a transport that is off, the suggested free port. */
    Map<String, String> shown(Set<Integer> taken) {
        Map<String, String> s = suggestions(taken);
        int base = -1; // where its own ports start: an off transport is offered its place in that block when free
        for (int i = 0; i < BLOCK.size(); i++) {
            String v = value(BLOCK.get(i));
            if (v.matches("\\d{1,5}")) {
                int start = Integer.parseInt(v) - i;
                base = base < 0 ? start : Math.min(base, start);
            }
        }
        if (base > 0) {
            Set<Integer> own = new java.util.HashSet<>();
            for (String f : BLOCK) {
                if (value(f).matches("\\d{1,5}")) {
                    own.add(Integer.parseInt(value(f)));
                }
            }
            for (int i = 0; i < BLOCK.size(); i++) {
                int candidate = base + i;
                if (value(BLOCK.get(i)).isEmpty() && !taken.contains(candidate) && !own.contains(candidate)) {
                    s.put(BLOCK.get(i), Integer.toString(candidate));
                }
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String field : BLOCK) {
            String v = value(field);
            out.put(field, v.isEmpty() ? s.get(field) : v);
        }
        return out;
    }

    /** The same without an authentication port: for servers that do no authentication. */
    VirtualServerForm withoutAuthPort() {
        return new VirtualServerForm(name, host, "", accountingPort, radsecPort, dtlsPort, tcpAuthPort, tcpAccountingPort,
                tacacsTlsPort, tacacsPlainPort, nasMode, catchAllAddress, catchAllIdentity, catchAllVendor, catchAllUnknown,
                radsecCertificate, radsecCa, tacacsCertificate, tacacsCa, radsecRevocation, radsecOcspUrl, radsecCrl,
                radsecSoftFail, tacacsRevocation, tacacsOcspUrl, tacacsCrl, tacacsSoftFail);
    }

    /** A form field's name as the page shows it, for the summary of problems at the top. */
    static String label(String field) {
        if (field.equals("name")) {
            return "Name";
        }
        if (field.equals("password")) {
            return "Your password";
        }
        if (field.equals("transports")) {
            return "Transports";
        }
        for (Field f : FIELDS) {
            if (f.form().equals(field)) {
                return f.label();
            }
        }
        return field;
    }

    /** The form of a stored row's {@code settings}. */
    static VirtualServerForm of(String name, Map<String, String> s) {
        return new VirtualServerForm(name, s.get("listen.host"), s.get("auth.port"), s.get("accounting.port"),
                s.get("radsec.port"), s.get("dtls.port"), s.get("tcp.auth.port"), s.get("tcp.accounting.port"),
                s.get("tacacs.tls.port"), s.get("tacacs.plain.port"),
                s.containsKey("catch-all.address") ? CATCH_ALL : INDIVIDUAL, s.get("catch-all.address"),
                s.get("catch-all.identity"), s.get("catch-all.vendor"), s.get("catch-all.unknown"),
                s.get("radsec.certificate"), s.get("radsec.ca"),
                s.get("tacacs.tls.certificate"), s.get("tacacs.tls.ca"), s.get("radsec.revocation"),
                s.get("radsec.ocsp.url"), s.get("radsec.crl"), s.get("radsec.revocation.soft.fail"),
                s.get("tacacs.tls.revocation"), s.get("tacacs.tls.ocsp.url"), s.get("tacacs.tls.crl"),
                s.get("tacacs.tls.revocation.soft.fail"));
    }

    /** The value of form field {@code form}. */
    public String value(String form) {
        return switch (form) {
            case "name" -> name;
            case "host" -> host;
            case "authPort" -> authPort;
            case "accountingPort" -> accountingPort;
            case "radsecPort" -> radsecPort;
            case "dtlsPort" -> dtlsPort;
            case "tcpAuthPort" -> tcpAuthPort;
            case "tcpAccountingPort" -> tcpAccountingPort;
            case "tacacsTlsPort" -> tacacsTlsPort;
            case "tacacsPlainPort" -> tacacsPlainPort;
            case "nasMode" -> nasMode;
            case "catchAllAddress" -> catchAllAddress;
            case "catchAllIdentity" -> catchAllIdentity;
            case "catchAllVendor" -> catchAllVendor;
            case "catchAllUnknown" -> catchAllUnknown;
            case "radsecCertificate" -> radsecCertificate;
            case "radsecCa" -> radsecCa;
            case "tacacsCertificate" -> tacacsCertificate;
            case "tacacsCa" -> tacacsCa;
            case "radsecRevocation" -> radsecRevocation;
            case "radsecOcspUrl" -> radsecOcspUrl;
            case "radsecCrl" -> radsecCrl;
            case "radsecSoftFail" -> radsecSoftFail;
            case "tacacsRevocation" -> tacacsRevocation;
            case "tacacsOcspUrl" -> tacacsOcspUrl;
            case "tacacsCrl" -> tacacsCrl;
            case "tacacsSoftFail" -> tacacsSoftFail;
            default -> throw new IllegalArgumentException(form);
        };
    }

    public boolean catchAll() {
        return CATCH_ALL.equals(nasMode);
    }

    /**
     * The row's settings: {@code kept} without what this form owns, then what it says. A catch-all's settings only
     * with {@link #CATCH_ALL}: individual NAS clients take it away, and its secret with it.
     */
    Map<String, String> settings(Map<String, String> kept) {
        Map<String, String> out = new TreeMap<>(kept);
        out.keySet().removeAll(OWNED);
        for (Field f : FIELDS) {
            String v = value(f.form());
            if (v.isEmpty() || (f.setting().startsWith("catch-all.") && !catchAll())) {
                continue;
            }
            out.put(f.setting(), v);
        }
        // a file's key goes with its file: a stored certificate brings its own, default's needs none (ADR 0076)
        if (!file(radsecCertificate)) {
            out.remove("radsec.key");
        }
        if (!file(tacacsCertificate)) {
            out.remove("tacacs.tls.key");
        }
        return out;
    }

    /** Whether a certificate setting names a file the operator placed (not {@code db:<name>}, not default's). */
    static boolean file(String value) {
        return !value.isEmpty() && !value.startsWith("db:");
    }

    /** What the form can say is wrong before asking a server: names, numbers, a port twice, a catch-all's range. */
    List<Problem> check(boolean creating) {
        return check(creating, Map.of(), null);
    }

    /** UDP or TCP for a port field. */
    static String protocol(String field) {
        return field.startsWith("tcp") || field.startsWith("radsec") || field.startsWith("tacacs") ? "tcp" : "udp";
    }

    /**
     * As above, and what the console knows of the servers, so the usual mistakes come back together rather than one
     * refusal at a time: {@code taken}, the ports other virtual servers use ({@code 21813/udp} → their name), and
     * {@code transports}, which ones the servers run ({@code null}: not known).
     */
    List<Problem> check(boolean creating, Map<String, String> taken, VirtualServers.Transports transports) {
        List<Problem> problems = new ArrayList<>();
        checkTaken(problems, taken);
        if (transports != null && transports.known()) {
            checkRun(problems, transports);
        }
        if (creating && !NAME.matcher(name).matches()) {
            problems.add(new Problem("name", "lowercase letters, digits and -, at most 31, starting with a letter or digit"));
        } else if (creating && name.equals("default")) {
            problems.add(new Problem("name", "default is the servers' own"));
        }
        checkUdp(problems);
        checkNumbers(problems);
        tls(problems, radsecCertificate, radsecCa, "radsecCertificate", "radsecCa",
                !radsecPort.isEmpty() || !dtlsPort.isEmpty(), "RadSec or DTLS");
        tls(problems, tacacsCertificate, tacacsCa, "tacacsCertificate", "tacacsCa", !tacacsTlsPort.isEmpty(),
                "TACACS+ over TLS");
        revocation(problems, radsecRevocation, radsecCa, radsecCrl, "radsec");
        revocation(problems, tacacsRevocation, tacacsCa, tacacsCrl, "tacacs");
        if (tcpAuthPort.isEmpty() != tcpAccountingPort.isEmpty()) {
            problems.add(new Problem(tcpAuthPort.isEmpty() ? "tcpAuthPort" : "tcpAccountingPort",
                    "RADIUS over TCP takes both ports or neither"));
        }
        if (catchAll()) {
            checkCatchAll(problems);
        }
        return problems;
    }

    /** Ports another virtual server has. */
    private void checkTaken(List<Problem> problems, Map<String, String> taken) {
        for (Field f : FIELDS) {
            String v = f.port() ? value(f.form()) : "";
            if (!v.isEmpty() && taken.containsKey(v + "/" + protocol(f.form()))) {
                problems.add(new Problem(f.form(), protocol(f.form()).toUpperCase(java.util.Locale.ROOT) + " port " + v
                        + " is already used by the virtual server " + taken.get(v + "/" + protocol(f.form()))));
            }
        }
    }

    /** Ports of a transport the servers do not run. */
    private void checkRun(List<Problem> problems, VirtualServers.Transports transports) {
        off(problems, transports.auth(), authPort, "authPort", "Authentication", "server.auth.enabled");
        off(problems, transports.radsec(), radsecPort, "radsecPort", "RadSec", "radsec.enabled");
        off(problems, transports.dtls(), dtlsPort, "dtlsPort", "RADIUS over DTLS", "radsec.dtls.enabled");
        off(problems, transports.tcp(), tcpAuthPort, "tcpAuthPort", "RADIUS over TCP", "radius.tcp.enabled");
        off(problems, transports.tacacs(), tacacsPlainPort + tacacsTlsPort, tacacsPlainPort.isEmpty()
                ? "tacacsTlsPort" : "tacacsPlainPort", "TACACS+", "tacacs.enabled");
    }

    /** RADIUS over UDP: both its ports, or another transport instead. */
    private void checkUdp(List<Problem> problems) {
        if (!accountingPort.isEmpty()) {
            return;
        }
        if (!authPort.isEmpty()) { // ticked, with one of its ports
            problems.add(new Problem("authPort", "RADIUS over UDP has both ports or neither"));
        } else if ((radsecPort + dtlsPort + tcpAuthPort + tacacsTlsPort + tacacsPlainPort).isEmpty()) {
            problems.add(new Problem("transports", "tick at least one: RADIUS over UDP, or another its devices use"));
        } else if (catchAll()) {
            problems.add(new Problem("transports", "a catch-all is RADIUS over UDP: tick it, or choose individual NAS"
                    + " clients"));
        }
    }

    /** Every port a number devices can send to, and none twice on one protocol. */
    private void checkNumbers(List<Problem> problems) {
        Map<String, String> seen = new LinkedHashMap<>();
        for (Field f : FIELDS) {
            if (!f.port() || value(f.form()).isEmpty()) {
                continue;
            }
            int port;
            try {
                port = Integer.parseInt(value(f.form()));
            } catch (NumberFormatException e) {
                problems.add(new Problem(f.form(), "a port number"));
                continue;
            }
            if (port < 1 || port > 65535) {
                problems.add(new Problem(f.form(), "from 1 to 65535"));
                continue;
            }
            String other = seen.put(port + "/" + protocol(f.form()), f.label());
            if (other != null) {
                problems.add(new Problem(f.form(), "the same port as " + other));
            }
        }
    }

    private void checkCatchAll(List<Problem> problems) {
        if (catchAllAddress.isEmpty()) {
            problems.add(new Problem("catchAllAddress", "required: the address or network its devices send from"));
        } else if (catchAllAddress.equals("0.0.0.0/0") || catchAllAddress.equals("::/0")) {
            problems.add(new Problem("catchAllAddress", "every address: name the sites' public range instead"));
        }
        if (!catchAllUnknown.isEmpty() && !catchAllIdentity.isEmpty()
                && !catchAllIdentity.contains("called-station-id")) {
            problems.add(new Problem("catchAllUnknown", "only APs told apart by their MAC can be registered:"
                    + " identify them by Called-Station-Id"));
        }
    }

    /**
     * A certificate of its own needs a CA of its own and the other way round (a virtual server with its own takes none
     * of default's TLS settings), and a transport that uses them.
     */
    private static void tls(List<Problem> problems, String certificate, String ca, String certificateField,
            String caField, boolean listens, String transports) {
        if (!certificate.isEmpty() && ca.isEmpty()) {
            problems.add(new Problem(caField, "a certificate of its own needs a trusted CA of its own; or default's for"
                    + " both"));
        } else if (certificate.isEmpty() && !ca.isEmpty()) {
            problems.add(new Problem(certificateField, "a trusted CA of its own needs a certificate of its own; or"
                    + " default's for both"));
        } else if (!certificate.isEmpty() && !listens) {
            problems.add(new Problem(certificateField, "turn on " + transports + " to use it, or keep default's"));
        }
    }

    /** Revocation goes with a CA of its own (the servers take no TLS setting of default's), CRL with its files. */
    private static void revocation(List<Problem> problems, String mode, String ca, String crl, String family) {
        if (mode.isEmpty()) {
            return;
        }
        if (ca.isEmpty()) {
            problems.add(new Problem(family + "Revocation", "checking revocation needs a trusted CA of its own; default's"
                    + " CA is checked as default's settings say"));
        } else if (mode.equals("crl") && crl.isEmpty()) {
            problems.add(new Problem(family + "Crl", "the CRL files: full paths on every RADIUS server, comma-separated"));
        }
    }

    private static void off(List<Problem> problems, boolean on, String port, String field, String what, String key) {
        if (!on && !port.isEmpty()) {
            problems.add(new Problem(field, what + " is not enabled on the RADIUS servers (" + key + ")"));
        }
    }

    /** The form field a server's refusal names by its setting ({@code auth.port}); {@code ""} for the form. */
    static String fieldOf(String setting) {
        for (Field f : FIELDS) {
            if (f.setting().equals(setting)) {
                return f.form();
            }
        }
        return setting.equals("name") ? "name" : "";
    }

    /** The settings that differ between {@code before} and {@code after}, as {@code key → "old → new"}, by key. */
    /** Settings as the audit log says them: in words, the setting's key only when it has no plainer name. */
    static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("accounting.port", "accounting port (UDP)"),
            Map.entry("auth.port", "authentication port (UDP)"),
            Map.entry("radsec.port", "RadSec port"),
            Map.entry("dtls.port", "DTLS port"),
            Map.entry("tcp.auth.port", "TCP authentication port"),
            Map.entry("tcp.accounting.port", "TCP accounting port"),
            Map.entry("tacacs.tls.port", "TACACS+ over TLS port"),
            Map.entry("tacacs.plain.port", "plain TACACS+ port"),
            Map.entry("listen.host", "listens on"),
            Map.entry("catch-all.address", "catch-all addresses"),
            Map.entry("catch-all.identity", "catch-all recognises APs by"),
            Map.entry("catch-all.vendor", "catch-all vendor"),
            Map.entry("catch-all.unknown", "APs not registered"),
            Map.entry("address", "address"),
            Map.entry("vendor", "vendor"),
            Map.entry("radsec", "RadSec"),
            Map.entry("radsec.identity", "RadSec certificate name"),
            Map.entry("dtls", "DTLS"),
            Map.entry("dtls.identity", "DTLS certificate name"),
            Map.entry("tcp", "RADIUS over TCP"),
            Map.entry("udp", "RADIUS over UDP"),
            Map.entry("tacacs", "TACACS+ over TLS"),
            Map.entry("tacacs.identity", "TACACS+ certificate name"),
            Map.entry("access.message-authenticator", "Message-Authenticator on logins"),
            Map.entry("message-authenticator", "Message-Authenticator on accounting"),
            Map.entry("identity", "recognises devices by"),
            Map.entry("idle.timeout", "stale session timeout"),
            Map.entry("secret", "shared secret"),
            Map.entry("tacacs.key", "TACACS+ key"),
            Map.entry("radsec.certificate", "RadSec and DTLS certificate"),
            Map.entry("radsec.key", "RadSec and DTLS key file"),
            Map.entry("radsec.ca", "RadSec and DTLS trusted CA"),
            Map.entry("tacacs.tls.certificate", "TACACS+ over TLS certificate"),
            Map.entry("tacacs.tls.key", "TACACS+ over TLS key file"),
            Map.entry("tacacs.tls.ca", "TACACS+ over TLS trusted CA"),
            Map.entry("auth.eap.methods", "EAP methods"),
            Map.entry("auth.eap.tls.certificate", "EAP certificate"),
            Map.entry("auth.eap.tls.key", "EAP key file"),
            Map.entry("auth.eap.tls.ca", "EAP-TLS trusted CA"),
            Map.entry("auth.eap.tls.revocation", "EAP-TLS revocation"),
            Map.entry("auth.eap.tls.ocsp.url", "EAP-TLS OCSP responder"),
            Map.entry("auth.eap.tls.crl", "EAP-TLS CRL files"),
            Map.entry("auth.eap.tls.revocation.soft.fail", "EAP-TLS soft-fail"),
            Map.entry("radsec.revocation", "RadSec and DTLS revocation"),
            Map.entry("radsec.ocsp.url", "RadSec and DTLS OCSP responder"),
            Map.entry("radsec.crl", "RadSec and DTLS CRL files"),
            Map.entry("radsec.revocation.soft.fail", "RadSec and DTLS soft-fail"),
            Map.entry("tacacs.tls.revocation", "TACACS+ over TLS revocation"),
            Map.entry("tacacs.tls.ocsp.url", "TACACS+ over TLS OCSP responder"),
            Map.entry("tacacs.tls.crl", "TACACS+ over TLS CRL files"),
            Map.entry("tacacs.tls.revocation.soft.fail", "TACACS+ over TLS soft-fail"));

    /** A setting's name in words, as above; another one as its key. */
    static String words(String key) {
        String w = WORDS.get(key);
        if (w != null) {
            return w;
        }
        // a pool's and a realm's settings (ADR 0078, 0079), as the forms that write them call them
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("auth\\.pool\\.([^.]+)\\.(.+)").matcher(key);
        if (m.matches()) {
            String what = switch (m.group(2)) {
                case "range" -> "addresses";
                case "lease" -> "held without a session";
                case "exhausted" -> "when empty";
                case "prefix" -> "IPv6 prefix";
                case "length" -> "prefix length";
                case "attribute" -> "sent in";
                default -> m.group(2);
            };
            return "pool " + m.group(1) + ": " + what;
        }
        if (key.equals("auth.pools")) {
            return "IP pools";
        }
        m = java.util.regex.Pattern.compile("realm\\.([^.]+)\\.(.+)").matcher(key);
        if (m.matches()) {
            String what = switch (m.group(2)) {
                case "name" -> "name";
                case "pool" -> "server group";
                case "strip" -> "user name without the realm";
                case "post-proxy.remove" -> "left out of answers";
                case "pre-proxy.add" -> "added to requests";
                default -> m.group(2);
            };
            return "realm " + m.group(1) + ": " + what;
        }
        m = java.util.regex.Pattern.compile("pool\\.([^.]+)\\.(servers|type)").matcher(key);
        if (m.matches()) {
            return "server group " + m.group(1) + ": " + (m.group(2).equals("servers") ? "home servers" : "with more than one");
        }
        m = java.util.regex.Pattern.compile("home\\.([^.]+)\\.(.+)").matcher(key);
        if (m.matches()) {
            return "home server " + m.group(1) + ": " + switch (m.group(2)) {
                case "tls.ca" -> "trusted CA";
                case "tls.certificate" -> "client certificate";
                case "secret" -> "shared secret";
                default -> m.group(2);
            };
        }
        return key.equals("proxy.enabled") ? "forwards realms" : key;
    }

    static Map<String, String> changes(Map<String, String> before, Map<String, String> after) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> keys = new TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (String k : keys) {
            String a = before.get(k);
            String b = after.get(k);
            if (!java.util.Objects.equals(a, b)) {
                out.put(words(k), value(k, a) + " → " + value(k, b));
            }
        }
        return out;
    }

    /** A value in a change's words: a certificate by its name ({@code rv-cert-test}, not {@code db:…}), none as default's. */
    static String value(String key, String v) {
        // a key file's "none" stays: its key then comes with the stored certificate, not from default
        boolean certificate = key.endsWith(".certificate") || key.endsWith(".ca");
        if (v == null) {
            return certificate ? "default's" : "none";
        }
        return certificate ? v.replaceFirst("^db:", "") : v;
    }

    /** Whether this edit weakens who may send: a catch-all added, or its range changed. */
    boolean weakens(Map<String, String> before) {
        return catchAll() && !catchAllAddress.equals(before.getOrDefault("catch-all.address", ""));
    }
}
