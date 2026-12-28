/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeSet;

/** A CA devices' certificates must chain to. */
public record CaRow(String key, StoredCertificate stored, List<Cert> cas, List<LoadedServer.Context> contexts,
        List<String> inherited) {

    public String keptIn() {
        return stored != null ? "console" : "file";
    }

    public String name() {
        return stored != null ? stored.name() : key.substring(key.lastIndexOf('/') + 1);
    }

    public String file() {
        return stored != null ? "" : key;
    }

    /** Its CAs' common names, the first one's if several. */
    public String title() {
        return cas.isEmpty() ? name() : cas.getFirst().cn() + (cas.size() > 1 ? " and " + (cas.size() - 1) + " more" : "");
    }

    public List<String> sameAs() {
        return stored == null ? List.of() : stored.sameAs();
    }

    public String issuer() {
        if (cas.isEmpty()) {
            return "";
        }
        Cert c = cas.getFirst();
        return c.selfSigned() ? "its own root" : "issued by " + c.issuerCn();
    }

    public List<String> virtualServers() {
        return CertificateWords.virtualServers(contexts, stored, inherited);
    }

    public List<String> namedBy() {
        return CertificateWords.badges(named());
    }

    public int moreNamedBy() {
        return named().size() - namedBy().size();
    }

    /** Those that name it themselves, without the ones that use default's. */
    private List<String> named() {
        return virtualServers().stream().filter(v -> !inherited.contains(v)).toList();
    }

    public String inheritedText() {
        return CertificateWords.inheritedWords(inherited);
    }

    /** What devices it is trusted for, in words. */
    public String trustedFor() {
        TreeSet<String> out = new TreeSet<>();
        contexts.forEach(c -> out.add(CertificateWords.devices(c.family())));
        if (stored != null) {
            stored.usedBy().forEach(u -> out.add(CertificateWords.devices(u.setting().substring(0,
                    u.setting().indexOf('.')))));
        }
        return String.join("; ", out);
    }

    /** The earliest expiry of its CAs. */
    public Cert first() {
        return cas.stream().min(java.util.Comparator.comparing(Cert::notAfter)).orElse(null);
    }

    private LoadedServer.Context one() {
        return contexts.isEmpty() ? null : contexts.getFirst();
    }

    /** How certificates of its devices are checked for revocation, in words. */
    public String revocationText() {
        LoadedServer.Context c = one();
        if (c == null) {
            return "";
        }
        return switch (c.revocation()) {
            case "crl" -> c.crlNextUpdate() == null ? "CRL" : "CRL · next update " + CertificateWords.in(c.crlNextUpdate());
            case "ocsp" -> "OCSP" + (c.ocspUrl() == null ? " from each certificate's responder" : " · " + c.ocspUrl());
            default -> "not checked";
        };
    }

    public String failText() {
        LoadedServer.Context c = one();
        if (c == null || "none".equals(c.revocation())) {
            return "";
        }
        return c.softFail() ? "unreachable: logins go on (soft-fail)" : "unreachable: logins refused (hard-fail)";
    }

    /** Whether a device is refused while its revocation cannot be checked. */
    public boolean hardFail() {
        LoadedServer.Context c = one();
        return c != null && !"none".equals(c.revocation()) && !c.softFail();
    }

    /** Bad for a CRL whose next update has passed, warn within a day. */
    public String revocationTone() {
        LoadedServer.Context c = one();
        if (c == null || c.crlNextUpdate() == null) {
            return "";
        }
        Duration left = Duration.between(Instant.now(), c.crlNextUpdate());
        return left.isNegative() ? "bad" : left.toHours() < 24 ? "warn" : "";
    }

    public String selectKey() {
        return java.net.URLEncoder.encode(key, java.nio.charset.StandardCharsets.UTF_8);
    }
}
