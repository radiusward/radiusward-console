/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * A proxy realm of a virtual server of the database, with its own server group and home servers, written into the
 * virtual server's proxy settings (ADR 0078: they apply without a restart). A realm the console made has one shape:
 * realm {@code <id>}, server group {@code <id>}, home servers {@code <id>-1} … {@code <id>-3}; one of another shape
 * is changed through the servers' write API ({@code PUT /virtual-servers/{name}}).
 */
public record RealmForm(
        String virtualServer,
        String name,
        String type,
        boolean strip,
        boolean stripVlans,
        String operatorName,
        List<Home> homes) {

    /** Taken out of the home servers' answers so a partner cannot put its users on one of our VLANs. */
    public static final String VLAN_ATTRIBUTES = "Tunnel-Type, Tunnel-Medium-Type, Tunnel-Private-Group-Id, Filter-Id";

    /** The most home servers the form takes. */
    public static final int HOMES = 3;

    static final Pattern NAME = Pattern.compile("\\*|[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");

    static final Pattern HOST = Pattern.compile("[A-Za-z0-9.:\\[\\]-]{1,253}");

    /**
     * One home server: {@code host[:port]}, {@code udp} or {@code tls} (RadSec), the shared secret over UDP (empty when
     * editing: kept), our client certificate and the CA it must chain to over RadSec (stored ones, {@code db:<name>}).
     */
    public record Home(String address, String transport, String secret, String certificate, String ca) {

        public Home {
            transport = "tls".equals(Texts.strip(transport)) ? "tls" : "udp";
            address = withPort(Texts.strip(address), "tls".equals(transport) ? 2083 : 1812);
            secret = secret == null ? "" : secret;
            certificate = stored(Texts.strip(certificate)); // the form sends the name, settings keep db:<name>
            ca = stored(Texts.strip(ca));
        }

        public boolean tls() {
            return "tls".equals(transport);
        }

        /** The stored certificate {@code certificate} names, without {@code db:}. */
        public String certificateName() {
            return certificate.startsWith("db:") ? certificate.substring(3) : certificate;
        }

        public String caName() {
            return ca.startsWith("db:") ? ca.substring(3) : ca;
        }

        private static String stored(String name) {
            return name.isEmpty() || name.startsWith("db:") ? name : "db:" + name;
        }

        boolean blank() {
            return address.isEmpty();
        }

        /** {@code host} with the port the servers take when none is given: 1812 over UDP, 2083 over RadSec. */
        static String withPort(String address, int port) {
            if (address.isEmpty()) {
                return address;
            }
            if (address.startsWith("[")) { // an IPv6 address: [2001:db8::1] or [2001:db8::1]:1812
                return address.endsWith("]") ? address + ":" + port : address;
            }
            long colons = address.chars().filter(c -> c == ':').count();
            return colons == 0 ? address + ":" + port : address; // more than one: an IPv6 address the servers refuse
        }

        /** The host part, without the port. */
        String host() {
            if (address.startsWith("[")) {
                return address.substring(1, Math.max(1, address.indexOf(']')));
            }
            int colon = address.lastIndexOf(':');
            return colon > 0 && address.indexOf(':') == colon ? address.substring(0, colon) : address;
        }

        /** The port part; -1 when there is none or it is no number. */
        int port() {
            int colon = address.lastIndexOf(':');
            String p = colon < 0 || (!address.startsWith("[") && address.indexOf(':') != colon) ? ""
                    : address.substring(colon + 1);
            return p.matches("\\d{1,5}") ? Integer.parseInt(p) : -1;
        }
    }

    public RealmForm {
        virtualServer = Texts.strip(virtualServer);
        name = Texts.strip(name).toLowerCase(Locale.ROOT);
        type = "load-balance".equals(Texts.strip(type)) ? "load-balance" : "failover";
        operatorName = Texts.strip(operatorName);
        List<Home> filled = new ArrayList<>(homes == null ? List.of() : homes);
        while (filled.size() < HOMES) {
            filled.add(new Home("", "udp", "", "", ""));
        }
        homes = List.copyOf(filled.subList(0, HOMES));
    }

    static RealmForm fresh(String virtualServer) {
        return new RealmForm(virtualServer, "", "failover", false, true, "", List.of());
    }

    /** The settings key of a realm name: {@code partner.example} is {@code partner-example}, {@code *} is {@code any}. */
    static String idOf(String name) {
        if (name.equals("*")) {
            return "any";
        }
        String id = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        id = id.startsWith("-") ? id.substring(1) : id; // one at most: each run of others became one
        id = id.endsWith("-") ? id.substring(0, id.length() - 1) : id;
        return id.length() > 40 ? id.substring(0, 40) : id;
    }

    public String id() {
        return idOf(name);
    }

    /**
     * Home server {@code n} (from 1) of realm {@code id} on virtual server {@code vs}: home server names are unique
     * across virtual servers, so the virtual server's name is part of it.
     */
    static String homeId(String vs, String id, int n) {
        return idOf(vs) + "-" + id + "-" + n;
    }

    String homeId(int n) {
        return homeId(virtualServer, id(), n);
    }

    /** This form with no secret typed: as {@link #of} reads it back. */
    RealmForm withoutSecrets() {
        return new RealmForm(virtualServer, name, type, strip, stripVlans, operatorName, homes.stream()
                .map(h -> new Home(h.address(), h.transport(), "", h.certificate(), h.ca()))
                .toList());
    }

    /** The home servers filled in. */
    public List<Home> filled() {
        return homes.stream().filter(h -> !h.blank()).toList();
    }

    /**
     * Realm {@code id} of {@code settings} as the form shows it; {@code null} when it is not of the shape the console
     * makes (changed through the servers' write API then).
     */
    static RealmForm of(String virtualServer, String id, Map<String, String> settings) {
        String r = "realm." + id + ".";
        String name = settings.get(r + "name");
        if (name == null || !id.equals(settings.get(r + "pool"))) {
            return null;
        }
        String servers = settings.getOrDefault("pool." + id + ".servers", "");
        List<Home> homes = new ArrayList<>();
        int n = 1;
        for (String s : servers.split(",")) {
            if (!s.trim().equals(homeId(virtualServer, id, n))) {
                return null;
            }
            String h = "home." + homeId(virtualServer, id, n) + ".";
            homes.add(new Home(settings.getOrDefault(h + "address", ""), settings.getOrDefault(h + "transport", "udp"),
                    "", settings.getOrDefault(h + "tls.certificate", ""), settings.getOrDefault(h + "tls.ca", "")));
            n++;
        }
        if (homes.isEmpty() || homes.size() > HOMES) {
            return null;
        }
        String remove = settings.getOrDefault(r + "post-proxy.remove", "");
        String add = settings.getOrDefault(r + "pre-proxy.add", "");
        java.util.regex.Matcher operator = Pattern.compile("Operator-Name\\s*=\\s*\"([^\"]*)\"").matcher(add);
        return new RealmForm(virtualServer, name, settings.getOrDefault("pool." + id + ".type", "failover"),
                "true".equals(settings.get(r + "strip")), remove.replace(" ", "").equals(VLAN_ATTRIBUTES.replace(" ", "")),
                operator.find() ? operator.group(1) : "", homes);
    }

    /**
     * What the console refuses before asking the servers: a name another realm of the virtual server has, no home
     * server, a UDP home server without a secret (unless editing one that has it), a RadSec one without a CA.
     */
    List<VirtualServerForm.Problem> check(Set<String> takenNames, Set<String> secretsKept) {
        List<VirtualServerForm.Problem> problems = new ArrayList<>();
        if (virtualServer.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("virtualServer", "choose a virtual server"));
        }
        if (!NAME.matcher(name).matches()) {
            problems.add(new VirtualServerForm.Problem(
                    "name", "a realm such as partner.example: letters, digits, . and -; or * for every other realm"));
        } else if (takenNames.contains(name)) {
            problems.add(new VirtualServerForm.Problem("name", "this virtual server has a realm of this name already"));
        }
        if (filled().isEmpty()) {
            problems.add(new VirtualServerForm.Problem("homes", "at least one home server"));
        }
        for (int i = 0; i < homes.size(); i++) {
            Home h = homes.get(i);
            if (h.blank()) {
                continue;
            }
            String field = "home" + i;
            if (!HOST.matcher(h.address()).matches()) {
                problems.add(new VirtualServerForm.Problem(field, "host or host:port, such as rad1.partner.example:1812"));
            } else if (h.port() < 1 || h.port() > 65535) {
                problems.add(new VirtualServerForm.Problem(field, "a port from 1 to 65535, such as :1812"));
            } else if (h.host().matches("[0-9.]+") && !h.host().matches(
                    "((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])")) {
                problems.add(new VirtualServerForm.Problem(field, h.host() + " is not an IPv4 address"));
            }
            if (h.tls()) {
                if (h.ca().isEmpty()) {
                    problems.add(new VirtualServerForm.Problem(field + ".ca", "RadSec needs the CA its certificate is signed by"));
                }
            } else if (h.secret().isEmpty() && !secretsKept.contains("home." + homeId(i + 1) + ".secret")) {
                problems.add(new VirtualServerForm.Problem(field + ".secret", "UDP needs the shared secret agreed with it"));
            }
        }
        if (operatorName.length() > 253 || operatorName.contains("\"")) {
            problems.add(new VirtualServerForm.Problem("operatorName", "at most 253 characters, without quotes"));
        }
        return problems;
    }

    /**
     * Whether it lowers protection: the home servers' VLAN and filter attributes reach the NAS, or every other realm is
     * forwarded ({@code *}). The console asks for the password again then.
     */
    boolean weakens(RealmForm before) {
        boolean wasStripping = before == null || before.stripVlans();
        boolean wasAny = before != null && before.name().equals("*");
        return (!stripVlans && wasStripping) || (name.equals("*") && !wasAny);
    }

    /** Every setting of realm {@code id} (and its group and home servers) in {@code settings}, to replace or remove. */
    static Map<String, String> without(Map<String, String> settings, String vs, String id) {
        Map<String, String> out = new TreeMap<>(settings);
        String homes = "home\\." + Pattern.quote(idOf(vs) + "-" + id) + "-[0-9]+\\..*";
        out.keySet().removeIf(k -> k.startsWith("realm." + id + ".") || k.startsWith("pool." + id + ".")
                || k.matches(homes));
        return out;
    }

    /** {@code before} with this realm in place of realm {@code replacing} ({@code null}: a new one). */
    Map<String, String> settings(Map<String, String> before, String replacing) {
        Map<String, String> out = new LinkedHashMap<>(replacing == null ? before : without(before, virtualServer, replacing));
        out.put("proxy.enabled", "true");
        String r = "realm." + id() + ".";
        out.put(r + "name", name);
        out.put(r + "pool", id());
        if (strip) {
            out.put(r + "strip", "true");
        }
        if (stripVlans) {
            out.put(r + "post-proxy.remove", VLAN_ATTRIBUTES);
        }
        if (!operatorName.isEmpty()) {
            out.put(r + "pre-proxy.add", "Operator-Name = \"" + operatorName + "\"");
        }
        List<String> ids = new ArrayList<>();
        List<Home> f = filled();
        for (int i = 0; i < f.size(); i++) {
            Home h = f.get(i);
            String hid = homeId(i + 1);
            ids.add(hid);
            String k = "home." + hid + ".";
            out.put(k + "address", h.address());
            out.put(k + "transport", h.transport());
            if (h.tls()) {
                if (!h.certificate().isEmpty()) {
                    out.put(k + "tls.certificate", h.certificate());
                }
                out.put(k + "tls.ca", h.ca());
            }
        }
        out.put("pool." + id() + ".servers", String.join(", ", ids));
        out.put("pool." + id() + ".type", type);
        return out;
    }

    /**
     * The secrets to send: each UDP home server's new secret; those of home servers removed or now on RadSec taken
     * away ({@code null}). {@code had}: the virtual server's secret names.
     */
    Map<String, String> secrets(Set<String> had, String replacing) {
        Map<String, String> out = new TreeMap<>();
        if (replacing != null) {
            for (String k : had) {
                if (k.matches("home\\." + Pattern.quote(idOf(virtualServer) + "-" + replacing) + "-[0-9]+\\.secret")) {
                    out.put(k, null);
                }
            }
        }
        List<Home> f = filled();
        for (int i = 0; i < f.size(); i++) {
            Home h = f.get(i);
            String key = "home." + homeId(i + 1) + ".secret";
            if (h.tls()) {
                continue; // RadSec: the secret is radsec, no setting
            }
            if (!h.secret().isEmpty()) {
                out.put(key, h.secret());
            } else if (had.contains(key) && id().equals(replacing)) {
                out.remove(key); // kept as it is
            }
        }
        return out;
    }

    /** {@code before} without realm {@code id}; with no realm left, without proxy settings at all. */
    static Map<String, String> removed(Map<String, String> before, String vs, String id) {
        Map<String, String> out = without(before, vs, id);
        boolean anyRealm = out.keySet().stream().anyMatch(k -> k.startsWith("realm."));
        if (!anyRealm) {
            out.keySet().removeIf(k -> k.startsWith("proxy.") || k.startsWith("pool.") || k.startsWith("home."));
        }
        return out;
    }

    /** The form field a setting the servers refuse belongs to. */
    static String fieldOf(String setting) {
        java.util.regex.Matcher m = Pattern.compile("home\\.[a-z0-9-]+-([0-9]+)\\.").matcher(setting);
        if (m.find()) {
            String home = "home" + (Integer.parseInt(m.group(1)) - 1);
            return setting.endsWith(".secret") ? home + ".secret"
                    : setting.endsWith(".tls.ca") ? home + ".ca"
                    : setting.endsWith(".tls.certificate") ? home + ".certificate"
                    : home;
        }
        if (setting.startsWith("realm.")) {
            return setting.endsWith(".pre-proxy.add") ? "operatorName" : "name";
        }
        return "";
    }

    /**
     * What differs from {@code before} ({@code null}: added, its values shown), in the form's words for the audit log:
     * {@code home servers: 192.0.2.20:1812 → 192.0.2.20:1812, 192.0.2.21:1812}, never a setting's key or a secret.
     * {@code secrets}: the secrets the save sends ({@code null} removes one), by setting key.
     */
    Map<String, String> changes(RealmForm before, Map<String, String> secrets) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        String[][] rows = {
            {"home servers", before == null ? null : before.homesText(), homesText()},
            {"with more than one", before == null || before.filled().size() < 2 && filled().size() < 2 ? null
                    : before.typeWords(), typeWords()},
            {"user name sent", before == null ? null : before.userNameWords(), userNameWords()},
            {"VLAN and filter attributes of their answers", before == null ? null : before.vlanWords(), vlanWords()},
            {"Operator-Name", before == null ? null : or(before.operatorName()), or(operatorName)}};
        for (String[] r : rows) {
            if (r[0].equals("with more than one") && filled().size() < 2) {
                continue;
            }
            if (r[1] == null) {
                if (!(before == null && r[0].equals("Operator-Name") && operatorName.isEmpty())) {
                    out.put(r[0], r[2]);
                }
            } else if (!r[1].equals(r[2])) {
                out.put(r[0], r[1] + " → " + r[2]);
            }
        }
        List<Home> f = filled();
        for (int i = 0; i < f.size(); i++) {
            String key = "home." + homeId(i + 1) + ".secret";
            if (secrets.containsKey(key) && secrets.get(key) != null) {
                out.put("shared secret of " + f.get(i).address(), before == null ? "set" : "new one set");
            }
        }
        return out;
    }

    private String homesText() {
        return String.join(", ", filled().stream().map(h -> h.address() + (h.tls() ? " (RadSec)" : "")).toList());
    }

    private String typeWords() {
        return "load-balance".equals(type) ? "load-balance by device" : "failover";
    }

    private String userNameWords() {
        return strip ? "without the realm" : "with the realm";
    }

    private String vlanWords() {
        return stripVlans ? "left out" : "passed to the NAS";
    }

    private static String or(String s) {
        return s == null || s.isEmpty() ? "none" : s;
    }

    String summary() {
        return name + " to " + filled().stream().map(Home::address).toList()
                + (filled().size() > 1 ? " (" + type + ")" : "");
    }
}
