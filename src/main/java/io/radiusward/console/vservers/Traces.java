/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Operators;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Traces of logins (ADR 0052, amended): the conditions running on the RADIUS servers, started and stopped here, and
 * the traces they kept in PostgreSQL beside the authentication log ({@code auth_trace}). Every condition the console
 * starts has a duration, so a trace someone forgot ends by itself.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class Traces {

    static final String AREA = "Login log";

    /** The durations offered: a trace someone forgot ends by itself after at most a day. */
    static final Set<String> DURATIONS = Set.of("15m", "1h", "24h");

    @Inject
    @RestClient
    TraceApi api;

    @Inject
    AccountingDatabase db;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.trace.token")
    Optional<String> token;

    public boolean available() {
        return token.isPresent() && !token.get().isBlank();
    }

    /** What a trace follows: a user, a device by its MAC address, or everyone through a NAS client. */
    public enum Kind {
        USER,
        DEVICE,
        NAS;

        /** {@code user}, {@code device} or {@code nas}, as a form sends it; {@link #USER} for anything else. */
        static Kind of(String text) {
            return "device".equals(text) ? DEVICE : "nas".equals(text) ? NAS : USER;
        }

        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** A condition running on the servers: whose logins, who asked and why, until when. */
    public record Running(String id, String user, String nas, String station, String by, String reason, Instant until) {

        /** The kind in words, before {@link #name()}. */
        public String kindText() {
            return user != null ? "User" : nas != null ? "NAS client" : "Device";
        }

        /** Whose logins: the user, the NAS client, or the device's MAC with its colons (the servers keep the digits). */
        public String name() {
            return user != null ? user : nas != null ? nas : station == null ? "?" : DeviceLog.hex(station) == null
                    ? station : DeviceLog.colons(DeviceLog.hex(station));
        }

        public String whom() {
            return user != null ? user : nas != null ? "NAS client " + nas : "device " + name();
        }

        public String leftText() {
            if (until == null) {
                return "always (configured on the servers)";
            }
            long minutes = Math.max(0, Duration.between(Instant.now(), until).toMinutes());
            return minutes >= 60 ? minutes / 60 + " h " + minutes % 60 + " min left" : minutes + " min left";
        }
    }

    /**
     * The running conditions, or the reason there are none to show; {@code capped}: requests left out at the cap;
     * {@code maxPerSecond}: how many a server traces a second.
     */
    public record Reading(List<Running> running, long capped, String problem, long maxPerSecond) {

        public Reading(List<Running> running, long capped, String problem) {
            this(running, capped, problem, 50);
        }
    }

    public Reading running() {
        if (!available()) {
            return new Reading(List.of(), 0, "The console has no token for the servers' trace API: set"
                    + " RADIUSWARD_TRACE_API_TOKEN to their trace.api.token.");
        }
        try (Response r = api.conditions()) {
            if (r.getStatus() == 401) {
                return new Reading(List.of(), 0, "The RADIUS servers refused the trace token: RADIUSWARD_TRACE_API_TOKEN"
                        + " must be their trace.api.token.");
            }
            if (r.getStatus() == 404) {
                return new Reading(List.of(), 0, "The RADIUS servers have no trace API: set trace.api.token on them.");
            }
            if (r.getStatus() != 200) { // not "none running"
                return new Reading(List.of(), 0, "The RADIUS servers answered " + r.getStatus() + ".");
            }
            JsonObject o = new JsonObject(r.readEntity(String.class));
            List<Running> out = new ArrayList<>();
            JsonArray a = o.getJsonArray("conditions", new JsonArray());
            for (int i = 0; i < a.size(); i++) {
                JsonObject c = a.getJsonObject(i);
                String until = c.getString("until");
                out.add(new Running(c.getString("id"), c.getString("user"), c.getString("nas"), c.getString("station"),
                        c.getString("by"), c.getString("reason"),
                        until == null || "configured".equals(until) ? null : Instant.parse(until)));
            }
            return new Reading(List.copyOf(out), o.getLong("capped", 0L), null, o.getLong("maxPerSecond", 50L));
        } catch (RuntimeException e) { // no answer (ProcessingException), or an answer that is not JSON
            return new Reading(List.of(), 0, "The RADIUS servers' trace API does not answer.");
        }
    }

    /**
     * Starts tracing the next logins of {@code name}, a user, a device or a NAS client as {@code kind} says, for
     * {@code duration}; {@code null} when started, else why not.
     */
    public String start(Operators.Actor actor, Kind kind, String name, String duration, String reason) {
        if (!available()) {
            return "The console has no token for the servers' trace API.";
        }
        String d = duration != null && DURATIONS.contains(duration) ? duration : "15m";
        String why = reason == null ? "" : reason.trim();
        try (Response r = api.start(kind == Kind.USER ? name : null, kind == Kind.NAS ? name : null,
                kind == Kind.DEVICE ? name : null, d, actor.name(), why)) {
            if (r.getStatus() != 200) {
                return "The RADIUS servers answered " + r.getStatus() + ".";
            }
        } catch (ProcessingException e) {
            return "The RADIUS servers' trace API does not answer.";
        }
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.SECURITY, AREA,
                "Trace", name, null, "Traced the next logins " + (kind == Kind.NAS ? "through NAS client "
                        : kind == Kind.DEVICE ? "of device " : "of ") + name + " for " + d
                        + (why.isEmpty() ? "" : " (" + why + ")"), Map.of()));
        return null;
    }

    /** Stops the condition {@code id}; {@code null} when stopped, else why not. */
    public String stop(Operators.Actor actor, String id, String whom) {
        try (Response r = api.stop(id)) {
            if (r.getStatus() == 404) {
                return "That trace has ended already.";
            }
            if (r.getStatus() != 200) {
                return "The RADIUS servers answered " + r.getStatus() + ".";
            }
        } catch (ProcessingException e) {
            return "The RADIUS servers' trace API does not answer.";
        }
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.SECURITY, AREA,
                "Trace", whom, null, "Stopped tracing " + whom, Map.of()));
        return null;
    }

    static String took(long micros) {
        return micros < 1000 ? micros + " µs" : String.format(java.util.Locale.ROOT, "%.1f ms", micros / 1000.0);
    }

    /** One step of a trace: its stage and what it says. */
    public record Step(String stage, String text) {

        /** The stage as a heading: what a page shows over its steps. */
        public String stageText() {
            return switch (stage) {
                case "request" -> "Request";
                case "eap" -> "EAP";
                case "tls" -> "TLS handshake";
                case "tunnel" -> "Tunnel";
                case "tacacs" -> "TACACS+";
                case "rule" -> "Rule";
                case "store" -> "Store";
                case "group" -> "Groups";
                case "check" -> "Checks";
                case "password" -> "Password";
                case "pool" -> "Pools";
                case "decision" -> "Decision";
                case "reply" -> "Reply";
                default -> stage;
            };
        }
    }

    private static final java.util.regex.Pattern METHOD =
            java.util.regex.Pattern.compile("(?:, | started| )(EAP-[A-Za-z0-9-]+|PEAP|TTLS|TEAP)(?: offered first| started|$)");

    /**
     * One login as the panel lists it: a request traced on its own, or every traced round of one EAP conversation
     * together (from the newest round: its id opens it), how many rounds, their time, and how it ended.
     */
    public record Login(long id, Instant at, String nas, String decision, String method, int rounds, long micros,
            boolean ended, boolean tacacs) {

        public String atText() {
            return Times.clockOrDay(at);
        }

        public String decisionWord() {
            return decision.startsWith("Access-") ? decision.substring("Access-".length()).toLowerCase(java.util.Locale.ROOT)
                    : decision;
        }

        public boolean accepted() {
            return "Access-Accept".equals(decision);
        }

        public String tookText() {
            return took(micros);
        }
    }

    /** {@code rows} (newest first) as logins: an EAP conversation's rounds as one, in the order of its newest. */
    static List<Login> logins(List<Kept> rows) {
        java.util.Map<String, List<Kept>> groups = new java.util.LinkedHashMap<>();
        for (Kept k : rows) {
            groups.computeIfAbsent(k.conversation() != null ? k.conversation() : "#" + k.id(), x -> new ArrayList<>())
                    .add(k);
        }
        List<Login> out = new ArrayList<>();
        for (List<Kept> g : groups.values()) {
            Kept newest = g.getFirst();
            String method = null;
            long micros = 0;
            for (Kept k : g) {
                micros += k.micros();
                if (method == null) {
                    method = k.method();
                }
            }
            out.add(new Login(newest.id(), newest.at(), newest.nas(), newest.decision(), method, g.size(), micros,
                    !"Access-Challenge".equals(newest.decision()), newest.tacacs()));
        }
        return out;
    }

    /** A kept trace: when, which server, whose, how it was decided, its steps and what was sent each way. */
    public record Kept(long id, Instant at, int serverId, String virtualServer, String user, String station, String nas,
            String decision, long micros, String request, List<Step> steps, String reply, String conversation,
            int round, String protocol, String conditionId) {

        public Kept(long id, Instant at, int serverId, String virtualServer, String user, String station, String nas,
                String decision, long micros, String request, List<Step> steps, String reply) {
            this(id, at, serverId, virtualServer, user, station, nas, decision, micros, request, steps, reply, null, 0,
                    "radius", null);
        }

        /** A TACACS+ login or authorization (ADR 0070), not a RADIUS request. */
        public boolean tacacs() {
            return "tacacs".equals(protocol);
        }

        /** The EAP method, from what the steps say (the method offered, or the one a Nak started); {@code null}. */
        public String method() {
            String found = null;
            for (Step s : steps) {
                java.util.regex.Matcher m = METHOD.matcher(s.text());
                if (m.find()) {
                    found = m.group(1);
                }
            }
            return found;
        }

        public boolean rejected() {
            return "Access-Reject".equals(decision) || "abandoned".equals(decision) || "no answer".equals(decision);
        }

        /** The decision in a word: accept, reject, challenge (a round that goes on), abandoned, no answer. */
        public String decisionWord() {
            return decision.startsWith("Access-") ? decision.substring("Access-".length()).toLowerCase(java.util.Locale.ROOT)
                    : decision;
        }

        public String atText() {
            return Times.clockOrDay(at);
        }

        public String tookText() {
            return took(micros);
        }

        public boolean accepted() {
            return "Access-Accept".equals(decision);
        }

        /** The trace as text, for a support ticket. */
        public String text() {
            StringBuilder out = new StringBuilder(atText() + " · " + decision + " · server " + serverId + " · NAS "
                    + nas + " · " + tookText() + "\n");
            steps.forEach(s -> out.append(s.stage()).append(": ").append(s.text()).append('\n'));
            return out.toString();
        }
    }

    /** {@code user}'s kept traces, newest first, at most {@code limit}; empty without a database or the table. */
    public List<Kept> of(String user, int limit) {
        if (!db.available() || user == null || user.isBlank()) {
            return List.of();
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_trace")) {
                return List.of();
            }
            return of(c, user, limit);
        } catch (SQLException e) {
            db.failed("Traces.of", e);
            return List.of();
        }
    }

    static List<Kept> of(Connection c, String user, int limit) throws SQLException {
        return read(c, " WHERE username = ? ORDER BY traced_at DESC, id DESC LIMIT ?", user, limit);
    }

    /** {@code user}'s traced logins, newest first, at most {@code limit}: an EAP login's rounds as one. */
    public List<Login> loginsOf(String user, int limit) {
        List<Login> all = logins(of(user, limit * 20)); // an EAP login is up to some 20 rounds
        return all.size() > limit ? List.copyOf(all.subList(0, limit)) : all;
    }

    /** Every traced round of the conversation, in order; empty without a database or the conversation. */
    public List<Kept> conversation(String conversation) {
        if (!db.available() || conversation == null) {
            return List.of();
        }
        try (Connection c = db.connection()) {
            return read(c, " WHERE conversation = ? ORDER BY round, id", conversation, -1);
        } catch (SQLException e) {
            db.failed("Traces.conversation", e);
            return List.of();
        }
    }

    /** The kept trace {@code id}; {@code null} when it is not there. */
    public Kept one(long id) {
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            List<Kept> k = read(c, " WHERE id = ?", id, -1);
            return k.isEmpty() ? null : k.getFirst();
        } catch (SQLException e) {
            db.failed("Traces.one", e);
            return null;
        }
    }

    /** Whether the table keeps EAP conversations (from servers that record them); older ones do not. */
    static boolean conversations(Connection c) throws SQLException {
        return column(c, "conversation");
    }

    static boolean column(Connection c, String name) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT 1 FROM information_schema.columns WHERE table_schema ="
                + " current_schema() AND table_name = 'auth_trace' AND column_name = ?")) {
            st.setString(1, name);
            try (ResultSet r = st.executeQuery()) {
                return r.next();
            }
        }
    }

    static List<Kept> read(Connection c, String where, Object key, int limit) throws SQLException {
        boolean rounds = conversations(c);
        if (!rounds && where.contains("conversation")) {
            return List.of();
        }
        try (PreparedStatement st = c.prepareStatement("SELECT id, traced_at, server_id, virtual_server, username,"
                + " calling_station_id, nas, decision, micros, request, steps::text, reply, "
                + (rounds ? "conversation, round" : "NULL::text, 0") + ", "
                + (column(c, "protocol") ? "protocol" : "'radius'") + ", condition_id FROM auth_trace" + where)) {
            st.setQueryTimeout(5);
            st.setObject(1, key);
            if (limit > 0) {
                st.setInt(2, limit);
            }
            List<Kept> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    List<Step> steps = new ArrayList<>();
                    try {
                        JsonArray a = new JsonArray(r.getString(11));
                        for (int i = 0; i < a.size(); i++) {
                            JsonObject s = a.getJsonObject(i);
                            steps.add(new Step(s.getString("stage", ""), s.getString("text", "")));
                        }
                    } catch (RuntimeException e) {
                        steps.add(new Step("", r.getString(11)));
                    }
                    Timestamp at = r.getTimestamp(2);
                    out.add(new Kept(r.getLong(1), at.toInstant(), r.getInt(3), r.getString(4), r.getString(5),
                            r.getString(6), r.getString(7), r.getString(8), r.getLong(9), r.getString(10),
                            List.copyOf(steps), r.getString(12), r.getString(13), r.getInt(14), r.getString(15),
                            r.getString(16)));
                }
            }
            return out;
        }
    }
}
