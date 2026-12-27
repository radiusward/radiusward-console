/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** {@code /proxy} and {@code /pools}: realms, home servers with Drain, IP pools and their leases. */
final class FakeNetwork {

    private FakeNetwork() {}

    /** Proxies of other virtual servers a test adds to every server's report: their JSON objects. */
    static final List<String> EXTRA_PROXIES = new CopyOnWriteArrayList<>();

    /** Pools a test adds to the pools report: their JSON objects. */
    static final List<String> EXTRA_POOLS = new CopyOnWriteArrayList<>();

    static String extra(List<String> objects) {
        return objects.isEmpty() ? "" : "," + String.join(",", objects);
    }

    /** Leases a test adds to pool vpn's: their JSON objects. */
    static final List<String> EXTRA_LEASES = new CopyOnWriteArrayList<>();

    /** Every lease search asked: its query (S13). */
    static final List<String> LEASE_SEARCHES = new CopyOnWriteArrayList<>();

    static String home(String name, String host, int port, String transport, boolean alive, long rtt,
            long requests, long accepted, long rejected) {
        return "{\"name\":" + FakeServerApi.q(name) + ",\"host\":" + FakeServerApi.q(host) + ",\"port\":" + port + ",\"transport\":" + FakeServerApi.q(transport)
                + ",\"discovered\":" + name.startsWith("discovered:") + ",\"coa\":" + name.equals("rad1") + ",\"alive\":"
                + alive + ",\"drained\":" + DRAINED.contains(name) + (rtt > 0 ? ",\"roundTripMillis\":" + rtt
                        + ",\"lastAnswer\":\"2026-12-20T10:01:30Z\"" : "")
                + ",\"counts\":{\"requests\":" + requests
                + ",\"accepted\":" + accepted + ",\"rejected\":" + rejected + ",\"challenged\":0,\"resent\":0,"
                + "\"timeouts\":" + (name.equals("uni") ? 41 : 0) + ",\"invalid\":0}}";
    }

    /** Home servers drained (ADR 0079), as the servers report them; the tests' drain and resume change it. */
    static final java.util.Set<String> DRAINED = ConcurrentHashMap.newKeySet();

    /** How a realm no entry names is decided: {@code local} or {@code reject}. */
    static volatile String unknownRealms = "local";

    /** The operations asked of /proxy and /pools: "drain uni", "release vpn 10.20.64.31 default". */
    static final List<String> NETWORK_CALLS = new CopyOnWriteArrayList<>();

    /** One proxy of default and staff-vpn, as server {@code id} reports it; on server 2 rad2 does not answer. */
    static String proxyOf(int id) {
        return "{\"virtualServers\":[\"default\",\"staff-vpn\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"inner\":false,\"unknownRealms\":"
                + FakeServerApi.q(unknownRealms) + ",\"localRealms\":[\"example.org\"],\"realms\":["
                + "{\"name\":\"partner.example\",\"discover\":false,\"strip\":false,\"pool\":\"partner-pool\","
                + "\"preProxyRemove\":[],\"preProxyAdd\":\"Operator-Name = \\\"1example.org\\\"\",\"postProxyRemove\":"
                + "[\"Tunnel-Type\",\"Tunnel-Medium-Type\",\"Tunnel-Private-Group-Id\",\"Filter-Id\"]},"
                + "{\"name\":\"uni.example.edu\",\"discover\":false,\"strip\":true,\"pool\":\"uni-pool\","
                + "\"preProxyRemove\":[],\"postProxyRemove\":[]},"
                + "{\"name\":\"roaming.example\",\"discover\":true,\"strip\":false,\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]}],"
                + "\"pools\":[{\"name\":\"partner-pool\",\"type\":\"load-balance\",\"servers\":[\"rad1\",\"rad2\"]},"
                + "{\"name\":\"uni-pool\",\"type\":\"failover\",\"servers\":[\"uni\"]}],\"homes\":["
                + home("rad1", "rad1.partner.example", 2083, "tls", true, 31, 10000, 9800, 200) + ","
                + home("rad2", "rad2.partner.example", 2083, "tls", id == 1, 44, 10000, 9800, 200) + ","
                + home("uni", "idp-radius.uni.example.edu", 1812, "udp", true, 212, 5000, 4800, 200) + ","
                + home("discovered:radsec-eu.roaming.example:2083", "radsec-eu.roaming.example", 2083, "tls", true, 58,
                        600, 590, 10)
                + "],\"discovered\":[{\"realm\":\"roaming.example\",\"keptSeconds\":1080,\"targets\":"
                + "[\"radsec-eu.roaming.example:2083\"]}]}";
    }

    static void network(HttpExchange exchange) throws IOException {
        if (!("Bearer " + FakeServerApi.TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            FakeServerApi.respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("POST")) {
            java.util.regex.Matcher home = java.util.regex.Pattern.compile("/proxy/homes/([^/]+)/(drain|resume)")
                    .matcher(path);
            java.util.regex.Matcher release = java.util.regex.Pattern
                    .compile("/pools/([^/]+)/leases/([^/]+)/release").matcher(path);
            if (home.matches()) {
                NETWORK_CALLS.add(home.group(2) + " " + home.group(1));
                if (home.group(1).equals("nope")) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such home server\"}");
                    return;
                }
                if (home.group(2).equals("drain")) {
                    DRAINED.add(home.group(1));
                } else {
                    DRAINED.remove(home.group(1));
                }
                FakeServerApi.respond(exchange, 200, "{\"home\":" + FakeServerApi.q(home.group(1)) + ",\"drained\":" + home.group(2).equals("drain")
                        + "}");
            } else if (release.matches()) {
                String query = exchange.getRequestURI().getQuery();
                NETWORK_CALLS.add("release " + release.group(1) + " " + release.group(2) + " "
                        + (query == null ? "" : query));
                if (release.group(2).equals("10.20.64.66")) { // the server goes away
                    exchange.close();
                } else if (release.group(2).equals("10.20.64.17")) {
                    FakeServerApi.respond(exchange, 409, "{\"error\":\"10.20.64.17 is in use by an open session: Disconnect ends"
                            + " the session, and its Stop frees the address\"}");
                } else {
                    FakeServerApi.respond(exchange, 200, "{\"pool\":" + FakeServerApi.q(release.group(1)) + ",\"released\":true}");
                }
            } else {
                FakeServerApi.respond(exchange, 404, "{\"error\":\"not found\"}");
            }
            return;
        }
        if (path.equals("/proxy")) {
            FakeServerApi.respond(exchange, 200, "{\"servers\":[{\"serverId\":1,\"self\":true,\"stale\":false,\"proxies\":["
                    + proxyOf(1) + extra(EXTRA_PROXIES) + "]},{\"serverId\":2,\"self\":false,\"stale\":false,"
                    + "\"updatedAt\":\"2026-12-20T10:02:00Z\",\"proxies\":[" + proxyOf(2) + extra(EXTRA_PROXIES) + "]}]}");
        } else if (path.equals("/pools")) {
            FakeServerApi.respond(exchange, 200, "{\"pools\":[{\"name\":\"vpn\",\"virtualServers\":[\"default\",\"staff-vpn\"],"
                    + "\"ranges\":[\"10.20.64.10-10.20.79.250\"],\"attribute\":\"Framed-IP-Address\",\"size\":4081,"
                    + "\"leaseSeconds\":300,\"whenEmpty\":\"reject\",\"sessions\":true,\"inUse\":3500},"
                    + "{\"name\":\"campus-v6\",\"virtualServers\":[\"default\"],\"ranges\":[],\"prefix\":"
                    + "\"2001:db8:40::/48\",\"length\":64,\"attribute\":\"Delegated-IPv6-Prefix\",\"size\":65536,"
                    + "\"leaseSeconds\":300,\"whenEmpty\":\"accept\",\"sessions\":true,\"inUse\":6120}"
                    + extra(EXTRA_POOLS) + "]}");
        } else if (path.equals("/pools/vpn/leases")) {
            String query = exchange.getRequestURI().getQuery();
            String qq = query == null ? "" : java.net.URLDecoder.decode(query.replaceAll(".*q=([^&]*).*", "$1"),
                    StandardCharsets.UTF_8);
            LEASE_SEARCHES.add(qq);
            String all = "{\"address\":\"10.20.64.17\",\"user\":\"d.silva\",\"device\":\"aa-bb-cc-00-00-01\","
                    + "\"nas\":\"10.0.0.2\",\"virtualServer\":\"staff-vpn\",\"since\":\"2026-12-20T08:12:00Z\"}";
            String other = "{\"address\":\"10.20.64.31\",\"user\":\"i.novak\",\"device\":\"aa-bb-cc-00-00-02\","
                    + "\"heldUntil\":\"2026-12-20T09:45:00Z\"}";
            String list = java.util.stream.Stream.concat(java.util.stream.Stream.of(all, other), EXTRA_LEASES.stream())
                    .filter(l -> l.toLowerCase(java.util.Locale.ROOT).contains(qq.toLowerCase(java.util.Locale.ROOT)))
                    .collect(java.util.stream.Collectors.joining(","));
            FakeServerApi.respond(exchange, 200, "{\"pool\":\"vpn\",\"leases\":[" + list + "]}");
        } else {
            FakeServerApi.respond(exchange, 404, "{\"error\":\"no such pool\"}");
        }
    }
}
