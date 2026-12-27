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
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A virtual server's authentication settings: Edit with what changes, the check of a store, and a login test. */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerAuthResource {

    @Inject
    VirtualServers servers;

    @Inject
    Certificates certificates;

    @Inject
    VirtualServerWrites writes;

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Inject
    Realms realms;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    VirtualServerTabs tabs;

    @Inject
    @Location("vserver-auth-form")
    Template authFormPage;

    @Inject
    @Location("vserver-auth-changes")
    Template authChangesPart;

    @Inject
    @Location("vserver-store-check")
    Template storeCheckPart;

    @Inject
    @Location("vserver-login-test")
    Template loginTestPage;

    /**
     * The settings that going back to default's removes, in words: a pool's keys as "IP pool vpn", the others as the
     * forms call them, each once.
     */
    static List<String> removedInWords(java.util.Collection<String> keys) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String k : keys) {
            java.util.regex.Matcher pool = java.util.regex.Pattern.compile("auth\\.pool\\.([^.]+)\\..*").matcher(k);
            if (pool.matches() && !k.startsWith("auth.pool.sql.") && !k.equals("auth.pool.sessions")) {
                out.add("its IP pool " + pool.group(1));
            } else if (!k.equals("auth.pools")) {
                out.add(VirtualServerForm.words(k));
            }
        }
        return List.copyOf(out);
    }

    /** What saving "Who may log in" would change, as the form stands: refreshed while it is filled in. */
    @POST
    @Path("{name}/auth/changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance authChanges(@PathParam("name") String name,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        return authChangesPart.data("changes", changes(v, authFormOf(f)));
    }

    private List<AuthChanges.Change> changes(VirtualServers.VirtualServer v, AuthForm form) {
        Map<String, String> use = new java.util.HashMap<>(); // its pools' use, in the words the Delete page has
        List<String> pools = LimitsForm.names(v.settings().get("auth.pools"));
        if (!pools.isEmpty()) {
            for (Realms.PoolRow p : realms.page().pools()) {
                if (pools.contains(p.name()) && p.inUse() != null) {
                    use.put(p.name(), io.radiusward.console.Numbers.grouped(p.inUse()) + " of "
                            + io.radiusward.console.Numbers.grouped(p.size()) + " in use");
                }
            }
        }
        List<AuthChanges.Change> out = new java.util.ArrayList<>(
                AuthChanges.of(v.settings(), java.util.Set.copyOf(v.secretNames()), form, use));
        // another CA behind the EAP certificate: devices ask their users or refuse, as Renew warns
        String was = v.settings().getOrDefault("auth.eap.tls.certificate", "");
        String now = form.eapCertificate() == null ? "" : form.eapCertificate().strip();
        if (form.own() && !was.isEmpty() && !now.isEmpty() && !was.equals(now)) {
            VirtualServers.Reading every = servers.all();
            Certificates.Page certs = certificates.page(every.ok() ? every.servers() : List.of());
            String from = issuerOf(certs, was);
            String to = issuerOf(certs, now);
            if (from != null && to != null && !from.equals(to)) {
                out.add(new AuthChanges.Change("warning", "the EAP certificate is from another CA, " + from + " → "
                        + to + ": phones and laptops ask their users whether to trust it, or refuse, until their"
                        + " profiles trust " + to));
            }
        }
        return out;
    }

    /** The CA that signed certificate {@code setting} (a file's path, or {@code db:<name>}); null when not known. */
    private static String issuerOf(Certificates.Page certs, String setting) {
        if (!certs.ok()) {
            return null;
        }
        return certs.certificates().stream().filter(r -> r.key().equals(setting) && r.leaf() != null).findFirst()
                .map(r -> r.leaf().issuerCn()).orElse(null);
    }

    @GET
    @Path("{name}/auth/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance authForm(@PathParam("name") String name, @QueryParam("own") String own) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        AuthForm form = AuthForm.of(v.settings(), java.util.Set.copyOf(v.secretNames()));
        boolean fresh = "true".equals(own) && !form.own();
        if (fresh) { // "use settings of its own": from default's, as the servers report them
            VirtualServers.Reading d = servers.one("default");
            form = form.startingOwn(d.ok() ? d.servers().getFirst().auth() : null);
        }
        return authPage(v, form, List.of(), null, false).data("fresh", fresh);
    }

    @POST
    @Path("{name}/auth/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object authSave(@PathParam("name") String name, jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        AuthForm form = authFormOf(f).withDefaults(certificates.page());
        long version = Long.parseLong(f.getFirst("version") == null ? "-1" : f.getFirst("version"));
        if ("add".equals(f.getFirst("action"))) { // one more store row, nothing saved
            List<AuthForm.Store> more = new java.util.ArrayList<>(form.stores());
            more.add(new AuthForm.Store("", "file", "", "", "", "", "", "", "", false, false, false));
            return authPage(v, new AuthForm(form.own(), more, form.eapMethods(), form.eapCertificate(), form.eapKey(),
                    form.eapCa(), form.totpMode(), form.totpDigits(), form.rejectDelay(), form.eapRevocation()), List.of(),
                    null, false);
        }
        List<VirtualServerForm.Problem> problems = form.check();
        if (!problems.isEmpty()) {
            return authPage(v, form, problems, null, false);
        }
        if (v.version() != version) {
            return authPage(v, form, List.of(), VirtualServerLookup.conflict(name), false);
        }
        if (form.settings(v.settings()).equals(v.settings())
                && form.secrets(java.util.Set.copyOf(v.secretNames())).isEmpty()) { // nothing to send or record
            return Response.seeOther(URI.create("/vservers/" + name + "/auth?done=unchanged")).build();
        }
        // who may log in: always your password again
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                "change who may log in on virtual server " + name);
        if (!you.ok()) {
            return authPage(v, form, VirtualServerLookup.wrong("confirmPassword", you), null, true);
        }
        VirtualServerWrites.Outcome o = writes.replaceAuth(you.actor(), name, version, v.settings(),
                java.util.Set.copyOf(v.secretNames()), form);
        if (!o.ok()) {
            List<VirtualServerForm.Problem> mapped = o.problems().stream()
                    .map(p -> new VirtualServerForm.Problem(authField(form, p.field()), p.message()))
                    .toList();
            return authPage(v, form, mapped, o.conflict() ? VirtualServerLookup.conflict(name) : o.message(), false);
        }
        if (!o.written().applied()) { // stored, not in use: say so where the admin lands, with the servers' reason
            return tabs.tab(name, "auth", null).data("problem", "Stored, but the RADIUS servers did not apply it, so "
                    + name + " still decides with what it had: " + o.written().refused()
                    + ". Edit it again to correct this.");
        }
        return Response.seeOther(URI.create("/vservers/" + name + "/auth?done=auth")).build();
    }

    // ---- Test a login (V5g) ---------------------------------------------------------------------------------------

    @GET
    @Path("{name}/login-test")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance loginTestForm(@PathParam("name") String name, @QueryParam("user") String user,
            @QueryParam("nas") String nas, @QueryParam("calling") String calling, @QueryParam("called") String called,
            @QueryParam("back") String back) {
        // filled in from a login of the Login log ("Test this login"): where it connected too, which rules may read
        return loginTestPage(lookup.existing(name), user == null ? "" : user, nas == null ? "" : nas,
                called == null ? "" : called, calling == null ? "" : calling, null).data("back", back(back));
    }

    /** Where "back" leads from the login test: the Login log as it was left, and nowhere else. */
    static String back(String back) {
        return back != null && back.matches("/(logins|users)(\\?[A-Za-z0-9_.~%&=:+\\-]*)?") ? back : null;
    }

    @POST
    @Path("{name}/login-test")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance loginTest(@PathParam("name") String name, @FormParam("user") String user,
            @FormParam("password") String password, @FormParam("nas") String nas,
            @FormParam("calledStationId") String called, @FormParam("callingStationId") String calling,
            @FormParam("back") String back) {
        VirtualServers.VirtualServer v = lookup.existing(name);
        String u = user == null ? "" : user.trim();
        if (u.isEmpty()) {
            return loginTestPage(v, u, nas, called, calling,
                    new VirtualServerWrites.LoginResult("", "", List.of(), "Enter a user name."))
                    .data("back", back(back));
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        if (called != null && !called.isBlank()) {
            attributes.put("Called-Station-Id", called.trim());
        }
        if (calling != null && !calling.isBlank()) {
            attributes.put("Calling-Station-Id", calling.trim());
        }
        return loginTestPage(v, u, nas, called, calling, writes.testLogin(acting.actor(), name, u, password, nas, attributes))
                .data("back", back(back));
    }

    private TemplateInstance loginTestPage(VirtualServers.VirtualServer v, String user, String nas, String called,
            String calling, VirtualServerWrites.LoginResult result) {
        NasClients.Listing listing = nasClients.of(v.name());
        List<String> entries = listing != null && listing.ok()
                ? listing.entries().stream().map(NasClients.Entry::name).toList()
                : List.of();
        return loginTestPage.data("name", v.name())
                .data("v", v)
                .data("user", user == null ? "" : user)
                .data("nas", nas == null ? "" : nas)
                .data("called", called == null ? "" : called)
                .data("calling", calling == null ? "" : calling)
                .data("entries", entries)
                .data("result", result);
    }

    /** "Check it" next to store {@code store} (its row): the servers try it with the form's values as typed. */
    @POST
    @Path("{name}/auth/store-check")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance storeCheck(@PathParam("name") String name, @QueryParam("store") int index,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        lookup.editable(name);
        AuthForm form = authFormOf(f).withDefaults(certificates.page());
        if (index < 0 || index >= form.stores().size() || form.stores().get(index).blank()) {
            return storeCheckPart.data("check", new VirtualServerWrites.StoreCheck(false, 0, "Fill in the store first."));
        }
        AuthForm.Store store = form.stores().get(index);
        List<VirtualServerForm.Problem> problems = form.check().stream()
                .filter(p -> p.field().startsWith("store" + index + ".") && !p.field().endsWith(".password"))
                .toList();
        if (!problems.isEmpty()) {
            return storeCheckPart.data("check",
                    new VirtualServerWrites.StoreCheck(false, 0, "Not checked: " + problems.getFirst().message()));
        }
        return storeCheckPart.data("check", writes.checkStore(name, store));
    }

    /** The form as posted: {@code store<i>.<field>} rows, EAP methods ticked, the rest by name. */
    static AuthForm authFormOf(jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        List<AuthForm.Store> stores = new java.util.ArrayList<>();
        for (int i = 0; i < 20 && f.containsKey("store" + i + ".type"); i++) {
            String p = "store" + i + ".";
            stores.add(new AuthForm.Store(f.getFirst(p + "name"), f.getFirst(p + "type"), f.getFirst(p + "path"),
                    f.getFirst(p + "url"), f.getFirst(p + "user"), f.getFirst(p + "password"),
                    f.getFirst(p + "bindDn"), f.getFirst(p + "baseDn"), f.getFirst(p + "userFilter"),
                    f.containsKey(p + "chap"), f.containsKey(p + "mschap"), "true".equals(f.getFirst(p + "hasPassword"))));
        }
        List<String> eap = AuthForm.EAP.stream().filter(m -> f.containsKey("eap." + m)).toList();
        // the pickers (ADR 0076): a stored certificate by db:<name>, none, or a file by its path; older forms send paths
        String certificate = f.getFirst("eapCertificate");
        String key = f.getFirst("eapKey");
        if (f.containsKey("eapSource")) {
            String source = String.valueOf(f.getFirst("eapSource"));
            certificate = source.equals("file") ? f.getFirst("eapCertificateFile") : source;
            key = source.equals("file") ? key : "";
        }
        String ca = f.getFirst("eapCa");
        if (f.containsKey("eapCaSource")) {
            String source = String.valueOf(f.getFirst("eapCaSource"));
            ca = source.equals("file") ? f.getFirst("eapCaFile") : source;
        }
        return new AuthForm("own".equals(f.getFirst("settings")), stores, eap, certificate, key, ca,
                String.valueOf(f.getFirst("totpMode")),
                String.valueOf(f.getFirst("totpDigits")), String.valueOf(f.getFirst("rejectDelay")),
                new AuthForm.Revocation(f.getFirst("eapRevocation"), f.getFirst("eapOcspUrl"), f.getFirst("eapCrl"),
                        f.containsKey("eapSoftFail")));
    }

    /** The form field a server's refusal names: a store's setting → that store's row, else the section. */
    static String authField(AuthForm form, String setting) {
        if (setting.startsWith("auth.store.")) {
            String rest = setting.substring("auth.store.".length());
            for (int i = 0; i < form.stores().size(); i++) {
                String prefix = form.stores().get(i).name() + ".";
                if (rest.startsWith(prefix)) {
                    String key = rest.substring(prefix.length());
                    return "store" + i + "." + switch (key) {
                        case "bind.dn" -> "bindDn";
                        case "base.dn" -> "baseDn";
                        case "user.filter" -> "userFilter";
                        case "bind.password" -> "password";
                        default -> key;
                    };
                }
            }
        }
        if (setting.startsWith("secrets.auth.store.")) {
            return authField(form, setting.substring("secrets.".length()));
        }
        return setting.startsWith("auth.eap.tls.ca") ? "eapCa"
                : setting.startsWith("auth.eap.tls") ? "eapCertificate"
                : setting.startsWith("auth.eap") ? "eap"
                : "";
    }

    private TemplateInstance authPage(VirtualServers.VirtualServer v, AuthForm form,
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
        List<String> summary = new java.util.ArrayList<>();
        byField.forEach((field, why) -> summary.add(authLabel(form, field) + ": " + why));
        java.util.Set<String> others = new java.util.TreeSet<>();
        for (String k : v.settings().keySet()) { // its own auth.* this form does not show: kept, and named
            if (k.startsWith("auth.") && !k.equals("auth.port") && !AuthForm.shows(k, form)) {
                others.add(k);
            }
        }
        List<Map<String, String>> storeProblems = new java.util.ArrayList<>();
        for (int i = 0; i < form.stores().size(); i++) {
            Map<String, String> mine = new LinkedHashMap<>();
            String prefix = "store" + i + ".";
            byField.forEach((field, why) -> {
                if (field.startsWith(prefix)) {
                    mine.put(field.substring(prefix.length()), why);
                }
            });
            storeProblems.add(mine);
        }
        return authFormPage.data("eapPickers", CertificatePickers.eap(form, certificates.page(), v.name()))
                .data("changes", changes(v, form))
                .data("name", v.name())
                .data("storeProblems", storeProblems)
                .data("v", v)
                .data("f", form)
                .data("eapOptions", AuthForm.EAP)
                .data("delays", AuthForm.REJECT_DELAYS)
                .data("problems", byField)
                .data("summary", summary)
                .data("problem", general.isEmpty() ? null : general.toString())
                .data("confirm", confirm)
                .data("needsCode", acting.needsCode())
                .data("others", removedInWords(others))
                .data("fresh", false);
    }

    private static String authLabel(AuthForm form, String field) {
        if (field.startsWith("store")) {
            int dot = field.indexOf('.');
            int i = Integer.parseInt(field.substring(5, dot));
            String name = i < form.stores().size() && !form.stores().get(i).name().isEmpty()
                    ? form.stores().get(i).name() : "store " + (i + 1);
            String what = switch (field.substring(dot + 1)) {
                case "path" -> "users file";
                case "url" -> "URL";
                case "user" -> "database user";
                case "baseDn" -> "base DN";
                case "bindDn" -> "service account";
                default -> field.substring(dot + 1);
            };
            return "Store " + name + ", " + what;
        }
        return switch (field) {
            case "stores" -> "Identity stores";
            case "eap", "eapCertificate", "eapKey", "eapCa", "eapRevocation", "eapCrl" -> "EAP";
            case "confirmPassword" -> "Your password";
            default -> field;
        };
    }
}
