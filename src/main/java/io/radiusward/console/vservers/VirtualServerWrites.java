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
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Creates, changes and deletes virtual servers through the RADIUS servers' write API (console step VS2): the servers
 * check, store and apply; the console turns their answers into what the page shows, and records each change in its
 * audit log, never a secret.
 */
@ApplicationScoped
public class VirtualServerWrites {

    static final String AREA = "Virtual servers";

    /** A port of the written virtual server that did not listen: taken by another program, or not yet. */
    public record FailedPort(String socket, String transport, int port, String error) {}

    /** What the server stored: its version, a catch-all's new secret (shown once), and whether it applied it. */
    public record Written(String name, long version, String secret, boolean applied, String refused,
            List<FailedPort> failedPorts, String previousUntil) {

        @Override
        public String toString() {
            return "Written[" + name + ", version " + version + "]"; // never the secret
        }
    }

    /**
     * A write's outcome: {@code written}, or the problems by form field (a 422), {@code conflict} (someone changed it
     * meanwhile), or a message for the whole form.
     */
    public record Outcome(Written written, List<VirtualServerForm.Problem> problems, boolean conflict, String message,
            List<VirtualServerForm.Problem> bySetting) {

        public Outcome(Written written, List<VirtualServerForm.Problem> problems, boolean conflict, String message) {
            this(written, problems, conflict, message, List.of());
        }

        public boolean ok() {
            return written != null;
        }

        static Outcome of(Written w) {
            return new Outcome(w, List.of(), false, null);
        }

        static Outcome refused(String message) {
            return new Outcome(null, List.of(), false, message);
        }
    }

    /** What deleting a virtual server stops, or why that is not known. */
    public record Impact(List<String> nasEntries, List<String> ports, long requests, String problem) {
        public String requestsText() {
            return VirtualServers.plural(requests, "request");
        }
    }

    @Inject
    @RestClient
    ConfigApi api;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    /** Creates virtual server {@code form.name()}. */
    public Outcome create(Operators.Actor actor, VirtualServerForm form) {
        Map<String, String> settings = form.settings(Map.of());
        Outcome o = call(() -> api.create(new JsonObject().put("name", form.name())
                .put("settings", new JsonObject(new LinkedHashMap<>(settings))).encode()), form.name());
        if (o.ok()) {
            Map<String, String> details = new LinkedHashMap<>(settings);
            if (o.written().secret() != null) {
                details.put("catch-all secret", "made");
            }
            java.util.List<String> parts = new java.util.ArrayList<>();
            if (!form.accountingPort().isEmpty()) {
                parts.add("UDP " + (form.authPort().isEmpty() ? "" : form.authPort() + "/") + form.accountingPort());
            }
            StringBuilder what = new StringBuilder(String.join(", ", parts));
            if (!form.radsecPort().isEmpty()) {
                what.append(what.isEmpty() ? "" : ", ").append("RadSec ").append(form.radsecPort());
            }
            if (!form.dtlsPort().isEmpty()) {
                what.append(what.isEmpty() ? "" : ", ").append("DTLS ").append(form.dtlsPort());
            }
            if (!form.tcpAuthPort().isEmpty()) {
                what.append(what.isEmpty() ? "" : ", ").append("TCP ").append(form.tcpAuthPort()).append('/').append(form.tcpAccountingPort());
            }
            if (!form.tacacsPlainPort().isEmpty() || !form.tacacsTlsPort().isEmpty()) {
                what.append(what.isEmpty() ? "" : ", ").append("TACACS+ ").append(String.join("/", java.util.stream.Stream.of(form.tacacsPlainPort(),
                        form.tacacsTlsPort()).filter(x -> !x.isEmpty()).toList()));
            }
            if (form.catchAll()) {
                what.append(", catch-all ").append(form.catchAllAddress());
            }
            record(actor, AuditEntry.Kind.CHANGE, form.name(), "Created virtual server " + form.name() + " (" + what + ")",
                    details);
        }
        return o;
    }

    /** Replaces virtual server {@code name}'s settings, read at {@code version} as {@code before}. */
    public Outcome replace(Operators.Actor actor, String name, long version, Map<String, String> before,
            VirtualServerForm form) {
        Map<String, String> settings = form.settings(before);
        Outcome o = call(() -> api.replace(name, Long.toString(version),
                new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(settings))).encode()), name);
        if (o.ok()) {
            Map<String, String> details = VirtualServerForm.changes(before, settings);
            if (o.written().secret() != null) {
                details.put("catch-all secret", "made");
            } else if (before.containsKey("catch-all.address") && !settings.containsKey("catch-all.address")) {
                details.put("catch-all secret", "removed");
            }
            // what changed, from what to what: a change and its undo read apart
            record(actor, AuditEntry.Kind.CHANGE, name, "Changed virtual server " + name + (details.isEmpty() ? " (nothing)"
                    : ": " + String.join("; ", details.entrySet().stream().map(e -> e.getKey() + " " + e.getValue())
                            .toList())), details);
        }
        return o;
    }

    /**
     * Replaces virtual server {@code name}'s settings, read at {@code version} as {@code before}, with {@code after}
     * and the {@code secrets} given (a {@code null} removes one); in the audit log as {@code sentence} with what
     * changed, never a secret's value.
     */
    public Outcome write(Operators.Actor actor, String name, long version, Map<String, String> before,
            Map<String, String> after, Map<String, String> secrets, AuditEntry.Kind kind, String sentence) {
        return write(actor, name, version, before, after, secrets, kind, sentence, null);
    }

    /**
     * Where an audit entry is filed when it is not the virtual server's own: a pool or realm of it, under its own area
     * and name, with what changed in words; still under the virtual server, so its history shows it too.
     */
    public record Filed(String area, String type, String object, Map<String, String> details) {}

    /** As {@link #write}, filed as {@code filed} says ({@code null}: as the virtual server's change). */
    public Outcome write(Operators.Actor actor, String name, long version, Map<String, String> before,
            Map<String, String> after, Map<String, String> secrets, AuditEntry.Kind kind, String sentence, Filed filed) {
        JsonObject body = new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(after)));
        if (!secrets.isEmpty()) {
            JsonObject s = new JsonObject();
            secrets.forEach(s::put);
            body.put("secrets", s);
        }
        Outcome o = call(() -> api.replace(name, Long.toString(version), body.encode()), name);
        if (o.ok() && filed != null) {
            audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, filed.area(), filed.type(),
                    filed.object(), name, sentence, filed.details()));
        } else if (o.ok()) {
            Map<String, String> details = VirtualServerForm.changes(before, after);
            secrets.forEach((k, v) -> details.put(k, v == null ? "removed" : "set"));
            record(actor, kind, name, sentence, details);
        }
        return o;
    }

    /** Adds an IP pool to virtual server {@code name}'s own authentication settings, read at {@code version}. */
    public Outcome addPool(Operators.Actor actor, String name, long version, Map<String, String> before, PoolForm form) {
        return write(actor, name, version, before, form.settings(before), Map.of(), AuditEntry.Kind.CHANGE,
                "Added IP pool " + form.name() + " to virtual server " + name + " (" + form.summary() + ")",
                new Filed(Realms.AREA_POOLS, "IP pool", form.name(), PoolForm.changes(null, form)));
    }

    /**
     * Its authentication from {@code form} (VS5b): the settings it shows replaced, the others kept; a store's new
     * password sent as a secret, one no store uses any more removed. Audited by what changed, never a value.
     */
    public Outcome replaceAuth(Operators.Actor actor, String name, long version, Map<String, String> before,
            java.util.Set<String> hadSecrets, AuthForm form) {
        Map<String, String> settings = form.settings(before);
        Map<String, String> secrets = form.secrets(hadSecrets);
        JsonObject body = new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(settings)));
        if (!secrets.isEmpty()) {
            JsonObject s = new JsonObject();
            secrets.forEach(s::put); // a null removes that secret
            body.put("secrets", s);
        }
        Outcome o = call(() -> api.replace(name, Long.toString(version), body.encode()), name);
        if (o.ok()) {
            Map<String, String> details = VirtualServerForm.changes(before, settings);
            secrets.forEach((k, v) -> details.put(k, v == null ? "removed" : "set")); // never the value
            // what the form said would change: "identity store local: CHAP added", not the whole settings again
            List<String> changed = AuthChanges.of(before, hadSecrets, form, Map.of()).stream()
                    .map(c -> c.kind() + " " + c.text()).toList();
            record(actor, AuditEntry.Kind.SECURITY, name, "Changed who may log in on virtual server " + name
                    + (changed.isEmpty() ? " (nothing)" : ": " + String.join("; ", changed)), details);
        }
        return o;
    }

    /** Its usage counters and rules file, every other setting kept; audited with what changed, never the password. */
    public Outcome replaceLimits(Operators.Actor actor, String name, long version, Map<String, String> before,
            LimitsForm form) {
        Map<String, String> settings = form.settings(before);
        Map<String, String> secrets = form.secrets();
        JsonObject body = new JsonObject().put("settings", new JsonObject(new LinkedHashMap<>(settings)));
        if (!secrets.isEmpty()) {
            JsonObject s = new JsonObject();
            secrets.forEach(s::put); // a null removes it
            body.put("secrets", s);
        }
        Outcome o = call(() -> api.replace(name, Long.toString(version), body.encode()), name);
        if (o.ok()) {
            Map<String, String> details = VirtualServerForm.changes(before, settings);
            secrets.forEach((k, v) -> details.put(k, v == null ? "removed" : "set"));
            List<String> names = form.filled().stream().map(LimitsForm.Counter::name).toList();
            record(actor, AuditEntry.Kind.SECURITY, name, "Changed the usage counters and rules of virtual server " + name
                    + " (counters: " + (names.isEmpty() ? "none" : String.join(", ", names)) + "; rules: "
                    + (form.rules().isEmpty() ? "none" : form.rules()) + ")", details);
        }
        return o;
    }

    /** A delete refused for a wrong name: in the audit log, as a wrong password is. */
    public void refusedDelete(Operators.Actor actor, String name) {
        record(actor, AuditEntry.Kind.SECURITY, name, "Refused to delete virtual server " + name
                + ": the name typed to confirm it did not match", Map.of());
    }

    /**
     * How a virtual server would decide a login (V5g): its decision, why, and the steps; {@code problem} when the
     * servers could not be asked. The reply's attributes are those of the step that starts with {@code reply: }.
     */
    public record LoginResult(String decision, String reason, List<String> steps, String problem) {

        public boolean accepted() {
            return "Access-Accept".equals(decision);
        }

        public boolean challenged() {
            return "Access-Challenge".equals(decision);
        }

        /** Why not, in a few words: the reason the servers give, else their last step ("credentials or method rejected"). */
        public String why() {
            if (!reason.isEmpty() || accepted()) {
                return reason;
            }
            List<String> how = howDecided();
            return how.isEmpty() ? "" : how.getLast();
        }

        /** The reason in plain words, for those written in the servers' terms; the steps keep theirs. */
        public String whyText() {
            String w = why();
            String r = w.toLowerCase(java.util.Locale.ROOT);
            if (r.startsWith("auth-type := reject in group ")) {
                return "Group " + w.substring("auth-type := reject in group ".length()) + " refuses its members.";
            }
            if (r.startsWith("auth-type := reject")) {
                return "The user is disabled or blocked.";
            }
            if (r.startsWith("outside login-time")) {
                String hours = howDecided().stream().filter(s -> s.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("outside login-time ")).findFirst().orElse(w).substring("outside login-time".length()).strip();
                return "Outside the allowed hours" + (hours.isEmpty() ? "." : ": " + UserGets.hoursText(hours) + ".");
            }
            if (r.startsWith("expired")) {
                return "The user's expiry date has passed.";
            }
            if (r.startsWith("simultaneous-use")) {
                return "The user has as many devices online as allowed.";
            }
            return w;
        }

        /** The steps as the page shows them: a session cut short by a limit with the time it ends, not only seconds. */
        public List<String> steps(Instant now) {
            String capped = "Session-Timeout capped to ";
            return howDecided().stream().map(s -> !s.matches(capped + "\\d{1,10}") ? s : "The session would end on "
                    + java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy 'at' HH:mm", java.util.Locale.ENGLISH)
                            .withZone(Times.zone()).format(now.plusSeconds(Long.parseLong(s.substring(capped.length()))))
                    + ": the user's expiry date, allowed hours or usage limit ends it (Session-Timeout "
                    + s.substring(capped.length()) + " seconds)").toList();
        }

        public List<String> shownSteps() {
            return steps(Instant.now());
        }

        /** The steps but the request and the reply, which are shown apart. */
        public List<String> howDecided() {
            return steps.stream().filter(s -> !s.startsWith("request: ") && !s.startsWith("reply: ")).toList();
        }

        /** The reply's attributes as {@code name = value}, in order. */
        public List<String> reply() {
            return steps.stream().filter(s -> s.startsWith("reply: "))
                    .flatMap(s -> java.util.Arrays.stream(s.substring("reply: ".length()).split(", (?=[A-Za-z][A-Za-z0-9-]* = )")))
                    .toList();
        }

        /** The reply as the page shows it: a session or idle time also in words ({@code Session-Timeout = 28800 (8 h)}). */
        public List<String> replyShown() {
            return reply().stream().map(r -> {
                java.util.regex.Matcher m = TIME.matcher(r);
                return m.matches() ? r + " (" + timeText(Long.parseLong(m.group(1))) + ")" : r;
            }).toList();
        }

        private static final java.util.regex.Pattern TIME =
                java.util.regex.Pattern.compile("(?:Session|Idle)-Timeout = (\\d{1,10})");

        private static String timeText(long seconds) {
            return seconds < 86_400 && seconds % 3600 == 0 ? GroupForm.duration(Long.toString(seconds))
                    : Sessions.duration(java.time.Duration.ofSeconds(seconds));
        }

        public String request() {
            return steps.stream().filter(s -> s.startsWith("request: ")).map(s -> s.substring("request: ".length()))
                    .findFirst().orElse("");
        }
    }

    /**
     * Asks how virtual server {@code name} would decide a PAP login of {@code user}: nothing reaches a device, nothing
     * is leased or held. Audited with the user and the decision, never the password.
     */
    public LoginResult testLogin(Operators.Actor actor, String name, String user, String password, String nas,
            Map<String, String> attributes) {
        JsonObject body = new JsonObject().put("user", user).put("password", password == null ? "" : password);
        if (nas != null && !nas.isBlank()) {
            body.put("nas", nas);
        }
        if (!attributes.isEmpty()) {
            body.put("attributes", new JsonObject(new LinkedHashMap<>(attributes)));
        }
        Answer a = send(() -> api.loginTest(name, body.encode()));
        if (a.problem() != null) {
            return new LoginResult("", "", List.of(), a.problem());
        }
        if (a.status() == 200) {
            JsonObject o = new JsonObject(a.body());
            List<String> steps = new java.util.ArrayList<>();
            o.getJsonArray("steps", new io.vertx.core.json.JsonArray()).forEach(s -> steps.add(String.valueOf(s)));
            LoginResult r = new LoginResult(o.getString("decision", ""), o.getString("reason", ""), List.copyOf(steps),
                    null);
            record(actor, AuditEntry.Kind.ACTION, name, "Tested a login of " + user + " on virtual server " + name
                    + ": " + r.decision() + (r.accepted() || r.whyText().isEmpty() ? "" : " (" + r.whyText().replaceAll("\\.$", "")
                            + ")"), Map.of("user", user, "decision", r.decision(),
                            "NAS client", nas == null || nas.isBlank() ? "a stand-in" : nas));
            return r;
        }
        if (a.status() == 404) {
            return new LoginResult("", "", List.of(), "The RADIUS servers cannot test a login yet: they run an older"
                    + " version.");
        }
        Outcome o = interpret(a, name);
        return new LoginResult("", "", List.of(), o.message() != null ? o.message()
                : o.problems().isEmpty() ? "The RADIUS servers answered " + a.status() + "."
                : o.problems().getFirst().message());
    }

    /** Whether a store opens and answers: reached in {@code millis}, or why not. */
    public record StoreCheck(boolean ok, long millis, String message) {}

    /**
     * Store {@code store} of {@code name}'s form, checked by the servers with its settings as typed (V6f): nothing is
     * saved; a password not typed is the one sealed for it. Not audited: it changes nothing.
     */
    public StoreCheck checkStore(String name, AuthForm.Store store) {
        JsonObject body = new JsonObject().put("store", store.name())
                .put("settings", new JsonObject(new LinkedHashMap<>(store.settings())));
        if (!store.typedSecrets().isEmpty()) {
            body.put("secrets", new JsonObject(new LinkedHashMap<>(store.typedSecrets())));
        }
        Answer a = send(() -> api.storeCheck(name, body.encode()));
        if (a.problem() != null) {
            return new StoreCheck(false, 0, a.problem());
        }
        if (a.status() == 200) {
            JsonObject o = new JsonObject(a.body());
            String message = o.getString("message", "");
            if (message.startsWith("not reached: ")) { // the badge says it already
                message = message.substring("not reached: ".length());
            }
            return new StoreCheck(o.getBoolean("ok", false), o.getLong("millis", 0L), message);
        }
        if (a.status() == 404) {
            return new StoreCheck(false, 0, "The RADIUS servers cannot check a store yet: they run an older version.");
        }
        Outcome o = interpret(a, name);
        return new StoreCheck(false, 0, o.message() != null ? o.message()
                : o.problems().isEmpty() ? "The RADIUS servers answered " + a.status() + "."
                : o.problems().getFirst().message());
    }

    /** Deletes virtual server {@code name}, read at {@code version}. */
    public Outcome delete(Operators.Actor actor, String name, long version) {
        Outcome o = call(() -> api.delete(name, Long.toString(version)), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.DELETE, name, "Deleted virtual server " + name, Map.of());
        }
        return o;
    }

    /** Closes port {@code port} virtual server {@code name} moved away from; {@code null} when done, else why not. */
    public String closePort(Operators.Actor actor, String name, int port) {
        Outcome o = call(() -> api.closePort(name, port), name);
        if (!o.ok()) {
            return o.message() != null ? o.message() : "The port could not be closed.";
        }
        record(actor, AuditEntry.Kind.ACTION, name, "Closed port " + port + " of virtual server " + name
                + ", which it moved away from", Map.of("port", Integer.toString(port)));
        return null;
    }

    /**
     * A new secret for {@code name}'s catch-all (VS4), answered once; the old one is accepted for {@code overlap}
     * ({@code 24h}, {@code 7d}, {@code 0s}) so its APs can be moved over.
     */
    public Outcome rotate(Operators.Actor actor, String name, String overlap) {
        Outcome o = call(() -> api.rotate(name, new JsonObject().put("overlap", overlap).encode()), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.SECURITY, name, "Rotated the catch-all secret of virtual server " + name
                    + ", the previous one accepted for " + overlap,
                    Map.of("catch-all secret", "rotated", "overlap", overlap,
                            "previous accepted until", String.valueOf(o.written().previousUntil())));
        }
        return o;
    }

    /** A new API token for stored virtual server {@code name}; the previous one accepted for {@code overlap}. */
    public Outcome rotateToken(Operators.Actor actor, String name, String overlap) {
        Outcome o = call(() -> api.rotateToken(name, new JsonObject().put("overlap", overlap).encode()), name);
        if (o.ok()) {
            String until = o.written().previousUntil();
            record(actor, AuditEntry.Kind.SECURITY, name, "Rotated the API token of virtual server " + name
                    + (until == null ? ": no previous one accepted" : ", the previous one accepted for " + overlap),
                    Map.of("API token", "rotated", "overlap", overlap, "previous accepted until", String.valueOf(until)));
        }
        return o;
    }

    /** Only the new API token of {@code name} from now on. */
    public Outcome endTokenOverlap(Operators.Actor actor, String name) {
        Outcome o = call(() -> api.endTokenOverlap(name), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.SECURITY, name, "Ended the overlap of virtual server " + name
                    + "'s API token: only the new one is accepted", Map.of("previous API token", "ended"));
        }
        return o;
    }

    /** Only the new secret of {@code name}'s catch-all from now on. */
    public Outcome endOverlap(Operators.Actor actor, String name) {
        Outcome o = call(() -> api.endOverlap(name), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.SECURITY, name, "Ended the overlap of virtual server " + name
                    + "'s catch-all secret: only the new one is accepted", Map.of("previous catch-all secret", "ended"));
        }
        return o;
    }

    /** What deleting {@code name} stops. */
    public Impact impact(String name) {
        Answer a = send(() -> api.impact(name));
        if (a.problem() != null || a.status() != 200) {
            String why = a.problem() != null ? a.problem() : interpret(a, name).message();
            return new Impact(List.of(), List.of(), 0, why != null ? why : "Not known.");
        }
        JsonObject o = new JsonObject(a.body());
        List<String> nas = new ArrayList<>();
        List<String> ports = new ArrayList<>();
        o.getJsonArray("nasEntries", new JsonArray()).forEach(x -> nas.add(String.valueOf(x)));
        o.getJsonArray("ports", new JsonArray()).forEach(x -> ports.add(String.valueOf(x)));
        return new Impact(List.copyOf(nas), List.copyOf(ports), o.getLong("requests", 0L), null);
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, String name, String sentence,
            Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, AREA, "virtual server", name,
                name, sentence, details));
    }

    /** An answer as it came, or why there was none. */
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

    /** One request, its answer turned into an outcome. */
    private Outcome call(java.util.function.Supplier<Response> request, String name) {
        Answer a = send(request);
        return a.problem() != null ? Outcome.refused(a.problem()) : interpret(a, name);
    }

    private Outcome interpret(Answer a, String name) {
        String body = a.body();
        int status = a.status();
        {
            if (status >= 200 && status < 300) {
                return Outcome.of(written(name, body));
            }
            return switch (status) {
                case 422 -> problems(body);
                case 412 -> new Outcome(null, List.of(), true, "Someone changed " + name
                        + " while you were editing it. Your changes are below and were not saved: open it again to see"
                        + " theirs.");
                case 401 -> Outcome.refused("The RADIUS server refused the token: RADIUSWARD_CONFIG_API_TOKEN must be"
                        + " the servers' config.api.token.");
                case 403 -> Outcome.refused("The token reaches one virtual server only and may not write: the console"
                        + " needs the servers' config.api.token.");
                case 404 -> Outcome.refused(error(body, "No such virtual server."));
                case 503 -> Outcome.refused(error(body, "The configuration database cannot be reached")
                        + " Nothing was changed.");
                default -> Outcome.refused(error(body, "The RADIUS server answered " + status + "."));
            };
        }
    }

    /** The answer of a write. */
    private static Written written(String name, String body) {
        if (body.isBlank()) {
            return new Written(name, -1, null, true, null, List.of(), null); // 204: deleted, or a port closed
        }
        JsonObject o = new JsonObject(body);
        List<FailedPort> failed = new ArrayList<>();
        JsonArray f = o.getJsonArray("failedPorts", new JsonArray());
        for (int i = 0; i < f.size(); i++) {
            JsonObject x = f.getJsonObject(i);
            failed.add(new FailedPort(x.getString("socket"), x.getString("transport"), x.getInteger("port", -1),
                    x.getString("error", "")));
        }
        return new Written(o.getString("name", name), o.getLong("version", -1L),
                o.getString("secret", o.getString("token")), // a rotated API token comes as token
                o.getBoolean("applied", true), o.getString("refused"), List.copyOf(failed), o.getString("previousUntil"));
    }

    private static Outcome problems(String body) {
        List<VirtualServerForm.Problem> out = new ArrayList<>();
        List<VirtualServerForm.Problem> bySetting = new ArrayList<>(); // as the server names them: for other forms
        try {
            JsonArray a = new JsonArray(body);
            for (int i = 0; i < a.size(); i++) {
                JsonObject p = a.getJsonObject(i);
                bySetting.add(new VirtualServerForm.Problem(p.getString("field", ""),
                        ServerWords.plain(p.getString("message", ""))));
                out.add(new VirtualServerForm.Problem(VirtualServerForm.fieldOf(p.getString("field", "")),
                        (p.getString("field", "").isEmpty() || !VirtualServerForm.fieldOf(p.getString("field")).isEmpty()
                                ? ""
                                : p.getString("field") + ": ")
                                + ServerWords.plain(p.getString("message", ""))));
            }
        } catch (RuntimeException e) {
            out.add(new VirtualServerForm.Problem("", "The RADIUS server refused it."));
        }
        return new Outcome(null, List.copyOf(out), false, null, List.copyOf(bySetting));
    }

    private static String error(String body, String fallback) {
        try {
            String e = new JsonObject(body).getString("error");
            return e == null || e.isBlank() ? fallback : capitalized(ServerWords.plain(e)) + (e.endsWith(".") ? "" : ".");
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static String capitalized(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
