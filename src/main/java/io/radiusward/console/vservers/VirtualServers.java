/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.api.RadiuswardApi;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * The virtual servers as the RADIUS server reports them ({@code GET /virtual-servers}, ADR 0074): from its configuration
 * file (read-only here) or its configuration database (written through {@link VirtualServerWrites}). Requests per
 * second come from two readings in a row, so the first page shows totals and the next refresh the rate.
 */
@ApplicationScoped
public class VirtualServers {

    /** How old a reading may be to count a rate from. */
    static final Duration RATE_WINDOW = Duration.ofMinutes(5);

    /**
     * One socket or listener: {@code accounting}, {@code auth}, {@code radsec}, {@code dtls}, {@code tcp-auth},
     * {@code tcp-accounting}, {@code tacacs-tls}, {@code tacacs-plain}. {@code state}: listening, draining (moved away
     * from, still answering until closed) or failed ({@code error} says why).
     */
    public record Port(String socket, String transport, int port, String state, long requests, double perSecond,
            String error, int connections, List<String> trustedCas) {

        /** The CAs a device's certificate must be signed by, readable ("radsec Test CA"); empty when not TLS. */
        public String trustedCasText() {
            return trustedCas.stream().map(Port::commonName).collect(java.util.stream.Collectors.joining(", "));
        }

        /** A subject's common name ({@code CN=Corp Device CA,O=…} → {@code Corp Device CA}), else the subject. */
        static String commonName(String dn) {
            java.util.regex.Matcher cn = java.util.regex.Pattern.compile("(?:^|,)CN=([^,]+)").matcher(dn);
            return cn.find() ? cn.group(1) : dn;
        }

        public boolean listening() {
            return "listening".equals(state);
        }

        public boolean draining() {
            return "draining".equals(state);
        }

        public boolean failed() {
            return "failed".equals(state);
        }

        public boolean tcp() {
            return "tcp".equals(transport) || "tls".equals(transport);
        }

        /** {@code UDP 21812} or {@code TCP 2083}, as the pages name a port. */
        public String label() {
            return (tcp() ? "TCP " : "UDP ") + port;
        }

        /**
         * Which port it is, from what the servers send apart: its purpose ({@code socket}: auth, accounting, radsec,
         * dtls, tacacs) and its {@code transport} (udp, tcp, tls, dtls). {@code auth}, {@code accounting},
         * {@code radsec}, {@code dtls}, {@code tcp-auth}, {@code tcp-accounting}, {@code tacacs-tls},
         * {@code tacacs-plain}.
         */
        public String kind() {
            return switch (socket) {
                case "auth", "accounting" -> "tcp".equals(transport) ? "tcp-" + socket : socket;
                case "tacacs" -> "tls".equals(transport) ? "tacacs-tls" : "tacacs-plain";
                default -> socket;
            };
        }

        /** What it carries, in words. */
        public String carries() {
            return switch (kind()) {
                case "auth" -> "authentication";
                case "accounting" -> "accounting";
                case "radsec" -> "RadSec";
                case "dtls" -> "DTLS";
                case "tcp-auth" -> "authentication over TCP";
                case "tcp-accounting" -> "accounting over TCP";
                case "tacacs-tls" -> "TACACS+ over TLS";
                case "tacacs-plain" -> "TACACS+";
                default -> socket;
            };
        }

        /** Requests per second, or "—" before a second reading. */
        public String rate() {
            return Double.isNaN(perSecond) ? "—" : format(perSecond);
        }
    }

    /** One RADIUS server's report of one of its ports ({@code server_port_state}, the configuration database). */
    public record ServerPort(String server, String transport, int port, String state, String error, boolean stale,
            String address) {

        public ServerPort(String server, String transport, int port, String state, String error, boolean stale) {
            this(server, transport, port, state, error, stale, "");
        }

        /** The address it listens on when it is one devices can send to; empty for every address (0.0.0.0, ::). */
        public String specificAddress() {
            return address == null || address.isEmpty() || address.equals("0.0.0.0") || address.equals("::")
                    || address.equals("*") ? "" : address;
        }

        /** {@code UDP 21922 auth}: its protocol from what it carries, so equal numbers on UDP and TCP read apart. */
        public String label() {
            boolean udp = transport.equals("auth") || transport.equals("accounting") || transport.equals("dtls")
                    || transport.equals("udp");
            return (udp ? "UDP " : "TCP ") + port + " " + transport;
        }
    }

    /**
     * One virtual server. {@code ownAuthentication}: identity stores of its own ({@code stores}), else the servers'
     * ({@code default}'s); {@code proxy}: own, default or none, with its realms. From the configuration database also
     * its {@code version}, {@code settings} (secrets shown as {@code (hidden)}), its catch-all, each RADIUS server's port
     * reports, and whether this server applied it ({@code refused} says why not). {@code notExposed}: ports it listens on
 * that the Kubernetes Service does not carry ({@code server.exposed.ports}), as {@code 21813/udp}.
     */
    public record VirtualServer(String name, String source, String host, List<Port> ports, long unknownNas,
            List<String> nas, boolean ownAuthentication, List<String> stores, String proxy, List<String> realms,
            long version, Map<String, String> settings, String catchAllEntry, String previousUntil,
            List<ServerPort> servers, boolean applied, String refused, List<String> notExposed, int withPrevious,
            int withCurrent, Auth auth, List<String> secretNames) {

        public boolean fromFile() {
            return "file".equals(source);
        }

        /**
         * A port it still listens on that its settings no longer name: just taken out, closing within seconds. Only for
         * a virtual server of the database, whose settings the console sees in full.
         */
        public boolean closing(Port p) {
            if (!fromDatabase()) {
                return false;
            }
            String key = switch (p.kind()) {
                case "auth" -> "auth.port";
                case "accounting" -> "accounting.port";
                case "radsec" -> "radsec.port";
                case "dtls" -> "dtls.port";
                case "tcp-auth" -> "tcp.auth.port";
                case "tcp-accounting" -> "tcp.accounting.port";
                case "tacacs-tls" -> "tacacs.tls.port";
                case "tacacs-plain" -> "tacacs.plain.port";
                default -> null;
            };
            return key != null && !Integer.toString(p.port()).equals(settings.getOrDefault(key, ""));
        }

        /** A port number its settings no longer name, as one RADIUS server reports it: closing within seconds. */
        public boolean closingPort(int port) {
            return fromDatabase() && settings.entrySet().stream().noneMatch(e -> e.getKey().endsWith(".port")
                    && e.getValue().equals(Integer.toString(port)));
        }

        public boolean fromDatabase() {
            return "database".equals(source);
        }

        public boolean isDefault() {
            return "default".equals(name);
        }

        /** Settings the API does not show: writing the row back would store them as shown, so the console does not. */
        public boolean hasHiddenSettings() {
            return settings.containsValue("(hidden)");
        }

        public boolean catchAll() {
            return catchAllEntry != null;
        }

        /** The ports it listens on now. */
        public List<Port> current() {
            return ports.stream().filter(Port::listening).toList();
        }

        /** Ports it moved away from that still answer until closed. */
        public List<Port> draining() {
            return ports.stream().filter(Port::draining).toList();
        }

        /** Ports it should listen on but could not bind. */
        public List<Port> failed() {
            return ports.stream().filter(Port::failed).toList();
        }

        /** The port of {@code kind} ({@link Port#kind()}) it listens on, or tries to; never one it drains. */
        public Optional<Port> port(String kind) {
            return ports.stream().filter(p -> p.kind().equals(kind) && !p.draining()).findFirst();
        }

        /** The authentication port, -1 without one. */
        public int authPort() {
            return port("auth").map(Port::port).orElse(-1);
        }

        /** The accounting port, -1 without one. */
        public int accountingPort() {
            return port("accounting").map(Port::port).orElse(-1);
        }

        /** Listening on every address, or one. */
        public String listensOn() {
            return host.equals("0.0.0.0") || host.equals("::") ? "all addresses" : host;
        }

        /** Every port it should listen on does: draining ones are extra, failed ones are not. */
        public boolean allListening() {
            return ports.stream().noneMatch(Port::failed) && !current().isEmpty();
        }

        /** Requests per second over every socket, or "—" before a second reading. */
        public String rate() {
            double sum = 0;
            for (Port p : ports) {
                sum += p.perSecond();
            }
            return Double.isNaN(sum) ? "—" : format(sum);
        }

        public long requests() {
            return ports.stream().mapToLong(Port::requests).sum();
        }

        /**
         * Requests per second by purpose, from each port's own count: authentication and accounting apart (UDP and TCP
         * together), RadSec, DTLS and TACACS+ on their own (a RadSec or DTLS connection carries both, which cannot be
         * told apart here); those with none left out. Empty before a second reading.
         */
        public String ratesText() {
            return VirtualServers.rates(ports);
        }

        /** Whether it has an API token of its own, stored sealed (a virtual server of the database). */
        public boolean hasApiToken() {
            return secretNames != null && secretNames.contains("api.token");
        }

        /** Until when a rotation's previous API token is still accepted; {@code null} when none is. */
        public java.time.Instant tokenPreviousUntil() {
            String until = settings == null ? null : settings.get("api.token.previous.until");
            if (until == null || secretNames == null || !secretNames.contains("api.token.previous")) {
                return null;
            }
            try {
                java.time.Instant t = java.time.Instant.parse(until);
                return t.isAfter(java.time.Instant.now()) ? t : null;
            } catch (java.time.format.DateTimeParseException e) {
                return null;
            }
        }

        public String tokenPreviousUntilText() {
            java.time.Instant t = tokenPreviousUntil();
            return t == null ? null : java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm 'UTC'",
                    java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC).format(t);
        }

        /** The ports besides UDP authentication and accounting, compactly: {@code RadSec 21874 · TACACS+ 21878/21879}. */
        public String otherPorts() {
            List<String> out = new ArrayList<>();
            java.util.Map<String, List<String>> by = new java.util.LinkedHashMap<>();
            for (Port p : current()) {
                String group = switch (p.kind()) {
                    case "radsec" -> "RadSec";
                    case "dtls" -> "DTLS";
                    case "tcp-auth", "tcp-accounting" -> "TCP";
                    case "tacacs-plain", "tacacs-tls" -> "TACACS+";
                    default -> null;
                };
                if (group != null) {
                    by.computeIfAbsent(group, g -> new ArrayList<>()).add(Integer.toString(p.port()));
                }
            }
            by.forEach((g, ports) -> out.add(g + " " + String.join("/", ports)));
            return String.join(" · ", out);
        }

        /** How many ports it listens on besides UDP authentication and accounting: the list's "+ 6". */
        public int otherPortCount() {
            return (int) current().stream().filter(p -> !p.kind().equals("auth") && !p.kind().equals("accounting"))
                    .count();
        }

        /** Its NAS clients in a word for the list: {@code 3}, {@code catch-all}, {@code catch-all + 2}. */
        public String nasSummary() {
            if (!catchAll()) {
                return Integer.toString(nas.size());
            }
            return nas.size() > 1 ? "catch-all + " + (nas.size() - 1) : "catch-all";
        }

        /** Until when the previous catch-all secret is accepted, readable; {@code null} when it is not any more. */
        public String previousUntilText() {
            if (previousUntil == null || previousUntil.isBlank() || previousUntil.equals("null")) {
                return null;
            }
            try {
                java.time.Instant until = java.time.Instant.parse(previousUntil);
                if (!until.isAfter(java.time.Instant.now())) {
                    return null;
                }
                return java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm 'UTC'", java.util.Locale.ENGLISH)
                        .withZone(java.time.ZoneOffset.UTC).format(until);
            } catch (java.time.format.DateTimeParseException e) {
                return previousUntil;
            }
        }

        /** {@code 1 request}, {@code 12 requests}. */
        public String requestsText() {
            return plural(requests(), "request");
        }
    }

    /**
     * What a new virtual server's ports may use, as the RADIUS servers report it ({@code transports}); each changes
     * only with a restart of the servers. {@code known} false (a server from before the report): everything is
     * offered and the servers' answer decides.
     */
    public record Transports(boolean known, boolean auth, boolean radsec, boolean dtls, boolean tcp, boolean tacacs) {
        static final Transports UNKNOWN = new Transports(false, true, true, true, true, true);
    }

    /** What the page shows: the virtual servers, or why there are none to show; and what their ports may use. */
    /**
     * What a virtual server decides logins with, as the servers report it: its own {@code auth.*} or default's. Older
     * servers report only the stores by name: then {@link #detailed()} is false and the rest is empty.
     */
    public record Auth(List<Store> stores, Eap eap, String totpMode, int totpDigits, long rejectDelayMillis,
            List<String> pools, List<String> counters, boolean rules, String timeZone, boolean detailed) {

        /** A store in the order they are asked, with the login methods it answers. */
        public record Store(String name, String type, boolean chap, boolean mschap, String verifier, String path) {

            /** PAP always; CHAP and MS-CHAP as the store opts in. */
            public String methods() {
                return "PAP" + (chap ? ", CHAP" : "") + (mschap ? ", MS-CHAP" : "");
            }

            public String typeText() {
                return switch (type) {
                    case "file" -> "users file";
                    case "sql" -> "SQL database";
                    case "ldap" -> "LDAP / Active Directory";
                    case "http" -> "HTTP service";
                    case "" -> "";
                    default -> type;
                };
            }
        }

        /** EAP as offered; {@code certificate} empty without a TLS-based method. */
        public record Eap(List<String> methods, String certificate, List<String> trustedCas, List<String> peapInner,
                List<String> ttlsInner, List<String> tlsVersions) {

            public Eap(List<String> methods, String certificate, List<String> trustedCas) {
                this(methods, certificate, trustedCas, List.of(), List.of(), List.of());
            }

            /** {@code PEAP (inside: MS-CHAPv2)}, … — the methods with what PEAP and TTLS offer inside their tunnel. */
            public String detailText() {
                List<String> out = new ArrayList<>();
                for (String m : methods) {
                    String upper = m.toUpperCase(java.util.Locale.ROOT);
                    List<String> inner = m.equals("peap") ? peapInner : m.equals("ttls") ? ttlsInner : List.of();
                    out.add(inner.isEmpty() ? upper : upper + " (inside: " + String.join(", ", inner.stream()
                            .map(i -> i.equals("mschapv2") ? "MS-CHAPv2" : i.toUpperCase(java.util.Locale.ROOT))
                            .toList()) + (m.equals("ttls") ? "; or PAP, CHAP" : "") + ")");
                }
                return String.join(", ", out);
            }

            /** {@code TLS 1.2 and 1.3}; empty when not reported. */
            public String tlsText() {
                List<String> v = tlsVersions.stream().map(t -> t.replace("TLSv", "")).toList();
                return v.isEmpty() ? "" : "TLS " + (v.size() == 1 ? v.getFirst()
                        : String.join(", ", v.subList(0, v.size() - 1)) + " and " + v.getLast());
            }

            public String methodsText() {
                return String.join(", ", methods.stream().map(m -> m.toUpperCase(java.util.Locale.ROOT)).toList());
            }

            public String trustedCasText() {
                return String.join(", ", trustedCas.stream().map(Port::commonName).toList());
            }

            public String certificateText() {
                return Port.commonName(certificate);
            }
        }

        static Auth of(JsonObject a) {
            List<Store> stores = new ArrayList<>();
            JsonArray details = a.getJsonArray("storeDetails");
            if (details != null) {
                for (int i = 0; i < details.size(); i++) {
                    JsonObject s = details.getJsonObject(i);
                    stores.add(new Store(s.getString("name"), s.getString("type", ""), s.getBoolean("chap", false),
                            s.getBoolean("mschap", false), s.getString("verifier"), s.getString("path", "")));
                }
            } else {
                strings(a.getJsonArray("stores")).forEach(n -> stores.add(new Store(n, "", false, false, null, "")));
            }
            JsonObject e = a.getJsonObject("eap");
            Eap eap = e == null ? null
                    : new Eap(strings(e.getJsonArray("methods")), e.getString("certificate", ""),
                            strings(e.getJsonArray("trustedCas")), strings(e.getJsonArray("peapInner")),
                            strings(e.getJsonArray("ttlsInner")), strings(e.getJsonArray("tlsVersions")));
            JsonObject totp = a.getJsonObject("totp", new JsonObject());
            return new Auth(List.copyOf(stores), eap, totp.getString("mode", ""), totp.getInteger("digits", 0),
                    a.getLong("rejectDelayMillis", -1L), strings(a.getJsonArray("pools")),
                    strings(a.getJsonArray("counters")), a.getBoolean("rules", false), a.getString("timeZone", ""),
                    details != null);
        }

        /** {@code 1 s}, {@code 250 ms}, {@code none}; empty when not reported. */
        /** The login methods its stores answer, together: PAP always, CHAP and MS-CHAP when a store does. */
        public String methodsText() {
            return "PAP" + (stores.stream().anyMatch(Store::chap) ? ", CHAP" : "")
                    + (stores.stream().anyMatch(Store::mschap) ? ", MS-CHAP" : "");
        }

        public String rejectDelayText() {
            if (rejectDelayMillis < 0) {
                return "";
            }
            if (rejectDelayMillis == 0) {
                return "none";
            }
            return rejectDelayMillis % 1000 == 0 ? rejectDelayMillis / 1000 + " s" : rejectDelayMillis + " ms";
        }

        /** The certificate EAP presents, by common name; empty without one. */
        public String certificateText() {
            return eap == null ? "" : eap.certificateText();
        }

        /** The CAs a user's certificate must be signed by, by common name; empty without. */
        public String casText() {
            return eap == null ? "" : eap.trustedCasText();
        }

        /** The stores with type and path, to compare: two called {@code local} on different files differ. */
        public String storesDetail() {
            return String.join("; ", stores.stream().map(s -> s.name() + " " + s.type() + " " + s.path()).toList());
        }

        public String storesText() {
            return stores.isEmpty() ? "none" : String.join(" → ", stores.stream().map(Store::name).toList());
        }

        public String eapText() {
            return eap == null || eap.methods().isEmpty() ? "off" : eap.methodsText();
        }

        public String totpText() {
            return totpMode.isEmpty() ? ""
                    : (totpMode.equals("append") ? "typed after the password" : "asked after the password") + ", "
                            + totpDigits + " digits";
        }

        /** EAP offered, but only MD5: no keys for Wi-Fi. */
        public boolean md5Only() {
            return eap != null && !eap.methods().isEmpty()
                    && eap.methods().stream().noneMatch(m -> List.of("tls", "peap", "ttls", "teap").contains(m));
        }
    }

    public record Reading(List<VirtualServer> servers, String problem, Transports transports) {
        public Reading(List<VirtualServer> servers, String problem) {
            this(servers, problem, Transports.UNKNOWN);
        }

        public boolean ok() {
            return problem == null;
        }
    }

    private record Sample(long requests, long nanos) {}

    @Inject
    @RestClient
    RadiuswardApi api;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    @ConfigProperty(name = "quarkus.rest-client.radiusward.url")
    Optional<String> serverUrl;

    private final ConcurrentHashMap<String, Sample> last = new ConcurrentHashMap<>();

    public String serverUrl() {
        return serverUrl.orElse("");
    }

    /** Every virtual server, {@code default} first. */
    public Reading all() {
        JsonObject[] whole = new JsonObject[1];
        Reading r = read(() -> {
            whole[0] = new JsonObject(api.virtualServers());
            return whole[0].getJsonArray("virtualServers");
        });
        JsonObject t = whole[0] == null ? null : whole[0].getJsonObject("transports");
        return t == null ? r : new Reading(r.servers(), r.problem(), new Transports(true, t.getBoolean("auth", true),
                t.getBoolean("radsec", true), t.getBoolean("dtls", true), t.getBoolean("tcp", true),
                t.getBoolean("tacacs", true)));
    }

    /** One virtual server, or a reading with the problem (none of that name included). */
    public Reading one(String name) {
        return read(() -> new JsonArray().add(new JsonObject(api.virtualServer(name))));
    }

    private Reading read(java.util.function.Supplier<JsonArray> fetch) {
        if (token.isEmpty() || token.get().isBlank()) {
            return new Reading(List.of(), "The console has no token for the servers' configuration API: set"
                    + " RADIUSWARD_CONFIG_API_TOKEN to their config.api.token.");
        }
        try {
            JsonArray array = fetch.get();
            long now = System.nanoTime();
            List<VirtualServer> list = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                list.add(parse(array.getJsonObject(i), now));
            }
            return new Reading(List.copyOf(list), null);
        } catch (WebApplicationException e) {
            int status = e.getResponse().getStatus();
            return new Reading(List.of(), switch (status) {
                case 401 -> "The RADIUS server refused the token: RADIUSWARD_CONFIG_API_TOKEN must be the servers'"
                        + " config.api.token.";
                case 404 -> "No such virtual server, or a RADIUS server from before virtual servers"
                        + " (they need radiusward with ADR 0074, V1).";
                default -> "The RADIUS server answered " + status + ".";
            });
        } catch (ProcessingException e) {
            return new Reading(List.of(), "The RADIUS server's management API at " + serverUrl()
                    + " does not answer.");
        } catch (RuntimeException e) {
            return new Reading(List.of(), "The RADIUS server's answer could not be read: " + e.getMessage());
        }
    }

    private VirtualServer parse(JsonObject o, long now) {
        String name = o.getString("name");
        List<Port> ports = new ArrayList<>();
        JsonArray p = o.getJsonArray("ports", new JsonArray());
        for (int i = 0; i < p.size(); i++) {
            JsonObject port = p.getJsonObject(i);
            String socket = port.getString("socket");
            int number = port.getInteger("port", -1);
            long requests = port.getLong("requests", 0L);
            Sample before = last.put(name + "/" + socket + "/" + number, new Sample(requests, now));
            double rate = Double.NaN; // a restarted server counts from zero again: no rate then either
            if (before != null && now - before.nanos() < RATE_WINDOW.toNanos() && now > before.nanos()
                    && requests >= before.requests()) {
                rate = (requests - before.requests()) / ((now - before.nanos()) / 1e9);
            }
            ports.add(new Port(socket, port.getString("transport", "udp"), number, port.getString("state", "unknown"),
                    requests, rate, port.getString("error"), port.getInteger("connections", 0),
                    strings(port.getJsonArray("trustedCas"))));
        }
        ports.sort(java.util.Comparator.comparingInt(VirtualServers::order));
        List<String> nas = new ArrayList<>();
        JsonArray n = o.getJsonArray("nas", new JsonArray());
        int withPrevious = -1;
        int withCurrent = -1;
        for (int i = 0; i < n.size(); i++) {
            JsonObject entry = n.getJsonObject(i);
            nas.add(entry.getString("name"));
            JsonObject previous = entry.getJsonObject("previousSecret");
            if (previous != null && entry.getString("name").equals(name + "-catch-all")) {
                withPrevious = previous.getInteger("withPrevious", -1); // requests with each secret since the rotation
                withCurrent = previous.getInteger("withCurrent", -1);
            }
        }
        JsonObject auth = o.getJsonObject("authentication", new JsonObject());
        JsonObject proxy = o.getJsonObject("proxy", new JsonObject());
        Map<String, String> settings = new TreeMap<>();
        o.getJsonObject("settings", new JsonObject()).forEach(e -> settings.put(e.getKey(), String.valueOf(e.getValue())));
        JsonObject catchAll = o.getJsonObject("catchAll");
        List<ServerPort> servers = new ArrayList<>();
        Object reported = o.getValue("servers");
        if (reported instanceof JsonArray s) {
            for (int i = 0; i < s.size(); i++) {
                JsonObject r = s.getJsonObject(i);
                servers.add(new ServerPort(String.valueOf(r.getValue("server")), r.getString("transport", "udp"),
                        r.getInteger("port", -1), r.getString("state", ""), r.getString("error"),
                        r.getBoolean("stale", false), r.getString("address", "")));
            }
            // as the ports are shown elsewhere: by server, then in the order of its ports (authentication first)
            List<Integer> order = ports.stream().map(Port::port).toList();
            servers.sort(java.util.Comparator.comparing(ServerPort::server)
                    .thenComparingInt(r -> order.indexOf(r.port()) < 0 ? Integer.MAX_VALUE : order.indexOf(r.port())));
        }
        return new VirtualServer(name, o.getString("source", "file"), o.getString("host", ""), List.copyOf(ports),
                o.getLong("unknownNas", 0L), List.copyOf(nas), "own".equals(auth.getString("settings")),
                strings(auth.getJsonArray("stores")), proxy.getString("settings", "none"),
                strings(proxy.getJsonArray("realms")), o.getLong("version", -1L), java.util.Collections.unmodifiableMap(settings),
                // the list carries no catch-all object; its entry's name says it all the same
                catchAll != null ? catchAll.getString("entry") : nas.contains(name + "-catch-all") ? name + "-catch-all" : null,
                catchAll == null ? null : catchAll.getString("previousUntil"), List.copyOf(servers),
                o.getBoolean("applied", true), o.getString("refused"), strings(o.getJsonArray("notExposed")), withPrevious,
                withCurrent, Auth.of(auth), strings(o.getJsonArray("secrets")));
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            a.forEach(x -> out.add(String.valueOf(x)));
        }
        return List.copyOf(out);
    }

    /** {@code 1 request}, {@code 0 requests}. */
    public static String plural(long n, String what) {
        return io.radiusward.console.Numbers.grouped(n) + " " + what + (n == 1 ? "" : "s");
    }

    /** The order ports are shown in, on every page: authentication first, then accounting, then the others. */
    private static final List<String> ORDER = List.of(
            "auth", "accounting", "radsec", "dtls", "tcp-auth", "tcp-accounting", "tacacs-plain", "tacacs-tls");

    private static int order(Port p) {
        int i = ORDER.indexOf(p.kind());
        return (i < 0 ? ORDER.size() : i) * 2 + (p.draining() ? 1 : 0);
    }

    /** {@link VirtualServer#ratesText()} of these ports. */
    static String rates(List<Port> ports) {
        java.util.Map<String, Double> by = new java.util.LinkedHashMap<>();
        for (String purpose : List.of("authentication", "accounting", "RadSec", "DTLS", "TACACS+")) {
            by.put(purpose, 0.0);
        }
        boolean any = false;
        for (Port p : ports) {
            if (Double.isNaN(p.perSecond())) {
                continue;
            }
            any = true;
            String purpose = switch (p.socket()) {
                case "auth" -> "authentication";
                case "accounting" -> "accounting";
                case "radsec" -> "RadSec";
                case "dtls" -> "DTLS";
                case "tacacs" -> "TACACS+";
                default -> null;
            };
            if (purpose != null) {
                by.merge(purpose, p.perSecond(), Double::sum);
            }
        }
        if (!any) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        by.forEach((purpose, rate) -> {
            if (rate > 0 || purpose.equals("authentication") || purpose.equals("accounting")) {
                parts.add(format(rate) + " " + purpose + "/s");
            }
        });
        return String.join(" · ", parts);
    }

    static String format(double perSecond) {
        if (perSecond >= 100) {
            return String.format(java.util.Locale.ROOT, "%,d", Math.round(perSecond));
        }
        return String.format(java.util.Locale.ROOT, perSecond >= 10 ? "%.0f" : "%.1f", perSecond);
    }
}
