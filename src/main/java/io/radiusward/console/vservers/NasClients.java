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
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * A virtual server's NAS clients (console step VS3) through the RADIUS servers' {@code /nas-clients} (ADR 0075): read
 * with the file's and the catch-all's, added, changed and deleted in the configuration database. Secrets are made by
 * the servers and shown once; the audit log records which changed, never a value.
 */
@ApplicationScoped
public class NasClients {

    static final String AREA = "NAS clients";

    static final String NO_ANSWER = "The RADIUS servers' management API does not answer. Nothing was changed.";

    /** One entry as the servers report it. {@code source}: file, database or catch-all. */
    public record Entry(String name, String source, String virtualServer, Map<String, String> settings,
            Set<String> secrets, long version, boolean applied, String refused, Activity activity) {

        public boolean fromDatabase() {
            return "database".equals(source);
        }

        public String address() {
            return settings.getOrDefault("address", "");
        }

        public String vendor() {
            return settings.getOrDefault("vendor", "default");
        }

        /** The transports it is reached on, in words. */
        public String transports() {
            List<String> out = new ArrayList<>();
            if (!address().isEmpty() && !"false".equals(settings.get("udp"))) {
                out.add("UDP");
            }
            if ("true".equals(settings.get("radsec"))) {
                out.add("RadSec");
            }
            if ("true".equals(settings.get("dtls"))) {
                out.add("DTLS");
            }
            if ("true".equals(settings.get("tcp"))) {
                out.add("TCP");
            }
            if ("true".equals(settings.get("tacacs"))) {
                out.add("TACACS+ (TLS)");
            }
            if (secrets.contains("tacacs.key")) {
                out.add("TACACS+ (plain)");
            }
            return String.join(" · ", out);
        }

        /** Its secrets in words, never a value: the shared secret, a TACACS+ key, a rotation's previous one. */
        public List<String> secretWords() {
            List<String> out = new ArrayList<>();
            for (String s : new java.util.TreeSet<>(secrets)) {
                switch (s) {
                    case "secret" -> out.add("shared secret");
                    case "secret.previous" -> out.add("the previous shared secret, still accepted");
                    case "secret.previous.until" -> { } // said with the previous one
                    case "radsec.secret" -> out.add("RadSec secret");
                    case "dtls.secret" -> out.add("DTLS secret");
                    case "tacacs.key" -> out.add("TACACS+ key");
                    case "coa.secret" -> out.add("CoA secret");
                    default -> out.add(s);
                }
            }
            return out;
        }

        /** How a device behind it is recognised, after "Recognised by": address, certificate, MAC, … */
        public String recognisedBy() {
            String r = recognised();
            return r.startsWith("by ") ? r.substring(3) : r;
        }

        /** Whether a rotation of its shared secret is under way: the previous one is still accepted. */
        public boolean rotating() {
            return secrets.contains("secret.previous");
        }

        /** Where it is kept, as both views say it: database, file, or catch-all (a virtual server's own). */
        public String keptIn() {
            return catchAll() ? "catch-all" : fromDatabase() ? "database" : "file";
        }

        /** Its vendor in words: the profile's name, or {@code default vendor} (standard attributes only). */
        public String vendorText() {
            String v = vendor();
            return v.isEmpty() || v.equals("default") ? "default vendor" : v;
        }

        /** Its transports, one each: UDP, RadSec, DTLS, TCP, TACACS+ (TLS), TACACS+ (plain). */
        public List<String> transportList() {
            String t = transports();
            return t.isEmpty() ? List.of() : List.of(t.split(" · "));
        }

        /** Message-Authenticator on logins: required unless set optional (the BlastRADIUS mitigation). */
        public boolean messageAuthenticatorOnLogins() {
            return !"optional".equals(settings.getOrDefault("access.message-authenticator", "required"));
        }

        /** Message-Authenticator on accounting: optional unless set required. */
        /** Whether it speaks RADIUS at all: a TACACS+-only device has no Message-Authenticator, no interim updates. */
        public boolean radius() {
            return NasClientForm.udpOn(settings) || "true".equals(settings.get("radsec"))
                    || "true".equals(settings.get("dtls")) || "true".equals(settings.get("tcp"));
        }

        public boolean messageAuthenticatorOnAccounting() {
            return "required".equals(settings.get("message-authenticator"));
        }

        /** Whether this console may change it: a database entry; the file's and a catch-all are changed elsewhere. */
        public boolean editable() {
            return fromDatabase();
        }

        public boolean catchAll() {
            return "catch-all".equals(source);
        }

        /** How a device behind it is recognised, in words. */
        public String recognised() {
            return switch (settings.getOrDefault("identity", "source-ip")) {
                case "called-station-id" -> "by MAC (Called-Station-Id)";
                case "nas-identifier" -> "by NAS-Identifier";
                case "nas-ip-address" -> "by NAS-IP-Address";
                default -> address().isEmpty() ? "by certificate" : "by address";
            };
        }
    }

    /**
     * What an entry sent and was answered since the RADIUS server that answered started (ADR 0075); {@code known}
     * false when that server does not count yet.
     */
    public record Activity(boolean known, long access, long accounting, long accepted, long rejected,
            java.time.Instant lastSeen, String lastFrom) {

        static final Activity UNKNOWN = new Activity(false, 0, 0, 0, 0, null, "");

        static Activity of(JsonObject a) {
            if (a == null) {
                return UNKNOWN;
            }
            String seen = a.getString("lastSeen");
            return new Activity(true, a.getLong("access", 0L), a.getLong("accounting", 0L), a.getLong("accepted", 0L),
                    a.getLong("rejected", 0L), seen == null ? null : java.time.Instant.parse(seen),
                    a.getString("lastFrom", ""));
        }

        public long requests() {
            return access + accounting;
        }

        /** Rejected Access-Requests in percent of those decided, one decimal; empty when none were decided. */
        public String rejectedShare() {
            long decided = accepted + rejected;
            return decided == 0 ? "" : String.format(java.util.Locale.ROOT, "%.1f %%", 100.0 * rejected / decided);
        }

        /** Heard from since start, but not for an hour: it went quiet. */
        public boolean silent() {
            return known && lastSeen != null && lastSeen.isBefore(java.time.Instant.now().minusSeconds(3600));
        }

        /** Not heard from at all since the RADIUS servers started (a new installation, a device not set up yet). */
        public boolean never() {
            return known && lastSeen == null;
        }

        /** {@code 2 s ago}, {@code 4 min ago}, {@code 3 h ago}, {@code 2 days ago}; {@code never} since start. */
        public String lastSeenText() {
            return ago(lastSeen);
        }
    }

    /** {@code at} as time passed: {@code 2 s ago} up to {@code 2 days ago}; {@code never} for none. */
    public static String ago(java.time.Instant at) {
        if (at == null) {
            return "never";
        }
        long s = Math.max(0, java.time.Duration.between(at, java.time.Instant.now()).toSeconds());
        return s < 60 ? s + " s ago" : s < 3600 ? s / 60 + " min ago" : s < 172_800 ? s / 3600 + " h ago"
                : s / 86_400 + " days ago";
    }

    /** A sender that is no NAS entry of the virtual server it sent to: refused, nothing answered. */
    public record Unknown(String address, String virtualServer, String kind, long requests, java.time.Instant lastSeen,
            String nasIdentifier) {

        public String lastSeenText() {
            return ago(lastSeen);
        }

        /** A name for the entry it would become: its NAS-Identifier when it is a usable name. */
        public String suggestedName() {
            return nasIdentifier.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,62}") ? nasIdentifier : "";
        }
    }

    /** The unknown senders, the latest first, and the IPv6 ones counted; empty with {@code problem} when not known. */
    public record Unknowns(List<Unknown> senders, long ipv6, String problem) {}

    /** The recent unknown senders (ADR 0075); a server that does not keep them answers 404: none known then. */
    public Unknowns unknown() {
        Answer a = send(() -> api.get("_unknown"));
        if (a.problem() != null) {
            return new Unknowns(List.of(), 0, a.problem());
        }
        if (a.status() != 200) {
            return new Unknowns(List.of(), 0, "The RADIUS servers do not keep unknown senders yet: they run an older"
                    + " version.");
        }
        JsonObject o = new JsonObject(a.body());
        List<Unknown> out = new ArrayList<>();
        JsonArray list = o.getJsonArray("unknown", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            JsonObject u = list.getJsonObject(i);
            out.add(new Unknown(u.getString("address", ""), u.getString("virtualServer", ""), u.getString("kind", ""),
                    u.getLong("requests", 0L), java.time.Instant.parse(u.getString("lastSeen")),
                    u.getString("nasIdentifier", "")));
        }
        return new Unknowns(List.copyOf(out), o.getLong("unknownIpv6", 0L), null);
    }

    /** What the tab shows: the entries, or why there are none to show. */
    public record Listing(List<Entry> entries, String problem) {
        public boolean ok() {
            return problem == null;
        }

        /** How many were silent for over an hour, and never heard from: the General tab's health. */
        public long silent() {
            return entries.stream().filter(e -> e.activity().silent()).count();
        }

        public long neverHeard() {
            return entries.stream().filter(e -> e.activity().never()).count();
        }

        /** Whether the servers count activity at all (older ones do not). */
        public boolean activityKnown() {
            return entries.stream().anyMatch(e -> e.activity().known());
        }

        /** The entries that accept logins without a Message-Authenticator (BlastRADIUS): by name. */
        public List<String> withoutMessageAuthenticator() {
            return entries.stream().filter(e -> !e.messageAuthenticatorOnLogins()).map(Entry::name).toList();
        }
    }

    /** A write's outcome: its version and the secrets made (shown once), or the problems by form field. */
    public record Outcome(long version, Map<String, String> secrets, boolean applied, String refused,
            List<VirtualServerForm.Problem> problems, boolean conflict, String message) {

        public boolean ok() {
            return version >= 0;
        }

        static Outcome failed(String message) {
            return new Outcome(-1, Map.of(), false, null, List.of(), false, message);
        }

        @Override
        public String toString() {
            return "Outcome[version " + version + ", secrets " + secrets.keySet() + "]"; // never a value
        }
    }

    @Inject
    @RestClient
    NasApi api;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    /** Virtual server {@code virtualServer}'s entries, in name order. */
    public Listing of(String virtualServer) {
        Answer a = send(() -> api.list(virtualServer));
        if (a.problem() != null) {
            return new Listing(List.of(), a.problem());
        }
        if (a.status() == 404 || a.status() == 405) {
            return new Listing(List.of(), "The RADIUS servers are from before NAS clients in the configuration"
                    + " database (they need radiusward with ADR 0075).");
        }
        if (a.status() != 200) {
            return new Listing(List.of(), "The RADIUS server answered " + a.status() + ".");
        }
        JsonArray list = new JsonObject(a.body()).getJsonArray("nasClients", new JsonArray());
        List<Entry> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            out.add(entry(list.getJsonObject(i)));
        }
        return new Listing(List.copyOf(out), null);
    }

    /** Entry {@code name}, if the servers have it. */
    public Optional<Entry> one(String name) {
        Answer a = send(() -> api.get(name));
        return a.problem() == null && a.status() == 200 ? Optional.of(entry(new JsonObject(a.body()))) : Optional.empty();
    }

    private static Entry entry(JsonObject o) {
        Map<String, String> settings = new TreeMap<>();
        o.getJsonObject("settings", new JsonObject()).forEach(e -> settings.put(e.getKey(), String.valueOf(e.getValue())));
        Set<String> secrets = new TreeSet<>();
        o.getJsonArray("secrets", new JsonArray()).forEach(x -> secrets.add(String.valueOf(x)));
        return new Entry(o.getString("name"), o.getString("source", "file"), o.getString("virtualServer", "default"),
                java.util.Collections.unmodifiableMap(settings), java.util.Collections.unmodifiableSet(secrets),
                o.getLong("version", -1L), o.getBoolean("applied", true), o.getString("refused"),
                Activity.of(o.getJsonObject("activity")));
    }

    /** Adds entry {@code form.name()} to virtual server {@code virtualServer}. */
    public Outcome create(Operators.Actor actor, String virtualServer, NasClientForm form, NasClientForm.Offer offer) {
        Map<String, String> settings = form.settings(Map.of(), virtualServer);
        List<String> generate = form.generate(true, Set.of(), offer);
        JsonObject body = new JsonObject().put("name", form.name()).put("settings", new JsonObject(new LinkedHashMap<>(settings)))
                .put("generate", String.join(",", generate));
        Outcome o = written(send(() -> api.create(body.encode())), form.name());
        if (o.ok()) {
            Map<String, String> details = new LinkedHashMap<>();
            settings.forEach((k, v) -> details.put(VirtualServerForm.words(k), v));
            generate.forEach(k -> details.put(VirtualServerForm.words(k), "made"));
            record(actor, AuditEntry.Kind.CHANGE, form.name(), virtualServer, "Added NAS client " + form.name() + " ("
                    + (form.address().isEmpty() ? "by certificate" : form.address()) + "; "
                    + transportsOf(settings, generate, offer) + ") to " + virtualServer, details);
        }
        return o;
    }

    /** Replaces entry {@code e}'s settings, read at its version; secrets made or dropped as the form says. */
    public Outcome replace(Operators.Actor actor, Entry e, NasClientForm form, NasClientForm.Offer offer) {
        Map<String, String> settings = form.settings(e.settings(), e.virtualServer());
        List<String> generate = form.generate(false, e.secrets(), offer);
        List<String> drop = form.drop(e.secrets(), offer);
        JsonObject secrets = new JsonObject();
        drop.forEach(k -> secrets.putNull(k));
        JsonObject body = new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(settings)))
                .put("secrets", secrets).put("generate", String.join(",", generate));
        Outcome o = written(send(() -> api.replace(e.name(), Long.toString(e.version()), body.encode())), e.name());
        if (o.ok()) {
            Map<String, String> details = readableChanges(e.settings(), settings); // "RadSec added", not "none → true"
            generate.forEach(k -> details.put(VirtualServerForm.words(k), e.secrets().contains(k) ? "replaced" : "made"));
            drop.forEach(k -> details.put(VirtualServerForm.words(k), "removed"));
            changed(actor, e, details);
        }
        return o;
    }

    /** Gives entry {@code e}, read at its version, {@code vendor} (empty: the default); the rest and its secrets stay. */
    public Outcome vendor(Operators.Actor actor, Entry e, String vendor) {
        Map<String, String> settings = new TreeMap<>(e.settings());
        if (vendor.isEmpty()) {
            settings.remove("vendor");
        } else {
            settings.put("vendor", vendor);
        }
        JsonObject body = new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(settings)))
                .put("secrets", new JsonObject()).put("generate", "");
        Outcome o = written(send(() -> api.replace(e.name(), Long.toString(e.version()), body.encode())), e.name());
        if (o.ok()) {
            changed(actor, e, readableChanges(e.settings(), settings));
        }
        return o;
    }

    /** From what to what, as a virtual server's change: "vendor default → aruba". */
    private void changed(Operators.Actor actor, Entry e, Map<String, String> details) {
        record(actor, AuditEntry.Kind.CHANGE, e.name(), e.virtualServer(), "Changed NAS client " + e.name()
                + (details.isEmpty() ? " (nothing)" : ": " + String.join("; ", details.entrySet().stream()
                        .map(d -> d.getKey() + " " + d.getValue()).toList())), details);
    }

    /** What a setting is when it is not set: as the NAS client pages say it. */
    private static final Map<String, String> DEFAULTS = Map.of("vendor", "default", "identity", "address",
            "access.message-authenticator", "required", "message-authenticator", "optional", "idle.timeout",
            "the cluster's");

    /** A transport ticked or not: {@code RadSec added}, never {@code none → true}. */
    private static final java.util.Set<String> SWITCHES = java.util.Set.of("radsec", "dtls", "tcp", "tacacs");

    /**
     * What changed in a NAS client's settings, in the pages' words, by the setting's name: {@code added}, {@code
     * removed}, or {@code address → NAS-Identifier}; the audit log and "What changes when you save" alike.
     */
    static Map<String, String> readableChanges(Map<String, String> before, Map<String, String> after) {
        Map<String, String> out = new LinkedHashMap<>();
        java.util.Set<String> keys = new java.util.TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        boolean udpWas = NasClientForm.udpOn(before); // from an address, unless switched off: not the key alone
        boolean udpNow = NasClientForm.udpOn(after);
        if (udpWas != udpNow) {
            out.put(VirtualServerForm.words("udp"), udpNow ? "added" : "removed");
        }
        for (String k : keys) {
            String a = before.get(k);
            String b = after.get(k);
            if (java.util.Objects.equals(a, b) || k.equals("udp")) {
                continue;
            }
            if (SWITCHES.contains(k)) {
                boolean was = k.equals("udp") ? !"false".equals(a) : "true".equals(a);
                boolean now = k.equals("udp") ? !"false".equals(b) : "true".equals(b);
                if (was != now) {
                    out.put(VirtualServerForm.words(k), now ? "added" : "removed");
                }
                continue;
            }
            out.put(VirtualServerForm.words(k), value(k, a) + " → " + value(k, b));
        }
        return out;
    }

    private static String value(String key, String v) {
        if (v == null || v.isEmpty()) {
            return DEFAULTS.getOrDefault(key, "none");
        }
        if (key.equals("identity")) {
            return switch (v) {
                case "nas-identifier" -> "NAS-Identifier";
                case "nas-ip-address" -> "NAS-IP-Address";
                case "called-station-id" -> "its MAC (Called-Station-Id)";
                default -> v;
            };
        }
        return v;
    }

    /** Deletes entry {@code e}, read at its version. */
    public Outcome delete(Operators.Actor actor, Entry e) {
        Outcome o = written(send(() -> api.delete(e.name(), Long.toString(e.version()))), e.name());
        if (o.ok()) {
            record(actor, AuditEntry.Kind.DELETE, e.name(), e.virtualServer(),
                    "Deleted NAS client " + e.name() + " of " + e.virtualServer(), Map.of());
        }
        return o;
    }

    /** The transports an entry's settings give it, in words, for the audit sentence. */
    private static String transportsOf(Map<String, String> settings, List<String> secrets, NasClientForm.Offer offer) {
        List<String> out = new ArrayList<>();
        if (settings.containsKey("address") && offer.udp() && !"false".equals(settings.get("udp"))) {
            out.add("UDP");
        }
        if ("true".equals(settings.get("radsec"))) {
            out.add("RadSec");
        }
        if ("true".equals(settings.get("dtls"))) {
            out.add("DTLS");
        }
        if ("true".equals(settings.get("tcp"))) {
            out.add("TCP");
        }
        if ("true".equals(settings.get("tacacs"))) {
            out.add("TACACS+ over TLS");
        }
        if (secrets.contains("tacacs.key")) {
            out.add("TACACS+ plain");
        }
        return String.join(", ", out);
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, String name, String virtualServer, String sentence,
            Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, AREA, "NAS client", name,
                virtualServer, sentence, details));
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
            return new Answer(0, "", NO_ANSWER);
        }
    }

    private static Outcome written(Answer a, String name) {
        if (a.problem() != null) {
            return Outcome.failed(a.problem());
        }
        int status = a.status();
        if (status >= 200 && status < 300) {
            if (a.body().isBlank()) {
                return new Outcome(0, Map.of(), true, null, List.of(), false, null); // 204: deleted
            }
            JsonObject o = new JsonObject(a.body());
            Map<String, String> secrets = new TreeMap<>();
            o.getJsonObject("secrets", new JsonObject()).forEach(e -> secrets.put(e.getKey(), String.valueOf(e.getValue())));
            return new Outcome(o.getLong("version", 0L), secrets, o.getBoolean("applied", true), o.getString("refused"),
                    List.of(), false, null);
        }
        if (status == 422) {
            List<VirtualServerForm.Problem> out = new ArrayList<>();
            try {
                JsonArray list = new JsonArray(a.body());
                for (int i = 0; i < list.size(); i++) {
                    JsonObject p = list.getJsonObject(i);
                    String setting = p.getString("field", "");
                    String field = NasClientForm.fieldOf(setting);
                    out.add(new VirtualServerForm.Problem(field,
                            (field.isEmpty() && !setting.isEmpty() ? setting + ": " : "")
                                    + ServerWords.plain(p.getString("message", ""))));
                }
            } catch (RuntimeException e) {
                out.add(new VirtualServerForm.Problem("", "The RADIUS server refused it."));
            }
            return new Outcome(-1, Map.of(), false, null, List.copyOf(out), false, null);
        }
        String error;
        try {
            error = new JsonObject(a.body()).getString("error", "");
        } catch (RuntimeException e) {
            error = "";
        }
        return switch (status) {
            case 412 -> new Outcome(-1, Map.of(), false, null, List.of(), true, "Someone changed " + name
                    + " while you were editing it. Your changes are below and were not saved: open it again to see"
                    + " theirs.");
            case 401 -> Outcome.failed("The RADIUS server refused the token: RADIUSWARD_CONFIG_API_TOKEN must be the"
                    + " servers' config.api.token.");
            case 404 -> Outcome.failed("No such NAS client.");
            case 409 -> Outcome.failed(error.isEmpty() ? "Refused." : Character.toUpperCase(error.charAt(0))
                    + error.substring(1) + (error.endsWith(".") ? "" : "."));
            default -> Outcome.failed("The RADIUS server answered " + status + (error.isEmpty() ? "." : ": " + error));
        };
    }
}
