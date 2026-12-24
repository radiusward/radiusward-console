/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Operators;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * The certificates the RADIUS servers show to devices and the CAs they trust from them (ADR 0076), as the
 * Certificates page shows them: those kept in the configuration database ({@code /certificates}) with what every
 * server loaded ({@code /certificates/_loaded}), files the operator placed included. Certificates of the database are
 * added, renewed and deleted here; a key goes to the servers once and is never shown.
 */
@ApplicationScoped
public class Certificates {

    static final String AREA = "Certificates";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);


    /** The extended key uses in words; another one as its OID. */
    private static final Map<String, String> USES = Map.of(
            "1.3.6.1.5.5.7.3.1", "Server Authentication",
            "1.3.6.1.5.5.7.3.2", "Client Authentication",
            "2.5.29.37.0", "any use");

    /** The longest validity Apple devices accept for a TLS server certificate. */
    static final long APPLE_DAYS = 398;

    /** One certificate as a RADIUS server read it. */
    public record Cert(String subject, String issuer, List<String> names, String keyType, int keyBits, boolean ca,
            List<String> uses, String serial, String sha256, Instant notBefore, Instant notAfter) {

        static Cert of(JsonObject o) {
            List<String> names = new ArrayList<>();
            o.getJsonArray("names", new JsonArray()).forEach(n -> names.add(String.valueOf(n)));
            List<String> uses = new ArrayList<>();
            o.getJsonArray("uses", new JsonArray()).forEach(n -> uses.add(String.valueOf(n)));
            return new Cert(o.getString("subject", ""), o.getString("issuer", ""), List.copyOf(names),
                    o.getString("keyType", ""), o.getInteger("keyBits", 0), o.getBoolean("ca", false),
                    List.copyOf(uses), o.getString("serial", ""), o.getString("sha256", ""),
                    Instant.parse(o.getString("notBefore")), Instant.parse(o.getString("notAfter")));
        }

        static List<Cert> all(JsonArray list) {
            List<Cert> out = new ArrayList<>();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    out.add(of(list.getJsonObject(i)));
                }
            }
            return List.copyOf(out);
        }

        /** Its common name, or the whole subject without one. */
        public String cn() {
            return commonName(subject);
        }

        public String issuerCn() {
            return commonName(issuer);
        }

        public boolean selfSigned() {
            return subject.equals(issuer);
        }

        /** Whole days until it expires; negative once it has. */
        public long daysLeft() {
            return Math.floorDiv(Duration.between(Instant.now(), notAfter).toHours(), 24);
        }

        /** How its expiry is shown: bad within 14 days or expired, warn within 30, ok after. */
        public String tone() {
            long d = daysLeft();
            return d <= 14 ? "bad" : d <= 30 ? "warn" : "ok";
        }

        public String validText() {
            long d = daysLeft();
            if (notAfter.isBefore(Instant.now())) {
                return "expired " + (d == -1 ? "yesterday" : -d + " days ago");
            }
            return d <= 30 ? (d == 0 ? "expires today" : d + (d == 1 ? " day left" : " days left")) : d + " days";
        }

        /** The day it expires, as {@code 23 Dec 2026}. */
        public String until() {
            return DATE.format(notAfter);
        }

        public String from() {
            return DATE.format(notBefore);
        }

        public long validityDays() {
            return Duration.between(notBefore, notAfter).toDays();
        }

        /** Valid for longer than Apple devices accept for a TLS server certificate. */
        public boolean overApple() {
            return validityDays() > APPLE_DAYS;
        }

        /** Its key in words: {@code ECDSA P-256}, {@code RSA 2048}. */
        public String keyText() {
            return switch (keyType) {
                case "EC" -> "ECDSA P-" + keyBits;
                case "RSA" -> "RSA " + keyBits;
                default -> keyType + (keyBits > 0 ? " " + keyBits : "");
            };
        }

        public boolean weakKey() {
            return "RSA".equals(keyType) && keyBits < 2048;
        }

        /** Its extended key uses in words; {@code any} when it lists none. */
        public String usesText() {
            if (uses.isEmpty()) {
                return "any (no extended key use)";
            }
            List<String> out = new ArrayList<>();
            uses.forEach(u -> out.add(USES.getOrDefault(u, u)));
            return String.join(", ", out);
        }

        public boolean serverAuth() {
            return uses.isEmpty() || uses.contains("1.3.6.1.5.5.7.3.1") || uses.contains("2.5.29.37.0");
        }

        public boolean dnsName() {
            return names.stream().anyMatch(n -> n.startsWith("DNS:"));
        }

        public String namesText() {
            return names.isEmpty() ? "" : String.join(", ", names);
        }

        /** The first and last groups of its fingerprint, for a narrow cell: {@code 9B:2E:61:…:C4:07}. */
        public String shortSha256() {
            return sha256.length() > 24 ? sha256.substring(0, 8) + ":…:" + sha256.substring(sha256.length() - 5)
                    : sha256;
        }
    }

    /** A setting that names a stored certificate: its virtual server and the key ({@code radsec.ca}). */
    public record Use(String virtualServer, String setting) {

        /** What the setting uses it for, in words. */
        public String text() {
            return family(setting.substring(0, setting.lastIndexOf('.') + 1)) + (setting.endsWith(".ca") ? " (CA)" : "");
        }
    }

    /** A certificate of the configuration database. */
    public record Stored(String name, String kind, long version, Instant changedAt, String changedBy,
            List<String> problems, List<String> warnings, boolean endsAtRoot, List<Cert> certificates,
            List<Use> usedBy, List<String> sameAs) {

        public Stored(String name, String kind, long version, Instant changedAt, String changedBy,
                List<String> problems, List<String> warnings, boolean endsAtRoot, List<Cert> certificates,
                List<Use> usedBy) {
            this(name, kind, version, changedAt, changedBy, problems, warnings, endsAtRoot, certificates, usedBy,
                    List.of());
        }

        /** Its fingerprint: the certificate's, or a CA's first one; empty without. */
        String fingerprint() {
            return certificates.isEmpty() ? "" : certificates.getFirst().sha256();
        }

        Stored withSameAs(List<String> others) {
            return new Stored(name, kind, version, changedAt, changedBy, problems, warnings, endsAtRoot, certificates,
                    usedBy, List.copyOf(others));
        }

        static Stored of(JsonObject o) {
            List<String> problems = new ArrayList<>();
            o.getJsonArray("problems", new JsonArray()).forEach(p -> problems.add(ServerWords.plain(String.valueOf(p))));
            List<String> warnings = new ArrayList<>();
            o.getJsonArray("warnings", new JsonArray()).forEach(p -> warnings.add(String.valueOf(p)));
            List<Use> used = new ArrayList<>();
            JsonArray u = o.getJsonArray("usedBy", new JsonArray());
            for (int i = 0; i < u.size(); i++) {
                used.add(new Use(u.getJsonObject(i).getString("virtualServer", ""),
                        u.getJsonObject(i).getString("setting", "")));
            }
            String changed = o.getString("changedAt");
            return new Stored(o.getString("name"), o.getString("kind", "server"), o.getLong("version", -1L),
                    changed == null ? null : Instant.parse(changed), o.getString("changedBy", ""), List.copyOf(problems),
                    List.copyOf(warnings), o.getBoolean("endsAtRoot", false), Cert.all(o.getJsonArray("certificates")),
                    List.copyOf(used));
        }

        public boolean ca() {
            return "ca".equals(kind);
        }

        /** When it was stored or renewed: {@code 20 Dec 2026 16:08 UTC}. */
        public String changedText() {
            return changedAt == null ? "" : Times.dayTime(changedAt);
        }
    }

    /** One TLS context of one RADIUS server: what it loaded. */
    public record Context(int serverId, String use, String family, String virtualServer, String certificate, String key,
            String ca,
            String revocation, boolean softFail, String ocspUrl, Instant crlNextUpdate, Instant loadedAt, long reloads,
            long reloadFailures, String lastError, Instant lastErrorAt, List<Cert> chain, List<Cert> trusted) {

        static Context of(int serverId, JsonObject o) {
            return new Context(serverId, o.getString("use", ""), o.getString("family", ""),
                    o.getString("virtualServer", "default"), o.getString("certificate", ""), o.getString("key", ""),
                    o.getString("ca"),
                    o.getString("revocation", "none"), o.getBoolean("softFail", false), o.getString("ocspUrl"),
                    instant(o.getString("crlNextUpdate")), instant(o.getString("loadedAt")), o.getLong("reloads", 0L),
                    o.getLong("reloadFailures", 0L), o.getString("lastError"), instant(o.getString("lastErrorAt")),
                    Cert.all(o.getJsonArray("chain")), Cert.all(o.getJsonArray("trusted")));
        }

        /** The SHA-256 of the certificate it presents; empty before one loaded. */
        String presented() {
            return chain.isEmpty() ? "" : chain.getFirst().sha256();
        }
    }

    /** One RADIUS server's report. */
    public record Server(int id, boolean self, boolean stale, Instant updatedAt, List<Context> contexts) {

        public String name() {
            return "server " + id;
        }
    }

    /** How a certificate stands on the RADIUS servers, for its row and its panel. */
    public record State(String tone, String text, String detail) {}

    /** What one RADIUS server serves of a certificate. */
    public record OnServer(String server, boolean matches, String text) {}

    /** A server certificate: kept in the database, a file, or both views of the same one. */
    public record ServerRow(String key, Stored stored, List<Cert> chain, List<Context> contexts, List<Server> servers,
            Instant checkedAt, java.util.Set<String> roots, List<String> inherited) {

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
            TreeSet<String> out = new TreeSet<>();
            contexts.forEach(c -> out.add(c.virtualServer()));
            if (stored != null) {
                stored.usedBy().forEach(u -> out.add(u.virtualServer()));
            }
            out.addAll(inherited);
            return List.copyOf(out);
        }

        /** Those that name it themselves (or default, whose it is), as badges: up to three, else the first. */
        public List<String> namedBy() {
            List<String> named = virtualServers().stream().filter(v -> !inherited.contains(v)).toList();
            return named.size() <= 3 ? named : named.subList(0, 1);
        }

        public int moreNamedBy() {
            return (int) virtualServers().stream().filter(v -> !inherited.contains(v)).count() - namedBy().size();
        }

        /** The virtual servers that present it because they use default's: in words, for the row and the panel. */
        public String inheritedText() {
            return inheritedWords(inherited);
        }

        public String usedFor() {
            TreeSet<String> out = new TreeSet<>();
            contexts.forEach(c -> out.add(family(c.family() + ".")));
            if (stored != null) {
                stored.usedBy().forEach(u -> out.add(family(u.setting().substring(0, u.setting().lastIndexOf('.') + 1))));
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
            return Certificates.state(this);
        }

        public List<OnServer> onServers() {
            List<OnServer> out = new ArrayList<>();
            String expected = expected(this);
            for (Server s : servers) {
                List<Context> mine = contexts.stream().filter(c -> c.serverId() == s.id()).toList();
                if (mine.isEmpty()) {
                    continue;
                }
                String error = mine.stream().map(Context::lastError).filter(e -> e != null).findFirst().orElse(null);
                String sha = mine.getFirst().presented();
                boolean matches = sha.equals(expected);
                String text = (matches ? "✓ " : "") + (s.stale() ? "not heard from since " + Times.clock(s.updatedAt()) : matches ? "serves it" : "serves another one, " + shortSha(sha))
                        + (error == null ? "" : "; a change did not load: " + ServerWords.plain(error));
                out.add(new OnServer(s.name(), matches && error == null && !s.stale(), text));
            }
            return out;
        }

        public String checkedText() {
            return Times.clock(checkedAt);
        }
    }

    /** A CA devices' certificates must chain to. */
    public record CaRow(String key, Stored stored, List<Cert> cas, List<Context> contexts, List<String> inherited) {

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
            TreeSet<String> out = new TreeSet<>();
            contexts.forEach(c -> out.add(c.virtualServer()));
            if (stored != null) {
                stored.usedBy().forEach(u -> out.add(u.virtualServer()));
            }
            out.addAll(inherited);
            return List.copyOf(out);
        }

        public List<String> namedBy() {
            List<String> named = virtualServers().stream().filter(v -> !inherited.contains(v)).toList();
            return named.size() <= 3 ? named : named.subList(0, 1);
        }

        public int moreNamedBy() {
            return (int) virtualServers().stream().filter(v -> !inherited.contains(v)).count() - namedBy().size();
        }

        public String inheritedText() {
            return inheritedWords(inherited);
        }

        /** What devices it is trusted for, in words. */
        public String trustedFor() {
            TreeSet<String> out = new TreeSet<>();
            contexts.forEach(c -> out.add(devices(c.family())));
            if (stored != null) {
                stored.usedBy().forEach(u -> out.add(devices(u.setting().substring(0, u.setting().indexOf('.')))));
            }
            return String.join("; ", out);
        }

        /** The earliest expiry of its CAs. */
        public Cert first() {
            return cas.stream().min(java.util.Comparator.comparing(Cert::notAfter)).orElse(null);
        }

        private Context one() {
            return contexts.isEmpty() ? null : contexts.getFirst();
        }

        /** How certificates of its devices are checked for revocation, in words. */
        public String revocationText() {
            Context c = one();
            if (c == null) {
                return "";
            }
            return switch (c.revocation()) {
                case "crl" -> c.crlNextUpdate() == null ? "CRL" : "CRL · next update " + in(c.crlNextUpdate());
                case "ocsp" -> "OCSP" + (c.ocspUrl() == null ? " from each certificate's responder" : " · " + c.ocspUrl());
                default -> "not checked";
            };
        }

        public String failText() {
            Context c = one();
            if (c == null || "none".equals(c.revocation())) {
                return "";
            }
            return c.softFail() ? "unreachable: logins go on (soft-fail)" : "unreachable: logins refused (hard-fail)";
        }

        /** Whether a device is refused while its revocation cannot be checked. */
        public boolean hardFail() {
            Context c = one();
            return c != null && !"none".equals(c.revocation()) && !c.softFail();
        }

        /** Bad for a CRL whose next update has passed, warn within a day. */
        public String revocationTone() {
            Context c = one();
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

    /** Default's EAP context as this RADIUS server loaded it; {@code null} when default does no TLS-based EAP. */
    static Context defaultsEap(Page page) {
        return defaults(page).stream().filter(c -> c.use().equals("eap")).findFirst().orElse(null);
    }

    /** Default's TLS contexts as this RADIUS server loaded them: EAP first, then RadSec and DTLS, then TACACS+. */
    static List<Context> defaults(Page page) {
        List<Context> out = new ArrayList<>();
        for (String use : List.of("eap", "radsec", "tacacs")) {
            for (Server s : page.servers()) {
                if (s.self()) {
                    s.contexts().stream().filter(c -> c.use().equals(use)).forEach(out::add);
                }
            }
        }
        return out;
    }

    /** Default's context of {@code use} ({@code eap}, {@code radsec}, {@code tacacs}); {@code null} for none. */
    static Context defaults(Page page, String use) {
        return defaults(page).stream().filter(c -> c.use().equals(use)).findFirst().orElse(null);
    }

    /** What a virtual server presents on one family of transports: its certificate and CA, its own or default's. */
    public record Presented(String transports, ServerRow certificate, CaRow ca, boolean defaults) {}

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
    static List<Presented> presentedBy(Page page, VirtualServers.VirtualServer v) {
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
            ServerRow cert = page.certificates().stream()
                    .filter(r -> r.contexts().stream().anyMatch(c -> c.use().equals(use))).findFirst().orElse(null);
            CaRow ca = page.cas().stream()
                    .filter(r -> r.contexts().stream().anyMatch(c -> c.use().equals(use))).findFirst().orElse(null);
            out.add(new Presented(f[1], cert, ca, !v.isDefault() && use.equals(f[0])));
        }
        return out;
    }

    /** What the page shows: the rows, or why they cannot be read. */
    public record Page(List<ServerRow> certificates, List<CaRow> cas, List<Server> servers, String problem,
            Instant checkedAt) {

        public boolean ok() {
            return problem == null;
        }

        public String checkedText() {
            return Times.clock(checkedAt);
        }

        public List<Server> staleServers() {
            return servers.stream().filter(Server::stale).toList();
        }
    }

    /** What {@code POST /certificates/_check} read: whether it may be stored, why not, what it is. */
    public record Check(boolean storable, List<VirtualServerForm.Problem> refusals, List<String> warnings,
            boolean endsAtRoot, List<Cert> certificates, String problem) {

        public Cert first() {
            return certificates.isEmpty() ? null : certificates.getFirst();
        }

        public String chainText() {
            return new ServerRow("", null, certificates, List.of(), List.of(), Instant.now(), java.util.Set.of(),
                    List.of()).chainText();
        }
    }

    /** A write's outcome: its version, or the problems by form field, or why it failed. */
    public record Outcome(long version, List<VirtualServerForm.Problem> problems, String message, boolean conflict) {

        public boolean ok() {
            return version >= 0;
        }

        static Outcome failed(String message) {
            return new Outcome(-1, List.of(), message, false);
        }
    }

    @Inject
    @RestClient
    CertificatesApi api;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    /** The stored certificates and what every server loaded, as rows. */
    public Page page() {
        return page(List.of());
    }

    /** As {@link #page()}, with the virtual servers that use default's certificates shown among their users. */
    public Page page(List<VirtualServers.VirtualServer> virtualServers) {
        Answer stored = send(() -> api.list());
        if (stored.problem() != null) {
            return new Page(List.of(), List.of(), List.of(), stored.problem(), Instant.now());
        }
        if (stored.status() == 404 || stored.status() == 405) {
            return new Page(List.of(), List.of(), List.of(), "The RADIUS servers are from before certificates in the"
                    + " configuration database (they need radiusward with ADR 0076).", Instant.now());
        }
        if (stored.status() != 200) {
            return new Page(List.of(), List.of(), List.of(), "The RADIUS server answered " + stored.status() + ".",
                    Instant.now());
        }
        List<Stored> all = new ArrayList<>();
        JsonArray list = new JsonObject(stored.body()).getJsonArray("certificates", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            all.add(Stored.of(list.getJsonObject(i)));
        }
        Answer loaded = send(() -> api.loaded());
        List<Server> servers = new ArrayList<>();
        if (loaded.problem() == null && loaded.status() == 200) {
            JsonArray s = new JsonObject(loaded.body()).getJsonArray("servers", new JsonArray());
            for (int i = 0; i < s.size(); i++) {
                JsonObject o = s.getJsonObject(i);
                int id = o.getInteger("serverId", 0);
                List<Context> contexts = new ArrayList<>();
                JsonArray uses = o.getJsonArray("uses", new JsonArray());
                for (int j = 0; j < uses.size(); j++) {
                    contexts.add(Context.of(id, uses.getJsonObject(j)));
                }
                servers.add(new Server(id, o.getBoolean("self", false), o.getBoolean("stale", false),
                        instant(o.getString("updatedAt")), List.copyOf(contexts)));
            }
        }
        return rows(all, servers, Instant.now(), inheriting(virtualServers, servers));
    }

    /**
     * The rows of {@code stored} and {@code servers}: a server certificate or CA per source ({@code db:<name>} or a
     * file's path), each with the contexts of every server that use it; stored ones no server uses included.
     */
    static Page rows(List<Stored> stored, List<Server> servers, Instant now) {
        return rows(stored, servers, now, Map.of());
    }

    /**
     * The virtual servers that use default's certificate and CA without naming their own, by family ({@code radsec}
     * for RadSec and DTLS, {@code tacacs} for TACACS+ over TLS, {@code eap}): those with such a port and no context of
     * their own, and for EAP those without authentication of their own.
     */
    static Map<String, List<String>> inheriting(List<VirtualServers.VirtualServer> all, List<Server> servers) {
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

    static Page rows(List<Stored> given, List<Server> servers, Instant now, Map<String, List<String>> inheriting) {
        List<Stored> stored = new ArrayList<>(); // each with the others of the same fingerprint: an upload twice
        for (Stored s : given) {
            stored.add(s.withSameAs(given.stream()
                    .filter(o -> o != s && !s.fingerprint().isEmpty() && o.fingerprint().equals(s.fingerprint()))
                    .map(Stored::name).toList()));
        }
        Map<String, Stored> byName = new TreeMap<>();
        stored.forEach(s -> byName.put(s.name(), s));
        Map<String, List<Context>> certContexts = new TreeMap<>();
        Map<String, List<Context>> caContexts = new TreeMap<>();
        for (Server s : servers) {
            for (Context c : s.contexts()) {
                certContexts.computeIfAbsent(c.certificate(), k -> new ArrayList<>()).add(c);
                if (c.ca() != null) {
                    caContexts.computeIfAbsent(c.ca(), k -> new ArrayList<>()).add(c);
                }
            }
        }
        for (Stored s : stored) {
            (s.ca() ? caContexts : certContexts).computeIfAbsent("db:" + s.name(), k -> new ArrayList<>());
        }
        java.util.Set<String> roots = new java.util.HashSet<>(); // the roots the servers know: stored and trusted
        stored.stream().filter(Stored::ca).forEach(s -> s.certificates().stream().filter(Cert::selfSigned)
                .forEach(c -> roots.add(c.subject())));
        servers.forEach(s -> s.contexts().forEach(c -> c.trusted().stream().filter(Cert::selfSigned)
                .forEach(t -> roots.add(t.subject()))));
        List<ServerRow> certs = new ArrayList<>();
        certContexts.forEach((key, contexts) -> {
            Stored s = key.startsWith("db:") ? byName.get(key.substring(3)) : null;
            List<Cert> chain = s != null ? s.certificates() : first(contexts, servers).chain();
            certs.add(new ServerRow(key, s, chain, List.copyOf(contexts), servers, now, java.util.Set.copyOf(roots),
                    inheritedOf(contexts, inheriting)));
        });
        List<CaRow> cas = new ArrayList<>();
        caContexts.forEach((key, contexts) -> {
            Stored s = key.startsWith("db:") ? byName.get(key.substring(3)) : null;
            List<Cert> list = s != null ? s.certificates() : first(contexts, servers).trusted();
            cas.add(new CaRow(key, s, list, List.copyOf(contexts), inheritedOf(contexts, inheriting)));
        });
        java.util.Comparator<ServerRow> soonest = java.util.Comparator.comparing(
                r -> r.leaf() == null ? Instant.MAX : r.leaf().notAfter());
        certs.sort(soonest);
        return new Page(List.copyOf(certs), List.copyOf(cas), List.copyOf(servers), null, now);
    }

    /** The virtual servers inheriting default's contexts among {@code contexts} (those without a virtual server's). */
    private static List<String> inheritedOf(List<Context> contexts, Map<String, List<String>> inheriting) {
        TreeSet<String> out = new TreeSet<>();
        contexts.stream().filter(c -> !c.use().contains(":"))
                .forEach(c -> out.addAll(inheriting.getOrDefault(c.family(), List.of())));
        return List.copyOf(out);
    }

    /** {@code rv-e2e, rv-all and 3 more}; empty for none. */
    static String inheritedWords(List<String> names) {
        if (names.isEmpty()) {
            return "";
        }
        if (names.size() <= 3) {
            return String.join(", ", names);
        }
        return String.join(", ", names.subList(0, 2)) + " and " + (names.size() - 2) + " more";
    }

    /** This server's context among {@code contexts}, the first otherwise. */
    private static Context first(List<Context> contexts, List<Server> servers) {
        for (Server s : servers) {
            if (s.self()) {
                for (Context c : contexts) {
                    if (c.serverId() == s.id()) {
                        return c;
                    }
                }
            }
        }
        return contexts.getFirst();
    }

    /** The fingerprint every server should serve: the stored one's, or this server's for a file. */
    static String expected(ServerRow r) {
        if (r.stored() != null && r.leaf() != null) {
            return r.leaf().sha256();
        }
        return r.contexts().isEmpty() ? "" : first(r.contexts(), r.servers()).presented();
    }

    static State state(ServerRow r) {
        if (r.contexts().isEmpty()) {
            return new State("", "not in use", "no virtual server names it yet");
        }
        String expected = expected(r);
        List<String> errors = new ArrayList<>();
        List<String> differ = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        TreeSet<Integer> serving = new TreeSet<>();
        for (Server s : r.servers()) {
            for (Context c : r.contexts()) {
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

    /** Stored certificate {@code name}'s PEM; empty when the servers do not have it. */
    public Optional<byte[]> pem(String name) {
        try (Response r = token.isEmpty() ? null : api.pem(name)) {
            return r != null && r.getStatus() == 200 ? Optional.of(r.readEntity(byte[].class)) : Optional.empty();
        } catch (ProcessingException e) {
            return Optional.empty();
        }
    }

    /** What the servers read from a pasted certificate (and key), without storing anything. */
    public Check check(String kind, String pem, String key) {
        JsonObject body = new JsonObject().put("kind", kind).put("pem", pem);
        if (key != null && !key.isBlank()) {
            body.put("key", key);
        }
        Answer a = send(() -> api.check(body.encode()));
        if (a.problem() != null) {
            return new Check(false, List.of(), List.of(), false, List.of(), a.problem());
        }
        if (a.status() == 422) {
            return new Check(false, problems(a.body()), List.of(), false, List.of(), null);
        }
        if (a.status() != 200) {
            return new Check(false, List.of(), List.of(), false, List.of(), "The RADIUS server answered " + a.status()
                    + ".");
        }
        JsonObject o = new JsonObject(a.body());
        List<VirtualServerForm.Problem> refusals = new ArrayList<>();
        JsonArray r = o.getJsonArray("refusals", new JsonArray());
        for (int i = 0; i < r.size(); i++) {
            refusals.add(new VirtualServerForm.Problem(r.getJsonObject(i).getString("field", ""),
                    ServerWords.plain(r.getJsonObject(i).getString("message", ""))));
        }
        List<String> warnings = new ArrayList<>();
        o.getJsonArray("warnings", new JsonArray()).forEach(w -> warnings.add(String.valueOf(w)));
        return new Check(o.getBoolean("storable", false), List.copyOf(refusals), List.copyOf(warnings),
                o.getBoolean("endsAtRoot", false), Cert.all(o.getJsonArray("certificates")), null);
    }

    /** Stores certificate {@code name}: a server certificate with its key, or a CA. */
    public Outcome create(Operators.Actor actor, String name, String kind, String pem, String key) {
        JsonObject body = new JsonObject().put("name", name).put("kind", kind).put("pem", pem);
        if ("server".equals(kind)) {
            body.put("key", key == null ? "" : key);
        }
        Answer a = send(() -> api.create(body.encode()));
        Outcome o = written(a, name);
        if (o.ok()) {
            Cert c = firstOf(a.body());
            Map<String, String> details = new LinkedHashMap<>();
            details.put("kind", "ca".equals(kind) ? "trusted CA" : "server certificate");
            describe(details, c);
            record(actor, AuditEntry.Kind.CHANGE, name, ("ca".equals(kind) ? "Added trusted CA " : "Added server"
                    + " certificate ") + name + (c == null ? "" : " (" + c.cn() + ")"), details);
        }
        return o;
    }

    /**
     * Renew's comparison of the new certificate with the current one: the same names, the same CA (devices keep
     * trusting it), the expiry before and after, and who uses it.
     */
    public record Compare(boolean sameNames, boolean sameCa, String issuerNow, String issuerNew, String untilNow,
            String untilNew, List<Use> usedBy, boolean earlier, boolean sameSubject) {}

    public static Compare compare(Stored current, Check check) {
        Cert now = current.certificates().isEmpty() ? null : current.certificates().getFirst();
        Cert next = check.first();
        if (now == null || next == null) {
            return null;
        }
        return new Compare(new java.util.TreeSet<>(now.names()).equals(new java.util.TreeSet<>(next.names())),
                now.issuer().equals(next.issuer()), now.issuerCn(), next.issuerCn(), now.until(), next.until(),
                current.usedBy(), next.daysLeft() < now.daysLeft(), now.subject().equals(next.subject()));
    }

    /** Renews stored certificate {@code s}, read at its version: the same name and kind, new certificates (and key). */
    public Outcome replace(Operators.Actor actor, Stored s, String pem, String key) {
        JsonObject body = new JsonObject().put("pem", pem);
        if (!s.ca()) {
            body.put("key", key == null ? "" : key);
        }
        Answer a = send(() -> api.replace(s.name(), Long.toString(s.version()), body.encode()));
        Outcome o = written(a, s.name());
        if (o.ok()) {
            Cert c = firstOf(a.body());
            Map<String, String> details = new LinkedHashMap<>();
            Cert before = s.certificates().isEmpty() ? null : s.certificates().getFirst();
            if (before != null && c != null) {
                details.put("SHA-256", before.shortSha256() + " → " + c.shortSha256());
                details.put("valid until", before.until() + " → " + c.until());
            } else {
                describe(details, c);
            }
            // what changed on the line itself, not only in the entry's panel
            record(actor, AuditEntry.Kind.CHANGE, s.name(), (s.ca() ? "Replaced trusted CA " : "Renewed server"
                    + " certificate ") + s.name() + (details.containsKey("valid until") ? ": valid until "
                            + details.get("valid until") : ""), details);
        }
        return o;
    }

    /** Deletes stored certificate {@code s}, read at its version; the servers refuse while a setting names it. */
    public Outcome delete(Operators.Actor actor, Stored s) {
        Outcome o = written(send(() -> api.delete(s.name(), Long.toString(s.version()))), s.name());
        if (o.ok()) {
            Map<String, String> details = new LinkedHashMap<>();
            describe(details, s.certificates().isEmpty() ? null : s.certificates().getFirst());
            record(actor, AuditEntry.Kind.DELETE, s.name(), (s.ca() ? "Deleted trusted CA " : "Deleted server"
                    + " certificate ") + s.name(), details);
        }
        return o;
    }

    private static void describe(Map<String, String> details, Cert c) {
        if (c != null) {
            details.put("subject", c.subject());
            details.put("SHA-256", c.sha256());
            details.put("valid until", c.until());
        }
    }

    private static Cert firstOf(String body) {
        try {
            List<Cert> all = Cert.all(new JsonObject(body).getJsonArray("certificates"));
            return all.isEmpty() ? null : all.getFirst();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, String name, String sentence,
            Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, AREA, "Certificate", name, null,
                sentence, details));
    }

    /** What a setting family is for, in words: {@code radsec.} → RadSec · DTLS. */
    static String family(String prefix) {
        return switch (prefix) {
            case "auth.eap.tls.", "auth.", "eap." -> "EAP";
            case "radsec." -> "RadSec · DTLS";
            case "tacacs.tls.", "tacacs." -> "TACACS+ over TLS";
            default -> prefix.endsWith(".") ? prefix.substring(0, prefix.length() - 1) : prefix;
        };
    }

    /** Whose certificates a CA is trusted for, by family. */
    static String devices(String family) {
        return switch (family) {
            case "eap", "auth" -> "EAP-TLS laptops and phones";
            case "radsec" -> "RadSec and DTLS devices";
            case "tacacs" -> "TACACS+ over TLS devices";
            default -> family;
        };
    }

    static String commonName(String subject) {
        for (String part : subject.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")) {
            String p = part.trim();
            if (p.regionMatches(true, 0, "CN=", 0, 3)) {
                return p.substring(3);
            }
        }
        return subject;
    }

    static String shortSha(String sha) {
        return sha.length() > 24 ? sha.substring(0, 8) + ":…" : sha;
    }

    /** How long until {@code at}, in words: {@code in 6 days}, {@code in 18 h}, {@code 2 h ago}. */
    static String in(Instant at) {
        long s = Duration.between(Instant.now(), at).toSeconds();
        long a = Math.abs(s);
        String span = a < 3600 ? a / 60 + " min" : a < 172_800 ? a / 3600 + " h" : a / 86_400 + " days";
        return s >= 0 ? "in " + span : span + " ago";
    }

    private static Instant instant(String text) {
        return text == null || text.isEmpty() ? null : Instant.parse(text);
    }

    private static List<VirtualServerForm.Problem> problems(String body) {
        List<VirtualServerForm.Problem> out = new ArrayList<>();
        try {
            JsonArray list = new JsonArray(body);
            for (int i = 0; i < list.size(); i++) {
                JsonObject p = list.getJsonObject(i);
                out.add(new VirtualServerForm.Problem(p.getString("field", ""),
                        ServerWords.plain(p.getString("message", ""))));
            }
        } catch (RuntimeException e) {
            out.add(new VirtualServerForm.Problem("", "The RADIUS server refused it."));
        }
        return List.copyOf(out);
    }

    private record Answer(int status, String body, String problem) {}

    private Answer send(java.util.function.Supplier<Response> request) {
        if (token.isEmpty() || token.get().isBlank()) {
            return new Answer(0, "", "The console has no token for the servers' configuration API: set"
                    + " RADIUSWARD_CONFIG_API_TOKEN to their config.api.token.");
        }
        try (Response r = request.get()) {
            return new Answer(r.getStatus(), r.hasEntity() ? r.readEntity(String.class) : "", null);
        } catch (ProcessingException e) {
            return new Answer(0, "", "The RADIUS servers' management API does not answer. Nothing was changed.");
        }
    }

    private static Outcome written(Answer a, String name) {
        if (a.problem() != null) {
            return Outcome.failed(a.problem());
        }
        int status = a.status();
        if (status >= 200 && status < 300) {
            if (a.body().isBlank()) {
                return new Outcome(0, List.of(), null, false); // 204: deleted
            }
            return new Outcome(new JsonObject(a.body()).getLong("version", 0L), List.of(), null, false);
        }
        if (status == 422) {
            return new Outcome(-1, problems(a.body()), null, false);
        }
        String error;
        try {
            error = new JsonObject(a.body()).getString("error", "");
        } catch (RuntimeException e) {
            error = "";
        }
        return switch (status) {
            case 412 -> new Outcome(-1, List.of(), "Someone changed " + name + " while you were renewing it. Nothing"
                    + " was saved: open it again.", true);
            case 401 -> Outcome.failed("The RADIUS server refused the token: RADIUSWARD_CONFIG_API_TOKEN must be the"
                    + " servers' config.api.token.");
            case 404 -> Outcome.failed("No such certificate.");
            case 409 -> Outcome.failed(error.isEmpty() ? "Refused." : Character.toUpperCase(error.charAt(0))
                    + ServerWords.plain(error.substring(1)) + (error.endsWith(".") ? "" : "."));
            default -> Outcome.failed("The RADIUS server answered " + status + (error.isEmpty() ? "." : ": " + error));
        };
    }
}
