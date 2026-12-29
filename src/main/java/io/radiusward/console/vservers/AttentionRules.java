/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.vservers.Attention.Severity;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** What the Overview's "Needs attention" lists, and how bad each is: one rule set for each page it gathers from. */
final class AttentionRules {

    /** A sink this far behind is named: every sink is a little behind while records arrive. */
    static final long BEHIND_BYTES = 10L * 1_048_576;

    /** Too few ended sessions say nothing about a NAS. */
    static final long ENDED_ENOUGH = 20;

    private AttentionRules() {}

    /**
     * A NAS's ended sessions of the last 24 hours, and how many of them never got their Stop; {@code nas} is
     * {@code null} for one that is no longer registered: the records keep only its number.
     */
    record LostStops(String nas, long ended, long lost) {
        long percent() {
            return ended == 0 ? 0 : Math.round(100.0 * lost / ended);
        }
    }

    static List<Attention> certificates(CertificatePage page, Instant now) {
        List<Attention> out = new ArrayList<>();
        for (LoadedServer s : page.servers()) {
            if (s.stale()) {
                out.add(Attention.see(Severity.BAD, s.name() + " has not reported for over 3 minutes",
                        "last heard " + NasClients.ago(s.updatedAt()) + ": it is down, or cut off from the"
                                + " configuration database", "/vservers", "See virtual servers"));
            }
        }
        for (CertificateRow r : page.certificates()) {
            if (r.contexts().isEmpty()) {
                continue; // stored, but nothing uses it
            }
            String href = "/certs?selected=" + r.selectKey();
            Cert leaf = r.leaf();
            if (leaf != null && !leaf.tone().equals("ok")) {
                out.add(new Attention(severity(leaf.tone()), "Certificate " + r.name() + " " + expires(leaf, now),
                        "until " + leaf.until() + " · " + r.usedFor() + " · devices refuse the servers once it has expired", href, "Renew",
                        "See certificate", null));
            }
            CertificateRow.State state = r.state();
            if (state.tone().equals("bad") || state.tone().equals("warn")) {
                out.add(Attention.see(severity(state.tone()), "Certificate " + r.name() + ": " + state.text(),
                        state.detail(), href, "See certificate"));
            }
        }
        for (CaRow ca : page.cas()) {
            if (ca.contexts().isEmpty()) {
                continue;
            }
            String href = "/certs?selected=" + ca.selectKey();
            Cert first = ca.first();
            if (first != null && !first.tone().equals("ok")) {
                out.add(new Attention(severity(first.tone()), "Trusted CA " + ca.name() + " " + expires(first, now),
                        "until " + first.until() + " · " + ca.trustedFor() + " · their certificates are refused once it has expired", href, "Replace",
                        "See CA", null));
            }
            boolean staleCrl = ca.contexts().stream().anyMatch(c -> "crl".equals(c.revocation())
                    && c.crlNextUpdate() != null && c.crlNextUpdate().isBefore(now));
            if (staleCrl) {
                out.add(Attention.see(ca.hardFail() ? Severity.BAD : Severity.WARN,
                        "The revocation list of " + ca.name() + " is out of date",
                        ca.hardFail() ? "every device of this CA is refused until a new list loads"
                                : "logins go on; a certificate revoked since is still accepted", href, "See CA"));
            }
        }
        return out;
    }

    static String expires(Cert c, Instant now) {
        if (c.notAfter().isBefore(now)) {
            return "has expired";
        }
        long d = c.daysLeft();
        return d == 0 ? "expires within a day" : "expires in " + VirtualServers.plural(d, "day");
    }

    static List<Attention> homeServers(Realms.Page page) {
        List<Attention> out = new ArrayList<>();
        for (Realms.HomeRow h : page.homes()) {
            if (h.drained()) {
                out.add(new Attention(Severity.INFO, "Home server " + h.address() + " is drained",
                        "taken out of its pools for maintenance: put it back when that is done", "/realms",
                        "Put it back", "See home servers", null));
                continue;
            }
            TreeSet<String> dead = new TreeSet<>();
            h.byServer().stream().filter(x -> !x.alive()).forEach(x -> dead.add("server " + x.serverId()));
            if (!dead.isEmpty()) {
                boolean all = h.byServer().stream().noneMatch(Realms.Home::alive);
                String timeouts = h.timeouts() == 0 ? "" : " · " + VirtualServers.plural(h.timeouts(), "request")
                        + " without an answer since the servers started";
                out.add(Attention.see(Severity.BAD, all ? "Home server " + h.address() + " does not answer"
                                : String.join(" and ", dead) + (dead.size() == 1 ? " gets" : " get")
                                        + " no answer from home server " + h.address(),
                        (all ? "no RADIUS server reaches it" : "the others reach it: look for a firewall between them")
                                + timeouts, "/realms", "See home servers"));
            } else if (h.state().tone().equals("warn")) {
                out.add(Attention.see(Severity.WARN, "Home server " + h.address() + " answers slowly",
                        h.roundTripMillis() + " ms for one request; a login takes several", "/realms",
                        "See home servers"));
            }
        }
        for (Realms.RealmRow r : page.realms()) {
            boolean named = r.homes().stream().anyMatch(h -> !h.drained()); // its servers are listed above
            if (!named && r.state().tone().equals("bad")) {
                out.add(Attention.see(Severity.BAD, "Logins of " + r.name() + " go nowhere", r.state().text(),
                        "/realms?selected=" + r.selectKey(), "See realm"));
            }
        }
        return out;
    }

    static List<Attention> virtualServers(List<VirtualServers.VirtualServer> servers) {
        List<Attention> out = new ArrayList<>();
        for (VirtualServers.VirtualServer v : servers) {
            String href = "/vservers/" + v.name();
            if (!v.applied()) {
                out.add(Attention.see(Severity.BAD, v.name() + " is stored, but the RADIUS servers did not apply it",
                        ServerWords.plain(v.refused() == null ? "" : v.refused()), href, "See virtual server"));
            }
            TreeSet<String> failed = new TreeSet<>();
            v.failed().forEach(p -> failed.add(p.carries() + " port " + p.port()));
            v.servers().stream().filter(p -> "failed".equals(p.state()) && !p.stale())
                    .forEach(p -> failed.add(p.label() + " on " + p.server()));
            if (!failed.isEmpty()) {
                out.add(Attention.see(Severity.BAD, v.name() + " cannot listen on every port",
                        String.join(", ", failed) + " · does another program use it?", href, "See virtual server"));
            }
            if (!v.notExposed().isEmpty()) {
                out.add(Attention.see(Severity.WARN, v.name() + ": " + String.join(", ", v.notExposed())
                                + (v.notExposed().size() == 1 ? " is" : " are") + " not in the Kubernetes Service",
                        "devices outside the cluster cannot reach " + (v.notExposed().size() == 1 ? "it" : "them"),
                        href, "See virtual server"));
            }
        }
        return out;
    }

    static List<Attention> nasClients(List<NasClients.Entry> entries, List<NasClients.Unknown> unknown, Instant now) {
        List<Attention> out = new ArrayList<>();
        List<String> refused = names(entries.stream().filter(e -> !e.applied()).toList());
        if (!refused.isEmpty()) {
            out.add(Attention.see(Severity.BAD, VirtualServers.plural(refused.size(), "NAS client")
                            + " stored, but not applied", some(refused) + " · the RADIUS servers refuse "
                            + (refused.size() == 1 ? "it" : "them"),
                    refused.size() == 1 ? nas(refused.getFirst()) : "/nas", "See why"));
        }
        silent(entries.stream().filter(e -> e.activity().silent()).toList(), now, out);
        List<NasClients.Entry> open = entries.stream()
                .filter(e -> e.applied() && e.radius() && !e.messageAuthenticatorOnLogins()).toList();
        List<String> inFile = names(open.stream().filter(e -> e.keptIn().equals("file")).toList());
        List<String> others = names(open.stream().filter(e -> !e.keptIn().equals("file")).toList());
        String why = " · open to forged answers (BlastRADIUS, CVE-2024-3596)";
        if (!inFile.isEmpty()) {
            StringBuilder how = new StringBuilder();
            inFile.forEach(n -> how.append("nas.").append(n).append(".access.message-authenticator = required\n"));
            out.add(Attention.inTheFile(Severity.WARN, withoutAuthenticator(inFile),
                    some(inFile) + why + " · set in the servers' configuration file",
                    how + "# on every RADIUS server, then reload it: SIGHUP or POST /reload"));
        }
        if (!others.isEmpty()) {
            out.add(new Attention(Severity.WARN, withoutAuthenticator(others), some(others) + why,
                    others.size() == 1 ? nas(others.getFirst()) : "/nas", "Require it", "See NAS clients", null));
        }
        List<NasClients.Unknown> recent = unknown.stream()
                .filter(u -> u.lastSeen() != null && u.lastSeen().isAfter(now.minusSeconds(3600))).toList();
        List<String> addresses = List.copyOf(new TreeSet<>(recent.stream().map(NasClients.Unknown::address).toList()));
        if (!addresses.isEmpty()) {
            out.add(new Attention(Severity.WARN, "Requests from " + (addresses.size() == 1 ? "an unknown address"
                            : addresses.size() + " unknown addresses") + " in the last hour",
                    some(addresses) + " · not answered: a device nobody registered?", "/nas#unknown", "See addresses",
                    "See addresses", null));
        }
        return out;
    }

    /** The devices gone quiet, the longest first; a catch-all entry is an address range, not a device. */
    private static void silent(List<NasClients.Entry> all, Instant now, List<Attention> out) {
        List<NasClients.Entry> devices = all.stream().filter(e -> !e.catchAll())
                .sorted(java.util.Comparator.comparing((NasClients.Entry e) -> e.activity().lastSeen())).toList();
        if (devices.isEmpty()) {
            return;
        }
        String longest = quietFor(devices.getFirst(), now);
        int ranges = all.size() - devices.size();
        String without = ranges == 0 ? "" : " · without " + VirtualServers.plural(ranges, "quiet catch-all range");
        if (devices.size() == 1) {
            String name = devices.getFirst().name();
            out.add(Attention.see(Severity.WARN, name + " has been silent for " + longest,
                    "a NAS client that sent requests before: is it down, or cut off?" + without, nas(name), "See it"));
            return;
        }
        out.add(Attention.see(Severity.WARN, devices.size() + " NAS clients are silent, the longest for " + longest,
                some(devices.stream().map(e -> e.name() + " (" + quietFor(e, now) + ")").toList()) + without,
                "/nas?activity=silent", "See them"));
    }

    private static String quietFor(NasClients.Entry e, Instant now) {
        long hours = Math.max(1, java.time.Duration.between(e.activity().lastSeen(), now).toHours());
        return hours < 48 ? VirtualServers.plural(hours, "hour") : hours / 24 + " days";
    }

    private static String withoutAuthenticator(List<String> names) {
        return VirtualServers.plural(names.size(), "NAS client") + " may log in without Message-Authenticator";
    }

    static List<Attention> lostStops(List<LostStops> all) {
        List<Attention> out = new ArrayList<>();
        for (LostStops l : all) {
            if (l.ended() >= ENDED_ENOUGH && l.percent() >= 10) {
                out.add(Attention.see(l.percent() >= 50 ? Severity.BAD : Severity.WARN,
                        (l.nas() == null ? "A NAS client no longer registered" : l.nas()) + " lost " + l.percent() + " % of its Stops in 24 hours",
                        "those sessions ended by idle timeout: their time and traffic are too low · is its interim"
                                + " interval longer than the idle timeout?",
                        "/accounting/sessions?how=idle" + (l.nas() == null ? "" : "&nas=" + encoded(l.nas())), "See sessions"));
            }
        }
        return out;
    }

    static List<Attention> sinks(SinkHealth.Health health) {
        List<Attention> out = new ArrayList<>();
        if (health.clusterSilent()) {
            out.add(Attention.see(Severity.BAD, "The cluster does not answer the RADIUS servers",
                    "accounting is answered only once the cluster has stored it: devices are waiting", "/accounting",
                    "See accounting"));
        }
        for (SinkHealth.Sink s : health.sinks()) {
            Severity severity = sinkSeverity(s);
            if (severity != null) {
                out.add(Attention.see(severity, "Sink " + s.name() + (s.detached() ? " is detached"
                                : s.resync() ? " is being written again" : " is " + s.behind() + " behind"),
                        s.detached() || s.resync() ? s.stateText()
                                : s.required() ? "it is required: the log is kept until it catches up"
                                : "its records arrive late", "/accounting", "See accounting"));
            }
        }
        return out;
    }

    /** How bad a sink's state is; {@code null} when it is as it should be. */
    static Severity sinkSeverity(SinkHealth.Sink s) {
        if (s.detached()) {
            return Severity.BAD;
        }
        if (s.resync()) {
            return Severity.INFO;
        }
        boolean behind = !s.caughtUp() && s.behindBytes() >= BEHIND_BYTES;
        return !behind ? null : s.required() ? Severity.BAD : Severity.WARN;
    }

    static List<Attention> tacacs(Tacacs.Page page) {
        List<Attention> out = new ArrayList<>();
        for (Tacacs.Server s : page.refusing()) {
            out.add(Attention.see(Severity.BAD, s.name() + " refused the changed TACACS+ rules",
                    "it goes on with the rules from before the change", "/tacacs", "See rules"));
        }
        if (page.refusing().isEmpty() && Boolean.FALSE.equals(page.sameRules())) {
            out.add(Attention.see(Severity.WARN, "The TACACS+ rules differ between the RADIUS servers",
                    "a command may be allowed on one and denied on the other", "/tacacs", "Compare"));
        }
        if (Boolean.FALSE.equals(page.sameNas())) {
            out.add(Attention.see(Severity.WARN, "The NAS clients differ between the RADIUS servers",
                    "a device may be answered by one and ignored by the other", "/tacacs", "Compare"));
        }
        return out;
    }

    private static Severity severity(String tone) {
        return tone.equals("bad") ? Severity.BAD : Severity.WARN;
    }

    private static List<String> names(List<NasClients.Entry> entries) {
        return entries.stream().map(NasClients.Entry::name).sorted().toList();
    }

    /** The first three, and how many more. */
    static String some(List<String> names) {
        return names.size() <= 4 ? String.join(", ", names)
                : String.join(", ", names.subList(0, 3)) + " and " + (names.size() - 3) + " more";
    }

    private static String nas(String name) {
        return "/nas?selected=" + encoded(name);
    }

    private static String encoded(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
