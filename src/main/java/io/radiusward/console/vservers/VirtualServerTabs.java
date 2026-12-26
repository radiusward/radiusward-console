/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;

/** A virtual server's page: its header and tabs, drawn for the page itself and after a save the servers did not apply. */
@RequestScoped
class VirtualServerTabs {

    /** The tabs of a virtual server, as the mockups have them. */
    public record Tab(String key, String label, String path) {}

    static final List<Tab> TABS = List.of(
            new Tab("general", "General", ""),
            new Tab("nas", "NAS clients", "/nas"),
            new Tab("auth", "Authentication", "/auth"),
            new Tab("authz", "Authorization", "/authz"),
            new Tab("acct", "Accounting", "/acct"));

    /** What a page says after a change, by its {@code done}. */
    static final Map<String, String> DONE = Map.of(
            "saved", "Saved. The servers apply it within seconds, without a restart.",
            "unchanged", "Nothing to save: it is as it was.",
            "auth", "Saved. The servers decide logins with it within seconds, without a restart.",
            "limits", "Saved. The servers count and apply it within seconds, without a restart.",
            "closed", "The old port is closed on the RADIUS server this console talks to; the other RADIUS servers close"
                    + " it at their next check, within seconds.",
            "overlap", "The overlap has ended: only the new secret is accepted from now on.",
            "token-overlap", "The overlap has ended: only the new API token is accepted from now on.");

    @Inject
    VirtualServers servers;

    @Inject
    Certificates certificates;

    @Inject
    NasClients nasClients;

    @Inject
    VirtualServerAccounting accounting;

    @Inject
    SinkHealth sinkHealth;

    @Inject
    Realms realms;

    @Inject
    SecurityIdentity identity;

    @Inject
    io.radiusward.console.audit.AuditLog auditLog;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    @Location("vserver")
    Template detail;

    /** The newest entry about the virtual server or one of its NAS clients: "Last changed … by …". */
    io.radiusward.console.audit.AuditLog.Stored lastChange(String name) {
        java.util.Set<io.radiusward.console.audit.AuditEntry.Kind> kinds = java.util.EnumSet.complementOf(
                java.util.EnumSet.of(io.radiusward.console.audit.AuditEntry.Kind.SIGN_IN));
        List<io.radiusward.console.audit.AuditLog.Stored> found = auditLog.search(new io.radiusward.console.audit.AuditLog
                .Query(kinds, null, null, null, null, null, null, null, null, 1, name)); // its NAS clients' too
        return found.isEmpty() ? null : found.getFirst();
    }

    /** The header's words for it: "today 10:01 by admin". */
    String lastChangeText(io.radiusward.console.audit.AuditLog.Stored s) {
        return s == null ? null : Times.clockOrDay(s.entry().at()) + " by " + (s.entry().actor() == null ? "—"
                : s.entry().actor());
    }

    TemplateInstance authzTab(String name, String user, String done) {
        TemplateInstance page = tab(name, "authz", done);
        String u = user == null ? "" : user.strip();
        return page.data("lookUser", u).data("userGiven", u.isEmpty() ? null : accounting.lastGiven(name, u))
                .data("userDays", VirtualServerAccounting.USER_DAYS);
    }

    TemplateInstance tab(String name, String tab, String done) {
        VirtualServerLookup.checked(name);
        VirtualServers.Reading reading = servers.one(name);
        VirtualServers.VirtualServer v = reading.ok() ? reading.servers().getFirst() : null;
        NasClients.Listing nas = v != null ? nasClients.of(name) : null; // every tab: what listens unused
        // its own authentication is compared with default's, side by side
        VirtualServers.Auth defaultAuth = null;
        List<String> defaultRealms = List.of();
        if (tab.equals("auth") && v != null && v.ownAuthentication()) {
            VirtualServers.Reading d = servers.one("default");
            defaultAuth = d.ok() ? d.servers().getFirst().auth() : null;
            defaultRealms = d.ok() ? d.servers().getFirst().realms() : List.of();
        }
        List<Certificates.Presented> presented = List.of(); // what it presents: on the tabs that show it
        Certificates.Presented defaultEap = null; // default's EAP certificate, for the comparison
        if (v != null) {
            VirtualServers.Reading every = servers.all();
            Certificates.Page certs = certificates.page(every.ok() ? every.servers() : List.of());
            presented = certs.ok() ? Certificates.presentedBy(certs, v) : List.of();
            if (certs.ok() && every.ok() && defaultAuth != null) {
                defaultEap = every.servers().stream().filter(VirtualServers.VirtualServer::isDefault).findFirst()
                        .map(d -> Certificates.presentedBy(certs, d)).orElse(List.of()).stream()
                        .filter(c -> c.transports().equals("EAP")).findFirst().orElse(null);
            }
        }
        List<String> usingDefault = List.of(); // on default's own tab: who uses its settings
        if (tab.equals("auth") && v != null && v.isDefault()) {
            VirtualServers.Reading every = servers.all();
            usingDefault = every.ok() ? every.servers().stream()
                    .filter(x -> !x.isDefault() && !x.ownAuthentication()).map(VirtualServers.VirtualServer::name)
                    .toList() : List.of();
        }
        List<NasClients.Unknown> unknowns = List.of(); // on its NAS tab: the senders it dropped
        if (tab.equals("nas") && v != null) {
            unknowns = nasClients.unknown().senders().stream().filter(u -> name.equals(u.virtualServer())).toList();
        }
        String identity = v == null ? null : v.settings().get("catch-all.identity");
        Map<String, String> poolInfo = new java.util.HashMap<>(); // its pools' addresses and use, beside their names
        if (tab.equals("authz") && v != null && v.auth() != null && !v.auth().pools().isEmpty()) {
            for (Realms.PoolRow p : realms.page().pools()) {
                if (v.auth().pools().contains(p.name())) {
                    poolInfo.put(p.name(), p.addresses() + (p.inUse() == null ? "" : " · "
                            + io.radiusward.console.Numbers.grouped(p.inUse()) + " of "
                            + io.radiusward.console.Numbers.grouped(p.size()) + " in use"));
                }
            }
        }
        Map<String, String> realmTrouble = new java.util.HashMap<>(); // a realm it forwards that forwards nothing now
        if (tab.equals("auth") && v != null && !v.realms().isEmpty()) {
            for (Realms.RealmRow r : realms.page().realms()) {
                if (v.realms().contains(r.name()) && r.virtualServers().contains(v.name())
                        && r.state().tone().equals("bad")) {
                    realmTrouble.put(r.name(), r.state().text());
                }
            }
        }
        VirtualServerAccounting.Facts acct = null; // its Accounting tab: records, sessions, logins
        long nasCount = 0;
        long maRequired = 0;
        boolean byMac = identity != null && identity.contains("called-station-id");
        List<String> ownIdle = new java.util.ArrayList<>(); // NAS clients with an idle timeout of their own
        if (v != null) {
            acct = accounting.read(v.name(), Times.zone());
        }
        if (tab.equals("acct") && v != null) {
            for (NasClients.Entry e : nasClients.of(v.name()).entries()) {
                String t = e.settings().get("idle.timeout");
                if (t != null && !t.isBlank()) {
                    ownIdle.add(e.name() + " " + t);
                }
                nasCount++;
                if ("required".equals(e.settings().get("message-authenticator"))) {
                    maRequired++;
                }
                String id = e.settings().get("identity");
                byMac |= id != null && id.contains("called-station-id");
            }
        }
        return detail.data("presented", presented)
                .data("lastChange", v == null ? null : lastChangeText(lastChange(name)))
                .data("acct", acct)
                .data("acctLive", acct != null && !acct.off() && acct.problem() == null)
                // nothing at all: one line, not three noughts
                .data("quiet", acct != null && acct.active() == 0 && acct.endedToday() == 0
                        && (acct.logins() == null || acct.logins().logins() == 0))
                .data("given", tab.equals("authz") && v != null ? accounting.given(v.name()) : List.of())
                .data("givenDays", VirtualServerAccounting.GIVEN_DAYS)
                .data("lookUser", "")
                .data("userGiven", null)
                .data("userDays", VirtualServerAccounting.USER_DAYS)
                .data("ownIdle", ownIdle)
                .data("certDays", Certificates.fewestDays(presented))
                .data("certWhich", Certificates.firstToExpire(presented))
                .data("mainPorts", v == null ? "" : mainPorts(v))
                .data("moreTransports", v == null ? 0 : moreTransports(v))
                .data("sinks", tab.equals("acct") && v != null ? sinkHealth.read() : null)
                .data("acctNas", nasCount)
                .data("acctMaRequired", maRequired)
                .data("acctByMac", byMac)
                .data("poolInfo", poolInfo)
                .data("realmTrouble", realmTrouble)
                .data("apLists", List.of()) // the NAS tab's access points fill these
                .data("apState", "")
                .data("apSearch", "")
                .data("apQuery", "")
                .data("apDone", null)
                .data("apProblem", null)
                .data("apNameMax", AccessPoints.NAME_MAX)
                .data("shown", null) // the NAS tab's search fills these
                .data("filter", null)
                .data("filterQuery", "")
                .data("allQuery", "")
                .data("unknowns", unknowns)
                .data("catchAllByMac", identity != null && identity.contains("called-station-id")) // else by address
                .data("defaultEap", defaultEap)
                .data("usingDefault", usingDefault)
                .data("defaultRealms", defaultRealms)
                .data("eapPresented", presented.stream().filter(c -> c.transports().equals("EAP")).findFirst()
                        .orElse(null))
                .data("name", name)
                .data("defaultAuth", defaultAuth)
                .data("reading", reading)
                .data("v", v)
                .data("tab", tab)
                .data("tabs", TABS)
                .data("admin", lookup.admin())
                .data("done", done == null ? null : DONE.get(done))
                .data("problem", null)
                .data("firewall", v == null ? "" : Reach.firewall(v, nas))
                .data("testCommands", v == null ? "" : Reach.tests(v, null))
                .data("transports", v == null ? List.of() : Reach.transports(v, nas))
                .data("idle", v == null ? List.of() : Reach.idle(v, nas))
                .data("nasListing", nas)
                .data("serverUrl", servers.serverUrl());
    }

    /** The header's ports: UDP authentication / accounting, else the first one it listens on. */
    static String mainPorts(VirtualServers.VirtualServer v) {
        if (v.accountingPort() >= 0) {
            return "UDP " + (v.authPort() >= 0 ? v.authPort() : "—") + " / " + v.accountingPort();
        }
        if (v.current().isEmpty()) {
            return "";
        }
        VirtualServers.Port p = v.current().getFirst(); // say what it is: "RadSec 21844", not "TCP 21844"
        String what = switch (p.kind()) {
            case "radsec" -> "RadSec";
            case "dtls" -> "DTLS";
            case "tcp-auth", "tcp-accounting" -> "RADIUS/TCP";
            case "tacacs-tls" -> "TACACS+ over TLS";
            case "tacacs-plain" -> "TACACS+";
            default -> p.tcp() ? "TCP" : "UDP";
        };
        return what + " " + p.port();
    }

    /** How many of its listening ports the header leaves to the General tab. */
    static int moreTransports(VirtualServers.VirtualServer v) {
        long udp = v.current().stream().filter(p -> p.kind().equals("auth") || p.kind().equals("accounting")).count();
        return (int) (v.current().size() - (v.accountingPort() >= 0 ? udp : Math.min(1, v.current().size())));
    }
}
