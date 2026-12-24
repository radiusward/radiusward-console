/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

/**
 * The TACACS+ page (the mockup tacacs.html): which rules file every RADIUS server runs, whether it is the same on all of
 * them, and a change one refused with its line (S5, ADR 0080); the rules as written and who may do what (S6, ADR
 * 0081). The command log follows.
 */
@Path("/tacacs")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class TacacsResource {

    @Inject
    Tacacs tacacs;

    @Inject
    @Location("tacacs")
    Template page;

    @Inject
    VirtualServers servers;

    @Inject
    TacacsLog log;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @jakarta.ws.rs.core.Context
    io.vertx.core.http.HttpServerRequest request;

    @Inject
    NasClients nasClients;

    @GET
    public TemplateInstance page(@jakarta.ws.rs.QueryParam("vs") String vs,
            @jakarta.ws.rs.QueryParam("set") String set) {
        return page(null, "", "", "", "", vs).data("set", set == null ? "" : set).data("shownSet", set == null ? "" : set);
    }

    /**
     * The rules file as it runs, for admins only: it names privileged users and core devices. Each download is in the
     * audit log.
     */
    @GET
    @Path("rules-file")
    @jakarta.annotation.security.RolesAllowed(Roles.ADMIN)
    @Produces(MediaType.TEXT_PLAIN)
    public jakarta.ws.rs.core.Response download() {
        Tacacs.RulesFile f = tacacs.rulesFile();
        if (f == null) {
            return jakarta.ws.rs.core.Response.status(502).entity("The RADIUS servers did not give the rules file.")
                    .build();
        }
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        audit.record(new io.radiusward.console.audit.AuditEntry(java.time.Instant.now(),
                identity.getPrincipal().getName(), address, io.radiusward.console.audit.AuditEntry.Kind.ACTION,
                "TACACS+", "rules file", "tacacs.rules", null, "Downloaded the TACACS+ rules file",
                java.util.Map.of("sha256", f.sha256() == null ? "" : f.sha256())));
        return jakarta.ws.rs.core.Response.ok(f.text())
                .header("Content-Disposition", "attachment; filename=\"tacacs.rules\"")
                .header("Cache-Control", "no-store")
                .build();
    }

    /** "Check who may do what": a dry run, nothing changes; a POST so user names stay out of addresses and logs. */
    @jakarta.ws.rs.POST
    @Path("check")
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance check(@jakarta.ws.rs.FormParam("user") String user,
            @jakarta.ws.rs.FormParam("groups") String groups, @jakarta.ws.rs.FormParam("device") String device,
            @jakarta.ws.rs.FormParam("command") String command, @jakarta.ws.rs.FormParam("vs") String vs) {
        Tacacs.Check c = tacacs.check(trim(user), trim(groups), trim(device), trim(command));
        return page(c, trim(user), trim(groups), trim(device), trim(command), vs);
    }

    private TemplateInstance page(Tacacs.Check check, String user, String groups, String device, String command,
            String vs) {
        String only = trim(vs);
        List<String> names = new java.util.ArrayList<>();
        VirtualServers.VirtualServer chosen = null;
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            for (VirtualServers.VirtualServer v : all.servers()) {
                names.add(v.name());
                if (v.name().equals(only)) {
                    chosen = v;
                }
            }
        }
        // its TACACS+ ports: none, and it has no TACACS+ (the mockup tacacs-vs.html)
        boolean tacacsOn = chosen == null || chosen.ports().stream().anyMatch(p -> p.socket().startsWith("tacacs"));
        // the filter offers the virtual servers with TACACS+, and the one chosen
        List<String> withTacacs = all.ok() ? all.servers().stream()
                .filter(v -> v.name().equals(only) || v.ports().stream().anyMatch(p -> p.socket().startsWith("tacacs")))
                .map(VirtualServers.VirtualServer::name)
                .toList() : names;
        Tacacs.Rules rules = tacacs.rules();
        Tacacs.Rules shown = rules.of(only);
        Tacacs.Page p = tacacs.page();
        boolean checked = check != null && check.problem() == null && check.fieldProblems().isEmpty();
        Tacacs.Server ref = p.reference();
        java.util.Map<Integer, java.time.Instant> last = ref == null ? java.util.Map.of() : log.lastMatched(ref.loadedAt());
        java.util.Map<Integer, String> matched = new java.util.HashMap<>();
        last.forEach((line, at) -> matched.put(line, Times.dayTime(at)));
        return page.data("p", p)
                .data("r", shown)
                .data("matched", matched)
                .data("matchedKnown", ref != null && ref.loadedAt() != null && log.lastMatchedKnown())
                .data("hitLine", checked ? check.line() : -1)
                .data("hitRule", checked ? shown.rule(check.line()) : null)
                .data("hitGroups", checked ? shown.groupsOf(device) : List.of())
                .data("hitSet", checked && check.commandSet() != null ? check.commandSet() : "")
                .data("hitPatternLine", checked && check.commandSet() != null && check.pattern() != null
                        ? shown.patternLine(check.commandSet(), check.pattern()) : null)
                .data("log", log.read(20, only, rules.devices().stream().map(Tacacs.Device::name).toList(),
                        Times.zone()))
                .data("vs", only)
                .data("virtualServers", withTacacs)
                .data("tacacsOn", tacacsOn)
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("check", check)
                .data("cUser", user)
                .data("cGroups", groups)
                .data("cDevice", device)
                .data("cCommand", command)
                .data("set", "")
                .data("shownSet", checked && check.commandSet() != null ? check.commandSet() : "")
                .data("addresses", addresses(names));
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /** Each NAS entry's address (or range), by name: shown under a device, and for a group whose entry is a range. */
    private java.util.Map<String, String> addresses(List<String> virtualServers) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (String vs : virtualServers) {
            for (NasClients.Entry e : nasClients.of(vs).entries()) {
                if (!e.address().isEmpty()) {
                    out.put(e.name(), e.address());
                }
            }
        }
        return out;
    }
}
