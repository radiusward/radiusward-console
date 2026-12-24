/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.List;

/**
 * The certificate pickers of a virtual server's form (ADR 0076): for RadSec and DTLS, and for TACACS+ over TLS, the
 * server certificate and the trusted CA — default's, one of the configuration database ({@code db:<name>}), or the file
 * its settings already name, kept. A CA another virtual server uses is marked, so a tenant never trusts another's by
 * mistake.
 */
final class CertificatePickers {

    private CertificatePickers() {}

    /** One choice: the setting's value ({@code ""}: default's) and how it reads. */
    public record Option(String value, String text, boolean selected) {}

    /** One picker: its form field, label, note and choices. */
    public record Picker(String field, String label, String note, List<Option> options) {}

    /**
     * The four pickers for {@code form} of virtual server {@code name}; {@code page} may be one that failed to read:
     * then default's and what the settings name only.
     */
    static List<Picker> of(VirtualServerForm form, Certificates.Page page, String name) {
        return List.of(
                server(form.radsecCertificate(), "radsecCertificate", "RadSec and DTLS: server certificate",
                        "what the access points and controllers check", page, name, "radsec"),
                ca(form.radsecCa(), "radsecCa", "RadSec and DTLS: trusted CA",
                        "only certificates it signed are accepted from devices", page, name, "radsec"),
                server(form.tacacsCertificate(), "tacacsCertificate", "TACACS+ over TLS: server certificate",
                        "what the switches and routers check", page, name, "tacacs"),
                ca(form.tacacsCa(), "tacacsCa", "TACACS+ over TLS: trusted CA",
                        "only certificates it signed are accepted from devices", page, name, "tacacs"));
    }

    private static Picker server(String current, String field, String label, String note, Certificates.Page page,
            String name, String family) {
        List<Option> out = new ArrayList<>();
        String defaults = "default's";
        for (Certificates.ServerRow r : page.certificates()) {
            if (r.contexts().stream().anyMatch(c -> c.use().equals(family)) && r.leaf() != null) {
                defaults = "default's — " + r.leaf().cn() + " (" + r.keptIn() + ")";
            }
        }
        out.add(new Option("", defaults, current.isEmpty()));
        boolean found = current.isEmpty();
        for (Certificates.ServerRow r : page.certificates()) {
            if (r.stored() == null || r.leaf() == null) {
                continue;
            }
            String value = "db:" + r.stored().name();
            String others = others(r.virtualServers(), name);
            out.add(new Option(value, r.leaf().cn() + " — " + r.stored().name() + ", until " + r.leaf().until()
                    + (others.isEmpty() ? "" : " · also " + others), value.equals(current)));
            found |= value.equals(current);
        }
        if (!found) { // a file, or a stored one the servers do not report now: kept as it is
            out.add(new Option(current, (VirtualServerForm.file(current) ? "file " : "") + current + " (as set now)",
                    true));
        }
        return new Picker(field, label, note, List.copyOf(out));
    }

    private static Picker ca(String current, String field, String label, String note, Certificates.Page page,
            String name, String family) {
        List<Option> out = new ArrayList<>();
        String defaults = "default's";
        for (Certificates.CaRow r : page.cas()) {
            if (r.contexts().stream().anyMatch(c -> c.use().equals(family))) {
                defaults = "default's — " + r.title() + " (" + r.keptIn() + ")";
            }
        }
        out.add(new Option("", defaults, current.isEmpty()));
        boolean found = current.isEmpty();
        for (Certificates.CaRow r : page.cas()) {
            if (r.stored() == null) {
                continue;
            }
            String value = "db:" + r.stored().name();
            String others = others(r.virtualServers(), name);
            out.add(new Option(value, r.title() + " — " + r.stored().name() + (others.isEmpty() ? ""
                    : " · " + others + "'s too"), value.equals(current)));
            found |= value.equals(current);
        }
        if (!found) {
            out.add(new Option(current, (VirtualServerForm.file(current) ? "file " : "") + current + " (as set now)",
                    true));
        }
        return new Picker(field, label, note, List.copyOf(out));
    }

    /**
     * The EAP pickers of the Authentication tab: its server certificate and the CA of users' certificates (EAP-TLS) —
     * none, one of the configuration database, or a file on every RADIUS server ({@code file}, its path beside).
     */
    static List<Picker> eap(AuthForm form, Certificates.Page page, String name) {
        List<Option> certs = new ArrayList<>();
        // default's certificates: its EAP one, else those it shows on RadSec and TACACS+ (any server certificate
        // serves EAP); each once, chosen again when the form names the same files or name
        List<Certificates.Context> defaults = new ArrayList<>();
        for (Certificates.Context c : Certificates.defaults(page)) {
            if (defaults.stream().noneMatch(d -> d.certificate().equals(c.certificate()))) {
                defaults.add(c);
            }
        }
        Certificates.Context picked = defaults.stream()
                .filter(d -> form.eapCertificate().equals(d.certificate())).findFirst().orElse(null);
        String cert = picked != null ? value(picked) : form.eapSource();
        certs.add(new Option("", "none: no TLS-based EAP", cert.isEmpty()));
        for (Certificates.Context d : defaults) {
            certs.add(new Option(value(d), (d.chain().isEmpty() ? d.certificate() : d.chain().getFirst().cn())
                    + " — default's " + family(d.use()) + " certificate" + (d.certificate().startsWith("db:") ? ""
                    : " (file)"), d == picked));
        }
        boolean found = cert.isEmpty() || cert.equals("file") || picked != null;
        for (Certificates.ServerRow r : page.certificates()) {
            if (r.stored() != null && r.leaf() != null) {
                String value = "db:" + r.stored().name();
                String others = others(r.virtualServers(), name);
                certs.add(new Option(value, r.leaf().cn() + " — " + r.stored().name() + ", until " + r.leaf().until()
                        + (others.isEmpty() ? "" : " · also " + others), value.equals(cert)));
                found |= value.equals(cert);
            }
        }
        if (!found) {
            certs.add(new Option(cert, cert + " (as set now)", true));
        }
        certs.add(new Option("file", "a file on every RADIUS server…", cert.equals("file")));
        List<Option> cas = new ArrayList<>();
        List<Certificates.Context> defaultCas = new ArrayList<>();
        for (Certificates.Context c : Certificates.defaults(page)) {
            if (c.ca() != null && defaultCas.stream().noneMatch(d -> d.ca().equals(c.ca()))) {
                defaultCas.add(c);
            }
        }
        Certificates.Context caPicked = defaultCas.stream()
                .filter(d -> form.eapCa().equals(d.ca())).findFirst().orElse(null);
        String ca = caPicked != null ? value(caPicked) : form.eapCaSource();
        cas.add(new Option("", "none: EAP-TLS off", ca.isEmpty()));
        for (Certificates.Context d : defaultCas) {
            String title = d.trusted().isEmpty() ? d.ca() : d.trusted().getFirst().cn();
            cas.add(new Option(value(d), title + " — default's " + family(d.use()) + " CA"
                    + (d.ca().startsWith("db:") ? "" : " (file)"), d == caPicked));
        }
        found = ca.isEmpty() || ca.equals("file") || caPicked != null;
        for (Certificates.CaRow r : page.cas()) {
            if (r.stored() != null) {
                String value = "db:" + r.stored().name();
                String others = others(r.virtualServers(), name);
                cas.add(new Option(value, r.title() + " — " + r.stored().name() + (others.isEmpty() ? ""
                        : " · " + others + "'s too"), value.equals(ca)));
                found |= value.equals(ca);
            }
        }
        if (!found) {
            cas.add(new Option(ca, ca + " (as set now)", true));
        }
        cas.add(new Option("file", "a file on every RADIUS server…", ca.equals("file")));
        return List.of(
                new Picker("eapSource", "Server certificate", "what phones and laptops check before they send a"
                        + " password: renewed from the same CA, they keep trusting it", List.copyOf(certs)),
                new Picker("eapCaSource", "CA of users' certificates", "EAP-TLS: only certificates it signed log in",
                        List.copyOf(cas)));
    }

    /** The picker's value for default's context: {@code default} for EAP's, {@code default:<use>} for another's. */
    private static String value(Certificates.Context d) {
        return d.use().equals("eap") ? AuthForm.DEFAULTS : AuthForm.DEFAULTS + ":" + d.use();
    }

    private static String family(String use) {
        return switch (use) {
            case "eap" -> "EAP";
            case "radsec" -> "RadSec";
            default -> "TACACS+";
        };
    }

    /** The virtual servers other than {@code name}, comma-separated. */
    private static String others(List<String> virtualServers, String name) {
        return String.join(", ", virtualServers.stream().filter(v -> !v.equals(name)).toList());
    }
}
