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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * The access points behind a NAS entry that tells them apart by MAC, a catch-all mostly (the servers' ADR 0077): as
 * every RADIUS server saw them, registered or blocked, with their guests; and the writes that register, block, unblock,
 * rename, import and remove them, each in the audit log.
 */
@ApplicationScoped
public class AccessPoints {

    /** The longest name of an access point, as the servers take it. */
    public static final int NAME_MAX = 64;

    /** One access point. {@code lastSeen} {@code null}: registered or blocked, never heard from. */
    public record Device(String mac, String state, String name, Instant lastSeen, String lastFrom, long access,
            long accounting, long accepted, long rejected, long refused, Long guests, String secret) {

        public boolean seen() {
            return lastSeen != null;
        }

        /** No request for over an hour. */
        public boolean silent() {
            return lastSeen != null && lastSeen.isBefore(Instant.now().minusSeconds(3600));
        }

        public String lastSeenText() {
            return NasClients.ago(lastSeen);
        }

        public long requests() {
            return access + accounting;
        }

        public boolean registered() {
            return "registered".equals(state);
        }

        public boolean blocked() {
            return "blocked".equals(state);
        }

        public boolean isNew() {
            return "new".equals(state);
        }

        /** Its MAC without separators, for the forms' paths. */
        public String key() {
            return mac.replace(":", "");
        }

        /** During a rotation: whether its last request came with the previous secret. */
        public boolean onPreviousSecret() {
            return "previous".equals(secret);
        }

        public boolean onCurrentSecret() {
            return "current".equals(secret);
        }
    }

    /** The access points of one entry, with the counts the filters show. */
    public record Listing(String entry, List<Device> devices, long all, long registered, long fresh, long blocked,
            long silent, boolean refusesUnknown, boolean guestsCounted, String guestsProblem, long notListed,
            boolean rotating, String problem) {

        public boolean ok() {
            return problem == null;
        }

        /** Whether any access point is on the previous secret during a rotation. */
        public long onPrevious() {
            return devices.stream().filter(Device::onPreviousSecret).count();
        }

        public long onCurrent() {
            return devices.stream().filter(Device::onCurrentSecret).count();
        }

        static Listing failed(String entry, String problem) {
            return new Listing(entry, List.of(), 0, 0, 0, 0, 0, false, false, null, 0, false, problem);
        }
    }

    /** A write's outcome: done, or what the servers or the console refused. */
    public record Result(boolean ok, String message) {

        static Result done() {
            return new Result(true, null);
        }

        static Result refused(String message) {
            return new Result(false, message);
        }
    }

    @Inject
    @RestClient
    NasApi api;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    /** The access points behind {@code entry}, found by part of a MAC or a name, of one state (or every one). */
    public Listing of(String entry, String q, String state) {
        Answer a = send(() -> api.devices(entry, blankToNull(q), blankToNull(state)));
        if (a.problem() != null) {
            return Listing.failed(entry, a.problem());
        }
        if (a.status() == 404) {
            return Listing.failed(entry, "The RADIUS servers do not list access points yet: they run an older"
                    + " version.");
        }
        if (a.status() != 200) {
            return Listing.failed(entry, message(a.body(), "The access points cannot be read (" + a.status() + ")."));
        }
        JsonObject o = new JsonObject(a.body());
        List<Device> devices = new ArrayList<>();
        JsonArray list = o.getJsonArray("devices", new JsonArray());
        boolean guests = false;
        for (int i = 0; i < list.size(); i++) {
            JsonObject d = list.getJsonObject(i);
            String seen = d.getString("lastSeen");
            Long g = d.containsKey("guests") ? d.getLong("guests") : null;
            guests |= g != null;
            devices.add(new Device(d.getString("mac"), d.getString("state", "new"), d.getString("name", ""),
                    seen == null ? null : Instant.parse(seen), d.getString("lastFrom", ""), d.getLong("access", 0L),
                    d.getLong("accounting", 0L), d.getLong("accepted", 0L), d.getLong("rejected", 0L),
                    d.getLong("refused", 0L), g, d.getString("secret")));
        }
        JsonObject counts = o.getJsonObject("counts", new JsonObject());
        long registered = counts.getLong("registered", 0L);
        long fresh = counts.getLong("new", 0L);
        long blocked = counts.getLong("blocked", 0L);
        return new Listing(entry, List.copyOf(devices), registered + fresh + blocked, registered, fresh, blocked,
                counts.getLong("silent", 0L), "refuse".equals(o.getString("unknown")),
                guests || o.getString("guestsProblem") == null, o.getString("guestsProblem"), o.getLong("notListed", 0L),
                o.containsKey("rotation"), null);
    }

    /** Registers {@code mac} behind {@code entry} under {@code name}: answered, also where unknown ones are refused. */
    public Result register(Operators.Actor actor, String virtualServer, String entry, String mac, String name) {
        return put(actor, virtualServer, entry, mac, name, "registered",
                "Registered access point " + colons(mac) + (name.isBlank() ? "" : " as " + name.strip()));
    }

    /** Blocks {@code mac}: answered nothing from then on, its name kept. */
    public Result block(Operators.Actor actor, String virtualServer, String entry, String mac, String name) {
        return put(actor, virtualServer, entry, mac, name, "blocked", "Blocked access point " + colons(mac));
    }

    /** Unblocks {@code mac}: registered again under its name. */
    public Result unblock(Operators.Actor actor, String virtualServer, String entry, String mac, String name) {
        return put(actor, virtualServer, entry, mac, name, "registered", "Unblocked access point " + colons(mac));
    }

    /** Renames a registered access point. */
    public Result rename(Operators.Actor actor, String virtualServer, String entry, String mac, String name) {
        return put(actor, virtualServer, entry, mac, name, "registered",
                "Renamed access point " + colons(mac) + " to " + name.strip());
    }

    /** Neither registered nor blocked any more: a new access point again (refused where unknown ones are). */
    public Result forget(Operators.Actor actor, String virtualServer, String entry, String mac) {
        Answer a = send(() -> api.forget(entry, mac));
        Result r = result(a);
        if (r.ok()) {
            record(actor, AuditEntry.Kind.DELETE, colons(mac), virtualServer,
                    "Removed access point " + colons(mac) + " from the register of " + entry, Map.of("entry", entry));
        }
        return r;
    }

    /**
     * Registers or blocks the access points of a CSV text: one per line, {@code mac,name,state} with name and state
     * optional (state {@code registered}, the default, or {@code blocked}); a header line naming {@code mac} is skipped.
     * Nothing is written when a line is wrong.
     */
    public Result importCsv(Operators.Actor actor, String virtualServer, String entry, String csv) {
        Map<String, JsonObject> devices = new LinkedHashMap<>();
        List<String> wrong = new ArrayList<>();
        String[] lines = (csv == null ? "" : csv).split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || (i == 0 && line.toLowerCase(Locale.ROOT).startsWith("mac"))) {
                continue;
            }
            String[] f = line.split(",", -1);
            String mac = mac(f[0]);
            String name = f.length > 1 ? f[1].strip() : "";
            String state = f.length > 2 && !f[2].isBlank() ? f[2].strip().toLowerCase(Locale.ROOT) : "registered";
            if (mac == null) {
                wrong.add("line " + (i + 1) + ": " + f[0].strip() + " is no MAC address");
            } else if (f.length > 3) {
                wrong.add("line " + (i + 1) + ": more than mac, name and state");
            } else if (!state.equals("registered") && !state.equals("blocked")) {
                wrong.add("line " + (i + 1) + ": the state is registered or blocked");
            } else if (name.length() > NAME_MAX) {
                wrong.add("line " + (i + 1) + ": a name of at most " + NAME_MAX + " characters");
            } else if (devices.put(mac, new JsonObject().put("name", name).put("state", state)) != null) {
                wrong.add("line " + (i + 1) + ": " + colons(mac) + " twice");
            }
        }
        if (!wrong.isEmpty()) {
            return Result.refused("Nothing imported. " + String.join("; ", wrong.subList(0, Math.min(5, wrong.size())))
                    + (wrong.size() > 5 ? "; and " + (wrong.size() - 5) + " more" : "") + ".");
        }
        if (devices.isEmpty()) {
            return Result.refused("Nothing to import: one access point per line, as mac,name,state.");
        }
        JsonObject body = new JsonObject();
        devices.forEach(body::put);
        Answer a = send(() -> api.importDevices(entry, new JsonObject().put("devices", body).encode()));
        Result r = result(a);
        if (r.ok()) {
            long blocked = devices.values().stream().filter(d -> "blocked".equals(d.getString("state"))).count();
            record(actor, AuditEntry.Kind.CHANGE, entry, virtualServer, "Imported " + devices.size()
                    + " access point" + (devices.size() == 1 ? "" : "s") + " behind " + entry
                    + (blocked > 0 ? " (" + blocked + " blocked)" : ""), Map.of("entry", entry,
                            "access points", Integer.toString(devices.size())));
        }
        return r;
    }

    private Result put(Operators.Actor actor, String virtualServer, String entry, String mac, String name, String state,
            String sentence) {
        String m = mac(mac);
        if (m == null) {
            return Result.refused(mac + " is no MAC address.");
        }
        String n = name == null ? "" : name.strip();
        if (n.length() > NAME_MAX) {
            return Result.refused("A name of at most " + NAME_MAX + " characters.");
        }
        Answer a = send(() -> api.device(entry, m, new JsonObject().put("name", n).put("state", state).encode()));
        Result r = result(a);
        if (r.ok()) {
            record(actor, AuditEntry.Kind.CHANGE, colons(m), virtualServer, sentence + " behind " + entry,
                    Map.of("entry", entry, "state", state, "name", n));
        }
        return r;
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, String object, String virtualServer, String sentence,
            Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, NasClients.AREA, "access point",
                object, virtualServer, sentence, details));
    }

    private static Result result(Answer a) {
        if (a.problem() != null) {
            return Result.refused(a.problem());
        }
        if (a.status() >= 200 && a.status() < 300) {
            return Result.done();
        }
        return Result.refused(message(a.body(), "The RADIUS servers refused it (" + a.status() + ")."));
    }

    /** The servers' words for a refusal: each problem's message, or {@code error}. */
    private static String message(String body, String fallback) {
        try {
            if (body.strip().startsWith("[")) { // 422: the problems, each with its field and message
                JsonArray problems = new JsonArray(body);
                List<String> out = new ArrayList<>();
                for (int i = 0; i < problems.size(); i++) {
                    out.add(problems.getJsonObject(i).getString("message"));
                }
                return out.isEmpty() ? fallback : sentence(String.join("; ", out));
            }
            JsonObject o = new JsonObject(body);
            JsonArray problems = o.getJsonArray("problems");
            if (problems != null && !problems.isEmpty()) {
                List<String> out = new ArrayList<>();
                for (int i = 0; i < problems.size(); i++) {
                    out.add(problems.getJsonObject(i).getString("message"));
                }
                return String.join("; ", out) + ".";
            }
            String error = o.getString("error");
            return error == null ? fallback : error.substring(0, 1).toUpperCase(Locale.ROOT) + error.substring(1) + ".";
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** {@code text} as a sentence: its first letter capital, a full stop at its end. */
    private static String sentence(String text) {
        String t = text.strip();
        if (t.isEmpty()) {
            return t;
        }
        t = t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1);
        return t.endsWith(".") ? t : t + ".";
    }

    /** A MAC in any notation as 12 lower-case hex digits; {@code null} when it is not one. */
    static String mac(String any) {
        if (any == null) {
            return null;
        }
        String digits = any.strip().toLowerCase(Locale.ROOT).replaceAll("[-:.]", "");
        return digits.matches("[0-9a-f]{12}") ? digits : null;
    }

    static String colons(String any) {
        String m = mac(any);
        if (m == null) {
            return any;
        }
        StringBuilder b = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            b.append(i > 0 ? ":" : "").append(m, i, i + 2);
        }
        return b.toString();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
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
}
