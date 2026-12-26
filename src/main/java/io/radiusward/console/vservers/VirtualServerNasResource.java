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
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The NAS clients of a virtual server: add with its secrets once, edit, delete, and what goes on the device. */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerNasResource {

    /** The vendor profiles the Add form offers; another one an entry has stays selectable. */
    static final List<String> VENDORS =
            List.of("cisco", "aruba", "juniper", "mikrotik", "huawei", "ruckus", "meraki", "ubiquiti");

    @Inject
    ShownOnce shownOnce;

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Context
    HttpServerRequest request;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    @Location("vserver-nas-form")
    Template nasFormPage;

    @Inject
    @Location("vserver-nas-device")
    Template nasDevicePart;

    @Inject
    @Location("vserver-nas-added")
    Template nasAddedPage;

    @Inject
    @Location("vserver-nas-delete")
    Template nasDeletePage;

    @Inject
    @Location("vserver-nas-changes")
    Template nasChangesPart;

    @GET
    @Path("{name}/nas/new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasNew(@PathParam("name") String name, @QueryParam("address") String address,
            @QueryParam("entry") String entry) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClientForm form = address == null && entry == null ? NasClientForm.fresh()
                : NasClientForm.prefilled(entry, address); // "+ Add as NAS client" of an unknown sender
        return nasForm(v, form, true, null, List.of(), null);
    }

    @POST
    @Path("{name}/nas/new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasCreate(@PathParam("name") String name, @BeanParam NasFields f) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClientForm form = f.form(null);
        NasClientForm.Offer offer = NasClientForm.Offer.of(v);
        List<VirtualServerForm.Problem> problems = form.check(true, offer);
        if (!problems.isEmpty()) {
            return nasForm(v, form, true, null, problems, null);
        }
        NasClients.Outcome o = nasClients.create(acting.actor(), name, form, offer);
        if (!o.ok()) {
            return nasForm(v, form, true, null, whoHasIt(o.problems(), v.name(), form, null), o.message());
        }
        shownOnce.keep(lookup.session(), "nas/" + form.name(), o.secrets(), Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/nas/" + form.name() + "/added" + fromQuery())).build();
    }

    /** The servers' "duplicate address", with who has it: "10.0.9.92 is already the address of rv-e2e-sw". */
    private List<VirtualServerForm.Problem> whoHasIt(List<VirtualServerForm.Problem> problems, String vs,
            NasClientForm form, String self) {
        if (problems.stream().noneMatch(p -> p.message().contains("duplicate address"))) {
            return problems;
        }
        NasClients.Listing l = nasClients.of(vs);
        String holder = l == null || !l.ok() ? null : l.entries().stream()
                .filter(x -> !x.name().equals(self) && x.address().equalsIgnoreCase(form.address().strip()))
                .map(NasClients.Entry::name).findFirst().orElse(null);
        return problems.stream().map(p -> !p.message().contains("duplicate address") ? p
                : new VirtualServerForm.Problem(p.field(), holder == null
                        ? form.address().strip() + " is already the address of another NAS client of " + vs
                        : form.address().strip() + " is already the address of " + holder + ", a NAS client of " + vs
                                + ": a device has one entry"))
                .toList();
    }

    /** Edit NAS client: what saving would change, as the form stands; refreshed while it is filled in. */
    @POST
    @Path("{name}/nas/{entry}/changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance nasChangesPart(@PathParam("name") String name, @PathParam("entry") String entry,
            @BeanParam NasFields f) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        return nasChangesPart.data("nasChanges", nasChanges(e, f.form(entry), NasClientForm.Offer.of(v)));
    }

    /**
     * What a save does to the secrets the client has now, in words ({@code replace the shared secret}, {@code remove
     * the TACACS+ key}): either cuts the device off, so either asks for the password. A first secret does not.
     */
    static List<String> securedSecrets(NasClients.Entry e, NasClientForm form, NasClientForm.Offer offer) {
        List<String> out = new java.util.ArrayList<>();
        form.generate(false, e.secrets(), offer).stream().filter(e.secrets()::contains)
                .forEach(k -> out.add("replace the " + (k.equals("tacacs.key") ? "TACACS+ key" : "shared secret")));
        form.drop(e.secrets(), offer)
                .forEach(k -> out.add("remove the " + (k.equals("tacacs.key") ? "TACACS+ key" : "shared secret")));
        return out;
    }

    /** The same comparison the audit log records after saving: each setting from what to what, and its secrets. */
    static List<AuthChanges.Change> nasChanges(NasClients.Entry e, NasClientForm form, NasClientForm.Offer offer) {
        List<AuthChanges.Change> out = new java.util.ArrayList<>();
        Map<String, String> after = form.settings(e.settings(), e.virtualServer());
        NasClients.readableChanges(e.settings(), after).forEach((what, change) -> out.add(switch (change) {
            case "added" -> new AuthChanges.Change("added", what);
            case "removed" -> new AuthChanges.Change("removed", what);
            default -> new AuthChanges.Change("changed", what + ": " + change);
        }));
        for (String k : form.generate(false, e.secrets(), offer)) {
            out.add(new AuthChanges.Change(e.secrets().contains(k) ? "changed" : "added", VirtualServerForm.words(k)
                    + (e.secrets().contains(k) ? ": a new one, shown once" : ", shown once")));
        }
        for (String k : form.drop(e.secrets(), offer)) {
            out.add(new AuthChanges.Change("removed", VirtualServerForm.words(k)));
        }
        if (!securedSecrets(e, form, offer).isEmpty()) {
            out.add(new AuthChanges.Change("asks", "saving asks for your password: a secret the device uses is replaced"
                    + " or removed, and the device is cut off until it is set up again"));
        }
        return out;
    }

    /** The device's configuration for the form as it is now: the Add and Edit pages ask again on every change. */
    @POST
    @Path("{name}/nas/device")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance nasDevice(@PathParam("name") String name, @BeanParam NasFields f,
            @FormParam("editing") String editing) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClientForm form = f.form(null);
        boolean edit = editing != null && !editing.isEmpty();
        java.util.Set<String> has = !edit ? java.util.Set.of() : nasClients.of(name).entries().stream()
                .filter(x -> x.name().equals(form.name())).findFirst().map(NasClients.Entry::secrets)
                .orElse(java.util.Set.of()); // a secret it gets for the first time is made on saving
        return nasDevicePart.data("f", form).data("editing", edit).data("hadSecrets", !has.isEmpty())
                .data("removesSecret", edit && !form.drop(has, NasClientForm.Offer.of(v)).isEmpty())
                .data("deviceSnippet", DeviceSnippet.of(v, form, Map.of(), edit, has));
    }

    /** After Add (or a new secret): the secrets this once, and what to set on the device. */
    @GET
    @Path("{name}/nas/{entry}/added")
    @RolesAllowed(Roles.ADMIN)
    public Response nasAdded(@PathParam("name") String name, @PathParam("entry") String entry,
            @QueryParam("changed") String changed) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClients.Entry e = entry(name, entry);
        Map<String, String> secrets = shownOnce.take(lookup.session(), "nas/" + entry, Instant.now());
        TemplateInstance page = nasAddedPage.data("name", name)
                // after an edit: "secret" a new one replaced the old, "first" one it had none of; else a new client
                .data("changed", "secret".equals(changed) || "first".equals(changed) ? changed : null)
                .data("back", nasBack(name))
                .data("navSection", fromNas() ? "/nas" : "")
                .data("v", v)
                .data("e", e)
                .data("secret", secrets.get("secret"))
                .data("tacacsKey", secrets.get("tacacs.key"))
                .data("hasSecrets", !e.secrets().isEmpty())
                .data("deviceSnippet", DeviceSnippet.of(v, NasClientForm.of(e.name(), e.settings(), e.secrets()), secrets))
                .data("shown", !secrets.isEmpty());
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("{name}/nas/{entry}/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasEditForm(@PathParam("name") String name, @PathParam("entry") String entry) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        return nasForm(v, NasClientForm.of(entry, e.settings(), e.secrets()), false, e, List.of(), null);
    }

    @POST
    @Path("{name}/nas/{entry}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasEdit(
            @PathParam("name") String name,
            @PathParam("entry") String entry,
            @BeanParam NasFields f,
            @FormParam("version") long version,
            @FormParam("confirmPassword") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        NasClientForm form = f.form(entry);
        NasClientForm.Offer offer = NasClientForm.Offer.of(v);
        List<VirtualServerForm.Problem> problems = form.check(false, offer);
        if (!problems.isEmpty()) {
            return nasForm(v, form, false, e, problems, null);
        }
        if (e.version() != version) {
            return nasForm(v, form, false, e, List.of(), "Someone changed " + entry + " while you were editing it."
                    + " Your changes are below and were not saved: open it again to see theirs.");
        }
        if (nasChanges(e, form, offer).isEmpty()) { // nothing to send, nothing to record
            return Response.seeOther(URI.create(fromNas() ? "/nas?selected=" + entry + "&vs=" + name + "&unchanged="
                    + entry : "/vservers/" + name + "/nas?unchanged=" + entry)).build();
        }
        // replacing or removing a secret it has cuts the device off: the password every time, as Delete
        List<String> replaced = securedSecrets(e, form, offer);
        Operators.Actor actor = acting.actor();
        if (!replaced.isEmpty()) {
            Acting.Confirmation you = acting.confirm(password, code, String.join(" and ", replaced)
                    + " of NAS client " + entry + " of virtual server " + name);
            if (!you.ok()) {
                return nasForm(v, form, false, e, VirtualServerLookup.wrong("confirmPassword", you), null).data("confirm", true);
            }
        }
        NasClients.Outcome o = nasClients.replace(actor, e, form, offer);
        if (!o.ok()) {
            return nasForm(v, form, false, e, whoHasIt(o.problems(), v.name(), form, e.name()), o.message());
        }
        if (!o.secrets().isEmpty()) {
            shownOnce.keep(lookup.session(), "nas/" + entry, o.secrets(), Instant.now());
            // a first secret is not a replacement: no "the old one stopped working"
            String changed = o.secrets().keySet().stream().anyMatch(e.secrets()::contains) ? "secret" : "first";
            return Response.seeOther(URI.create("/vservers/" + name + "/nas/" + entry + "/added"
                    + (fromQuery().isEmpty() ? "?changed=" + changed : fromQuery() + "&changed=" + changed))).build();
        }
        return Response.seeOther(URI.create(fromNas() ? "/nas?selected=" + entry + "&vs=" + name + "&done=" + entry
                : "/vservers/" + name + "/nas?done=" + entry)).build();
    }

    @GET
    @Path("{name}/nas/{entry}/delete")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasDeleteForm(@PathParam("name") String name, @PathParam("entry") String entry) {
        lookup.existing(name);
        return nasDeletePage(name, editableEntry(name, entry), null);
    }

    @POST
    @Path("{name}/nas/{entry}/delete")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasDelete(
            @PathParam("name") String name,
            @PathParam("entry") String entry,
            @FormParam("version") long version,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        lookup.existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        Acting.Confirmation you = acting.confirm(password, code, "delete NAS client " + entry + " of virtual server " + name);
        if (!you.ok()) {
            return nasDeletePage(name, e, you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        if (e.version() != version) {
            return nasDeletePage(name, e, "Someone changed " + entry + " meanwhile: check it again before deleting.");
        }
        NasClients.Outcome o = nasClients.delete(actor, e);
        if (!o.ok()) {
            return nasDeletePage(name, e, o.message());
        }
        return Response.seeOther(URI.create(fromNas() ? "/nas?vs=" + name + "&deleted=" + entry
                : "/vservers/" + name + "/nas?deleted=" + entry)).build();
    }

    private TemplateInstance nasDeletePage(String name, NasClients.Entry e, String problem) {
        return nasDeletePage.data("name", name)
                .data("back", nasBack(name))
                .data("fromQuery", fromQuery())
                .data("navSection", fromNas() ? "/nas" : "")
                .data("e", e)
                .data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    /** Whether a NAS page was opened from the NAS clients page ({@code ?from=nas}): it stays there, and returns. */
    private boolean fromNas() {
        return "nas".equals(request.getParam("from"));
    }

    /** Where a NAS page's Cancel and end lead: the NAS clients page it came from, or the virtual server's tab. */
    private String nasBack(String name) {
        return fromNas() ? "/nas?vs=" + name : "/vservers/" + name + "/nas";
    }

    private String fromQuery() {
        return fromNas() ? "?from=nas" : "";
    }

    private TemplateInstance nasForm(VirtualServers.VirtualServer v, NasClientForm form, boolean creating,
            NasClients.Entry e, List<VirtualServerForm.Problem> problems, String message) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        return nasFormPage.data("confirm", false)
                .data("needsCode", acting.needsCode())
                .data("nasChanges", creating || e == null ? List.of()
                        : nasChanges(e, form, NasClientForm.Offer.of(v)))
                .data("name", v.name())
                .data("catchAllRange", v.catchAll() ? v.settings().get("catch-all.address") : null)
                .data("editing", !creating)
                .data("back", nasBack(v.name()))
                .data("fromQuery", fromQuery())
                .data("navSection", fromNas() ? "/nas" : "")
                .data("loopbackHost", VirtualServerLookup.loopback(v.host()))
                .data("offer", NasClientForm.Offer.of(v))
                .data("vendors", VENDORS)
                .data("ports", Snippets.ports(v))
                .data("radsecCas", v.port("radsec").or(() -> v.port("dtls")).map(VirtualServers.Port::trustedCasText)
                        .orElse(""))
                .data("tacacsCas", v.port("tacacs-tls").map(VirtualServers.Port::trustedCasText).orElse(""))
                .data("deviceSnippet", DeviceSnippet.of(v, form, Map.of(), !creating,
                        e == null ? java.util.Set.of() : e.secrets()))
                .data("hadSecrets", e != null && !e.secrets().isEmpty())
                .data("removesSecret", e != null && !form.drop(e.secrets(), NasClientForm.Offer.of(v)).isEmpty())
                .data("canNewSecret", form.usesSharedSecret(NasClientForm.Offer.of(v)))
                .data("v", v)
                .data("f", form)
                .data("e", e)
                .data("creating", creating)
                .data("problems", byField)
                .data("problem", general.isEmpty() ? null : general.toString());
    }

    /** The NAS form's fields, as posted. */
    public static class NasFields {
        @FormParam("entry")
        String name;

        @FormParam("address")
        String address;

        @FormParam("vendor")
        String vendor;

        @FormParam("tacacs")
        String tacacs;

        @FormParam("radsec")
        String radsec;

        @FormParam("radsecIdentity")
        String radsecIdentity;

        @FormParam("dtls")
        String dtls;

        @FormParam("dtlsIdentity")
        String dtlsIdentity;

        @FormParam("tcp")
        String tcp;

        @FormParam("tacacsIdentity")
        String tacacsIdentity;

        @FormParam("udp")
        String udp;

        @FormParam("accessMessageAuthenticator")
        String accessMessageAuthenticator;

        @FormParam("messageAuthenticator")
        String messageAuthenticator;

        @FormParam("identity")
        String identity;

        @FormParam("idleTimeout")
        String idleTimeout;

        @FormParam("newSecret")
        String newSecret;

        @FormParam("newKey")
        String newKey;

        NasClientForm form(String fixedName) {
            return new NasClientForm(fixedName != null ? fixedName : name, address, vendor, tacacs,
                    radsec != null && !radsec.isEmpty(), radsecIdentity, dtls != null && !dtls.isEmpty(), dtlsIdentity,
                    tcp != null && !tcp.isEmpty(), tacacsIdentity, udp != null && !udp.isEmpty(), accessMessageAuthenticator,
                    messageAuthenticator, identity, idleTimeout, newSecret != null && !newSecret.isEmpty(),
                    newKey != null && !newKey.isEmpty());
        }
    }

    /** Entry {@code entry} of virtual server {@code name}; 404 for none, or another virtual server's. */
    private NasClients.Entry entry(String name, String entry) {
        if (!NasClientForm.NAME.matcher(entry).matches()) {
            throw new NotFoundException();
        }
        NasClients.Entry e = nasClients.one(entry).orElseThrow(NotFoundException::new);
        if (!e.virtualServer().equals(name)) {
            throw new NotFoundException();
        }
        return e;
    }

    /** An entry the console may change: one of the configuration database. */
    private NasClients.Entry editableEntry(String name, String entry) {
        NasClients.Entry e = entry(name, entry);
        if (!e.fromDatabase()) {
            throw new NotFoundException(); // the file's and the catch-all are changed where they live
        }
        return e;
    }
}
