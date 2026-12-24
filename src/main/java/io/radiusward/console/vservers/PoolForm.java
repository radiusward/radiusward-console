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
import java.util.regex.Pattern;

/**
 * A new IP pool of a virtual server with its own authentication settings: written into them as {@code auth.pools}
 * and {@code auth.pool.<name>.*}, which the RADIUS servers take and reload without a restart (ADR 0050, 0059).
 */
public record PoolForm(
        String virtualServer,
        String name,
        String kind,
        String addresses,
        String prefix,
        String length,
        String attribute,
        String lease,
        String whenEmpty) {

    public static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,62}");

    /** The reply attributes an IPv6 pool may fill. */
    public static final List<String> IPV6_ATTRIBUTES =
            List.of("Delegated-IPv6-Prefix", "Framed-IPv6-Prefix", "Framed-IPv6-Address");

    public PoolForm {
        virtualServer = trim(virtualServer);
        name = trim(name).toLowerCase(java.util.Locale.ROOT);
        kind = "ipv6".equals(trim(kind)) ? "ipv6" : "ipv4";
        addresses = trim(addresses);
        prefix = trim(prefix);
        length = trim(length).isEmpty() ? "64" : trim(length);
        attribute = IPV6_ATTRIBUTES.contains(trim(attribute)) ? trim(attribute) : IPV6_ATTRIBUTES.getFirst();
        lease = trim(lease).isEmpty() ? "5m" : trim(lease);
        whenEmpty = "accept".equals(trim(whenEmpty)) ? "accept" : "reject";
    }

    static PoolForm fresh(String virtualServer) {
        return new PoolForm(virtualServer, "", "ipv4", "", "", "64", "", "5m", "reject");
    }

    /** Pool {@code name} of a virtual server's {@code settings}, as the form shows it to edit. */
    static PoolForm of(String virtualServer, String name, Map<String, String> settings) {
        String k = "auth.pool." + name + ".";
        boolean v6 = settings.containsKey(k + "prefix");
        return new PoolForm(virtualServer, name, v6 ? "ipv6" : "ipv4", settings.getOrDefault(k + "range", ""),
                settings.getOrDefault(k + "prefix", ""), settings.getOrDefault(k + "length", "64"),
                settings.getOrDefault(k + "attribute", ""), settings.getOrDefault(k + "lease", "5m"),
                "accept".equals(settings.get(k + "exhausted")) ? "accept" : "reject");
    }

    /** Whether {@code settings} name pool {@code name} among their {@code auth.pools}. */
    static boolean named(Map<String, String> settings, String name) {
        for (String p : settings.getOrDefault("auth.pools", "").split(",")) {
            if (p.trim().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** {@code before} with this pool's settings in place of its old ones; its place in {@code auth.pools} kept. */
    Map<String, String> replacing(Map<String, String> before) {
        Map<String, String> kept = new LinkedHashMap<>(before);
        kept.keySet().removeIf(k -> k.startsWith("auth.pool." + name + "."));
        Map<String, String> out = settings(kept);
        out.put("auth.pools", before.getOrDefault("auth.pools", name)); // settings() appended it again
        return out;
    }

    /** {@code before} without pool {@code name}: out of {@code auth.pools}, its settings gone. */
    static Map<String, String> removed(Map<String, String> before, String name) {
        Map<String, String> out = new LinkedHashMap<>(before);
        out.keySet().removeIf(k -> k.startsWith("auth.pool." + name + "."));
        List<String> left = new ArrayList<>();
        for (String p : before.getOrDefault("auth.pools", "").split(",")) {
            if (!p.isBlank() && !p.trim().equals(name)) {
                left.add(p.trim());
            }
        }
        if (left.isEmpty()) {
            out.remove("auth.pools");
        } else {
            out.put("auth.pools", String.join(", ", left));
        }
        return out;
    }

    public boolean ipv6() {
        return "ipv6".equals(kind);
    }

    /**
     * What the console refuses before asking the servers: a name another pool has anywhere (every pool keeps its
     * addresses in one table, by name), no addresses, a length that is no number.
     */
    List<VirtualServerForm.Problem> check(Set<String> poolNames) {
        List<VirtualServerForm.Problem> problems = new ArrayList<>();
        if (virtualServer.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("virtualServer", "choose a virtual server"));
        }
        if (!NAME.matcher(name).matches()) {
            problems.add(new VirtualServerForm.Problem(
                    "name", "lower-case letters, digits, - and _, starting with a letter or digit"));
        } else if (poolNames.contains(name)) {
            problems.add(new VirtualServerForm.Problem(
                    "name", "a pool of this name exists already: pools share one table of addresses by name"));
        }
        if (ipv6()) {
            if (prefix.isEmpty()) {
                problems.add(new VirtualServerForm.Problem("prefix", "required, such as 2001:db8:40::/48"));
            } else if (prefixLength() < 0) {
                problems.add(new VirtualServerForm.Problem("prefix", "a prefix with its length, such as 2001:db8:40::/48"));
            }
            if (!length.matches("\\d{1,3}") || Integer.parseInt(length) < 1 || Integer.parseInt(length) > 128) {
                problems.add(new VirtualServerForm.Problem("length", "a prefix length from 1 to 128"));
            } else if (prefixLength() >= 0) {
                String why = lengthProblem();
                if (why != null) {
                    problems.add(new VirtualServerForm.Problem("length", why));
                }
            }
        } else if (addresses.isEmpty()) {
            problems.add(new VirtualServerForm.Problem(
                    "addresses", "required: ranges, networks or addresses, such as 10.30.0.10-10.30.3.250"));
        } else {
            for (String part : addresses.split(",")) {
                if (!IPV4_PART.matcher(part.trim()).matches() || !octets(part)) {
                    problems.add(new VirtualServerForm.Problem("addresses", part.trim() + " is not an IPv4 address,"
                            + " range (10.30.0.10-10.30.3.250) or network (10.30.0.0/22)"));
                    break;
                }
            }
        }
        if (!lease.isEmpty() && !LEASE.matcher(lease).matches()) {
            problems.add(new VirtualServerForm.Problem("lease", "a duration such as 5m, 60m or 1h"));
        }
        return problems;
    }

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    static final Pattern IPV4_PART =
            Pattern.compile(IPV4 + "(\\s*-\\s*" + IPV4 + "|/\\d{1,2})?");

    static final Pattern LEASE = Pattern.compile("\\d+\\s*(ms|s|m|h|d)?");

    private static boolean octets(String part) {
        for (String n : part.replaceAll("/\\d+$", "").split("[.\\s-]+")) {
            if (!n.isEmpty() && Integer.parseInt(n) > 255) {
                return false;
            }
        }
        return true;
    }

    /** {@code before}, the virtual server's settings, with this pool added. */
    Map<String, String> settings(Map<String, String> before) {
        Map<String, String> out = new LinkedHashMap<>(before);
        String pools = before.getOrDefault("auth.pools", "").trim();
        out.put("auth.pools", pools.isEmpty() ? name : pools + ", " + name);
        String key = "auth.pool." + name + ".";
        if (ipv6()) {
            out.put(key + "prefix", prefix);
            out.put(key + "length", length);
            out.put(key + "attribute", attribute);
        } else {
            out.put(key + "range", addresses);
        }
        out.put(key + "lease", lease);
        if ("accept".equals(whenEmpty)) {
            out.put(key + "exhausted", "accept");
        }
        return out;
    }

    /** The form field a setting the servers refuse belongs to. */
    static String fieldOf(String setting) {
        if (setting.endsWith(".range")) {
            return "addresses";
        }
        for (String f : List.of("prefix", "length", "attribute", "lease")) {
            if (setting.endsWith("." + f)) {
                return f;
            }
        }
        return setting.endsWith(".exhausted") ? "whenEmpty" : "";
    }

    /** The pool's own prefix length ({@code 48} of {@code 2001:db8:40::/48}); -1 when it has none. */
    int prefixLength() {
        int slash = prefix.indexOf('/');
        String n = slash < 0 ? "" : prefix.substring(slash + 1).trim();
        return n.matches("\\d{1,3}") && Integer.parseInt(n) <= 128 ? Integer.parseInt(n) : -1;
    }

    /** How many prefixes an IPv6 pool gives; -1 when its lengths are not both known or each is not inside it. */
    long prefixes() {
        int of = prefixLength();
        if (of < 0 || !length.matches("\\d{1,3}") || Integer.parseInt(length) < of || Integer.parseInt(length) > 128) {
            return -1;
        }
        int bits = Integer.parseInt(length) - of;
        return bits >= 62 ? Long.MAX_VALUE : 1L << bits;
    }

    /** What is wrong with the length each one gets inside the pool's prefix; {@code null} when nothing. */
    String lengthProblem() {
        int of = prefixLength();
        int each = Integer.parseInt(length);
        if (each < of) {
            return "each gets a part of the pool's /" + of + ": /" + of + " or longer, such as /" + Math.min(128,
                    Math.max(of, 56));
        }
        if (each - of > 16) {
            return "/" + each + " out of a /" + of + " is more than 65,536 prefixes: /" + (of + 16) + " at most";
        }
        return null;
    }

    /** "refuse the login" or "accept it without an address", as the form says it. */
    String whenEmptyWords() {
        return "accept".equals(whenEmpty) ? "accept it without an address" : "refuse the login";
    }

    /** What it gives, in words: {@code 10.0.9.90-10.0.9.95} or {@code 2001:db8::/48 as /64 (Delegated-IPv6-Prefix)}. */
    String gives() {
        return ipv6() ? prefix + " as /" + length + " (" + attribute + ")" : addresses;
    }

    /**
     * What differs from {@code before} ({@code null}: added, every value shown), in the form's words for the audit
     * log: {@code when empty: refuse the login → accept it without an address}, never a setting's key.
     */
    static Map<String, String> changes(PoolForm before, PoolForm after) {
        Map<String, String> out = new LinkedHashMap<>();
        String[][] rows = {
            {"gives", before == null ? null : before.gives(), after.gives()},
            {"held without a session", before == null ? null : before.lease(), after.lease()},
            {"when empty", before == null ? null : before.whenEmptyWords(), after.whenEmptyWords()}};
        for (String[] r : rows) {
            if (r[1] == null) {
                out.put(r[0], r[2]);
            } else if (!r[1].equals(r[2])) {
                out.put(r[0], r[1] + " → " + r[2]);
            }
        }
        return out;
    }

    // ---- IPv4 arithmetic: what a pool gives, and where it meets another pool or a NAS client ----

    /** The address ranges {@code addresses} gives, as [first, last] numbers; a network without its first and last. */
    static List<long[]> ranges(String addresses) {
        List<long[]> out = new ArrayList<>();
        for (String part : (addresses == null ? "" : addresses).split(",")) {
            long[] r = range(part.trim(), true);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    /**
     * One part as [first, last]; {@code null} when it is no IPv4 address, range or network. {@code pool}: a pool's
     * network leaves out its network and broadcast addresses, a NAS client's network is all of it.
     */
    static long[] range(String part, boolean pool) {
        if (part == null || !IPV4_PART.matcher(part.trim()).matches() || !octets(part)) {
            return null;
        }
        String p = part.trim();
        if (p.contains("-")) {
            String[] ab = p.split("\\s*-\\s*");
            long a = number(ab[0]);
            long b = number(ab[1]);
            return a <= b ? new long[] {a, b} : new long[] {b, a};
        }
        if (p.contains("/")) {
            int bits = Integer.parseInt(p.substring(p.indexOf('/') + 1));
            if (bits > 32) {
                return null;
            }
            long size = 1L << (32 - bits);
            long first = number(p.substring(0, p.indexOf('/'))) & ~(size - 1) & 0xFFFFFFFFL;
            return pool && size > 2 ? new long[] {first + 1, first + size - 2} : new long[] {first, first + size - 1};
        }
        long a = number(p);
        return new long[] {a, a};
    }

    /** How many addresses {@code addresses} gives (overlaps of its own parts counted once). */
    static long count(String addresses) {
        List<long[]> rs = new ArrayList<>(ranges(addresses));
        rs.sort(java.util.Comparator.comparingLong(r -> r[0]));
        long n = 0;
        long upTo = -1;
        for (long[] r : rs) {
            long from = Math.max(r[0], upTo + 1);
            if (from <= r[1]) {
                n += r[1] - from + 1;
                upTo = r[1];
            }
        }
        return n;
    }

    /** The first address both give, or {@code null}. */
    static String overlap(List<long[]> a, List<long[]> b) {
        long best = -1;
        for (long[] x : a) {
            for (long[] y : b) {
                long from = Math.max(x[0], y[0]);
                if (from <= Math.min(x[1], y[1]) && (best < 0 || from < best)) {
                    best = from;
                }
            }
        }
        return best < 0 ? null : text(best);
    }

    static long number(String address) {
        long n = 0;
        for (String o : address.trim().split("\\.")) {
            n = n * 256 + Integer.parseInt(o);
        }
        return n;
    }

    static String text(long n) {
        return (n >> 24 & 255) + "." + (n >> 16 & 255) + "." + (n >> 8 & 255) + "." + (n & 255);
    }

    /** In a few words, for the audit log. */
    String summary() {
        return ipv6() ? prefix + " as /" + length + " (" + attribute + ")" : addresses;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
