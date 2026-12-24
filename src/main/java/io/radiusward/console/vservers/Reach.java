/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * How a virtual server is reached, transport by transport, from its ports and its NAS clients: which transports listen
 * with no device that may use them yet, the firewall rules with each transport's own sources, and a test command for
 * each. UDP's sources are the catch-all's range and the clients' addresses; RadSec's, DTLS's, TCP's and TACACS+'s are
 * the addresses of the clients that may use that transport, or any address for one known by its certificate alone.
 */
public final class Reach {

    private Reach() {}

    /** A transport the servers listen on for it: what it is called, its ports, and whether a device may use it. */
    public record Transport(String key, String label, String protocol, List<Integer> ports, boolean used,
            String addPath, String trustedCas) {

        public String portsText() {
            return ports.stream().map(String::valueOf).collect(Collectors.joining("/"));
        }

        /** {@code UDP} or {@code TCP}. */
        public String protocolLabel() {
            return protocol.toUpperCase(java.util.Locale.ROOT);
        }
    }

    /** The transports in the order shown: UDP first. */
    private static final List<String> KEYS = List.of("udp", "radsec", "dtls", "tcp", "tacacs-tls", "tacacs-plain");

    private static String keyOf(VirtualServers.Port p) {
        return switch (p.kind()) {
            case "auth", "accounting" -> "udp";
            case "tcp-auth", "tcp-accounting" -> "tcp";
            default -> p.kind();
        };
    }

    private static String label(String key) {
        return switch (key) {
            case "udp" -> "RADIUS over UDP";
            case "radsec" -> "RadSec";
            case "dtls" -> "RADIUS over DTLS";
            case "tcp" -> "RADIUS over TCP";
            case "tacacs-tls" -> "TACACS+ over TLS";
            case "tacacs-plain" -> "TACACS+";
            default -> key;
        };
    }

    /** Whether NAS client {@code e} may use transport {@code key}. */
    static boolean uses(NasClients.Entry e, String key) {
        Map<String, String> s = e.settings();
        return switch (key) {
            case "udp" -> !e.address().isEmpty() && !"false".equals(s.get("udp"));
            case "radsec" -> "true".equals(s.get("radsec"));
            case "dtls" -> "true".equals(s.get("dtls"));
            case "tcp" -> "true".equals(s.get("tcp"));
            case "tacacs-tls" -> "true".equals(s.get("tacacs"));
            case "tacacs-plain" -> e.secrets().contains("tacacs.key");
            default -> false;
        };
    }

    /** Its transports with their ports; {@code nas}: its clients, {@code null} when not known (all count as used). */
    public static List<Transport> transports(VirtualServers.VirtualServer v, NasClients.Listing nas) {
        Map<String, List<Integer>> ports = new LinkedHashMap<>();
        Map<String, String> cas = new LinkedHashMap<>();
        for (VirtualServers.Port p : v.current()) {
            ports.computeIfAbsent(keyOf(p), k -> new ArrayList<>()).add(p.port());
            if (!p.trustedCas().isEmpty()) {
                cas.putIfAbsent(keyOf(p), p.trustedCasText());
            }
        }
        List<Transport> out = new ArrayList<>();
        for (String key : KEYS) {
            List<Integer> list = ports.get(key);
            if (list == null) {
                continue;
            }
            boolean used = nas == null || !nas.ok() || (key.equals("udp") && v.catchAll())
                    || nas.entries().stream().anyMatch(e -> uses(e, key));
            out.add(new Transport(key, label(key), key.equals("udp") || key.equals("dtls") ? "udp" : "tcp",
                    List.copyOf(list), used, "/vservers/" + v.name() + "/nas/new", cas.getOrDefault(key, "")));
        }
        return out;
    }

    /** The transports that listen with no device that may use them yet. */
    public static List<Transport> idle(VirtualServers.VirtualServer v, NasClients.Listing nas) {
        return transports(v, nas).stream().filter(t -> !t.used()).toList();
    }

    /** Where transport {@code key}'s devices send from: their addresses, any (by certificate), or not known yet. */
    private static String sources(VirtualServers.VirtualServer v, NasClients.Listing nas, String key) {
        Set<String> from = new TreeSet<>();
        boolean anyAddress = false;
        if (key.equals("udp")) {
            String catchAll = v.settings().getOrDefault("catch-all.address", "");
            if (!catchAll.isEmpty()) {
                from.add(catchAll);
            }
        }
        if (nas != null && nas.ok()) {
            for (NasClients.Entry e : nas.entries()) {
                if (key.equals("udp") && e.source().equals("catch-all")) {
                    continue; // its range is above
                }
                if (uses(e, key)) {
                    if (e.address().isEmpty()) {
                        anyAddress = true;
                    } else {
                        from.add(e.address());
                    }
                }
            }
        }
        if (anyAddress) {
            return "any address";
        }
        if (from.isEmpty()) {
            return key.equals("udp") ? "<NAS clients' addresses>" : "<its " + label(key) + " devices' addresses>";
        }
        return String.join(", ", from);
    }

    /** One firewall rule per transport and source, each with that transport's own devices. */
    public static String firewall(VirtualServers.VirtualServer v, NasClients.Listing nas) {
        Map<String, Set<Integer>> rules = new LinkedHashMap<>();
        Map<String, String> why = new LinkedHashMap<>();
        for (Transport t : transports(v, nas)) {
            String source = sources(v, nas, t.key());
            String rule = "allow " + t.protocol() + " " + source + " → every RADIUS server : ";
            rules.computeIfAbsent(rule, r -> new TreeSet<>()).addAll(t.ports());
            if (source.equals("any address") && nas != null && nas.ok()) { // say why, so it does not look careless
                nas.entries().stream().filter(e -> uses(e, t.key()) && e.address().isEmpty()).map(NasClients.Entry::name)
                        .forEach(n -> why.merge(rule, n, (a, b) -> a.contains(b) ? a : a + ", " + b));
            }
        }
        return rules.entrySet().stream()
                .map(e -> e.getKey() + e.getValue().stream().map(String::valueOf).collect(Collectors.joining(","))
                        + (why.containsKey(e.getKey()) ? "   # " + why.get(e.getKey()) + ": known by certificate" : ""))
                .collect(Collectors.joining("\n"));
    }

    /**
     * A test for each transport, sent from a NAS client's address (UDP, TCP) or with a device certificate (RadSec,
     * TACACS+ over TLS); {@code secret} when the page knows it, the server's own address when it listens on one.
     */
    public static String tests(VirtualServers.VirtualServer v, String secret) {
        String server = v.host().isEmpty() || v.host().equals("0.0.0.0") || v.host().equals("::") ? "<radius server>"
                : v.host().contains(":") ? "[" + v.host() + "]" : v.host();
        String s = secret == null ? "…" : secret;
        String ca = v.port("radsec").or(() -> v.port("tacacs-tls")).map(VirtualServers.Port::trustedCasText)
                .filter(t -> !t.isEmpty())
                .map(t -> "<" + t + (t.endsWith("CA") ? "" : " CA") + " file>")
                .orElse("<the servers' CA file>");
        StringBuilder out = new StringBuilder();
        if (v.authPort() >= 0) {
            out.append("radiusward radclient auth --server ").append(server).append(':').append(v.authPort())
                    .append(" --secret '").append(s).append("' --user test --password '…'\n");
        }
        if (v.accountingPort() >= 0) {
            out.append("radiusward radclient acct --server ").append(server).append(':').append(v.accountingPort())
                    .append(" --secret '").append(s).append("' --status start --session-id test-1\n");
        }
        v.port("radsec").ifPresent(p -> out.append("radiusward radclient auth --transport radsec --server ").append(server)
                .append(':').append(p.port()).append(" --tls-ca ").append(ca)
                .append(" --tls-cert device.pem --tls-key device.key --user test --password '…'\n"));
        v.port("dtls").ifPresent(p -> out.append("# DTLS (port ").append(p.port())
                .append("): radiusward radclient has no DTLS mode; test with a device, or radsecproxy forwarding to it\n"));
        v.port("tcp-auth").ifPresent(p -> out.append("radiusward radclient auth --transport tcp --server ").append(server)
                .append(':').append(p.port()).append(" --secret '…' --user test --password '…'\n"));
        v.port("tacacs-tls").ifPresent(p -> out.append("radiusward radclient tacacs login --server ").append(server)
                .append(':').append(p.port()).append(" --tls-ca ").append(ca)
                .append(" --tls-cert device.pem --tls-key device.key --user test --password '…'\n"));
        v.port("tacacs-plain").ifPresent(p -> out.append("radiusward radclient tacacs login --server ").append(server)
                .append(':').append(p.port()).append(" --key '…' --user test --password '…'\n"));
        return out.toString().strip();
    }
}
