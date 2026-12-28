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
        NasClients.Listing nas = v == null ? null : nasClients.of(name); // every tab: what listens unused
        VirtualServers.Reading every = v == null ? null : servers.all();
        CertificatePage certs = v == null ? null : certificates.page(every.ok() ? every.servers() : List.of());
        TemplateInstance page = detail.data("name", name)
                .data("reading", reading)
                .data("v", v)
                .data("tab", tab)
                .data("tabs", TABS)
                .data("admin", lookup.admin())
                .data("done", done == null ? null : DONE.get(done))
                .data("problem", null)
                .data("lastChange", v == null ? null : lastChangeText(lastChange(name)));
        portsData(page, v, nas);
        certificatesData(page, v, certs);
        nasData(page, v, tab.equals("nas"));
        authenticationData(page, tab.equals("auth") ? v : null, every, certs);
        authorizationData(page, tab.equals("authz") ? v : null);
        accountingData(page, v, tab.equals("acct") ? nas : null);
        return page;
    }

    /** What it listens on, how to reach it and what nothing uses; {@code v} null: it could not be read. */
    private static void portsData(TemplateInstance page, VirtualServers.VirtualServer v, NasClients.Listing nas) {
        page.data("mainPorts", v == null ? "" : mainPorts(v))
                .data("moreTransports", v == null ? 0 : moreTransports(v))
                .data("nasListing", nas)
                .data("firewall", v == null ? "" : Reach.firewall(v, nas))
                .data("testCommands", v == null ? "" : Reach.tests(v, null))
                .data("transports", v == null ? List.of() : Reach.transports(v, nas))
                .data("idle", v == null ? List.of() : Reach.idle(v, nas));
    }

    /** The certificates it presents, and the one of EAP on its own. */
    private static void certificatesData(TemplateInstance page, VirtualServers.VirtualServer v, CertificatePage certs) {
        List<CertificatePage.Presented> presented = v != null && certs.ok() ? CertificatePage.presentedBy(certs, v) : List.of();
        page.data("presented", presented)
                .data("certDays", CertificatePage.fewestDays(presented))
                .data("certWhich", CertificatePage.firstToExpire(presented))
                .data("eapPresented", ofEap(presented));
    }

    private static CertificatePage.Presented ofEap(List<CertificatePage.Presented> presented) {
        return presented.stream().filter(c -> c.transports().equals("EAP")).findFirst().orElse(null);
    }

    /** Its NAS tab ({@code shown}): the senders it dropped; its search and access points are filled in by its page. */
    private void nasData(TemplateInstance page, VirtualServers.VirtualServer v, boolean shown) {
        page.data("unknowns", v == null || !shown ? List.of() : nasClients.unknown().senders().stream()
                        .filter(u -> v.name().equals(u.virtualServer())).toList())
                .data("catchAllByMac", v != null && byMac(v.settings().get("catch-all.identity"))) // else by address
                .data("apLists", List.of())
                .data("apState", "")
                .data("apSearch", "")
                .data("apQuery", "")
                .data("apDone", null)
                .data("apProblem", null)
                .data("apNameMax", AccessPoints.NAME_MAX)
                .data("shown", null)
                .data("filter", null)
                .data("filterQuery", "")
                .data("allQuery", "");
    }

    private static boolean byMac(String identity) {
        return identity != null && identity.contains("called-station-id");
    }

    /**
     * Its Authentication tab ({@code v} null on the others): its own settings side by side with default's, or on
     * default's who uses them; and the realms it forwards that forward nothing now.
     */
    private void authenticationData(TemplateInstance page, VirtualServers.VirtualServer v, VirtualServers.Reading every,
            CertificatePage certs) {
        VirtualServers.Reading d = v != null && v.ownAuthentication() ? servers.one("default") : null;
        VirtualServers.VirtualServer defaults = d != null && d.ok() ? d.servers().getFirst() : null;
        VirtualServers.Auth defaultAuth = defaults == null ? null : defaults.auth();
        page.data("defaultAuth", defaultAuth)
                .data("defaultRealms", defaults == null ? List.of() : defaults.realms())
                .data("defaultEap", defaultAuth == null || !certs.ok() || !every.ok() ? null : every.servers().stream()
                        .filter(VirtualServers.VirtualServer::isDefault).findFirst()
                        .map(x -> ofEap(CertificatePage.presentedBy(certs, x))).orElse(null))
                .data("usingDefault", v == null || !v.isDefault() || !every.ok() ? List.of() : every.servers().stream()
                        .filter(x -> !x.isDefault() && !x.ownAuthentication()).map(VirtualServers.VirtualServer::name)
                        .toList())
                .data("realmTrouble", v == null || v.realms().isEmpty() ? Map.of() : realmTrouble(v));
    }

    /** The realms {@code v} forwards that forward nothing now, and why. */
    private Map<String, String> realmTrouble(VirtualServers.VirtualServer v) {
        Map<String, String> out = new java.util.HashMap<>();
        for (Realms.RealmRow r : realms.page().realms()) {
            if (v.realms().contains(r.name()) && r.virtualServers().contains(v.name())
                    && r.state().tone().equals("bad")) {
                out.put(r.name(), r.state().text());
            }
        }
        return out;
    }

    /** Its Authorization tab ({@code v} null on the others): what logins were given, its pools' addresses and use. */
    private void authorizationData(TemplateInstance page, VirtualServers.VirtualServer v) {
        page.data("given", v == null ? List.of() : accounting.given(v.name()))
                .data("givenDays", VirtualServerAccounting.GIVEN_DAYS)
                .data("lookUser", "")
                .data("userGiven", null)
                .data("userDays", VirtualServerAccounting.USER_DAYS)
                .data("poolInfo", v == null || v.auth() == null || v.auth().pools().isEmpty() ? Map.of()
                        : poolInfo(v.auth().pools()));
    }

    private Map<String, String> poolInfo(List<String> pools) {
        Map<String, String> out = new java.util.HashMap<>();
        for (Realms.PoolRow p : realms.page().pools()) {
            if (pools.contains(p.name())) {
                out.put(p.name(), p.addresses() + (p.inUse() == null ? "" : " · "
                        + io.radiusward.console.Numbers.grouped(p.inUse()) + " of "
                        + io.radiusward.console.Numbers.grouped(p.size()) + " in use"));
            }
        }
        return out;
    }

    /** Its records, sessions and logins; {@code nas}: its NAS clients on its Accounting tab, null on the others. */
    private void accountingData(TemplateInstance page, VirtualServers.VirtualServer v, NasClients.Listing nas) {
        VirtualServerAccounting.Facts acct = v == null ? null : accounting.read(v.name(), Times.zone());
        List<NasClients.Entry> entries = nas == null ? List.of() : nas.entries();
        page.data("acct", acct)
                .data("acctLive", acct != null && !acct.off() && acct.problem() == null)
                // nothing at all: one line, not three noughts
                .data("quiet", acct != null && acct.active() == 0 && acct.endedToday() == 0
                        && (acct.logins() == null || acct.logins().logins() == 0))
                .data("sinks", nas == null ? null : sinkHealth.read())
                .data("ownIdle", entries.stream().filter(e -> !Texts.strip(e.settings().get("idle.timeout")).isEmpty())
                        .map(e -> e.name() + " " + e.settings().get("idle.timeout")).toList())
                .data("acctNas", (long) entries.size())
                .data("acctMaRequired", entries.stream()
                        .filter(e -> "required".equals(e.settings().get("message-authenticator"))).count())
                .data("acctByMac", v != null && byMac(v.settings().get("catch-all.identity"))
                        || entries.stream().anyMatch(e -> byMac(e.settings().get("identity"))));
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
