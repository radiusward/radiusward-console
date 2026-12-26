/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
import io.radiusward.console.operator.Operators;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** New and Edit of a virtual server: the form, what it will give, and the catch-all's secret once after "New". */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerEditResource {

    @Inject
    VirtualServers servers;

    @Inject
    Certificates certificates;

    @Inject
    VirtualServerWrites writes;

    @Inject
    ShownOnce shownOnce;

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    @Location("vserver-form")
    Template formPage;

    @Inject
    @Location("vserver-created")
    Template created;

    @Inject
    @Location("vserver-preview")
    Template previewPart;

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newForm() {
        VirtualServers.Reading all = servers.all();
        VirtualServerForm fresh = VirtualServerForm.fresh(takenPorts(all));
        if (!all.transports().auth()) { // the servers do no authentication: an authentication port would be refused
            fresh = fresh.withoutAuthPort();
        }
        return form(fresh, true, -1, Map.of(), List.of(), null, false);
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object create(@BeanParam Fields f) {
        VirtualServerForm form = f.form(null);
        VirtualServers.Reading all = servers.all();
        List<VirtualServerForm.Problem> problems = form.check(true, portsOf(all, null), all.transports());
        if (!problems.isEmpty()) {
            return form(form, true, -1, Map.of(), problems, null, false);
        }
        VirtualServerWrites.Outcome o = writes.create(acting.actor(), form);
        if (!o.ok()) {
            return form(form, true, -1, Map.of(), o.problems(), o.message(), false);
        }
        if (o.written().secret() != null) {
            shownOnce.keep(lookup.session(), form.name(), Map.of("secret", o.written().secret()), Instant.now());
        }
        return Response.seeOther(URI.create("/vservers/" + form.name() + "/created")).build();
    }

    /** After New (or a catch-all added): its secret this once, the ports and what to do outside radiusward. */
    @GET
    @Path("{name}/created")
    @RolesAllowed(Roles.ADMIN)
    public Response created(@PathParam("name") String name) {
        VirtualServerLookup.checked(name);
        String secret = shownOnce.take(lookup.session(), name, Instant.now()).get("secret");
        VirtualServers.Reading reading = servers.one(name);
        VirtualServers.VirtualServer v = reading.ok() ? reading.servers().getFirst() : null;
        NasClients.Listing nas = v != null ? nasClients.of(name) : null;
        TemplateInstance page = created.data("name", name)
                .data("secret", secret)
                .data("reading", reading)
                .data("v", v)
                .data("firewall", v == null ? "" : Reach.firewall(v, nas))
                .data("testCommands", v == null ? "" : Reach.tests(v, secret))
                .data("idle", v == null ? List.of() : Reach.idle(v, nas));
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    // ---- What you will get: New and Edit's panel, as the General tab would show it after saving ----------------------

    @POST
    @Path("new/preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance newPreview(@BeanParam Fields f) {
        VirtualServers.Reading all = servers.all();
        VirtualServerForm form = f.form(null);
        return preview(form, null, null, form.check(true, portsOf(all, null), all.transports()), defaultHost(all));
    }

    @POST
    @Path("{name}/edit/preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance editPreview(@PathParam("name") String name, @BeanParam Fields f) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        VirtualServers.Reading all = servers.all();
        VirtualServerForm form = f.form(name);
        return preview(form, v, nasClients.of(name), form.check(false, portsOf(all, name), all.transports()),
                defaultHost(all));
    }

    /** The panel: its ports, the firewall rule, what is missing, and its NAS clients, from the same code as General. */
    private TemplateInstance preview(VirtualServerForm form, VirtualServers.VirtualServer before,
            NasClients.Listing nas, List<VirtualServerForm.Problem> problems, String defaultHost) {
        return previewData(previewPart.instance(), form, before == null ? null : before.settings(), nas, problems,
                defaultHost);
    }

    /** The panel's data on {@code t}, each key {@code pv…}: the form page has keys of its own by the same names. */
    private TemplateInstance previewData(TemplateInstance t, VirtualServerForm form, Map<String, String> before,
            NasClients.Listing nas, List<VirtualServerForm.Problem> problems, String defaultHost) {
        VirtualServers.VirtualServer v = previewed(form, before);
        List<String> missing = new java.util.ArrayList<>();
        boolean tls = v.port("radsec").isPresent() || v.port("dtls").isPresent();
        if (tls && form.radsecCertificate().isBlank()) {
            missing.add("RadSec and DTLS: no certificate of its own, so the servers' own (radsec.certificate)");
        }
        if (v.port("tacacs-tls").isPresent() && form.tacacsCertificate().isBlank()) {
            missing.add("TACACS+ over TLS: no certificate of its own, so the servers' own (tacacs.tls.certificate)");
        }
        String host = form.host().isEmpty() ? defaultHost : form.host();
        if (host != null && VirtualServerLookup.loopback(host) != null) {
            missing.add(host + " is a loopback address: no NAS reaches it");
        }
        // the one line the save bar shows on a narrow screen: "3 ports · 2 firewall rules · 1 note · Name: …"
        long portCount = v.current().size();
        long rules = Reach.firewall(v, nas).lines().filter(l -> !l.isBlank()).count();
        String strip = portCount + (portCount == 1 ? " port" : " ports") + " · " + rules
                + (rules == 1 ? " firewall rule" : " firewall rules")
                + (missing.isEmpty() ? "" : " · " + missing.size() + (missing.size() == 1 ? " note" : " notes"))
                + " · " + (problems.isEmpty() ? "ready to save" : "not ready: " + (problems.getFirst().field().isEmpty()
                        ? problems.getFirst().message() : VirtualServerForm.label(problems.getFirst().field()).toLowerCase(
                                java.util.Locale.ROOT) + " " + problems.getFirst().message()));
        return t.data("pvStrip", strip)
                .data("pvTransports", Reach.transports(v, nas))
                .data("pvFirewall", Reach.firewall(v, nas))
                .data("pvHost", host == null || host.isEmpty() ? "default's address" : host)
                .data("pvMissing", missing)
                .data("pvProblems", problems.stream().map(p -> (p.field().isEmpty() ? "" : VirtualServerForm.label(
                        p.field()) + ": ") + p.message()).toList())
                .data("pvCatchAll", form.catchAll() ? form.catchAllAddress() : null)
                .data("pvNasCount", nas == null || !nas.ok() ? 0 : nas.entries().size())
                .data("pvCreating", before == null);
    }

    /** The virtual server as it would be with this form saved: its ports listening, its settings the form's. */
    static VirtualServers.VirtualServer previewed(VirtualServerForm form, Map<String, String> before) {
        Map<String, String> settings = form.settings(before == null ? Map.of() : before);
        List<VirtualServers.Port> ports = new java.util.ArrayList<>();
        String[][] kinds = {
            {"auth.port", "auth", "udp"}, {"accounting.port", "accounting", "udp"}, {"radsec.port", "radsec", "tls"},
            {"dtls.port", "dtls", "dtls"}, {"tcp.auth.port", "auth", "tcp"}, {"tcp.accounting.port", "accounting", "tcp"},
            {"tacacs.tls.port", "tacacs", "tls"}, {"tacacs.plain.port", "tacacs", "plain"}};
        for (String[] k : kinds) {
            String value = settings.getOrDefault(k[0], "");
            if (value.matches("\\d{1,5}")) {
                ports.add(new VirtualServers.Port(k[1], k[2], Integer.parseInt(value), "listening", 0, Double.NaN, "", 0,
                        List.of()));
            }
        }
        String name = form.name().isEmpty() ? "new" : form.name();
        return new VirtualServers.VirtualServer(name, "database", settings.getOrDefault("listen.host", ""),
                ports, 0, List.of(), false, List.of(), "none", List.of(), 0, settings, form.catchAll() ? name + "-catch-all" : null, null,
                List.of(), true, "", List.of(), 0, 0, null, List.of());
    }

    // ---- Edit (VS2) -----------------------------------------------------------------------------------------------

    @GET
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance editForm(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        return form(VirtualServerForm.of(name, v.settings()), false, v.version(), v.settings(), List.of(), null, false)
                .data("v", v);
    }

    @POST
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object edit(
            @PathParam("name") String name,
            @BeanParam Fields f,
            @FormParam("version") long version,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        VirtualServerForm form = f.form(name);
        VirtualServers.Reading all = servers.all();
        List<VirtualServerForm.Problem> problems = form.check(false, portsOf(all, name), all.transports());
        if (!problems.isEmpty()) {
            return form(form, false, version, v.settings(), problems, null, false).data("v", v);
        }
        if (v.version() != version) {
            return form(form, false, version, v.settings(), List.of(), VirtualServerLookup.conflict(name), false).data("v", v);
        }
        Operators.Actor actor = acting.actor();
        if (form.settings(v.settings()).equals(v.settings())) { // nothing to send, nothing to record
            return Response.seeOther(URI.create("/vservers/" + name + "?done=unchanged")).build();
        }
        if (form.weakens(v.settings())) {
            Acting.Confirmation you = acting.confirmUnlessRecent(password, code,
                    "let more devices reach virtual server " + name);
            if (!you.ok()) {
                return form(form, false, version, v.settings(), VirtualServerLookup.wrong("password", you), null, true).data("v", v);
            }
            actor = you.actor();
        }
        VirtualServerWrites.Outcome o = writes.replace(actor, name, version, v.settings(), form);
        if (!o.ok()) {
            return form(form, false, version, v.settings(), o.problems(), o.conflict() ? VirtualServerLookup.conflict(name) : o.message(),
                            false)
                    .data("v", v);
        }
        if (o.written().secret() != null) { // a catch-all added: its secret once
            shownOnce.keep(lookup.session(), name, Map.of("secret", o.written().secret()), Instant.now());
            return Response.seeOther(URI.create("/vservers/" + name + "/created")).build();
        }
        return Response.seeOther(URI.create("/vservers/" + name + "?done=saved")).build();
    }

    /** The form's fields, as posted. */
    public static class Fields {
        @FormParam("name")
        String name;

        @FormParam("radsecCertificate")
        String radsecCertificate;

        @FormParam("radsecCa")
        String radsecCa;

        @FormParam("tacacsCertificate")
        String tacacsCertificate;

        @FormParam("tacacsCa")
        String tacacsCa;

        @FormParam("radsecRevocation")
        String radsecRevocation;

        @FormParam("radsecOcspUrl")
        String radsecOcspUrl;

        @FormParam("radsecCrl")
        String radsecCrl;

        @FormParam("radsecSoftFail")
        String radsecSoftFail;

        @FormParam("tacacsRevocation")
        String tacacsRevocation;

        @FormParam("tacacsOcspUrl")
        String tacacsOcspUrl;

        @FormParam("tacacsCrl")
        String tacacsCrl;

        @FormParam("tacacsSoftFail")
        String tacacsSoftFail;

        @FormParam("host")
        String host;

        @FormParam("authPort")
        String authPort;

        @FormParam("accountingPort")
        String accountingPort;

        @FormParam("udp")
        String udp;

        @FormParam("radsec")
        String radsec;

        @FormParam("radsecPort")
        String radsecPort;

        @FormParam("dtls")
        String dtls;

        @FormParam("dtlsPort")
        String dtlsPort;

        @FormParam("tcp")
        String tcp;

        @FormParam("tcpAuthPort")
        String tcpAuthPort;

        @FormParam("tcpAccountingPort")
        String tcpAccountingPort;

        @FormParam("tacacs")
        String tacacs; // both at once, as the form had it before plain and TLS got a box each

        @FormParam("tacacsTls")
        String tacacsTls;

        @FormParam("tacacsPlain")
        String tacacsPlain;

        @FormParam("tacacsTlsPort")
        String tacacsTlsPort;

        @FormParam("tacacsPlainPort")
        String tacacsPlainPort;

        @FormParam("nasMode")
        String nasMode;

        @FormParam("catchAllAddress")
        String catchAllAddress;

        @FormParam("catchAllIdentity")
        String catchAllIdentity;

        @FormParam("catchAllVendor")
        String catchAllVendor;

        @FormParam("catchAllUnknown")
        String catchAllUnknown;

        /** The form; a transport not ticked has no ports. {@code fixedName}: Edit's, which the form cannot change. */
        VirtualServerForm form(String fixedName) {
            return new VirtualServerForm(fixedName != null ? fixedName : name, host, on(udp) ? authPort : "",
                    on(udp) ? accountingPort : "",
                    on(radsec) ? radsecPort : "", on(dtls) ? dtlsPort : "", on(tcp) ? tcpAuthPort : "",
                    on(tcp) ? tcpAccountingPort : "", on(tacacs) || on(tacacsTls) ? tacacsTlsPort : "",
                    on(tacacs) || on(tacacsPlain) ? tacacsPlainPort : "", nasMode, catchAllAddress, catchAllIdentity, catchAllVendor,
                    catchAllUnknown, radsecCertificate, radsecCa, tacacsCertificate, tacacsCa, radsecRevocation, radsecOcspUrl, radsecCrl,
                    radsecSoftFail, tacacsRevocation, tacacsOcspUrl, tacacsCrl, tacacsSoftFail);
        }

        private static boolean on(String box) {
            return box != null && !box.isEmpty();
        }
    }

    private TemplateInstance form(VirtualServerForm form, boolean creating, long version, Map<String, String> before,
            List<VirtualServerForm.Problem> problems, String message, boolean confirm) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        VirtualServers.Reading all = servers.all(); // once per page: ports taken, default's address, transports
        String defaultHost = defaultHost(all);
        List<String> summary = new java.util.ArrayList<>();
        byField.forEach((field, why) -> summary.add(VirtualServerForm.label(field) + ": " + why));
        // the panel filled in as the page opens: its own checks from the start ("Not ready: name missing"), the fields
        // themselves marked only once the form was sent
        List<VirtualServerForm.Problem> checked = form.check(creating, portsOf(all, creating ? null : form.name()),
                all.transports());
        return previewData(formPage.instance(), form, creating ? null : before, creating ? null
                : nasClients.of(form.name()), checked, defaultHost).data("f", form)
                .data("pickers", CertificatePickers.of(form, certificates.page(), form.name()))
                .data("ports", form.shown(takenPorts(all)))
                .data("transports", all.transports())
                .data("summary", summary)
                .data("creating", creating)
                .data("name", form.name())
                .data("version", version)
                .data("problems", byField)
                .data("problem", general.isEmpty() ? null : general.toString())
                .data("confirm", confirm)
                .data("needsCode", acting.needsCode())
                .data("hadCatchAll", before.containsKey("catch-all.address"))
                .data("defaultHost", defaultHost)
                .data("defaultLoopback", VirtualServerLookup.loopback(defaultHost))
                .data("hostLoopback", form.host().isEmpty() ? null : VirtualServerLookup.loopback(form.host()))
                .data("v", null);
    }

    /** The address default listens on, which a virtual server without its own takes; {@code null} when unknown. */
    private static String defaultHost(VirtualServers.Reading all) {
        return all.ok()
                ? all.servers().stream().filter(VirtualServers.VirtualServer::isDefault).map(VirtualServers.VirtualServer::host)
                        .findFirst().orElse(null)
                : null;
    }

    /** The ports the other virtual servers use, {@code 21813/udp} → their name; {@code except} left out (Edit's own). */
    private static Map<String, String> portsOf(VirtualServers.Reading all, String except) {
        Map<String, String> out = new java.util.HashMap<>();
        if (all.ok()) {
            for (VirtualServers.VirtualServer v : all.servers()) {
                if (!v.name().equals(except)) {
                    v.ports().forEach(p -> out.put(p.port() + "/" + (p.tcp() ? "tcp" : "udp"), v.name()));
                }
            }
        }
        return out;
    }

    private static Set<Integer> takenPorts(VirtualServers.Reading all) {
        Set<Integer> taken = new HashSet<>();
        if (all.ok()) {
            all.servers().forEach(v -> v.ports().forEach(p -> taken.add(p.port())));
        }
        return taken;
    }
}
