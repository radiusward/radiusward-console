/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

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
import java.util.TreeSet;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Proxy realms, their home servers and the IP pools (S13), as the Realms and pools page shows them: read from what the
 * RADIUS servers run — realms and pools stay in their configuration — with each home server's status checks on every
 * server, the realms found in DNS, and how full each pool is.
 */
@ApplicationScoped
public class Realms {


    /** A round trip from this many milliseconds on is slow. */
    static final long SLOW_MILLIS = 150;

    /** A home server as one RADIUS server sees it. */
    public record Home(int serverId, String name, String host, int port, String transport, boolean discovered,
            boolean coa, boolean alive, long roundTripMillis, Instant lastAnswer, Map<String, Long> counts,
            boolean drained) {

        /** Whether it ever answered (a request or a status check): {@code alive} alone only says it is not dead. */
        public boolean answered() {
            return lastAnswer != null;
        }


        static Home of(int serverId, JsonObject o) {
            Map<String, Long> counts = new LinkedHashMap<>();
            o.getJsonObject("counts", new JsonObject()).forEach(e -> counts.put(e.getKey(),
                    ((Number) e.getValue()).longValue()));
            String last = o.getString("lastAnswer");
            return new Home(serverId, o.getString("name", ""), o.getString("host", ""), o.getInteger("port", 0),
                    o.getString("transport", "udp"), o.getBoolean("discovered", false), o.getBoolean("coa", false),
                    o.getBoolean("alive", true), o.getLong("roundTripMillis", 0L),
                    last == null ? null : Instant.parse(last), Map.copyOf(counts), o.getBoolean("drained", false));
        }

        long count(String name) {
            return counts.getOrDefault(name, 0L);
        }
    }

    /** A realm as configured: where it goes and how. */
    public record Realm(String name, String pool, boolean discover, boolean strip, List<String> preRemove,
            String preAdd, List<String> postRemove) {}

    /** A pool of home servers. */
    public record HomePool(String name, String type, List<String> servers) {}

    /** A realm found in DNS, as kept. */
    public record Lookup(String realm, List<String> targets, long keptSeconds) {}

    /** One proxy of one server: the virtual servers using it and what it has. */
    public record Proxy(int serverId, List<String> virtualServers, long timeoutMillis, int retries,
            long deadAfterMillis, long statusIntervalMillis, List<Realm> realms, List<HomePool> pools, List<Home> homes,
            List<Lookup> discovered, boolean rejectsUnknownRealms, List<String> localRealms) {

        static Proxy of(int serverId, JsonObject o) {
            List<Realm> realms = new ArrayList<>();
            for (Object r : o.getJsonArray("realms", new JsonArray())) {
                JsonObject j = (JsonObject) r;
                realms.add(new Realm(j.getString("name", ""), j.getString("pool"), j.getBoolean("discover", false),
                        j.getBoolean("strip", false), strings(j.getJsonArray("preProxyRemove")),
                        j.getString("preProxyAdd", ""), strings(j.getJsonArray("postProxyRemove"))));
            }
            List<HomePool> pools = new ArrayList<>();
            for (Object p : o.getJsonArray("pools", new JsonArray())) {
                JsonObject j = (JsonObject) p;
                pools.add(new HomePool(j.getString("name", ""), j.getString("type", "failover"),
                        strings(j.getJsonArray("servers"))));
            }
            List<Home> homes = new ArrayList<>();
            for (Object h : o.getJsonArray("homes", new JsonArray())) {
                homes.add(Home.of(serverId, (JsonObject) h));
            }
            List<Lookup> found = new ArrayList<>();
            for (Object d : o.getJsonArray("discovered", new JsonArray())) {
                JsonObject j = (JsonObject) d;
                found.add(new Lookup(j.getString("realm", ""), strings(j.getJsonArray("targets")),
                        j.getLong("keptSeconds", 0L)));
            }
            return new Proxy(serverId, strings(o.getJsonArray("virtualServers")), o.getLong("timeoutMillis", 0L),
                    o.getInteger("retries", 0), o.getLong("deadAfterMillis", 0L),
                    o.getLong("statusIntervalMillis", 0L), List.copyOf(realms), List.copyOf(pools),
                    List.copyOf(homes), List.copyOf(found), "reject".equals(o.getString("unknownRealms")),
                    strings(o.getJsonArray("localRealms")));
        }

        /** The home servers a realm's requests go to: its pool's, or those found for it in DNS. */
        List<String> homesOf(Realm r) {
            if (r.discover()) {
                List<String> out = new ArrayList<>();
                discovered.stream().filter(l -> l.realm().equalsIgnoreCase(r.name()))
                        .forEach(l -> l.targets().forEach(t -> out.add("discovered:" + t)));
                return out;
            }
            return pools.stream().filter(p -> p.name().equals(r.pool())).findFirst().map(HomePool::servers)
                    .orElse(List.of());
        }
    }

    /** A RADIUS server's report. */
    public record Server(int id, boolean self, boolean stale, Instant updatedAt, List<Proxy> proxies) {

        public String name() {
            return "server " + id;
        }

        public String updatedText() {
            return updatedAt == null ? "" : Times.clock(updatedAt);
        }
    }

    /** How something stands: tone ({@code ok}, {@code warn}, {@code bad}, or empty) and words. */
    public record State(String tone, String text) {}

    /** One RADIUS server's view of a home server, for a panel. */
    public record OnServer(String server, String text, boolean ok) {}

    /** A realm row: its settings, where it goes, its counts on every server that reports. */
    public record RealmRow(Realm realm, Proxy proxy, List<Home> homes, Lookup lookup) {

        public String name() {
            return realm.name();
        }

        public String key() {
            return "realm:" + realm.name();
        }

        public String selectKey() {
            return java.net.URLEncoder.encode(key(), java.nio.charset.StandardCharsets.UTF_8);
        }

        public List<String> virtualServers() {
            return proxy.virtualServers();
        }

        /** The badges to show: all of them up to three; beyond, the first and how many more. */
        public List<String> shownVirtualServers() {
            return Realms.shown(virtualServers());
        }

        /** How many more use it than {@link #shownVirtualServers()} names. */
        public int moreVirtualServers() {
            return virtualServers().size() - shownVirtualServers().size();
        }


        /** Where its requests go, in words. */
        public String goesTo() {
            if (realm.discover()) {
                return "found in DNS (RFC 7585)";
            }
            return realm.pool() == null ? "" : realm.pool();
        }

        /** How the pool picks a server, and over what. */
        public String how() {
            if (realm.discover()) {
                int n = lookup == null ? 0 : lookup.targets().size();
                return "RadSec · " + (lookup == null ? "not looked up yet" : n == 0 ? "none found" : n + " server"
                        + (n == 1 ? "" : "s") + " found");
            }
            HomePool p = pool();
            if (p == null) {
                return "";
            }
            TreeSet<String> transports = new TreeSet<>();
            homes.forEach(h -> transports.add(Realms.transport(h.transport())));
            return p.type() + (p.type().equals("load-balance") ? " by device" : "") + " · " + String.join(", ",
                    transports);
        }

        public HomePool pool() {
            return proxy.pools().stream().filter(p -> p.name().equals(realm.pool())).findFirst().orElse(null);
        }

        public boolean loadBalance() {
            HomePool p = pool();
            return p != null && p.type().equals("load-balance");
        }

        public String userName() {
            return realm.strip() ? "user (realm removed)" : "user@realm";
        }

        public long requests() {
            return homes.stream().mapToLong(h -> h.count("requests")).sum();
        }

        public long accepted() {
            return homes.stream().mapToLong(h -> h.count("accepted")).sum();
        }

        public long rejected() {
            return homes.stream().mapToLong(h -> h.count("rejected")).sum();
        }

        public long timeouts() {
            return homes.stream().mapToLong(h -> h.count("timeouts")).sum();
        }

        /** The accepted share of the answered ones, as {@code 98.1 %}; empty before any answer. */
        public String acceptedShare() {
            long answered = accepted() + rejected();
            return answered == 0 ? "" : String.format(Locale.ROOT, "%.1f %%", 100.0 * accepted() / answered);
        }

        /** Its state: no home server alive is bad, one slow or dead is warn. */
        public State state() {
            if (homes.isEmpty()) {
                return realm.discover() && lookup != null && lookup.targets().isEmpty()
                        ? new State("bad", "none found in DNS")
                        : new State("", realm.discover() ? "not looked up yet" : "no home servers");
            }
            if (homes.stream().allMatch(Home::drained)) {
                return new State("bad", "every home server drained: nothing is forwarded");
            }
            boolean anyAlive = homes.stream().anyMatch(Home::alive);
            if (!anyAlive) {
                return new State("bad", "no home server answers");
            }
            if (homes.stream().anyMatch(h -> !h.alive())) {
                return new State("warn", "one home server down");
            }
            if (homes.stream().noneMatch(Home::answered)) {
                return new State("", "no answer yet"); // not dead, but never heard from either
            }
            long slowest = homes.stream().mapToLong(Home::roundTripMillis).max().orElse(0);
            return slowest >= SLOW_MILLIS ? new State("warn", "slow · " + slowest + " ms") : new State("ok", "healthy");
        }

        /** The attributes taken out of the home servers' answers, in words. */
        public String answersFilter() {
            return String.join(", ", realm.postRemove());
        }

        /** Whether its answers may set a VLAN: none of the tunnel attributes is taken out. */
        public boolean vlanFromPartner() {
            return !realm.postRemove().contains("Tunnel-Private-Group-Id");
        }

        public String requestsAdd() {
            return realm.preAdd();
        }

        public String requestsRemove() {
            return String.join(", ", realm.preRemove());
        }

        public boolean coa() {
            return homes.stream().anyMatch(Home::coa);
        }

        public String statusText() {
            return "Status-Server every " + proxy.statusIntervalMillis() / 1000 + " s; no answer for "
                    + proxy.deadAfterMillis() / 1000 + " s while requests wait: skipped until it answers again";
        }

        public String keptText() {
            return lookup == null ? "" : "kept " + minutes(lookup.keptSeconds()) + " more";
        }
    }

    /** A home server row: its address and pool, and its status checks on every server that reports. */
    public record HomeRow(String name, String host, int port, String transport, String usedBy, boolean discovered,
            long keptSeconds, List<Home> byServer, List<Server> servers) {

        public String address() {
            return host + ":" + port;
        }

        public String transportText() {
            return Realms.transport(transport);
        }

        /** The round trip as this server sees it (the first that reports one). */
        public long roundTripMillis() {
            return byServer.stream().mapToLong(Home::roundTripMillis).filter(r -> r > 0).findFirst().orElse(0);
        }

        /** Taken out of its pools for maintenance (ADR 0079). */
        public boolean drained() {
            return byServer.stream().anyMatch(Home::drained);
        }

        public long accepted() {
            return byServer.stream().mapToLong(h -> h.count("accepted")).sum();
        }

        public long rejected() {
            return byServer.stream().mapToLong(h -> h.count("rejected")).sum();
        }

        public long timeouts() {
            return byServer.stream().mapToLong(h -> h.count("timeouts")).sum();
        }

        public State state() {
            if (drained()) {
                return new State("warn", "drained");
            }
            boolean anyDead = byServer.stream().anyMatch(h -> !h.alive());
            boolean allDead = byServer.stream().noneMatch(Home::alive);
            if (allDead) {
                return new State("bad", "dead");
            }
            if (anyDead) {
                return new State("warn", "dead on " + String.join(", ", byServer.stream().filter(h -> !h.alive())
                        .map(h -> "server " + h.serverId()).toList()));
            }
            if (byServer.stream().noneMatch(Home::answered)) {
                return new State("", "no answer yet"); // no request and no status check answered: not known alive
            }
            return roundTripMillis() >= SLOW_MILLIS ? new State("warn", "slow") : new State("ok", "alive");
        }

        /** Each server's view, for the realm's panel. */
        public List<OnServer> onServers() {
            List<OnServer> out = new ArrayList<>();
            for (Home h : byServer) {
                Server s = servers.stream().filter(x -> x.id() == h.serverId()).findFirst().orElse(null);
                String text = (!h.alive() ? "✗ no answer" : h.answered() ? "✓ answers" : "no answer yet") + (h.roundTripMillis() > 0 ? ", "
                        + h.roundTripMillis() + " ms" : "") + (s != null && s.stale() ? " (not heard from since "
                        + s.updatedText() + ")" : "");
                out.add(new OnServer("server " + h.serverId(), text, h.alive()));
            }
            return out;
        }

        public String keptText() {
            return discovered ? "found in DNS: NAPTR → SRV · kept " + minutes(keptSeconds) + " more" : "";
        }
    }

    /** An IP pool, as the servers run it. */
    public record PoolRow(String name, List<String> virtualServers, List<String> ranges, String prefix, int length,
            String attribute, long size, long leaseSeconds, String whenEmpty, Long inUse, String problem) {

        public String key() {
            return "pool:" + name;
        }

        /** The virtual server its leases are asked of: the first that uses it. */
        public String firstVirtualServer() {
            return virtualServers.isEmpty() ? "" : virtualServers.getFirst();
        }

        public String selectKey() {
            return java.net.URLEncoder.encode(key(), java.nio.charset.StandardCharsets.UTF_8);
        }

        public List<String> shownVirtualServers() {
            return Realms.shown(virtualServers);
        }

        public int moreVirtualServers() {
            return virtualServers.size() - shownVirtualServers().size();
        }

        public String addresses() {
            return prefix.isEmpty() ? String.join(", ", ranges) : prefix + " as /" + length + "s";
        }

        public long percent() {
            return inUse == null || size == 0 ? 0 : Math.min(100, Math.round(100.0 * inUse / size));
        }

        /** Its fill: warn from 80 %, bad from 95 %. */
        public String tone() {
            long p = percent();
            return p >= 95 ? "bad" : p >= 80 ? "warn" : "ok";
        }

        public String whenEmptyText() {
            return whenEmpty.equals("accept") ? "accept without one" : "reject";
        }

        public String leaseText() {
            return minutes(leaseSeconds);
        }

        /** The fill bar's width class, by tens: {@code w-50}. */
        public String widthClass() {
            return "meter-w-" + (percent() / 10 * 10);
        }
    }

    /** A lease in use. */
    public record Lease(String address, String user, String device, String nas, Instant since, Instant heldUntil,
            String virtualServer) {

        /** An open session whose user Disconnect can end: its virtual server is known (ADR 0036). */
        public boolean disconnectable() {
            return since != null && virtualServer != null && !virtualServer.isEmpty() && !user.isEmpty();
        }

        public String sinceText() {
            return since != null ? Times.minute(since)
                    : heldUntil != null ? "held until " + Times.minute(heldUntil) : "";
        }

        /** Given with an Access-Accept, its session not started: Release frees it (ADR 0079). */
        public boolean held() {
            return since == null && heldUntil != null;
        }

        public String heldText() {
            return heldUntil == null ? "" : Times.minute(heldUntil);
        }
    }

    /** What the page shows, or why it cannot. */
    public record Page(List<RealmRow> realms, List<HomeRow> homes, List<PoolRow> pools, List<Server> servers,
            String problem, String poolsProblem, Instant checkedAt) {

        public boolean ok() {
            return problem == null;
        }

        public String checkedText() {
            return Times.clock(checkedAt);
        }

        /** How long a proxied request waits for an answer in all, as default's proxy is set; empty without one. */
        public String timeoutText() {
            for (Server s : servers) {
                for (Proxy p : s.proxies()) {
                    if (s.self() && p.virtualServers().contains("default") && p.timeoutMillis() > 0) {
                        double seconds = p.timeoutMillis() / 1000.0;
                        String each = seconds == Math.rint(seconds) ? (long) seconds + " s" : seconds + " s";
                        return each + " and " + p.retries() + " more tr" + (p.retries() == 1 ? "y" : "ies");
                    }
                }
            }
            return "";
        }

        /** Whether a home server was found in DNS: the note on how those are trusted applies. */
        public boolean anyDiscovered() {
            return homes.stream().anyMatch(HomeRow::discovered);
        }

        public List<Server> staleServers() {
            return servers.stream().filter(Server::stale).toList();
        }

        /**
         * How a realm no entry names is decided by default's proxy as this server runs it (ADR 0079): here by the
         * identity stores, or rejected unless it is one of the local realms; {@code null} without one.
         */
        public String unknownRealms() {
            for (Server s : servers) {
                if (!s.self()) {
                    continue;
                }
                for (Proxy p : s.proxies()) {
                    if (p.virtualServers().contains("default")) {
                        return !p.rejectsUnknownRealms() ? null
                                : "rejected here, before any identity store is asked" + (p.localRealms().isEmpty()
                                        ? ""
                                        : "; decided here: " + String.join(", ", p.localRealms()));
                    }
                }
            }
            return null;
        }

        /** The virtual servers with a proxy of their own or default's. */
        public List<String> proxying() {
            TreeSet<String> out = new TreeSet<>();
            servers.stream().filter(Server::self).forEach(s -> s.proxies().forEach(p -> out.addAll(p.virtualServers())));
            return List.copyOf(out);
        }
    }

    @Inject
    @RestClient
    NetworkApi api;

    @RestClient
    CoaApi coa;

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "radiusward.api.token")
    java.util.Optional<String> coaToken;

    /** Disconnects the user on each of {@code virtualServers}; what came of it, in a sentence. */
    public String disconnectOn(io.radiusward.console.operator.Operators.Actor actor, String user, List<String> virtualServers, String area) {
        List<String> said = new java.util.ArrayList<>();
        for (String vs : virtualServers) {
            Done d = disconnect(actor, user, vs, area);
            if (d.message().equals(NONE_OPEN)) {
                continue; // most virtual servers of a store: nothing was sent, nothing to say
            }
            if (d.ok()) {
                said.add(d.message());
            } else {
                said.add(vs + ": " + d.message());
            }
        }
        return said.isEmpty() ? "Its sessions: none was open." : "Disconnect sent: " + String.join("; ", said) + ".";
    }

    /** Whether the console may end sessions: it has the servers' {@code coa.api.token}. */
    public boolean canDisconnect() {
        return coaToken.isPresent() && !coaToken.get().isBlank();
    }

    /**
     * A Disconnect-Request to every active session of {@code user} of {@code virtualServer} (ADR 0036); the NASes'
     * answers in words, in the audit log. Its addresses are freed by the Stops that follow.
     */
    public Done disconnect(io.radiusward.console.operator.Operators.Actor actor, String user, String virtualServer) {
        return disconnect(actor, () -> coa.disconnect(user, virtualServer), AREA_POOLS, user + " on " + virtualServer,
                "Disconnected " + user + " on virtual server " + virtualServer);
    }

    /**
     * As {@link #disconnect(io.radiusward.console.operator.Operators.Actor, String, String)}, filed under {@code area};
     * not in the audit log when no session was open.
     */
    public Done disconnect(io.radiusward.console.operator.Operators.Actor actor, String user, String virtualServer,
            String area) {
        return disconnect(actor, false, () -> coa.disconnect(user, virtualServer), area, user,
                "Disconnected " + user + " on virtual server " + virtualServer);
    }

    /**
     * A Disconnect-Request to one session: {@code session} (its Acct-Session-Id) on NAS entry {@code nas} (ADR 0036),
     * from Active sessions; in the audit log as {@code user}'s.
     */
    public Done disconnectSession(io.radiusward.console.operator.Operators.Actor actor, String nas, String session,
            String user, String virtualServer) {
        return disconnect(actor, () -> coa.disconnectSession(nas, session), "Active sessions",
                user + " on " + virtualServer, "Disconnected session " + session + " of " + user + " on NAS " + nas);
    }

    static final String AREA_POOLS = "Realms and pools";

    private Done disconnect(io.radiusward.console.operator.Operators.Actor actor,
            java.util.function.Supplier<Response> request, String area, String object, String sentence) {
        return disconnect(actor, true, request, area, object, sentence);
    }

    /** What {@link #disconnectText} says of no session at all. */
    private static final String NONE_OPEN = "no active session of this user any more";

    private Done disconnect(io.radiusward.console.operator.Operators.Actor actor, boolean recordNone,
            java.util.function.Supplier<Response> request, String area, String object, String sentence) {
        if (!canDisconnect()) {
            return new Done(false, "The console has no token for the servers' CoA API: set RADIUSWARD_COA_API_TOKEN"
                    + " to their coa.api.token.");
        }
        Answer a;
        try (Response r = request.get()) {
            a = new Answer(r.getStatus(), r.hasEntity() ? r.readEntity(String.class) : "", null);
        } catch (ProcessingException e) {
            return new Done(false, "The RADIUS servers' management API does not answer.");
        }
        if (a.status() == 401) {
            return new Done(false, "The RADIUS server refused the token: RADIUSWARD_COA_API_TOKEN must be the servers'"
                    + " coa.api.token.");
        }
        if (a.status() == 404) {
            return new Done(false, "The RADIUS servers have no CoA API: set coa.enabled and coa.api.token on them.");
        }
        if (a.status() != 200) {
            return done(a);
        }
        Map<String, Integer> by = new java.util.TreeMap<>();
        try {
            io.vertx.core.json.JsonArray sessions = new JsonObject(a.body()).getJsonArray("sessions");
            for (int i = 0; sessions != null && i < sessions.size(); i++) {
                by.merge(sessions.getJsonObject(i).getString("result", "unknown"), 1, Integer::sum);
            }
        } catch (RuntimeException e) {
            return new Done(false, "The RADIUS servers' answer could not be read.");
        }
        String said = disconnectText(by);
        if (recordNone || !by.isEmpty()) {
            record(actor, area, "Session", object, SessionCoa.outcome(sentence, by.containsKey("ack")) + ": " + said);
        }
        return new Done(by.isEmpty() || by.containsKey("ack"), said);
    }

    /** What the NASes answered, in words: {@code ack} ended, {@code nak} refused, the others not reached. */
    static String disconnectText(Map<String, Integer> by) {
        if (by.isEmpty()) {
            return NONE_OPEN;
        }
        List<String> parts = new ArrayList<>();
        by.forEach((result, n) -> parts.add(n + " " + switch (result) {
            case "ack" -> n == 1 ? "session ended" : "sessions ended";
            case "nak" -> "refused by the NAS";
            case "timeout" -> "unanswered by the NAS";
            case "unreachable" -> "on a NAS that cannot be reached";
            default -> result;
        }));
        return String.join(", ", parts) + (by.containsKey("ack") ? "; their Stops free the addresses" : "");
    }

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    /** An operation's outcome: done, or the servers' words for why not. */
    public record Done(boolean ok, String message) {}

    /** Drains home server {@code home}, or resumes it (ADR 0079); in the audit log. */
    public Done drain(io.radiusward.console.operator.Operators.Actor actor, String home, boolean drain) {
        Done d = done(send(() -> api.home(home, drain ? "drain" : "resume")));
        if (d.ok()) {
            String named = page().homes().stream().filter(h -> h.name().equals(home)).findFirst()
                    .map(h -> h.address() + " (" + home + ")").orElse(home); // as the list shows it, and its name
            record(actor, "home server", home, (drain ? "Drained" : "Resumed") + " home server " + named
                    + (drain ? ": no new request goes to it" : ": back in its server group"));
        }
        return d;
    }

    /** Frees a held lease of pool {@code pool} (ADR 0079); in the audit log. */
    public Done release(io.radiusward.console.operator.Operators.Actor actor, String pool, String address,
            String virtualServer) {
        Done d = done(send(() -> api.release(pool, address, virtualServer)));
        if (d.ok()) {
            record(actor, "IP lease", pool + " " + address, "Released the held lease of " + address + " in pool "
                    + pool);
        }
        return d;
    }

    private void record(io.radiusward.console.operator.Operators.Actor actor, String type, String object,
            String sentence) {
        record(actor, AREA_POOLS, type, object, sentence);
    }

    private void record(io.radiusward.console.operator.Operators.Actor actor, String area, String type, String object,
            String sentence) {
        audit.record(new io.radiusward.console.audit.AuditEntry(Instant.now(), actor.name(), actor.address(),
                io.radiusward.console.audit.AuditEntry.Kind.CHANGE, area, type, object, null, sentence, Map.of()));
    }

    private static Done done(Answer a) {
        if (a.problem() != null) {
            return new Done(false, a.problem());
        }
        if (a.status() >= 200 && a.status() < 300) {
            return new Done(true, null);
        }
        String error;
        try {
            error = new JsonObject(a.body()).getString("error", "");
        } catch (RuntimeException e) {
            error = "";
        }
        return new Done(false, error.isEmpty() ? "The RADIUS servers refused it (" + a.status() + ")."
                : error.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + error.substring(1) + ".");
    }

    /** Every server's proxies and the pools, as rows. */
    /** The pools by name with the virtual servers that have them; {@code null} when they cannot be read. */
    public Map<String, List<String>> poolServers() {
        Answer p = send(() -> api.pools());
        if (p.problem() != null || p.status() != 200) {
            return null;
        }
        Map<String, List<String>> out = new java.util.HashMap<>();
        for (Object x : new JsonObject(p.body()).getJsonArray("pools", new JsonArray())) {
            JsonObject o = (JsonObject) x;
            out.computeIfAbsent(o.getString("name", ""), k -> new ArrayList<>())
                    .addAll(strings(o.getJsonArray("virtualServers")));
        }
        return out;
    }

    public Page page() {
        Answer proxy = send(() -> api.proxy());
        if (proxy.problem() != null) {
            return new Page(List.of(), List.of(), List.of(), List.of(), proxy.problem(), null, Instant.now());
        }
        if (proxy.status() == 404 || proxy.status() == 405) {
            return new Page(List.of(), List.of(), List.of(), List.of(), "The RADIUS servers are from before realms and"
                    + " pools over their API (they need radiusward with /proxy and /pools).", null, Instant.now());
        }
        if (proxy.status() != 200) {
            return new Page(List.of(), List.of(), List.of(), List.of(), "The RADIUS server answered " + proxy.status()
                    + ".", null, Instant.now());
        }
        List<Server> servers = new ArrayList<>();
        for (Object s : new JsonObject(proxy.body()).getJsonArray("servers", new JsonArray())) {
            JsonObject o = (JsonObject) s;
            int id = o.getInteger("serverId", 0);
            List<Proxy> proxies = new ArrayList<>();
            for (Object p : o.getJsonArray("proxies", new JsonArray())) {
                proxies.add(Proxy.of(id, (JsonObject) p));
            }
            String updated = o.getString("updatedAt");
            servers.add(new Server(id, o.getBoolean("self", false), o.getBoolean("stale", false),
                    updated == null ? null : Instant.parse(updated), List.copyOf(proxies)));
        }
        List<PoolRow> pools = new ArrayList<>();
        String poolsProblem = null;
        Answer p = send(() -> api.pools());
        if (p.problem() == null && p.status() == 200) {
            for (Object x : new JsonObject(p.body()).getJsonArray("pools", new JsonArray())) {
                JsonObject o = (JsonObject) x;
                pools.add(new PoolRow(o.getString("name", ""), strings(o.getJsonArray("virtualServers")),
                        strings(o.getJsonArray("ranges")), o.getString("prefix", ""), o.getInteger("length", 64),
                        o.getString("attribute", ""), o.getLong("size", 0L), o.getLong("leaseSeconds", 0L),
                        o.getString("whenEmpty", "reject"), o.containsKey("inUse") ? o.getLong("inUse") : null,
                        o.getString("problem")));
            }
        } else {
            poolsProblem = p.problem() != null ? p.problem() : "The RADIUS server answered " + p.status() + " for the"
                    + " pools.";
        }
        return rows(servers, pools, poolsProblem, Instant.now());
    }

    /**
     * The rows: realms and home servers of this server's proxies (the configuration is the same on every server), each
     * home server with every reporting server's view of it.
     */
    static Page rows(List<Server> servers, List<PoolRow> pools, String poolsProblem, Instant now) {
        List<Server> live = servers.stream().filter(s -> !s.stale()).toList();
        Server self = servers.stream().filter(Server::self).findFirst().orElse(null);
        List<RealmRow> realms = new ArrayList<>();
        Map<String, HomeRow> homes = new LinkedHashMap<>();
        if (self != null) {
            for (Proxy proxy : self.proxies()) {
                String key = proxy.virtualServers().isEmpty() ? "" : proxy.virtualServers().getFirst();
                for (Realm r : proxy.realms()) {
                    List<String> names = proxy.homesOf(r);
                    List<Home> all = new ArrayList<>();
                    for (Server s : live) {
                        for (Proxy q : s.proxies()) {
                            if (!q.virtualServers().isEmpty() && q.virtualServers().getFirst().equals(key)) {
                                q.homes().stream().filter(h -> names.contains(h.name())).forEach(all::add);
                            }
                        }
                    }
                    Lookup lookup = proxy.discovered().stream().filter(l -> l.realm().equalsIgnoreCase(r.name()))
                            .findFirst().orElse(null);
                    realms.add(new RealmRow(r, proxy, List.copyOf(all), lookup));
                }
                for (Home h : proxy.homes()) {
                    List<Home> byServer = new ArrayList<>();
                    for (Server s : servers) {
                        for (Proxy q : s.proxies()) {
                            if (!q.virtualServers().isEmpty() && q.virtualServers().getFirst().equals(key)) {
                                q.homes().stream().filter(x -> x.name().equals(h.name())).forEach(byServer::add);
                            }
                        }
                    }
                    String usedBy = proxy.pools().stream().filter(p -> p.servers().contains(h.name()))
                            .map(HomePool::name).findFirst().orElse("");
                    long kept = 0;
                    if (h.discovered()) {
                        String target = h.host() + ":" + h.port();
                        for (Lookup l : proxy.discovered()) {
                            if (l.targets().contains(target)) {
                                usedBy = l.realm();
                                kept = l.keptSeconds();
                            }
                        }
                    }
                    homes.putIfAbsent(key + "/" + h.name(), new HomeRow(h.name(), h.host(), h.port(), h.transport(),
                            usedBy, h.discovered(), kept, List.copyOf(byServer), servers));
                }
            }
        }
        return new Page(List.copyOf(realms), List.copyOf(homes.values()), List.copyOf(pools), List.copyOf(servers),
                null, poolsProblem, now);
    }

    /** Pool {@code name}'s leases in use, those of {@code q}; empty with a problem when they cannot be read. */
    public record Leases(List<Lease> leases, String problem) {

        /** Whether Release has something to free here. */
        public boolean anyHeld() {
            return leases.stream().anyMatch(Lease::held);
        }
    }

    /** Of pool {@code name}, those that hold {@code q}; a MAC address in any notation, as each NAS writes its own. */
    public Leases leases(String name, String q, String virtualServer) {
        Map<String, Lease> found = new java.util.LinkedHashMap<>();
        for (String text : io.radiusward.console.MacText.searches(q)) {
            Leases some = leasesHolding(name, text, virtualServer);
            if (some.problem() != null) {
                return some;
            }
            some.leases().forEach(l -> found.putIfAbsent(l.address(), l));
        }
        return new Leases(List.copyOf(found.values()), null);
    }

    private Leases leasesHolding(String name, String q, String virtualServer) {
        Answer a = send(() -> api.leases(name, q, virtualServer));
        if (a.problem() != null) {
            return new Leases(List.of(), a.problem());
        }
        if (a.status() != 200) {
            String error;
            try {
                error = new JsonObject(a.body()).getString("error", "");
            } catch (RuntimeException e) {
                error = "";
            }
            return new Leases(List.of(), "The leases cannot be read" + (error.isEmpty() ? "." : ": " + error));
        }
        List<Lease> out = new ArrayList<>();
        for (Object x : new JsonObject(a.body()).getJsonArray("leases", new JsonArray())) {
            JsonObject o = (JsonObject) x;
            String since = o.getString("since");
            String held = o.getString("heldUntil");
            out.add(new Lease(o.getString("address", ""), o.getString("user", ""), o.getString("device", ""),
                    o.getString("nas", ""), since == null ? null : Instant.parse(since),
                    held == null ? null : Instant.parse(held), o.getString("virtualServer")));
        }
        return new Leases(List.copyOf(out), null);
    }

    /** A transport in words. */
    static String transport(String t) {
        return switch (t) {
            case "tls" -> "RadSec";
            case "dtls" -> "DTLS";
            case "tcp" -> "TCP";
            default -> "UDP";
        };
    }

    /** Up to three names as they are; more: the first only (default's, when it is one of them). */
    static List<String> shown(List<String> names) {
        if (names.size() <= 3) {
            return names;
        }
        return List.of(names.contains("default") ? "default" : names.getFirst());
    }

    static String minutes(long seconds) {
        return seconds < 60 ? seconds + " s" : seconds < 7200 ? seconds / 60 + " min" : seconds / 3600 + " h";
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            a.forEach(x -> out.add(String.valueOf(x)));
        }
        return List.copyOf(out);
    }

    /** What {@link #send} says of servers it cannot reach. */
    static final String NO_ANSWER = "The RADIUS servers' management API does not answer.";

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
}
