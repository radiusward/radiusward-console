/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settingspage;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.ViewerZone;
import io.radiusward.console.WebAddress;
import io.radiusward.console.common.Roles;
import io.radiusward.console.mail.Mail;
import io.radiusward.console.mail.MailMessage;
import io.radiusward.console.mail.MailSender;
import io.radiusward.console.mail.MailServer;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.Acting;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.settings.SettingDef;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.radiusward.console.settings.SettingsService;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Settings page (ST1: sign-in and security, the mail server). One form: every value checked, changes that weaken
 * security confirmed with the password first, a save from an outdated page refused. Values fixed by the configuration
 * are shown read-only; secrets only as "set".
 */
@Path("/settings")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class SettingsResource {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    /** The short names the template uses for each setting. */
    static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("idle", SettingsRegistry.IDLE), Map.entry("maxAge", SettingsRegistry.MAX_AGE),
            Map.entry("codes", SettingsRegistry.CODES_FOR), Map.entry("minLength", SettingsRegistry.MIN_LENGTH),
            Map.entry("bcrypt", SettingsRegistry.BCRYPT), Map.entry("lockFor", SettingsRegistry.LOCK_FOR),
            Map.entry("lockAfter", SettingsRegistry.LOCK_AFTER), Map.entry("reset", SettingsRegistry.RESET),
            Map.entry("resetRoles", SettingsRegistry.RESET_ROLES), Map.entry("resetValid", SettingsRegistry.RESET_VALID),
            Map.entry("mailHost", SettingsRegistry.MAIL_HOST), Map.entry("mailPort", SettingsRegistry.MAIL_PORT),
            Map.entry("mailSecurity", SettingsRegistry.MAIL_SECURITY), Map.entry("mailUser", SettingsRegistry.MAIL_USER),
            Map.entry("mailPassword", SettingsRegistry.MAIL_PASSWORD), Map.entry("mailFrom", SettingsRegistry.MAIL_FROM),
            Map.entry("publicUrl", SettingsRegistry.PUBLIC_URL), Map.entry("auditKeep", SettingsRegistry.AUDIT_KEEP),
            Map.entry("sso", SettingsRegistry.SSO), Map.entry("ssoLabel", SettingsRegistry.SSO_LABEL),
            Map.entry("ssoIssuer", SettingsRegistry.SSO_ISSUER), Map.entry("ssoClient", SettingsRegistry.SSO_CLIENT),
            Map.entry("ssoSecret", SettingsRegistry.SSO_SECRET), Map.entry("ssoClaim", SettingsRegistry.SSO_ROLES_CLAIM),
            Map.entry("ssoAdmin", SettingsRegistry.SSO_ADMIN), Map.entry("ssoOperator", SettingsRegistry.SSO_OPERATOR),
            Map.entry("ssoViewer", SettingsRegistry.SSO_VIEWER), Map.entry("ssoPasswords", SettingsRegistry.SSO_PASSWORDS));

    /**
     * One setting as the page shows it.
     *
     * @param value the typed value after a refused save, else the one that applies
     * @param note "set by the configuration (X)", "saved by ada · 14 Dec", or empty
     */
    /**
     * @param typedSecret a secret typed on the page that came back unsaved (a confirm step, a wrong field): kept in its
     *     password field so it is not lost; otherwise empty. Never a saved secret.
     */
    public record Field(String key, String value, boolean fixed, String note, String problem, String defaultValue, String savedBy,
            String typedSecret, boolean resettable) {

        /** For role lists: whether {@code role} is in the value. */
        public boolean has(String role) {
            return SettingDef.roles(value).contains(role);
        }

        public boolean on() {
            return "true".equals(value);
        }
    }

    public record Confirm(List<SettingsService.Change> changes, boolean needCode, String error) {}

    /**
     * A module on the Modules card.
     *
     * @param now whether it runs now; {@code after} whether it runs after a restart (the setting)
     */
    public record ModuleRow(String label, String key, boolean switchable, boolean now, boolean after, boolean fixed, String note) {

        public boolean pending() {
            return now != after;
        }
    }

    @Inject
    @Location("settings")
    Template page;

    @Inject
    Settings settings;

    @Inject
    SettingsService service;

    @Inject
    SecurityIdentity identity;

    @Inject
    Acting acting;

    @Inject
    ConsoleUsers users;

    @Inject
    MailSender mail;

    @Inject
    ViewerZone viewer;

    @Inject
    io.radiusward.console.common.ConsoleModules consoleModules;

    @Inject
    @io.quarkus.arc.All
    List<io.radiusward.console.common.ConsoleModule> installed;

    @Context
    HttpServerRequest request;

    /** This page's scheme and host, as the browser reached it (behind a proxy: its forwarded address). */
    private String origin() {
        try {
            java.net.URI u = java.net.URI.create(request.absoluteURI());
            return u.getScheme() + "://" + u.getRawAuthority();
        } catch (RuntimeException e) {
            return "https://<the console's address>";
        }
    }

    @Inject
    io.radiusward.console.sso.SsoConfig ssoConfig;

    @GET
    public TemplateInstance show(@QueryParam("saved") String saved, @QueryParam("restart") String restart) {
        String applies = restart == null ? "; it applies now, on every console within seconds."
                : saved.equals("1") ? "; it applies after a restart of the console." : ". Module changes apply after a restart of the console; the others now, on every console within seconds.";
        String notice = saved == null ? null
                : saved.equals("0") ? "Nothing changed." : "Saved " + saved + (saved.equals("1") ? " change" : " changes") + applies;
        return render(null, Map.of(), notice, null, null, settings.version());
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object save(MultivaluedMap<String, String> form) {
        Instant now = Instant.now();
        Map<String, String> typed = typed(form);
        long version = parseVersion(form.getFirst("version"));
        Operators.Actor actor = acting.actor();
        Acting.Confirmation you = acting.confirmUnlessRecent(form.getFirst("confirmPassword"), form.getFirst("confirmCode"),
                "save settings that weaken the console");
        if (you.problem() != null) {
            SettingsService.Outcome again = service.save(typed, version, false, actor.name(), actor.address(), now);
            List<SettingsService.Change> weakening = again instanceof SettingsService.Outcome.ConfirmFirst c ? c.weakening() : List.of();
            return render(typed, Map.of(), null, new Confirm(weakening, acting.needsCode(), you.problem()), null, version);
        }
        return switch (service.save(typed, version, you.ok(), actor.name(), actor.address(), now)) {
            case SettingsService.Outcome.Saved s -> Response.seeOther(URI.create("/settings?saved=" + s.changes().size()
                    + (s.changes().stream().anyMatch(c -> settings.def(c.key()).map(SettingDef::restart).orElse(false)) ? "&restart=1" : ""))).build();
            case SettingsService.Outcome.Unchanged u -> Response.seeOther(URI.create("/settings?saved=0")).build();
            case SettingsService.Outcome.Invalid i -> Response.status(Response.Status.BAD_REQUEST)
                    .entity(render(typed, i.problems(), null, null, null, version)).build();
            case SettingsService.Outcome.ConfirmFirst c -> render(typed, Map.of(), null,
                    new Confirm(c.weakening(), acting.needsCode(), null), null, version);
            case SettingsService.Outcome.Conflict c -> Response.status(Response.Status.CONFLICT).entity(render(typed, Map.of(),
                    "Another admin saved Settings while you were editing. Your values are kept below: check them against the"
                            + " current ones and save again.", null, null, settings.version())).build();
        };
    }

    @Inject
    Connections connections;

    @Inject
    @Location("settings-connections")
    Template connectionsTemplate;

    /** The Connections card's checks, loaded after the page so one that does not answer never holds the page up. */
    @GET
    @Path("connections")
    public TemplateInstance connections() {
        return connectionsTemplate.data("checks", connections.checkAll())
                .data("checkedAt", java.time.ZonedDateTime.now(viewer.zone()).format(DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH)));
    }

    /** Sends a test mail with the mail server as typed (maybe unsaved), to the admin's own address or the one given. */
    @POST
    @Path("mail-test")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance mailTest(MultivaluedMap<String, String> form) {
        Map<String, String> typed = typed(form);
        Operators.Actor actor = acting.actor();
        String to = form.getFirst("testTo");
        if (to == null || to.isBlank()) {
            to = users.email(actor.name()).orElse("");
        }
        String result;
        if (to.isBlank()) {
            result = "No address to send it to: you have none in My account; type one next to the button.";
        } else {
            MailServer server = typedServer(typed);
            result = !server.username().isBlank() && server.password().isEmpty()
                    && settings.secret(SettingsRegistry.MAIL_PASSWORD).isPresent()
                    ? "not sent: type the mail password too, the saved one goes only to the saved mail server"
                    : mail.test(server, new MailMessage(to.strip(), "radiusward console: test mail",
                    "This is a test from the radiusward console's Settings, sent by " + actor.name() + ".",
                    "<p>This is a test from the radiusward console's Settings, sent by " + actor.name() + ".</p>"));
            result = "To " + to.strip() + ": " + result;
        }
        return render(typed, Map.of(), null, null, result, parseVersion(form.getFirst("version")));
    }

    private MailServer typedServer(Map<String, String> typed) {
        MailServer saved = Mail.server(settings);
        String password = typed.getOrDefault(SettingsRegistry.MAIL_PASSWORD, "");
        int port;
        try {
            port = Integer.parseInt(typed.getOrDefault(SettingsRegistry.MAIL_PORT, String.valueOf(saved.port())).strip());
        } catch (NumberFormatException e) {
            port = saved.port();
        }
        String host = typed.getOrDefault(SettingsRegistry.MAIL_HOST, saved.host());
        String security = typed.getOrDefault(SettingsRegistry.MAIL_SECURITY, saved.security());
        // the saved password goes only where it goes already: not to another server, nor unencrypted, by a mere test
        boolean savedServer = host.strip().equalsIgnoreCase(saved.host().strip()) && port == saved.port()
                && security.equals(saved.security());
        return new MailServer(host, port, security, typed.getOrDefault(SettingsRegistry.MAIL_USER, saved.username()),
                password.isEmpty() && savedServer ? saved.password() : password, typed.getOrDefault(SettingsRegistry.MAIL_FROM, saved.from()));
    }

    /** The registered settings in the form: role lists from their checkboxes (none ticked: none), switches on/off. */
    Map<String, String> typed(MultivaluedMap<String, String> form) {
        Map<String, String> typed = new LinkedHashMap<>();
        for (SettingDef def : settings.defs().values()) {
            List<String> values = form.get(def.key());
            boolean onPage = values != null || "1".equals(form.getFirst("present." + def.key()));
            if (!onPage) {
                continue;
            }
            switch (def.kind()) {
                case ROLES -> typed.put(def.key(), values == null ? "none" : String.join(",", values));
                case BOOL -> typed.put(def.key(), values != null && values.contains("true") ? "true" : "false");
                default -> typed.put(def.key(), values == null || values.isEmpty() ? "" : values.getLast());
            }
        }
        return typed;
    }

    private static long parseVersion(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException | NullPointerException e) {
            return -1;
        }
    }


    private TemplateInstance render(Map<String, String> typed, Map<String, String> problems, String notice, Confirm confirm,
            String testResult, long version) {
        Map<String, Field> fields = new HashMap<>();
        for (Map.Entry<String, String> n : NAMES.entrySet()) {
            Settings.Effective e = settings.effective(n.getValue());
            boolean fixed = e.layer() == Settings.Layer.FIXED;
            String value = typed != null && typed.containsKey(n.getValue()) && !fixed
                    && e.def().kind() != SettingDef.Kind.SECRET ? typed.get(n.getValue()) : e.value();
            String label = io.radiusward.console.settings.SettingsLabels.label(n.getValue());
            String note = switch (e.layer()) {
                case FIXED -> label + ": set by the configuration (" + e.fixedBy() + "), so it can't be changed here";
                case SAVED -> e.def().kind() == SettingDef.Kind.SECRET || e.defaultValue() == null || e.defaultValue().isEmpty()
                        ? "" : label + ": default " + SettingsService.shown(e.def(), e.defaultValue());
                case DEFAULT -> "";
            };
            String savedBy = e.layer() == Settings.Layer.SAVED
                    ? "saved by " + e.savedBy() + " · " + e.savedAt().atZone(viewer.zone()).format(DAY) : "";
            String typedSecret = e.def().kind() == SettingDef.Kind.SECRET && typed != null && !fixed
                    ? typed.getOrDefault(n.getValue(), "") : "";
            boolean resettable = e.layer() == Settings.Layer.SAVED && e.def().kind() != SettingDef.Kind.SECRET
                    && !SettingsService.same(e.def(), e.value(), e.defaultValue());
            fields.put(n.getKey(), new Field(n.getValue(), value == null ? "" : value, fixed, note, problems.get(n.getValue()),
                    e.defaultValue(), savedBy, typedSecret, resettable));
        }
        java.util.Set<String> running = new java.util.HashSet<>();
        consoleModules.enabled().forEach(m -> running.add(m.id()));
        List<ModuleRow> modules = installed.stream()
                .sorted(java.util.Comparator.comparingInt(io.radiusward.console.common.ConsoleModule::order))
                .map(m -> {
                    String key = SettingsRegistry.MODULE_PREFIX + m.id() + SettingsRegistry.MODULE_SUFFIX;
                    if (!m.switchable()) {
                        return new ModuleRow(m.label(), key, false, true, true, false, "always on: a core page");
                    }
                    Settings.Effective e = settings.effective(key);
                    boolean after = typed != null && typed.containsKey(key) && e.layer() != Settings.Layer.FIXED
                            ? "true".equals(typed.get(key)) : settings.bool(key);
                    String note = e.layer() == Settings.Layer.FIXED ? "set by the configuration (" + e.fixedBy() + ")" : "";
                    return new ModuleRow(m.label(), key, true, running.contains(m.id()), after, e.layer() == Settings.Layer.FIXED, note);
                })
                .toList();
        String base = WebAddress.withoutEndSlashes(settings.text(SettingsRegistry.PUBLIC_URL).strip());
        String mailStatus = mail.lastResult().map(r -> (r.ok() ? "last mail sent " : "last mail failed ")
                + r.at().atZone(viewer.zone()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH))).orElse("");
        boolean mailOk = mail.lastResult().map(MailSender.Status::ok).orElse(true);
        String mailWhy = mail.lastResult().map(MailSender.Status::message).orElse("");
        TemplateInstance t = page.data("version", version).data("modules", modules)
                .data("mailStatus", mailStatus).data("mailOk", mailOk).data("mailWhy", mailWhy)
                .data("ssoTested", ssoConfig.tested()).data("ssoConfigured", ssoConfig.configured())
                .data("ssoRedirect", (base.isEmpty() ? origin() : base) + io.radiusward.console.sso.SsoTenants.SIGN_IN)
                .data("ssoRedirectGuessed", base.isEmpty()).data("notice", notice).data("confirm", confirm)
                .data("testResult", testResult).data("problems", !problems.isEmpty())
                .data("myEmail", users.email(identity.getPrincipal().getName()).orElse(""));
        for (Map.Entry<String, Field> f : fields.entrySet()) {
            t = t.data(f.getKey(), f.getValue());
        }
        return t;
    }
}
