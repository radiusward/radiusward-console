/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What the page shows: the rows, or why they cannot be read; {@code usesProblem}: why it is not known which of
 * them are in use, when it is not.
 */
public record CertificatePage(List<CertificateRow> certificates, List<CaRow> cas, List<LoadedServer> servers,
        String problem, Instant checkedAt, String usesProblem) {

    public CertificatePage(List<CertificateRow> certificates, List<CaRow> cas, List<LoadedServer> servers,
            String problem, Instant checkedAt) {
        this(certificates, cas, servers, problem, checkedAt, null);
    }

    CertificatePage usesUnknown(String why) {
        return new CertificatePage(certificates, cas, servers, problem, checkedAt, why);
    }

    public boolean ok() {
        return problem == null;
    }

    public String checkedText() {
        return Times.clock(checkedAt);
    }

    public List<LoadedServer> staleServers() {
        return servers.stream().filter(LoadedServer::stale).toList();
    }

    /**
     * The rows of {@code stored} and {@code servers}: a server certificate or CA per source ({@code db:<name>} or a
     * file's path), each with the contexts of every server that use it; stored ones no server uses included.
     */
    static CertificatePage rows(List<StoredCertificate> stored, List<LoadedServer> servers, Instant now) {
        return rows(stored, servers, now, Map.of());
    }

    static CertificatePage rows(List<StoredCertificate> given, List<LoadedServer> servers, Instant now, Map<String,
            List<String>> inheriting) {
        List<StoredCertificate> stored = new ArrayList<>(); // each with the others of the same fingerprint: an upload twice
        for (StoredCertificate s : given) {
            stored.add(s.withSameAs(given.stream()
                    .filter(o -> o != s && !s.fingerprint().isEmpty() && o.fingerprint().equals(s.fingerprint()))
                    .map(StoredCertificate::name).toList()));
        }
        Map<String, StoredCertificate> byName = new TreeMap<>();
        stored.forEach(s -> byName.put(s.name(), s));
        Map<String, List<LoadedServer.Context>> certContexts = new TreeMap<>();
        Map<String, List<LoadedServer.Context>> caContexts = new TreeMap<>();
        for (LoadedServer s : servers) {
            for (LoadedServer.Context c : s.contexts()) {
                certContexts.computeIfAbsent(c.certificate(), k -> new ArrayList<>()).add(c);
                if (c.ca() != null) {
                    caContexts.computeIfAbsent(c.ca(), k -> new ArrayList<>()).add(c);
                }
            }
        }
        for (StoredCertificate s : stored) {
            (s.ca() ? caContexts : certContexts).computeIfAbsent("db:" + s.name(), k -> new ArrayList<>());
        }
        java.util.Set<String> roots = new java.util.HashSet<>(); // the roots the servers know: stored and trusted
        stored.stream().filter(StoredCertificate::ca).forEach(s -> s.certificates().stream().filter(Cert::selfSigned)
                .forEach(c -> roots.add(c.subject())));
        servers.forEach(s -> s.contexts().forEach(c -> c.trusted().stream().filter(Cert::selfSigned)
                .forEach(t -> roots.add(t.subject()))));
        List<CertificateRow> certs = new ArrayList<>();
        certContexts.forEach((key, contexts) -> {
            StoredCertificate s = key.startsWith("db:") ? byName.get(key.substring(3)) : null;
            List<Cert> chain = s != null ? s.certificates() : LoadedServer.first(contexts, servers).chain();
            certs.add(new CertificateRow(key, s, chain, List.copyOf(contexts), servers, now, java.util.Set.copyOf(roots),
                    inheritedOf(contexts, inheriting)));
        });
        List<CaRow> cas = new ArrayList<>();
        caContexts.forEach((key, contexts) -> {
            StoredCertificate s = key.startsWith("db:") ? byName.get(key.substring(3)) : null;
            List<Cert> list = s != null ? s.certificates() : LoadedServer.first(contexts, servers).trusted();
            cas.add(new CaRow(key, s, list, List.copyOf(contexts), inheritedOf(contexts, inheriting)));
        });
        java.util.Comparator<CertificateRow> soonest = java.util.Comparator.comparing(
                r -> r.leaf() == null ? Instant.MAX : r.leaf().notAfter());
        certs.sort(soonest);
        return new CertificatePage(List.copyOf(certs), List.copyOf(cas), List.copyOf(servers), null, now);
    }

    /**
     * The virtual servers that use default's certificate and CA without naming their own, by family ({@code radsec}
     * for RadSec and DTLS, {@code tacacs} for TACACS+ over TLS, {@code eap}): those with such a port and no context of
     * their own, and for EAP those without authentication of their own.
     */
    static Map<String, List<String>> inheriting(List<VirtualServers.VirtualServer> all, List<LoadedServer> servers) {
        java.util.Set<String> own = new java.util.HashSet<>();
        servers.forEach(s -> s.contexts().forEach(c -> own.add(c.use())));
        Map<String, List<String>> out = new TreeMap<>();
        for (VirtualServers.VirtualServer v : all) {
            if (v.isDefault()) {
                continue;
            }
            if ((v.port("radsec").isPresent() || v.port("dtls").isPresent()) && !own.contains("radsec:" + v.name())) {
                out.computeIfAbsent("radsec", k -> new ArrayList<>()).add(v.name());
            }
            if (v.port("tacacs-tls").isPresent() && !own.contains("tacacs:" + v.name())) {
                out.computeIfAbsent("tacacs", k -> new ArrayList<>()).add(v.name());
            }
            if (!v.ownAuthentication() && v.port("auth").isPresent() && !own.contains("eap:" + v.name())) {
                out.computeIfAbsent("eap", k -> new ArrayList<>()).add(v.name());
            }
        }
        return out;
    }

    /** The virtual servers inheriting default's contexts among {@code contexts} (those without a virtual server's). */
    private static List<String> inheritedOf(List<LoadedServer.Context> contexts, Map<String, List<String>> inheriting) {
        TreeSet<String> out = new TreeSet<>();
        contexts.stream().filter(c -> !c.use().contains(":"))
                .forEach(c -> out.addAll(inheriting.getOrDefault(c.family(), List.of())));
        return List.copyOf(out);
    }

    /** Default's TLS contexts as this RADIUS server loaded them: EAP first, then RadSec and DTLS, then TACACS+. */
    static List<LoadedServer.Context> defaults(CertificatePage page) {
        List<LoadedServer.Context> out = new ArrayList<>();
        for (String use : List.of("eap", "radsec", "tacacs")) {
            for (LoadedServer s : page.servers()) {
                if (s.self()) {
                    s.contexts().stream().filter(c -> c.use().equals(use)).forEach(out::add);
                }
            }
        }
        return out;
    }

    /** Default's context of {@code use} ({@code eap}, {@code radsec}, {@code tacacs}); {@code null} for none. */
    static LoadedServer.Context defaults(CertificatePage page, String use) {
        return defaults(page).stream().filter(c -> c.use().equals(use)).findFirst().orElse(null);
    }

    /** What a virtual server presents on one family of transports: its certificate and CA, its own or default's. */
    public record Presented(String transports, CertificateRow certificate, CaRow ca, boolean defaults) {}

    /** What presents the certificate that expires first ({@code EAP}, {@code RadSec and DTLS}); empty without one. */
    public static String firstToExpire(List<Presented> presented) {
        Cert first = fewestDays(presented);
        for (Presented p : presented) {
            if (first != null && p.certificate() != null && p.certificate().leaf() == first) {
                return p.transports();
            }
        }
        return "";
    }

    /** The certificate it presents that expires first: for the summary line; {@code null} when it presents none. */
    public static Cert fewestDays(List<Presented> presented) {
        Cert first = null;
        for (Presented p : presented) {
            Cert c = p.certificate() == null ? null : p.certificate().leaf();
            if (c != null && (first == null || c.notAfter().isBefore(first.notAfter()))) {
                first = c;
            }
        }
        return first;
    }

    /**
     * What virtual server {@code v} presents, by transport: RadSec and DTLS, TACACS+ over TLS, EAP — each that it
     * has, from what the RADIUS servers loaded for it, or for default when it uses default's.
     */
    static List<Presented> presentedBy(CertificatePage page, VirtualServers.VirtualServer v) {
        List<Presented> out = new ArrayList<>();
        java.util.Set<String> loaded = new java.util.HashSet<>();
        page.servers().forEach(s -> s.contexts().forEach(c -> loaded.add(c.use())));
        String[][] families = {{"radsec", "RadSec and DTLS"}, {"tacacs", "TACACS+ over TLS"}, {"eap", "EAP"}};
        for (String[] f : families) {
            boolean has = switch (f[0]) {
                case "radsec" -> v.port("radsec").isPresent() || v.port("dtls").isPresent();
                case "tacacs" -> v.port("tacacs-tls").isPresent();
                default -> v.port("auth").isPresent();
            };
            String own = f[0] + ":" + v.name();
            String use = v.isDefault() ? f[0] : loaded.contains(own) ? own : f[0];
            if (!has || !loaded.contains(use)) {
                continue;
            }
            CertificateRow cert = page.certificates().stream()
                    .filter(r -> r.contexts().stream().anyMatch(c -> c.use().equals(use))).findFirst().orElse(null);
            CaRow ca = page.cas().stream()
                    .filter(r -> r.contexts().stream().anyMatch(c -> c.use().equals(use))).findFirst().orElse(null);
            out.add(new Presented(f[1], cert, ca, !v.isDefault() && use.equals(f[0])));
        }
        return out;
    }
}
