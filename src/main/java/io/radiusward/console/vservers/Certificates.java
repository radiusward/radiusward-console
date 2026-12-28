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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

    /** What {@code POST /certificates/_check} read: whether it may be stored, why not, what it is. */
    public record Check(boolean storable, List<VirtualServerForm.Problem> refusals, List<String> warnings,
            boolean endsAtRoot, List<Cert> certificates, String problem) {

        public Cert first() {
            return certificates.isEmpty() ? null : certificates.getFirst();
        }

        public String chainText() {
            return new CertificateRow("", null, certificates, List.of(), List.of(), Instant.now(), java.util.Set.of(),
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
    public CertificatePage page() {
        return page(List.of());
    }

    /** As {@link #page()}, with the virtual servers that use default's certificates shown among their users. */
    public CertificatePage page(List<VirtualServers.VirtualServer> virtualServers) {
        Answer stored = send(() -> api.list());
        if (stored.problem() != null) {
            return new CertificatePage(List.of(), List.of(), List.of(), stored.problem(), Instant.now());
        }
        if (stored.status() == 404 || stored.status() == 405) {
            return new CertificatePage(List.of(), List.of(), List.of(),
                    "The RADIUS servers are from before certificates in the"
                    + " configuration database (they need radiusward with ADR 0076).", Instant.now());
        }
        if (stored.status() != 200) {
            return new CertificatePage(List.of(), List.of(), List.of(), "The RADIUS server answered "
                    + stored.status() + ".",
                    Instant.now());
        }
        List<StoredCertificate> all = new ArrayList<>();
        JsonArray list = new JsonObject(stored.body()).getJsonArray("certificates", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            all.add(StoredCertificate.of(list.getJsonObject(i)));
        }
        Answer loaded = send(() -> api.loaded());
        List<LoadedServer> servers = new ArrayList<>();
        if (loaded.problem() == null && loaded.status() == 200) {
            JsonArray s = new JsonObject(loaded.body()).getJsonArray("servers", new JsonArray());
            for (int i = 0; i < s.size(); i++) {
                JsonObject o = s.getJsonObject(i);
                int id = o.getInteger("serverId", 0);
                List<LoadedServer.Context> contexts = new ArrayList<>();
                JsonArray uses = o.getJsonArray("uses", new JsonArray());
                for (int j = 0; j < uses.size(); j++) {
                    contexts.add(LoadedServer.Context.of(id, uses.getJsonObject(j)));
                }
                servers.add(new LoadedServer(id, o.getBoolean("self", false), o.getBoolean("stale", false),
                        LoadedServer.instant(o.getString("updatedAt")), List.copyOf(contexts)));
            }
        }
        CertificatePage page = CertificatePage.rows(all, servers, Instant.now(),
                CertificatePage.inheriting(virtualServers, servers));
        return loaded.problem() == null && loaded.status() == 200 ? page : page.usesUnknown(loaded.problem() != null
                ? loaded.problem() : "The RADIUS server answered " + loaded.status() + ".");
    }

    /** StoredCertificate certificate {@code name}'s PEM; empty when the servers do not have it. */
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
            return new Check(false, a.problems(), List.of(), false, List.of(), null);
        }
        if (a.status() != 200) {
            return new Check(false, List.of(), List.of(), false, List.of(), "The RADIUS server answered " + a.status()
                    + (a.error().isEmpty() ? "." : ": " + a.error()));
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
            String untilNew, List<StoredCertificate.Use> usedBy, boolean earlier, boolean sameSubject) {}

    public static Compare compare(StoredCertificate current, Check check) {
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
    public Outcome replace(Operators.Actor actor, StoredCertificate s, String pem, String key) {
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
    public Outcome delete(Operators.Actor actor, StoredCertificate s) {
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

    private Answer send(java.util.function.Supplier<Response> request) {
        return Answer.of(token, Answer.NO_CONFIG_TOKEN, request);
    }

    private static Outcome written(Answer a, String name) {
        if (a.problem() != null) {
            return Outcome.failed(a.problemOfChange());
        }
        int status = a.status();
        if (status >= 200 && status < 300) {
            if (a.body().isBlank()) {
                return new Outcome(0, List.of(), null, false); // 204: deleted
            }
            return new Outcome(new JsonObject(a.body()).getLong("version", 0L), List.of(), null, false);
        }
        if (status == 422) {
            return new Outcome(-1, a.problems(), null, false);
        }
        String error = a.error();
        return switch (status) {
            case 412 -> new Outcome(-1, List.of(), "Someone changed " + name + " while you were renewing it. Nothing"
                    + " was saved: open it again.", true);
            case 404 -> Outcome.failed("No such certificate.");
            case 409 -> Outcome.failed(error.isEmpty() ? "Refused." : Character.toUpperCase(error.charAt(0))
                    + ServerWords.plain(error.substring(1)) + (error.endsWith(".") ? "" : "."));
            default -> Outcome.failed("The RADIUS server answered " + status + (error.isEmpty() ? "." : ": " + error));
        };
    }
}
