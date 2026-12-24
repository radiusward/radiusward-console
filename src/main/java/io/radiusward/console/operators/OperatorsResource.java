/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.Views;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.session.SessionMechanism;
import io.radiusward.console.session.SessionStore;
import io.vertx.core.http.HttpServerRequest;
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
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Operators tab: the list, one operator's panel, and every action on it. The rules live in {@link Operators};
 * this page turns its answers into views: done (a notice), refused (the reason), or "confirm your password first".
 * Answers are 200 with the message on the page, because htmx (hx-boost) does not swap 4xx responses.
 */
@Path("/team")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class OperatorsResource {

    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    /** What an action is called on the confirm panel, and what it says when done. */
    record Action(String path, String button, String sentence, String done) {}

    static final Map<String, Action> ACTIONS = Map.of(
            "reset-password", new Action("reset-password", "Reset the password", "reset the password of %s; their sessions end", null),
            "disable", new Action("disable", "Disable", "disable %s; their sessions end", "Disabled %s; their sessions ended."),
            "enable", new Action("enable", "Enable", "enable %s", "Enabled %s."),
            "delete", new Action("delete", "Delete", "delete %s; they can be restored for 30 days", "Deleted %s; restorable for 30 days."),
            "restore", new Action("restore", "Restore", "restore %s with their role", "Restored %s."),
            "unlock", new Action("unlock", "Unlock", "unlock %s", "Unlocked %s."),
            "logout-everywhere", new Action("logout-everywhere", "Log out everywhere", "end every session of %s", "Ended every session of %s."),
            "reset-code", new Action("reset-code", "Reset the code", "reset the one-time code of %s; their sessions end and they set up a new code at the next login", "Reset the one-time code of %s; they set up a new one at the next login."),
            "save", new Action("", "Save changes", "change %s", "Saved %s."));

    public record Row(String name, String fullName, String role, String roleClass, String status, String statusClass,
            String lastLogin, int sessions, boolean selected, boolean you, boolean code, String href, boolean provider,
            boolean noPassword) {}

    public record SessionView(String id, String browser, String address, String lastUsed) {}

    public record Field(String name, String value) {}

    /** The right-hand panel. {@code mode}: none, view, add, password, confirm. */
    public record Panel(String mode, Account account, String status, String statusClass, boolean you, String created,
            String lastLogin, String lockedFor, String restorableUntil, List<SessionView> sessions, String password,
            String passwordTitle, String passwordLead, Action action, String confirmSentence, List<Field> hidden, String error,
            String notice, boolean needPassword, String code, boolean needCode) {

        static Panel none(String notice) {
            return new Panel("none", null, null, null, false, null, null, null, null, List.of(), null, null, null, null,
                    null, List.of(), null, notice, false, null, false);
        }
    }

    @Inject
    io.radiusward.console.ViewerZone viewer;

    @Inject
    io.radiusward.console.sso.SsoConfig sso;

    @Inject
    @Location("operators")
    Template page;

    @Inject
    Operators operators;

    @Inject
    io.radiusward.console.codes.CodeService codes;

    @Inject
    SecurityIdentity identity;

    @Context
    HttpServerRequest request;

    @GET
    public TemplateInstance list(
            @QueryParam("selected") String selected,
            @QueryParam("role") String role,
            @QueryParam("status") String status,
            @QueryParam("view") String view,
            @QueryParam("done") String done) {
        Instant now = Instant.now();
        if ("add".equals(view)) {
            return render(role, status, null, addPanel(null, "", "", "viewer"), now);
        }
        if (selected == null || selected.isEmpty()) {
            return render(role, status, null, Panel.none(null), now);
        }
        return render(role, status, selected, view(selected, done, null, now), now);
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object add(
            @FormParam("name") String name,
            @FormParam("fullName") String fullName,
            @FormParam("role") String role,
            @FormParam("email") String email,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        Instant now = Instant.now();
        Operators.Actor actor = actor(password, code, now);
        List<Field> addFields = List.of(new Field("name", name), new Field("fullName", fullName), new Field("role", role),
                new Field("email", email == null ? "" : email));
        if (actor == null) {
            return render(null, null, null, confirmPanel(addAction(), name, addFields, "That password or code is not right."), now);
        }
        try {
            String temporary = operators.add(actor, name, fullName, role, email, now);
            Account a = operators.get(name);
            return render(null, null, name, passwordPanel(a, temporary, "Member added",
                    name + " (" + display(a.fullName()) + ") is a " + a.role() + ".", now), now);
        } catch (Operators.ConfirmFirst e) {
            return render(null, null, null, confirmPanel(addAction(), name, addFields, null), now);
        } catch (Operators.Refused e) {
            return render(null, null, null, addPanel(e.getMessage(), name, fullName, role), now).data("draftEmail", email == null ? "" : email);
        }
    }

    @POST
    @Path("{name}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object save(
            @PathParam("name") String name,
            @FormParam("fullName") String fullName,
            @FormParam("role") String role,
            @FormParam("email") String email,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        Instant now = Instant.now();
        Operators.Actor actor = actor(password, code, now);
        List<Field> fields = email == null
                ? List.of(new Field("fullName", fullName), new Field("role", role))
                : List.of(new Field("fullName", fullName), new Field("role", role), new Field("email", email));
        if (actor == null) {
            return render(null, null, name, confirmPanel(ACTIONS.get("save"), name, fields, "That password or code is not right."), now);
        }
        try {
            operators.save(actor, name, fullName, role, email, now);
            return done(name, "save");
        } catch (Operators.ConfirmFirst e) {
            return render(null, null, name, confirmPanel(ACTIONS.get("save"), name, fields, null), now);
        } catch (Operators.Refused e) {
            return render(null, null, name, view(name, null, e.getMessage(), now), now);
        }
    }

    /** The confirm panel of an action, before it is sent. */
    @GET
    @Path("{name}/confirm/{action}")
    public TemplateInstance confirm(@PathParam("name") String name, @PathParam("action") String action) {
        Instant now = Instant.now();
        Action a = ACTIONS.get(action);
        if (a == null || a.path().isEmpty()) {
            return render(null, null, name, view(name, null, null, now), now);
        }
        return render(null, null, name, confirmPanel(a, name, List.of(), null), now);
    }

    @POST
    @Path("{name}/{action}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object act(
            @PathParam("name") String name,
            @PathParam("action") String action,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        Instant now = Instant.now();
        Action a = ACTIONS.get(action);
        if (a == null || a.path().isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        Operators.Actor actor = actor(password, code, now);
        if (actor == null) {
            return render(null, null, name, confirmPanel(a, name, List.of(), "That password or code is not right."), now);
        }
        try {
            switch (action) {
                case "reset-password" -> {
                    String temporary = operators.resetPassword(actor, name, now);
                    return render(null, null, name, passwordPanel(operators.get(name), temporary, "Password reset",
                            name + "'s sessions have ended; the old password no longer works.", now), now);
                }
                case "disable" -> operators.disable(actor, name, now);
                case "enable" -> operators.enable(actor, name, now);
                case "delete" -> operators.delete(actor, name, now);
                case "restore" -> operators.restore(actor, name, now);
                case "unlock" -> operators.unlock(actor, name, now);
                case "logout-everywhere" -> operators.endAllSessions(actor, name, now);
                case "reset-code" -> operators.resetCode(actor, name, now);
                default -> throw new IllegalStateException(action);
            }
            return done(name, action);
        } catch (Operators.ConfirmFirst e) {
            return render(null, null, name, confirmPanel(a, name, List.of(), null), now);
        } catch (Operators.Refused e) {
            return render(null, null, name, view(name, null, e.getMessage(), now), now);
        }
    }

    @POST
    @Path("{name}/sessions/{id}/end")
    public Object endSession(@PathParam("name") String name, @PathParam("id") String id) {
        Instant now = Instant.now();
        try {
            operators.endSession(actor(null, null, now), name, id, now);
            return done(name, "session");
        } catch (Operators.Refused e) {
            return render(null, null, name, view(name, null, e.getMessage(), now), now);
        }
    }

    private Response done(String name, String action) {
        return Response.seeOther(URI.create("/team?selected=" + name + "&done=" + action)).build();
    }

    /**
     * The acting admin. With a password: checks it first (confirm it's you); {@code null} if it was wrong.
     */
    private Operators.Actor actor(String password, String code, Instant now) {
        String name = identity.getPrincipal().getName();
        String session = identity.getAttribute(SessionMechanism.SESSION);
        Instant stepUp = identity.getAttribute(SessionMechanism.STEP_UP_AT);
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        Operators.Actor actor = new Operators.Actor(name, session, address, stepUp);
        if (password == null || password.isEmpty()) {
            return actor;
        }
        if (!operators.confirm(actor, password, code)) {
            return null;
        }
        return new Operators.Actor(name, session, address, now);
    }

    private TemplateInstance render(String role, String status, String selected, Panel panel, Instant now) {
        String me = identity.getPrincipal().getName();
        List<Account> all = operators.list();
        Map<String, Integer> sessions = operators.sessionCounts(now);
        java.util.Set<String> withCode = codes.enrolledNames();
        String roleFilter = role == null ? "" : role;
        String statusFilter = status == null ? "" : status;
        List<Row> rows = new ArrayList<>();
        for (Account a : all) {
            String[] st = status(a, now);
            boolean deleted = a.status() == Account.Status.DELETED;
            boolean statusMatches = statusFilter.isEmpty() ? !deleted : statusFilter.equals(st[0]);
            if (!statusMatches || (!roleFilter.isEmpty() && !roleFilter.equals(a.role()))) {
                continue;
            }
            rows.add(new Row(a.name(), a.fullName(), a.role(), roleClass(a.role()), st[0], st[1], Views.when(a.lastLoginAt(), now, viewer.zone()),
                    sessions.getOrDefault(a.name(), 0), a.name().equals(selected), a.name().equals(me), withCode.contains(a.name()),
                    Views.link("/team", "selected", a.name(), "role", roleFilter, "status", statusFilter),
                    operators.fromProvider(a.name()), passwordOff(a)));
        }
        long active = all.stream().filter(a -> a.status() != Account.Status.DELETED).count();
        // the role tabs count what each tab would list with the chosen status, so a number never promises rows that aren't there
        Map<String, Long> byRole = new java.util.HashMap<>();
        long shownTotal = 0;
        for (Account a : all) {
            boolean deleted = a.status() == Account.Status.DELETED;
            if (statusFilter.isEmpty() ? !deleted : statusFilter.equals(status(a, now)[0])) {
                byRole.merge(a.role(), 1L, Long::sum);
                shownTotal++;
            }
        }
        String memberEmail = panel.account() == null || panel.account().name().isEmpty()
                ? "" : operators.email(panel.account().name()).orElse("");
        Map<String, String> tabs = new java.util.LinkedHashMap<>();
        for (String r : List.of("", "admin", "operator", "viewer")) {
            tabs.put(r.isEmpty() ? "all" : r, Views.link("/team", "role", r, "status", statusFilter));
        }
        String memberSso = panel.account() != null && !panel.account().name().isEmpty() && operators.fromProvider(panel.account().name())
                ? sso.label() : "";
        return page.data("rows", rows)
                .data("ssoLabel", sso.enabled() ? sso.label() : "")
                .data("adminsOnly", sso.enabled() && !sso.passwordAllowed("viewer"))
                .data("memberNoPassword", panel.account() != null && !panel.account().name().isEmpty()
                        && memberSso.isEmpty() && !sso.passwordAllowed(panel.account().role()))
                .data("tabs", tabs)
                .data("memberSso", memberSso)
                .data("memberEmail", memberEmail)
                .data("draftEmail", "")
                .data("panel", panel)
                .data("roleFilter", roleFilter)
                .data("statusFilter", statusFilter)
                .data("total", shownTotal)
                .data("admins", byRole.getOrDefault("admin", 0L))
                .data("operatorCount", byRole.getOrDefault("operator", 0L))
                .data("viewers", byRole.getOrDefault("viewer", 0L))
                .data("deleted", all.size() - active);
    }

    /**
     * A console member whose password does not let them in now: single sign-on is on with console passwords for admins
     * only (Settings, Sign-in), and they are no admin.
     */
    private boolean passwordOff(Account a) {
        return !operators.fromProvider(a.name()) && !sso.passwordAllowed(a.role());
    }

    private Panel view(String name, String done, String error, Instant now) {
        Account a;
        try {
            a = operators.get(name);
        } catch (Operators.Refused e) {
            return Panel.none(e.getMessage());
        }
        String[] st = status(a, now);
        boolean you = a.name().equals(identity.getPrincipal().getName());
        List<SessionView> sessions = you ? List.of() : operators.sessionsOf(name, now).stream()
                .map(s -> new SessionView(s.id(), Views.browser(s.userAgent()), s.address() == null ? "" : s.address(), Views.when(s.lastSeenAt(), now, viewer.zone())))
                .toList();
        String lockedFor = a.lockedAt(now) ? (Duration.between(now, a.lockedUntil()).toMinutes() + 1) + " more min" : null;
        String restorable = a.status() == Account.Status.DELETED && a.deletedAt() != null
                ? a.deletedAt().plus(Operators.RESTORABLE).atZone(viewer.zone()).format(DAY) : null;
        String notice = done == null ? null : noticeFor(done, name);
        String code = codes.setUpAt(name)
                .map(at -> "set up " + at.atZone(viewer.zone()).format(DAY) + " · " + codes.recoveryLeft(name) + " recovery codes left")
                .orElse(codes.required(a.role()) ? "not set up — asked at the next login" : "not set up (not needed for " + a.role() + "s)");
        return new Panel("view", a, st[0], st[1], you, a.createdAt() == null ? "—" : a.createdAt().atZone(viewer.zone()).format(DAY)
                + (a.createdBy() == null ? "" : " by " + a.createdBy()), Views.when(a.lastLoginAt(), now, viewer.zone()), lockedFor, restorable,
                sessions, null, null, null, null, null, List.of(), error, notice, false, code, false);
    }

    private static String noticeFor(String done, String name) {
        if (done.equals("session")) {
            return "Ended that session of " + name + ".";
        }
        Action a = ACTIONS.get(done);
        return a == null || a.done() == null ? null : a.done().formatted(name);
    }

    private Panel addPanel(String error, String name, String fullName, String role) {
        Account draft = new Account(name == null ? "" : name, fullName == null ? "" : fullName, role == null ? "viewer" : role,
                Account.Status.ACTIVE, "", false, null, 0, null, null, null, null, null, null);
        return new Panel("add", draft, null, null, false, null, null, null, null, List.of(), null, null, null, null, null,
                List.of(), error, null, false, null, false);
    }

    private Panel passwordPanel(Account a, String password, String title, String lead, Instant now) {
        String valid = now.plus(Duration.ofDays(7)).atZone(viewer.zone()).format(DAY);
        return new Panel("password", a, null, null, false, null, null, null, valid, List.of(), password, title, lead, null,
                null, List.of(), null, null, false, null, false);
    }

    private static Action addAction() {
        return new Action("", "Add member", "add the admin %s", null);
    }

    private Panel confirmPanel(Action action, String name, List<Field> hidden, String error) {
        String target = action.button().equals("Add member") ? "/team"
                : action.path().isEmpty() ? "/team/" + name : "/team/" + name + "/" + action.path();
        Action a = new Action(target, action.button(), action.sentence(), action.done());
        Account who = Account.of(name, "", "");
        Instant stepUp = identity.getAttribute(SessionMechanism.STEP_UP_AT);
        boolean fresh = error == null && stepUp != null && stepUp.plus(Operators.STEP_UP_VALID).isAfter(Instant.now());
        return new Panel("confirm", who, null, null, false, null, null, null, null, List.of(), null, null, null, a,
                action.sentence().formatted(name), hidden, error, null, !fresh, null,
                !fresh && operators.needsCode(identity.getPrincipal().getName()));
    }

    /** The status label and its badge colour, as in the list. */
    static String[] status(Account a, Instant now) {
        if (a.status() == Account.Status.DELETED) {
            return new String[] {"deleted", "bad"};
        }
        if (a.status() == Account.Status.DISABLED) {
            return new String[] {"disabled", "bad"};
        }
        if (a.lockedAt(now)) {
            return new String[] {"locked", "warn"};
        }
        if (a.temporaryPasswordExpiredAt(now)) {
            return new String[] {"expired", "bad"}; // sign-in refused until an admin resets the password
        }
        if (a.passwordTemporary()) {
            return a.neverSetOwnPassword() ? new String[] {"new", "warn"} : new String[] {"reset", "warn"};
        }
        return new String[] {"active", "ok"};
    }

    static String roleClass(String role) {
        return switch (role) {
            case "admin" -> "accent";
            case "operator" -> "ok";
            default -> "";
        };
    }

    static String display(String fullName) {
        return fullName == null || fullName.isBlank() ? "no full name" : fullName;
    }
}
