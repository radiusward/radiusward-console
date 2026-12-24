/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.codes.CodeService;
import io.radiusward.console.codes.Totp;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;

/**
 * Setting up a one-time code during login (the role needs one and there is none yet): scan the QR code, type one code
 * back, then the recovery codes are shown once and the login is complete.
 */
@Path(StagePages.CODE_SETUP)
@RolesAllowed(SessionStore.CODE_SETUP_ROLE)
@Produces(MediaType.TEXT_HTML)
public class CodeSetupResource {

    @Inject
    @Location("code-setup")
    Template page;

    @Inject
    @Location("recovery-codes")
    Template recoveryPage;

    @Inject
    SecurityIdentity identity;

    @Inject
    CodeService codes;

    @Inject
    SessionStore sessions;

    @Inject
    LoginResource login;

    @GET
    public Response form() {
        return Response.ok(setupPage(page, codes, identity.getPrincipal().getName(), Totp.newSecret(), null, "/login/code-setup")).build();
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response enroll(
            @FormParam("secret") String secretText,
            @FormParam("code") String code,
            @CookieParam(SessionTokens.COOKIE) String token,
            @HeaderParam("User-Agent") String userAgent,
            @Context HttpServerRequest request) {
        String name = identity.getPrincipal().getName();
        byte[] secret = Totp.fromBase32(secretText);
        if (secret == null || secret.length != 20) {
            return form();
        }
        String address = LoginResource.address(request);
        List<String> recovery = codes.enroll(name, secret, code, address, Instant.now());
        if (recovery == null) {
            return Response.ok(setupPage(page, codes, name, secret,
                    "That code is not right. Check the time on your phone, then type the code your app shows now.",
                    "/login/code-setup")).build();
        }
        var cookie = StagePages.advance(sessions, login, token, name, SessionStore.Stage.FULL, address, userAgent);
        return Response.ok(recoveryPage.data("codes", recovery).data("next", "/").data("first", true)).cookie(cookie).build();
    }

    /** The setup page for {@code secret}: QR code, the secret as text, the code to type back. */
    static io.quarkus.qute.TemplateInstance setupPage(Template page, CodeService codes, String name, byte[] secret, String error, String action) {
        String text = Totp.base32(secret);
        return page.data("name", name)
                .data("secret", text)
                .data("secretGrouped", text.replaceAll("(.{4})(?!$)", "$1 "))
                .data("uri", codes.uri(name, secret))
                .data("error", error)
                .data("action", action);
    }
}
