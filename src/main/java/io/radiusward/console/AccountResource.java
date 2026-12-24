/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.MyAccount;
import io.radiusward.console.session.SessionMechanism;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * My account: every operator's own password, full name and sessions. Answers are 200 with the message on the page
 * (htmx does not swap 4xx responses); a done change redirects with a notice.
 */
@Path("/account")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class AccountResource {

    @Inject
    io.radiusward.console.reset.PasswordReset reset;

    static final Map<String, String> DONE = Map.of(
            "password", "Your password is changed. Your other sessions have ended; this one stays.",
            "name", "Your full name is saved.",
            "session", "That session has ended.",
            "others", "Your other sessions have ended.",
            "zone", "Times are now shown in your chosen time zone.");

    /** Region zones (Europe/Berlin …) and UTC, for the time zone choice. */
    static final List<String> ZONES = java.time.ZoneId.getAvailableZoneIds().stream()
            .filter(z -> z.matches("(Africa|America|Antarctica|Asia|Atlantic|Australia|Europe|Indian|Pacific)/[A-Za-z_/-]+"))
            .sorted()
            .collect(java.util.stream.Collectors.collectingAndThen(java.util.stream.Collectors.toList(), l -> {
                l.addFirst("UTC");
                return List.copyOf(l);
            }));

    public record SessionRow(String id, String browser, String address, String lastUsed, boolean current) {}

    @Inject
    io.radiusward.console.ViewerZone viewer;

    @Inject
    @Location("account")
    Template page;

    @Inject
    MyAccount myAccount;

    @Inject
    io.radiusward.console.operator.ConsoleUsers users;

    @Inject
    io.radiusward.console.codes.CodeService codes;

    @Inject
    @Location("code-setup")
    Template codeSetup;

    @Inject
    @Location("recovery-codes")
    Template recoveryPage;

    @Inject
    SecurityIdentity identity;

    @Context
    HttpServerRequest request;

    @GET
    public TemplateInstance view(@QueryParam("done") String done) {
        return render(done == null ? null : DONE.get(done), null, null);
    }

    @POST
    @Path("password")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object changePassword(
            @FormParam("current") String current, @FormParam("password") String password, @FormParam("again") String again) {
        String problem = myAccount.changePassword(me(), current, password, again, Instant.now());
        return problem == null ? done("password") : render(null, problem, null);
    }

    /** Set up a one-time code, or move it to a new phone. */
    @GET
    @Path("code")
    public TemplateInstance codeForm() {
        return codeSetupPage(io.radiusward.console.codes.Totp.newSecret(), null);
    }

    @POST
    @Path("code")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object setUpCode(@FormParam("current") String current, @FormParam("secret") String secretText, @FormParam("code") String code) {
        byte[] secret = io.radiusward.console.codes.Totp.fromBase32(secretText);
        if (secret == null || secret.length != 20) {
            return codeForm();
        }
        MyAccount.Me me = me();
        if (!myAccount.currentPasswordRight(me, current)) {
            return codeSetupPage(secret, "Your current password is not right.");
        }
        boolean first = !codes.enrolled(me.name());
        var recovery = codes.enroll(me.name(), secret, code, me.address(), Instant.now());
        if (recovery == null) {
            return codeSetupPage(secret, "That code is not right. Check the time on your phone, then type the code your app shows now.");
        }
        return recoveryPage.data("codes", recovery).data("next", "/account").data("first", first);
    }

    /** New recovery codes, shown once; the current password first. */
    @POST
    @Path("recovery-codes")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object newRecoveryCodes(@FormParam("current") String current) {
        MyAccount.Me me = me();
        if (!codes.enrolled(me.name())) {
            return render(null, null, null);
        }
        if (!myAccount.currentPasswordRight(me, current)) {
            return render(null, null, null).data("codeError", "Your current password is not right.");
        }
        return recoveryPage.data("codes", codes.newRecoveryCodes(me.name(), me.address(), Instant.now()))
                .data("next", "/account").data("first", false);
    }

    private TemplateInstance codeSetupPage(byte[] secret, String error) {
        return CodeSetupResource.setupPage(codeSetup, codes, identity.getPrincipal().getName(), secret, error, "/account/code")
                .data("needCurrent", true)
                .data("cancel", "/account");
    }

    @POST
    @Path("time-zone")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object saveTimeZone(@FormParam("zone") String zone) {
        return myAccount.saveTimeZone(me(), zone, Instant.now())
                ? done("zone")
                : render("That is not a time zone; choose one from the list.", null, null);
    }

    @POST
    @Path("name")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object saveName(@FormParam("fullName") String fullName) {
        myAccount.saveFullName(me(), fullName, Instant.now());
        return done("name");
    }

    @POST
    @Path("sessions/{id}/end")
    public Object endSession(@PathParam("id") String id) {
        return myAccount.endSession(me(), id, Instant.now())
                ? done("session")
                : render(null, null, "That session is not one you can end here; it may have ended already.");
    }

    @POST
    @Path("sessions/end-others")
    public Object endOthers() {
        myAccount.endOtherSessions(me(), Instant.now());
        return done("others");
    }

    private Response done(String what) {
        return Response.seeOther(URI.create("/account?done=" + what)).build();
    }

    private MyAccount.Me me() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new MyAccount.Me(identity.getPrincipal().getName(), identity.getAttribute(SessionMechanism.SESSION), address);
    }

    private TemplateInstance render(String notice, String passwordError, String sessionError) {
        MyAccount.Me me = me();
        Instant now = Instant.now();
        Account a = myAccount.account(me);
        List<SessionRow> sessions = myAccount.sessions(me, now).stream()
                .map(s -> new SessionRow(s.info().id(), Views.browser(s.info().userAgent()),
                        s.info().address() == null ? "" : s.info().address(), Views.when(s.info().lastSeenAt(), now, viewer.zone()),
                        s.current()))
                .toList();
        String code = codes.setUpAt(a.name())
                .map(at -> "On since " + Views.when(at, now, viewer.zone()) + " · " + codes.recoveryLeft(a.name()) + " recovery codes left")
                .orElse(null);
        String chosen = users.timeZone(a.name()).orElse("");
        return page.data("account", a)
                .data("email", users.email(a.name()).orElse(""))
                .data("resetByEmail", reset.availableFor(a.role()))
                .data("zones", ZONES)
                .data("chosenZone", chosen)
                .data("zoneNow", viewer.label(now))
                .data("browserZone", viewer.browser().map(java.time.ZoneId::getId).orElse("not known yet"))
                .data("code", code)
                .data("codeRequired", codes.required(a.role()))
                .data("codeError", null)
                .data("created", a.createdAt() == null ? "—" : Views.when(a.createdAt(), now, viewer.zone()))
                .data("lastLogin", Views.when(a.lastLoginAt(), now, viewer.zone()))
                .data("sessions", sessions)
                .data("others", sessions.stream().filter(s -> !s.current()).count())
                .data("notice", notice)
                .data("passwordError", passwordError)
                .data("sessionError", sessionError);
    }
}
