/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * The TACACS+ page's data (the mockup tacacs.html, S5): the rules file each RADIUS server runs, whether it is the same
 * on every server, and a change one refused with its line; read from {@code GET /loaded} (ADR 0080).
 */
@ApplicationScoped
public class Tacacs {

    @RestClient
    LoadedApi api;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    /** One server's rules file and NAS entries as it reported them. */
    public record Server(int id, boolean self, boolean stale, Instant updatedAt, boolean rulesFile, String path,
            int rules, String sha256, Instant loadedAt, String refused, Instant refusedAt, int nasEntries,
            String nasSha256) {

        public String name() {
            return "server " + id;
        }

        /** The first characters of the file's SHA-256: enough to tell two files apart at a glance. */
        public String shortSha() {
            return sha256 == null ? "" : sha256.substring(0, Math.min(12, sha256.length()));
        }

        public String loadedText() {
            return loadedAt == null ? "" : Times.dayTime(loadedAt);
        }

        public String refusedText() {
            return refusedAt == null ? "" : Times.dayTime(refusedAt);
        }

        public String updatedText() {
            return updatedAt == null ? "" : Times.dayTime(updatedAt);
        }
    }

    /**
     * The page: every server, whether their rules files and NAS entries are the same ({@code null}: not known), what
     * this page could not read.
     */
    public record Page(List<Server> servers, Boolean sameRules, Boolean sameNas, String problem, Instant checkedAt) {

        /** The rules as the servers run them: the first server that reports a file. */
        public Server reference() {
            return servers.stream().filter(s -> s.rulesFile() && !s.stale()).findFirst()
                    .orElse(servers.stream().filter(Server::rulesFile).findFirst().orElse(null));
        }

        /** Servers that refused their last change of the rules file. */
        public List<Server> refusing() {
            return servers.stream().filter(s -> s.refused() != null).toList();
        }

        public List<Server> stale() {
            return servers.stream().filter(Server::stale).toList();
        }

        /** Whether any server runs TACACS+ command authorization with a rules file. */
        public boolean anyRules() {
            return servers.stream().anyMatch(Server::rulesFile);
        }

        /** "server 1 and server 2", for "same on …". */
        public String serverNames() {
            List<String> n = servers.stream().filter(s -> !s.stale()).map(Server::name).toList();
            return n.size() <= 1 ? String.join("", n)
                    : String.join(", ", n.subList(0, n.size() - 1)) + " and " + n.getLast();
        }

        public String checkedText() {
            return checkedAt == null ? "" : Times.clock(checkedAt);
        }
    }

    public Page page() {
        Instant now = Instant.now();
        if (token.isEmpty() || token.get().isBlank()) {
            return new Page(List.of(), null, null, "The console has no token for the servers' configuration API: set"
                    + " RADIUSWARD_CONFIG_API_TOKEN to their config.api.token.", now);
        }
        String body;
        try (Response r = api.loaded()) {
            if (r.getStatus() == 404) {
                return new Page(List.of(), null, null, "The RADIUS servers do not report what they loaded yet: they"
                        + " need a newer release (ADR 0080).", now);
            }
            if (r.getStatus() != 200) {
                return new Page(List.of(), null, null, "The RADIUS servers answered " + r.getStatus() + ".", now);
            }
            body = r.readEntity(String.class);
        } catch (ProcessingException e) {
            return new Page(List.of(), null, null, "The RADIUS servers' management API does not answer.", now);
        }
        return parse(new JsonObject(body), now);
    }

    /** A rule as written: its line, users, devices, whether it permits, command set, privilege and limits. */
    public record Rule(int line, String users, String devices, boolean permit, String commands, Integer privLvl,
            Integer timeout, Integer idletime) {

        public String limits() {
            List<String> l = new ArrayList<>();
            if (timeout != null) {
                l.add("session " + timeout + " min");
            }
            if (idletime != null) {
                l.add("idle " + idletime + " min");
            }
            return String.join(" · ", l);
        }
    }

    public record DeviceGroup(String name, int line, List<String> members, List<String> devices) {}

    /** A line of a command set; {@code note}: the comment written on it, {@code null} without. */
    public record Entry(int line, boolean permit, String pattern, String note) {}

    public record CommandSet(String name, int line, List<Entry> entries) {}

    public record Device(String name, String transport, String virtualServer, boolean anyonePermitted) {}

    /** The rules a server runs, as written; {@code problem} when they cannot be read. */
    public record Rules(List<Rule> rules, List<DeviceGroup> groups, List<CommandSet> sets, List<Device> devices,
            String problem) {

        /** TACACS+ NAS entries in no device group (the mockup's "none" row). */
        public List<Device> ungrouped() {
            java.util.Set<String> grouped = new java.util.HashSet<>();
            groups.forEach(g -> grouped.addAll(g.devices()));
            return devices.stream().filter(d -> !grouped.contains(d.name())).toList();
        }

        /** The command set shown: {@code name}, else the first; {@code null} without any. */
        public CommandSet set(String name) {
            return sets.stream().filter(c -> c.name().equals(name)).findFirst()
                    .orElse(sets.isEmpty() ? null : sets.getFirst());
        }

        /**
         * The line of {@code pattern} in the command set {@code name}; {@code null} when the file has no such set (the
         * built-in {@code all}) or the set no such pattern.
         */
        public Integer patternLine(String name, String pattern) {
            return sets.stream().filter(c -> c.name().equals(name)).flatMap(c -> c.entries().stream())
                    .filter(e -> e.pattern().equals(pattern)).map(Entry::line).findFirst().orElse(null);
        }

        /** The rule written on {@code line}; {@code null} for none (0: "anyone else"). */
        public Rule rule(int line) {
            return rules.stream().filter(r -> r.line() == line).findFirst().orElse(null);
        }

        /** The device groups {@code device} is in, by name. */
        public List<String> groupsOf(String device) {
            return groups.stream().filter(g -> g.devices().contains(device)).map(DeviceGroup::name).toList();
        }

        /** TACACS+ NAS entries nobody may log in to: in no group by mistake. */
        public List<Device> unreachable() {
            return devices.stream().filter(d -> !d.anyonePermitted()).toList();
        }

        /** These rules as one virtual server sees them: its TACACS+ NAS clients only; {@code vs} empty: all. */
        public Rules of(String vs) {
            if (vs == null || vs.isEmpty()) {
                return this;
            }
            java.util.Set<String> mine = new java.util.HashSet<>();
            devices.stream().filter(d -> d.virtualServer().equals(vs)).forEach(d -> mine.add(d.name()));
            return new Rules(rules, groups.stream()
                    .map(g -> new DeviceGroup(g.name(), g.line(), g.members(),
                            g.devices().stream().filter(mine::contains).toList()))
                    .toList(), sets, devices.stream().filter(d -> mine.contains(d.name())).toList(), problem);
        }

        public long tls() {
            return devices.stream().filter(d -> d.transport().equals("tls")).count();
        }

        public long plain() {
            return devices.size() - tls();
        }
    }

    /** What a check answered: permitted or not, by which line, set and pattern, with which groups. */
    public record Check(boolean permitted, int line, String reason, String groupsFrom, List<String> groups,
            String commandSet, String pattern, Integer privLvl, Integer timeout, String problem,
            java.util.Map<String, String> fieldProblems, String knownIn) {

        /** The groups were looked up and no identity store knows the user. */
        public boolean unknownUser() {
            return "stores".equals(groupsFrom) && knownIn == null;
        }
    }

    public Rules rules() {
        if (token.isEmpty() || token.get().isBlank()) {
            return new Rules(List.of(), List.of(), List.of(), List.of(), "no token");
        }
        try (Response r = api.tacacsRules()) {
            if (r.getStatus() == 404) {
                return new Rules(List.of(), List.of(), List.of(), List.of(), null);
            }
            if (r.getStatus() != 200) {
                return new Rules(List.of(), List.of(), List.of(), List.of(), "The RADIUS servers answered "
                        + r.getStatus() + " for the rules.");
            }
            return rules(new JsonObject(r.readEntity(String.class)));
        } catch (ProcessingException e) {
            return new Rules(List.of(), List.of(), List.of(), List.of(), "The RADIUS servers' management API does not"
                    + " answer.");
        }
    }

    static Rules rules(JsonObject o) {
        List<Rule> rules = new ArrayList<>();
        for (Object x : o.getJsonArray("rules", new JsonArray())) {
            JsonObject r = (JsonObject) x;
            rules.add(new Rule(r.getInteger("line", 0), r.getString("users", ""), r.getString("devices", "*"),
                    "permit".equals(r.getString("result")), r.getString("commands", ""), r.getInteger("priv-lvl"),
                    r.getInteger("timeout"), r.getInteger("idletime")));
        }
        List<DeviceGroup> groups = new ArrayList<>();
        for (Object x : o.getJsonArray("deviceGroups", new JsonArray())) {
            JsonObject g = (JsonObject) x;
            groups.add(new DeviceGroup(g.getString("name", ""), g.getInteger("line", 0), strings(g.getJsonArray("members")),
                    strings(g.getJsonArray("devices"))));
        }
        List<CommandSet> sets = new ArrayList<>();
        for (Object x : o.getJsonArray("commandSets", new JsonArray())) {
            JsonObject c = (JsonObject) x;
            List<Entry> entries = new ArrayList<>();
            for (Object y : c.getJsonArray("entries", new JsonArray())) {
                JsonObject e = (JsonObject) y;
                entries.add(new Entry(e.getInteger("line", 0), "permit".equals(e.getString("result")),
                        e.getString("pattern", ""), e.getString("note")));
            }
            sets.add(new CommandSet(c.getString("name", ""), c.getInteger("line", 0), List.copyOf(entries)));
        }
        List<Device> devices = new ArrayList<>();
        for (Object x : o.getJsonArray("devices", new JsonArray())) {
            JsonObject d = (JsonObject) x;
            devices.add(new Device(d.getString("name", ""), d.getString("transport", ""),
                    d.getString("virtualServer", "default"), d.getBoolean("anyonePermitted", true)));
        }
        return new Rules(List.copyOf(rules), List.copyOf(groups), List.copyOf(sets), List.copyOf(devices), null);
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            a.forEach(v -> out.add(String.valueOf(v)));
        }
        return List.copyOf(out);
    }

    /** The rules file's text as it runs and its SHA-256; {@code null} when the servers do not give it. */
    public record RulesFile(String text, String sha256) {}

    public RulesFile rulesFile() {
        try (Response r = api.tacacsRulesFile()) {
            return r.getStatus() != 200 ? null : new RulesFile(r.readEntity(String.class), r.getHeaderString("X-Rules-Sha256"));
        } catch (ProcessingException e) {
            return null;
        }
    }

    /** Asks the servers which rule decides; {@code groups} empty: the stores' groups. */
    public Check check(String user, String groups, String device, String command) {
        JsonObject body = new JsonObject().put("user", user).put("device", device).put("command", command);
        if (groups != null && !groups.isBlank()) {
            body.put("groups", groups);
        }
        try (Response r = api.tacacsCheck(body.encode())) {
            String text = r.hasEntity() ? r.readEntity(String.class) : "";
            if (r.getStatus() == 422) {
                java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
                try {
                    for (Object x : new JsonArray(text)) {
                        JsonObject p = (JsonObject) x;
                        fields.merge(p.getString("field", ""), p.getString("message", ""), (a, b) -> a + "; " + b);
                    }
                } catch (RuntimeException e) {
                    fields.put("", "The RADIUS servers refused it.");
                }
                return new Check(false, 0, null, null, List.of(), null, null, null, null, null, fields, null);
            }
            if (r.getStatus() != 200) {
                String why;
                try {
                    why = new JsonObject(text).getString("error", "");
                } catch (RuntimeException e) {
                    why = "";
                }
                return new Check(false, 0, null, null, List.of(), null, null, null, null,
                        why.isEmpty() ? "The RADIUS servers answered " + r.getStatus() + "." : why, java.util.Map.of(), null);
            }
            JsonObject o = new JsonObject(text);
            return new Check(o.getBoolean("permitted", false), o.getInteger("line", 0), o.getString("reason"),
                    o.getString("groupsFrom"), strings(o.getJsonArray("groups")), o.getString("commandSet"),
                    o.getString("pattern"), o.getInteger("priv-lvl"), o.getInteger("timeout"), null, java.util.Map.of(),
                    o.getString("knownIn"));
        } catch (ProcessingException e) {
            return new Check(false, 0, null, null, List.of(), null, null, null, null,
                    "The RADIUS servers' management API does not answer.", java.util.Map.of(), null);
        }
    }

    static Page parse(JsonObject o, Instant now) {
        List<Server> servers = new ArrayList<>();
        JsonArray all = o.getJsonArray("servers", new JsonArray());
        for (int i = 0; i < all.size(); i++) {
            JsonObject s = all.getJsonObject(i);
            JsonObject t = s.getJsonObject("tacacs");
            JsonObject n = s.getJsonObject("nas", new JsonObject());
            servers.add(new Server(s.getInteger("serverId", 0), s.getBoolean("self", false), s.getBoolean("stale", false),
                    instant(s.getString("updatedAt")), t != null, t == null ? null : t.getString("path"),
                    t == null ? 0 : t.getInteger("rules", 0), t == null ? null : t.getString("sha256"),
                    t == null ? null : instant(t.getString("loadedAt")), t == null ? null : t.getString("refused"),
                    t == null ? null : instant(t.getString("refusedAt")), n.getInteger("entries", 0),
                    n.getString("sha256")));
        }
        servers.sort(java.util.Comparator.comparingInt(Server::id));
        JsonObject same = o.getJsonObject("same", new JsonObject());
        return new Page(List.copyOf(servers), same.getBoolean("tacacs"), same.getBoolean("nas"), null, now);
    }

    private static Instant instant(String s) {
        try {
            return s == null ? null : Instant.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
