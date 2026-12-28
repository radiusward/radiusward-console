/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** A server certificate: kept in the database, a file, or both views of the same one. */
public record CertificateRow(String key, StoredCertificate stored, List<Cert> chain,
        List<LoadedServer.Context> contexts, List<LoadedServer> servers, Instant checkedAt, java.util.Set<String> roots,
        List<String> inherited) {

    public Cert leaf() {
        return chain.isEmpty() ? null : chain.getFirst();
    }

    public String keptIn() {
        return stored != null ? "console" : "file";
    }

    /** Its name: a stored certificate's, or a file's name. */
    public String name() {
        return stored != null ? stored.name() : key.substring(key.lastIndexOf('/') + 1);
    }

    /** The path of a file the operator placed; empty for a stored one. */
    public String file() {
        return stored != null ? "" : key;
    }

    public List<String> virtualServers() {
        return CertificateWords.virtualServers(contexts, stored, inherited);
    }

    /** Those that name it themselves (or default, whose it is), as badges: up to three, else the first. */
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

    /** The virtual servers that present it because they use default's: in words, for the row and the panel. */
    public String inheritedText() {
        return CertificateWords.inheritedWords(inherited);
    }

    public String usedFor() {
        TreeSet<String> out = new TreeSet<>();
        contexts.forEach(c -> out.add(CertificateWords.family(c.family() + ".")));
        if (stored != null) {
            stored.usedBy().forEach(u -> out.add(CertificateWords.family(u.setting().substring(0,
                    u.setting().lastIndexOf('.') + 1))));
        }
        return String.join(" · ", out);
    }

    /** {@code ?selected=} of this row. */
    public String selectKey() {
        return java.net.URLEncoder.encode(key, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Whether the chain it sends ends at a root, or at an issuer devices must already trust. */
    public String chainText() {
        if (chain.isEmpty()) {
            return "";
        }
        List<String> names = new ArrayList<>();
        chain.forEach(c -> names.add(c.cn()));
        Cert last = chain.getLast();
        return String.join(" → ", names) + (last.selfSigned() ? "" : " → " + last.issuerCn() + " (not sent)");
    }

    /**
     * Whether devices may get the certificate alone while its issuer is an intermediate: not when its issuer is a
     * root the servers know (a stored CA, or one they trust).
     */
    public boolean maybeIncomplete() {
        return chain.size() == 1 && !chain.getFirst().selfSigned() && !roots.contains(chain.getFirst().issuer());
    }

    /** The stored certificate's warnings, the one about a missing intermediate left out when its issuer is a root. */
    public List<String> warnings() {
        if (stored == null) {
            return List.of();
        }
        return stored.warnings().stream().filter(w -> maybeIncomplete() || !w.startsWith("only the certificate"))
                .toList();
    }

    /** The other stored certificates with the same certificate (its fingerprint): an upload made twice. */
    public List<String> sameAs() {
        if (stored == null || leaf() == null) {
            return List.of();
        }
        return stored.sameAs();
    }

    /** The stored name under the certificate's, when it says something more. */
    public String storedName() {
        return stored == null || leaf() == null || stored.name().equals(leaf().cn()) ? "" : stored.name();
    }

    public State state() {
        return state(this);
    }

    public List<OnServer> onServers() {
        List<OnServer> out = new ArrayList<>();
        String expected = expected(this);
        for (LoadedServer s : servers) {
            List<LoadedServer.Context> mine = contexts.stream().filter(c -> c.serverId() == s.id()).toList();
            if (mine.isEmpty()) {
                continue;
            }
            String error = mine.stream().map(LoadedServer.Context::lastError).filter(e -> e != null).findFirst().orElse(null);
            String sha = mine.getFirst().presented();
            boolean matches = sha.equals(expected);
            String text = (matches ? "✓ " : "") + (s.stale() ? "not heard from since " + Times.clock(s.updatedAt())
                    : matches ? "serves it" : "serves another one, " + Cert.shortSha(sha))
                    + (error == null ? "" : "; a change did not load: " + ServerWords.plain(error));
            out.add(new OnServer(s.name(), matches && error == null && !s.stale(), text));
        }
        return out;
    }

    public String checkedText() {
        return Times.clock(checkedAt);
    }

    /** How a certificate stands on the RADIUS servers, for its row and its panel. */
    public record State(String tone, String text, String detail) {}

    /** What one RADIUS server serves of a certificate. */
    public record OnServer(String server, boolean matches, String text) {}

    /** The fingerprint every server should serve: the stored one's, or this server's for a file. */
    static String expected(CertificateRow r) {
        if (r.stored() != null && r.leaf() != null) {
            return r.leaf().sha256();
        }
        return r.contexts().isEmpty() ? "" : LoadedServer.first(r.contexts(), r.servers()).presented();
    }

    static State state(CertificateRow r) {
        if (r.contexts().isEmpty()) {
            return new State("", "not in use", "no virtual server names it yet");
        }
        String expected = expected(r);
        List<String> errors = new ArrayList<>();
        List<String> differ = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        TreeSet<Integer> serving = new TreeSet<>();
        for (LoadedServer s : r.servers()) {
            for (LoadedServer.Context c : r.contexts()) {
                if (c.serverId() != s.id()) {
                    continue;
                }
                serving.add(s.id());
                if (s.stale()) {
                    stale.add(s.name());
                } else if (c.lastError() != null) {
                    errors.add(s.name());
                } else if (!c.presented().equals(expected)) {
                    differ.add(s.name());
                }
            }
        }
        List<String> uniqueErrors = List.copyOf(new TreeSet<>(errors));
        List<String> uniqueDiffer = List.copyOf(new TreeSet<>(differ));
        if (!uniqueErrors.isEmpty()) {
            return new State("bad", "renewal did not load", String.join(", ", uniqueErrors) + " still serve"
                    + (uniqueErrors.size() == 1 ? "s" : "") + " the previous one");
        }
        if (!uniqueDiffer.isEmpty()) {
            return new State("warn", "differs", String.join(", ", uniqueDiffer) + " serve" + (uniqueDiffer.size() == 1
                    ? "s" : "") + " another one");
        }
        String note = stale.isEmpty() ? "" : "; " + String.join(", ", new TreeSet<>(stale)) + " not heard from";
        int n = serving.size() - new TreeSet<>(stale).size();
        return new State("ok", n <= 1 ? "loaded" : "same on all " + n, n <= 1 && r.servers().size() <= 1
                ? "on this RADIUS server" + note : "on every RADIUS server that reports" + note);
    }
}
