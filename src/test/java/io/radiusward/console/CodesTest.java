/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.codes.CodeService;
import io.radiusward.console.codes.Totp;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** One-time codes as production has them: admins and operators need one. */
@QuarkusTest
@TestProfile(CodesTest.Required.class)
class CodesTest {

    public static class Required implements QuarkusTestProfile {
        @Override
        public java.util.Map<String, String> getConfigOverrides() {
            return java.util.Map.of("console.codes.required-for", "admin,operator");
        }
    }

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    AuditLog audit;

    @Inject
    CodeService codes;

    private String operator(String role) {
        String name = "c" + NEXT.incrementAndGet();
        ((MemoryConsoleUsers) ClientProxy.unwrap(users))
                .create(new NewOperator(name, "", role, hashes.rehash(name + "-password"), false, null, "test"), Instant.now());
        return name;
    }

    private static Response logIn(String name) {
        return TestForms.form().header("X-Forwarded-For", "192.0.2." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name + "-password")
                .redirects().follow(false).when().post("/login");
    }

    private static Response post(String session, String path, String... params) {
        var spec = TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1));
        for (int i = 0; i < params.length; i += 2) {
            spec = spec.formParam(params[i], params[i + 1]);
        }
        return spec.when().post(path);
    }

    /** Sets up a code through the login's setup page; returns the secret and the full session. */
    private record Enrolled(byte[] secret, String session, List<String> recovery) {}

    private Enrolled enroll(String name) {
        Response login = logIn(name);
        login.then().header("Location", endsWith("/login/code-setup"));
        String session = login.getCookie(SessionTokens.COOKIE);
        String page = given().cookie(SessionTokens.COOKIE, session).when().get("/login/code-setup").asString();
        Matcher m = Pattern.compile("name=\"secret\" value=\"([A-Z2-7]{32})\"").matcher(page);
        assertTrue(m.find(), page);
        assertTrue(page.contains("data-otpauth=\"otpauth://totp/radiusward%20console:" + name + "?secret=" + m.group(1)));
        byte[] secret = Totp.fromBase32(m.group(1));
        Response done = post(session, "/login/code-setup", "secret", m.group(1), "code", Totp.code(secret, Totp.step(Instant.now())));
        done.then().statusCode(200).body(containsString("Save your recovery codes"));
        Matcher codes = Pattern.compile("<code>([a-z2-9]{5}-[a-z2-9]{5})</code>").matcher(done.asString());
        List<String> recovery = new java.util.ArrayList<>();
        while (codes.find()) {
            recovery.add(codes.group(1));
        }
        assertEquals(10, recovery.size());
        return new Enrolled(secret, done.getCookie(SessionTokens.COOKIE), recovery);
    }

    private static boolean works(String session) {
        return given().cookie(SessionTokens.COOKIE, session).redirects().follow(false).when().get("/").statusCode() == 200;
    }

    private String lastAbout(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).findFirst().map(AuditEntry::sentence).orElse("");
    }

    @Test
    void anOperatorSetsUpACodeAtTheFirstLoginThenLogsInWithIt() {
        String name = operator("operator");
        Enrolled e = enroll(name);
        assertTrue(works(e.session()), "in after setting up");
        assertEquals("Set up a one-time code", audit.recent(500).stream().filter(x -> name.equals(x.objectId()))
                .filter(x -> x.sentence().startsWith("Set up")).findFirst().orElseThrow().sentence());

        Response login = logIn(name);
        login.then().header("Location", endsWith("/login/code"));
        String half = login.getCookie(SessionTokens.COOKIE);
        assertFalse(works(half), "nothing opens before the code");
        long step = Totp.step(Instant.now());
        post(half, "/login/code", "code", "000000".equals(Totp.code(e.secret(), step + 1)) ? "111111" : "000000")
                .then().statusCode(200).body(containsString("not right"));
        assertEquals(1, users.find(name).orElseThrow().failedLogins(), "a wrong code counts like a wrong password");
        Response in = post(half, "/login/code", "code", Totp.code(e.secret(), step + 1));
        in.then().statusCode(303).header("Location", endsWith("/"));
        assertTrue(works(in.getCookie(SessionTokens.COOKIE)));
        assertEquals("Logged in with the one-time code", lastAbout(name));

        String again = logIn(name).getCookie(SessionTokens.COOKIE);
        post(again, "/login/code", "code", Totp.code(e.secret(), step + 1)).then().statusCode(200).body(containsString("not right"));
    }

    @Test
    void aRecoveryCodeWorksOnce() {
        String name = operator("operator");
        Enrolled e = enroll(name);
        String half = logIn(name).getCookie(SessionTokens.COOKIE);
        post(half, "/login/code", "code", e.recovery().get(0).toUpperCase()).then().statusCode(303);
        assertEquals("Logged in with a recovery code (9 left)", lastAbout(name));
        String next = logIn(name).getCookie(SessionTokens.COOKIE);
        post(next, "/login/code", "code", e.recovery().get(0)).then().statusCode(200).body(containsString("not right"));
    }

    @Test
    void aViewerNeedsNoCodeButMaySetOneUpInMyAccount() {
        String name = operator("viewer");
        Response login = logIn(name);
        login.then().header("Location", endsWith("/"));
        String s = login.getCookie(SessionTokens.COOKIE);
        String page = given().cookie(SessionTokens.COOKIE, s).when().get("/account/code").asString();
        Matcher m = Pattern.compile("name=\"secret\" value=\"([A-Z2-7]{32})\"").matcher(page);
        assertTrue(m.find(), page);
        byte[] secret = Totp.fromBase32(m.group(1));
        String code = Totp.code(secret, Totp.step(Instant.now()));
        post(s, "/account/code", "current", "wrong", "secret", m.group(1), "code", code).then().body(containsString("current password is not right"));
        post(s, "/account/code", "current", name + "-password", "secret", m.group(1), "code", code)
                .then().statusCode(200).body(containsString("Save your recovery codes"));
        assertTrue(codes.enrolled(name));
        logIn(name).then().header("Location", endsWith("/login/code"));
        given().cookie(SessionTokens.COOKIE, s).when().get("/account").then().body(containsString("10 recovery codes left"));
        post(s, "/account/recovery-codes", "current", name + "-password").then().body(containsString("Save your recovery codes"));
    }

    @Test
    void someonePromotedToARoleThatNeedsACodeSetsItUpAtTheNextClick() {
        String name = operator("viewer");
        String s = logIn(name).getCookie(SessionTokens.COOKIE);
        assertTrue(works(s));
        users.updateProfile(name, "", "operator");
        given().cookie(SessionTokens.COOKIE, s).redirects().follow(false).when().get("/")
                .then().statusCode(303).header("Location", endsWith("/login/code-setup"));
    }

    @Test
    void anAdminConfirmsWithPasswordAndCodeAndCanResetSomeonesCode() {
        String admin = operator("admin");
        Enrolled a = enroll(admin);
        String target = operator("operator");
        Enrolled t = enroll(target);
        assertTrue(works(t.session()));

        Response confirm = given().cookie(SessionTokens.COOKIE, a.session()).when().get("/team/" + target + "/confirm/reset-code");
        confirm.then().body(containsString("Code from your app"));
        long step = Totp.step(Instant.now());
        post(a.session(), "/team/" + target + "/reset-code", "password", admin + "-password", "code", "000000".equals(Totp.code(a.secret(), step + 1)) ? "111111" : "000000")
                .then().body(containsString("password or code is not right"));
        post(a.session(), "/team/" + target + "/reset-code", "password", admin + "-password", "code", Totp.code(a.secret(), step + 1))
                .then().statusCode(303);
        assertFalse(codes.enrolled(target));
        assertFalse(works(t.session()), "their sessions ended");
        assertTrue(lastAbout(target).startsWith("Reset the one-time code of " + target));
        logIn(target).then().header("Location", endsWith("/login/code-setup"));
    }
}
