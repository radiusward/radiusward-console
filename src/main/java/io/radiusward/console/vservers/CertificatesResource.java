/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.session.SessionMechanism;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The Certificates page (the mockup's certs.html, ADR 0076): the certificates the RADIUS servers show to devices and
 * the CAs they trust, those of the configuration database and the files alike, each with the virtual servers using it
 * and what every server loaded; one opened beside the list. An admin adds, renews and deletes those of the database.
 */
@Path("/certs")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class CertificatesResource {

    private static final Map<String, String> DONE = Map.of(
            "added", "Added. To use it, choose it on a virtual server: its Edit form for RadSec, DTLS and TACACS+ over"
                    + " TLS, its Authentication tab for EAP.",
            "renewed", "Renewed. The servers read it at their next check, within a minute, without a restart.",
            "deleted", "Deleted.",
            "replaced", "Replaced. Every RADIUS server reads it within a minute, without a restart.");

    @Inject
    Certificates certificates;

    @Inject
    VirtualServers servers;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    /** Who last changed stored certificate {@code name}, as the audit log has it; {@code null} when it does not. */
    private String changedBy(String name) {
        return audit.recent(500).stream()
                .filter(e -> Certificates.AREA.equals(e.area()) && name.equals(e.objectId()))
                .map(io.radiusward.console.audit.AuditEntry::actor)
                .findFirst()
                .orElse(null);
    }

    /** The page with the virtual servers that use default's certificates among their users. */
    private Certificates.Page page() {
        VirtualServers.Reading all = servers.all();
        return certificates.page(all.ok() ? all.servers() : List.of());
    }

    @Inject
    SecurityIdentity identity;

    @Context
    HttpServerRequest request;

    @Inject
    @Location("certs")
    Template page;

    @Inject
    @Location("cert-form")
    Template form;

    @Inject
    io.radiusward.console.operator.Operators operators;

    /** The key pasted for a renewal, held for its password step only: never written into the page. */
    @Inject
    ShownOnce held;

    @Inject
    @Location("cert-delete")
    Template deletePage;

    @Inject
    @Location("cert-check")
    Template checkPart;

    @GET
    public TemplateInstance list(@QueryParam("selected") String selected, @QueryParam("vs") String vs,
            @QueryParam("done") String done, @QueryParam("problem") String problem, @QueryParam("gone") String gone,
            @QueryParam("ca") String ca) {
        Certificates.Page p = page();
        String only = vs == null ? "" : vs;
        // sorted by expiry, the soonest first: why an engineer opens this page
        List<Certificates.ServerRow> rows = p.certificates().stream()
                .filter(r -> only.isEmpty() || r.virtualServers().contains(only))
                .sorted(java.util.Comparator.comparingLong(r -> r.leaf() == null ? Long.MAX_VALUE : r.leaf().daysLeft()))
                .toList();
        List<Certificates.CaRow> cas = p.cas().stream()
                .filter(r -> only.isEmpty() || r.virtualServers().contains(only))
                .sorted(java.util.Comparator.comparingLong(r -> r.first() == null ? Long.MAX_VALUE : r.first().daysLeft()))
                .toList();
        Certificates.ServerRow chosen = selected == null ? null
                : p.certificates().stream().filter(r -> r.key().equals(selected)).findFirst().orElse(null);
        Certificates.CaRow chosenCa = selected == null || chosen != null ? null
                : p.cas().stream().filter(r -> r.key().equals(selected)).findFirst().orElse(null);
        TreeSet<String> virtualServers = new TreeSet<>();
        p.certificates().forEach(r -> virtualServers.addAll(r.virtualServers()));
        p.cas().forEach(r -> virtualServers.addAll(r.virtualServers()));
        return page.data("p", p)
                .data("soon", rows.stream().filter(r -> r.leaf() != null && r.leaf().daysLeft() <= 30).count())
                .data("soonest", rows.stream().filter(r -> r.leaf() != null).findFirst().map(r -> r.leaf().validText())
                        .orElse(""))
                .data("unused", rows.stream().filter(r -> r.namedBy().isEmpty() && r.inheritedText().isEmpty()).count())
                .data("casSoon", cas.stream().filter(c -> c.first() != null && c.first().daysLeft() <= 30).count())
                .data("rows", rows)
                .data("cas", cas)
                .data("chosen", chosen)
                .data("chosenCa", chosenCa)
                .data("vs", only)
                .data("vsQuery", only.isEmpty() ? "" : "&vs=" + URLEncoder.encode(only, StandardCharsets.UTF_8))
                .data("virtualServers", List.copyOf(virtualServers))
                .data("done", done == null ? null : "deleted".equals(done) && gone != null && gone.matches("[A-Za-z0-9._-]{1,63}")
                        ? gone + " is deleted" + ("true".equals(ca) ? "." : ", with its key.") : DONE.get(done))
                .data("justAdded", "added".equals(done))
                .data("changedBy", chosen != null && chosen.stored() != null ? changedBy(chosen.stored().name())
                        : chosenCa != null && chosenCa.stored() != null ? changedBy(chosenCa.stored().name()) : null)
                .data("problem", problem)
                .data("admin", identity.hasRole(Roles.ADMIN));
    }

    /** A stored certificate's PEM, public: for a device profile. Never a key. */
    @GET
    @Path("{name}/pem")
    @Produces("application/x-pem-file")
    public Response pem(@PathParam("name") String name) {
        byte[] pem = certificates.pem(name).orElseThrow(NotFoundException::new);
        return Response.ok(pem).header("Content-Disposition", "attachment; filename=\"" + name + ".pem\"").build();
    }

    /** The form to add a server certificate ({@code kind=server}) or a trusted CA ({@code kind=ca}). */
    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance add(@QueryParam("kind") String kind) {
        return form(null, "ca".equals(kind) ? "ca" : "server", "", "", List.of(), null, null);
    }

    /** What the servers read from what was pasted, beside the form; nothing stored. */
    @POST
    @Path("check")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance check(@FormParam("kind") String kind, @FormParam("pem") String pem,
            @FormParam("key") String key, @FormParam("current") String current) {
        boolean empty = pem == null || pem.isBlank();
        Certificates.Check check = empty ? null : certificates.check(kindOf(kind), pem, key);
        if (check != null && check.first() != null) { // the same one stored already: said before it is stored twice
            String sha = check.first().sha256();
            List<String> same = certificates.page().certificates().stream()
                    .map(Certificates.ServerRow::stored)
                    .filter(s -> s != null && !s.certificates().isEmpty()
                            && s.certificates().getFirst().sha256().equals(sha))
                    .map(Certificates.Stored::name).toList();
            List<String> sameCa = certificates.page().cas().stream()
                    .map(Certificates.CaRow::stored)
                    .filter(s -> s != null && !s.certificates().isEmpty()
                            && s.certificates().getFirst().sha256().equals(sha))
                    .map(Certificates.Stored::name).toList();
            List<String> all = new java.util.ArrayList<>(same);
            all.addAll(sameCa);
            if (!all.isEmpty()) {
                List<String> warnings = new java.util.ArrayList<>();
                warnings.add("already stored as " + String.join(", ", all) + ": renew that one instead of adding it"
                        + " again");
                warnings.addAll(check.warnings());
                check = new Certificates.Check(check.storable(), check.refusals(), List.copyOf(warnings),
                        check.endsAtRoot(), check.certificates(), check.problem());
            }
        }
        Certificates.Stored now = null;
        if (current != null && !current.isBlank() && check != null) {
            try {
                now = stored(current);
            } catch (NotFoundException e) {
                now = null;
            }
        }
        return checkPart.data("check", readable(check)).data("kind", kindOf(kind))
                .data("compare", now == null ? null : Certificates.compare(now, check));
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object create(@FormParam("kind") String kind, @FormParam("name") String name, @FormParam("pem") String pem,
            @FormParam("key") String key) {
        String k = kindOf(kind);
        String n = name == null ? "" : name.trim();
        Certificates.Outcome o = certificates.create(actor(), n, k, pem == null ? "" : pem, key);
        if (o.ok()) {
            return Response.seeOther(URI.create("/certs?done=added&selected=" + URLEncoder.encode("db:" + n,
                    StandardCharsets.UTF_8))).build();
        }
        return form(null, k, n, pem, o.problems(), o.message(), key); // the key is not sent back: pasted again
    }

    /** Renewing a stored certificate: the same name and kind, new certificates and key. */
    @GET
    @Path("{name}/renew")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance renew(@PathParam("name") String name) {
        Certificates.Stored s = stored(name);
        return form(s, s.kind(), s.name(), "", List.of(), null, null);
    }

    @POST
    @Path("{name}/renew")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object renewed(@PathParam("name") String name, @FormParam("version") long version,
            @FormParam("pem") String pem, @FormParam("key") String key, @FormParam("confirmPassword") String password,
            @FormParam("code") String code) {
        Certificates.Stored s = stored(name);
        Certificates.Stored read = new Certificates.Stored(s.name(), s.kind(), version, s.changedAt(), s.changedBy(),
                s.problems(), s.warnings(), s.endsAtRoot(), s.certificates(), s.usedBy());
        // it replaces what devices check, on every virtual server naming it: the password every time, as Delete;
        // a version that changed meanwhile is said first, before any password is asked for
        String session = identity.getAttribute(SessionMechanism.SESSION);
        if ((key == null || key.isBlank()) && !s.ca()) { // the password step: the key pasted before, held here
            key = held.take(session, "cert-key/" + name, java.time.Instant.now()).getOrDefault("key", key);
        }
        Certificates.Check check = pem == null || pem.isBlank() ? null : certificates.check(s.kind(), pem, key);
        if (check != null && check.storable() && s.version() == version) {
            if (password == null || password.isEmpty()) {
                if (key != null && !key.isBlank()) {
                    held.keep(session, "cert-key/" + name, java.util.Map.of("key", key), java.time.Instant.now());
                }
                return form(read, s.kind(), s.name(), pem, List.of(), null, key).data("confirm", true);
            }
            if (!operators.confirm(actor(), password, code, (s.ca() ? "replace trusted CA " : "renew server certificate ")
                    + name)) {
                if (key != null && !key.isBlank()) { // held again for the next try
                    held.keep(session, "cert-key/" + name, java.util.Map.of("key", key), java.time.Instant.now());
                }
                return form(read, s.kind(), s.name(), pem, List.of(new VirtualServerForm.Problem("confirmPassword",
                        "That password or code is not right.")), null, key).data("confirm", true);
            }
        }
        Certificates.Outcome o = certificates.replace(actor(), read, pem == null ? "" : pem, key);
        if (o.ok()) {
            return Response.seeOther(URI.create("/certs?done=" + (s.ca() ? "replaced" : "renewed") + "&selected="
                    + URLEncoder.encode("db:" + name, StandardCharsets.UTF_8))).build();
        }
        return form(read, s.kind(), s.name(), pem, o.problems(), o.message(), key);
    }

    /** A Delete page as for NAS clients: what goes, and the password; not a browser dialog. */
    @GET
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance deleteForm(@PathParam("name") String name) {
        return deletePage(stored(name), null);
    }

    private TemplateInstance deletePage(Certificates.Stored s, String problem) {
        return deletePage.data("s", s).data("problem", problem)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    @POST
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object delete(@PathParam("name") String name, @FormParam("version") long version,
            @FormParam("password") String password, @FormParam("code") String code) {
        Certificates.Stored s = stored(name);
        if (!operators.confirm(actor(), password == null ? "" : password, code, "delete "
                + (s.ca() ? "trusted CA " : "server certificate ") + name)) {
            return deletePage(s, "That password or code is not right.");
        }
        Certificates.Stored read = new Certificates.Stored(s.name(), s.kind(), version, s.changedAt(), s.changedBy(),
                s.problems(), s.warnings(), s.endsAtRoot(), s.certificates(), s.usedBy());
        Certificates.Outcome o = certificates.delete(actor(), read);
        if (o.ok()) {
            return Response.seeOther(URI.create("/certs?done=deleted&gone=" + URLEncoder.encode(name,
                    StandardCharsets.UTF_8) + (s.ca() ? "&ca=true" : ""))).build();
        }
        String why = o.message() != null ? o.message() : o.problems().isEmpty() ? "Refused."
                : o.problems().getFirst().message();
        return Response.seeOther(URI.create("/certs?selected=" + URLEncoder.encode("db:" + name, StandardCharsets.UTF_8)
                + "&problem=" + URLEncoder.encode(why, StandardCharsets.UTF_8))).build();
    }

    /** The form; {@code key} only to read what was pasted again after a refusal, never sent back to the page. */
    private TemplateInstance form(Certificates.Stored renewing, String kind, String name, String pem,
            List<VirtualServerForm.Problem> problems, String message, String key) {
        java.util.Map<String, String> byField = new java.util.LinkedHashMap<>();
        problems.forEach(p -> byField.merge(p.field(), p.message(), (a, b) -> a + " " + b));
        Certificates.Check check = pem == null || pem.isBlank() ? null : certificates.check(kind, pem, key);
        return form.data("renewing", renewing)
                .data("check", readable(check))
                .data("compare", renewing == null || check == null ? null : Certificates.compare(renewing, check))
                .data("confirm", false)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                .data("kind", kind)
                .data("name", name)
                .data("pem", pem == null ? "" : pem)
                .data("problems", byField)
                .data("message", message);
    }

    /** The servers' refusals as the page writes: "expired on 1 Feb 2026", not a raw time. */
    static Certificates.Check readable(Certificates.Check c) {
        if (c == null) {
            return null;
        }
        java.util.regex.Pattern instant = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z");
        List<VirtualServerForm.Problem> refusals = c.refusals().stream().map(p -> {
            java.util.regex.Matcher m = instant.matcher(p.message());
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(out, java.time.Instant.parse(m.group()).atZone(java.time.ZoneOffset.UTC)
                        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)));
            }
            m.appendTail(out);
            return new VirtualServerForm.Problem(p.field(), out.toString());
        }).toList();
        return new Certificates.Check(c.storable(), refusals, c.warnings(), c.endsAtRoot(), c.certificates(), c.problem());
    }

    private Certificates.Stored stored(String name) {
        Certificates.Page p = page();
        for (Certificates.ServerRow r : p.certificates()) {
            if (r.stored() != null && r.stored().name().equals(name)) {
                return r.stored();
            }
        }
        for (Certificates.CaRow r : p.cas()) {
            if (r.stored() != null && r.stored().name().equals(name)) {
                return r.stored();
            }
        }
        throw new NotFoundException();
    }

    private static String kindOf(String kind) {
        return "ca".equals(kind) ? "ca" : "server";
    }

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(), identity.getAttribute(SessionMechanism.SESSION),
                address, identity.getAttribute(SessionMechanism.STEP_UP_AT));
    }
}
