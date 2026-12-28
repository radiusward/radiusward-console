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
        return List.of(
                new Picker("eapSource", "Server certificate", "what phones and laptops check before they send a"
                        + " password: renewed from the same CA, they keep trusting it", eapCertificates(form, page, name)),
                new Picker("eapCaSource", "CA of users' certificates", "EAP-TLS: only certificates it signed log in",
                        eapCas(form, page, name)));
    }

    private static List<Option> eapCertificates(AuthForm form, Certificates.Page page, String name) {
        List<Option> stored = new ArrayList<>();
        // default's certificates: its EAP one, else those it shows on RadSec and TACACS+ (any server certificate
        // serves EAP); each once, chosen again when the form names the same files or name
        List<Certificates.Context> defaults = eachOnce(page, Certificates.Context::certificate);
        Certificates.Context picked = defaults.stream()
                .filter(d -> form.eapCertificate().equals(d.certificate())).findFirst().orElse(null);
        String chosen = picked != null ? value(picked) : form.eapSource();
        for (Certificates.ServerRow r : page.certificates()) {
            if (r.stored() != null && r.leaf() != null) {
                String value = "db:" + r.stored().name();
                String others = others(r.virtualServers(), name);
                stored.add(new Option(value, r.leaf().cn() + " — " + r.stored().name() + ", until " + r.leaf().until()
                        + (others.isEmpty() ? "" : " · also " + others), value.equals(chosen)));
            }
        }
        return options("none: no TLS-based EAP", chosen, defaults.stream().map(d -> new Option(value(d),
                (d.chain().isEmpty() ? d.certificate() : d.chain().getFirst().cn()) + " — default's " + family(d.use())
                        + " certificate" + inFile(d.certificate()), d == picked)).toList(), stored);
    }

    private static List<Option> eapCas(AuthForm form, Certificates.Page page, String name) {
        List<Option> stored = new ArrayList<>();
        List<Certificates.Context> defaults = eachOnce(page, Certificates.Context::ca);
        Certificates.Context picked = defaults.stream()
                .filter(d -> form.eapCa().equals(d.ca())).findFirst().orElse(null);
        String chosen = picked != null ? value(picked) : form.eapCaSource();
        for (Certificates.CaRow r : page.cas()) {
            if (r.stored() != null) {
                String value = "db:" + r.stored().name();
                String others = others(r.virtualServers(), name);
                stored.add(new Option(value, r.title() + " — " + r.stored().name() + (others.isEmpty() ? ""
                        : " · " + others + "'s too"), value.equals(chosen)));
            }
        }
        return options("none: EAP-TLS off", chosen, defaults.stream().map(d -> new Option(value(d),
                (d.trusted().isEmpty() ? d.ca() : d.trusted().getFirst().cn()) + " — default's " + family(d.use())
                        + " CA" + inFile(d.ca()), d == picked)).toList(), stored);
    }

    /** Default's contexts that have a certificate or CA ({@code of}), each one once. */
    private static List<Certificates.Context> eachOnce(Certificates.Page page,
            java.util.function.Function<Certificates.Context, String> of) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        return Certificates.defaults(page).stream().filter(c -> of.apply(c) != null && seen.add(of.apply(c))).toList();
    }

    /**
     * A picker's choices: none, default's, the stored ones, what is set now when it is none of these, and a file.
     */
    private static List<Option> options(String none, String chosen, List<Option> defaults, List<Option> stored) {
        List<Option> out = new ArrayList<>();
        out.add(new Option("", none, chosen.isEmpty()));
        out.addAll(defaults);
        out.addAll(stored);
        Option file = new Option("file", "a file on every RADIUS server…", chosen.equals("file"));
        if (!file.selected() && out.stream().noneMatch(Option::selected)) {
            out.add(new Option(chosen, chosen + " (as set now)", true));
        }
        out.add(file);
        return List.copyOf(out);
    }

    private static String inFile(String value) {
        return value.startsWith("db:") ? "" : " (file)";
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
