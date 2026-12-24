/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Sign-in through an OpenID Connect provider, end to end and without Docker: Quarkus' in-JVM OIDC dev server plays the
 * provider (its "custom user" form signs in anyone with any roles). The provider's settings are fixed by this profile.
 */
@QuarkusTest
@TestProfile(SsoSignInTest.Provider.class)
class SsoSignInTest {

    public static class Provider implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.ofEntries(
                    Map.entry("quarkus.oidc.tenant-enabled", "true"), // the dev server only starts with the default tenant on
                    Map.entry("quarkus.oidc.devservices.enabled", "true"),
                    Map.entry("console.sso.enabled", "true"),
                    Map.entry("console.sso.issuer", "${quarkus.oidc.auth-server-url}"),
                    Map.entry("console.sso.client-id", "${quarkus.oidc.client-id}"),
                    Map.entry("console.sso.client-secret", "${quarkus.oidc.credentials.secret}"),
                    Map.entry("console.sso.roles-claim", "groups"),
                    Map.entry("console.sso.role.admin", "radius-admins"),
                    Map.entry("console.sso.role.operator", "radius-operators, noc"),
                    Map.entry("console.sso.role.viewer", "radius-viewers"));
        }
    }

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    ConsoleUsers users;

    @Inject
    AuditLog audit;

    @Inject
    Settings settings;

    @Inject
    SsoConfig sso;

    /** Through the provider's login page as {@code name} with {@code roles}: the console's answer at the end. */
    private static Response viaProvider(String path, String name, String roles, Map<String, String> consoleCookies) {
        Response start = given().cookies(consoleCookies).redirects().follow(false).when().get(path);
        String authorize = start.getHeader("Location");
        assertNotNull(authorize, "the console sends the browser to the provider");
        String issuer = authorize.substring(0, authorize.indexOf("/authorize"));
        String page = given().redirects().follow(false).when().get(authorize).asString();
        Matcher m = Pattern.compile("name='redirect_uri' value='([^']+)'").matcher(page);
        assertTrue(m.find(), page);
        Response code = given().redirects().follow(false)
                .formParam("redirect_uri", URLDecoder.decode(m.group(1), StandardCharsets.UTF_8))
                .formParam("response_type", "code").formParam("client_id", "quarkus-app").formParam("scope", "openid profile email")
                .formParam("name", name).formParam("roles", roles).formParam("login", "")
                .when().post(issuer + "/login");
        Map<String, String> cookies = new HashMap<>(consoleCookies);
        cookies.putAll(start.getCookies());
        Response exchanged = given().cookies(cookies).redirects().follow(false).when().get(code.getHeader("Location"));
        cookies.putAll(exchanged.getCookies());
        return given().cookies(cookies).redirects().follow(false).when().get(exchanged.getHeader("Location"));
    }

    private String lastAbout(String name) {
        return audit.recent(100).stream().filter(e -> name.equals(e.objectId())).findFirst().map(AuditEntry::sentence).orElse("");
    }

    private static String passwordSession(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.18.0." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    @Test
    void aMappedRoleSignsInAndAddsTheMemberFromTheProvider() {
        String name = "carla" + NEXT.incrementAndGet();
        Response done = viaProvider("/login/sso", name, "radius-admins,staff", Map.of());
        assertEquals(303, done.statusCode(), lastAbout(name));
        String session = done.getCookie(SessionTokens.COOKIE);
        assertNotNull(session, "the console's own session");
        given().cookie(SessionTokens.COOKIE, session).redirects().follow(false).when().get("/").then().statusCode(200);
        assertEquals("admin", users.find(name).orElseThrow().role());
        assertTrue(users.ssoSubject(name).isPresent());
        assertEquals("Logged in with " + sso.label(), lastAbout(name));
        assertTrue(audit.recent(100).stream().anyMatch(e -> e.sentence().equals("Added " + name + " to the team (admin) from " + sso.label())));
        assertTrue(done.getHeaders().getValues("Set-Cookie").stream().anyMatch(c -> c.startsWith("q_session_sso") && c.contains("Max-Age=0")),
                "the provider's session cookie goes: the console keeps its own");

        String team = given().cookie(SessionTokens.COOKIE, session).when().get("/team?selected=" + name).asString();
        assertTrue(team.contains("from " + sso.label()) && !team.contains("/team/" + name + "/confirm/reset-password"), team);
    }

    @Test
    void theProviderDecidesTheRoleAtEverySignInAndNoRoleMeansNoEntry() {
        String name = "erin" + NEXT.incrementAndGet();
        assertEquals(303, viaProvider("/login/sso", name, "noc", Map.of()).statusCode());
        assertEquals("operator", users.find(name).orElseThrow().role(), "a second role name in the list");
        assertEquals(303, viaProvider("/login/sso", name, "radius-viewers", Map.of()).statusCode());
        assertEquals("viewer", users.find(name).orElseThrow().role());
        assertTrue(audit.recent(100).stream().anyMatch(e -> e.sentence().equals("Changed " + name + " from " + sso.label()
                + ": role operator → viewer")));

        String nobody = "dave" + NEXT.incrementAndGet();
        Response refused = viaProvider("/login/sso", nobody, "guests", Map.of());
        assertEquals(403, refused.statusCode());
        assertTrue(refused.asString().contains("Sign-in didn&#39;t work") || refused.asString().contains("Sign-in didn't work"), refused.asString());
        assertTrue(users.find(nobody).isEmpty());
        assertTrue(lastAbout(nobody).contains("none of its roles [guests] is mapped to a console role"), lastAbout(nobody));
    }

    @Test
    void aConsoleAccountOfTheSameNameIsNeverJoined() {
        Response refused = viaProvider("/login/sso", "otto", "radius-admins", Map.of());
        assertEquals(403, refused.statusCode());
        assertEquals("operator", users.find("otto").orElseThrow().role(), "the console account is untouched");
        assertTrue(audit.recent(100).stream().anyMatch(e -> e.sentence().equals("Refused a " + sso.label()
                + " sign-in of otto: a console account has that name; the two are never joined")));
    }

    @Test
    void passwordsAreForAdminsOnlyAndNeverForTheProvidersMembers() {
        assertNotNull(passwordSession("ada"), "an admin keeps the console password: the break-glass");
        TestForms.form().formParam("name", "otto").formParam("password", "otto").redirects().follow(false).when().post("/login")
                .then().header("Location", containsString("error"));
        assertTrue(audit.recent(100).stream().anyMatch(e -> e.sentence().equals("Refused a password login of otto: while "
                + sso.label() + " sign-in is on, console passwords are for admins only")));
        given().when().get("/login").then().body(containsString("Sign in with " + sso.label()));
    }

    @Test
    void theLoginPageAndTheTeamPageSayThatConsolePasswordsAreForAdminsOnly() {
        given().when().get("/login").then().body(containsString("<b>admins only</b> while " + sso.label() + " sign-in is on"));
        given().when().get("/login?error=wrong").then().body(containsString("Not an admin? Sign in with " + sso.label() + "."));

        String ada = passwordSession("ada");
        String team = given().cookie(SessionTokens.COOKIE, ada).when().get("/team").asString();
        int otto = team.indexOf(">otto</a>");
        assertTrue(otto > 0 && team.indexOf("can't log in while " + sso.label() + " is on", otto) > otto
                && team.indexOf("can't log in while", otto) < team.indexOf("</tr>", otto), "otto's row says so: " + team);
        int adaRow = team.indexOf(">ada</a>");
        assertFalse(team.indexOf("can't log in while", adaRow) > adaRow
                && team.indexOf("can't log in while", adaRow) < team.indexOf("</tr>", adaRow), "not an admin's");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?selected=otto").then()
                .body(containsString("otto can't log in now: while " + sso.label() + " sign-in is on"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?view=add").then()
                .body(containsString("a viewer or operator added here can't log in. Add them in " + sso.label() + " instead"));
    }

    @Test
    void aMemberFromTheProviderIsMarkedInTheListAndCanBeDisabledOrDeletedHere() {
        String name = "nina" + NEXT.incrementAndGet();
        assertEquals(303, viaProvider("/login/sso", name, "radius-viewers", Map.of()).statusCode(), lastAbout(name));
        String ada = passwordSession("ada");
        String team = given().cookie(SessionTokens.COOKIE, ada).when().get("/team").asString();
        assertTrue(team.contains(">" + name + "</a> <span class=\"badge\">" + sso.label() + "</span>"), "marked: " + team);
        String panel = given().cookie(SessionTokens.COOKIE, ada).when().get("/team?selected=" + name).asString();
        assertTrue(panel.contains("Here you can end their sessions, disable and delete them.")
                && panel.contains("href=\"/team/" + name + "/confirm/disable\"")
                && panel.contains("href=\"/team/" + name + "/confirm/delete\"")
                && panel.contains("<h3>Active sessions</h3>")
                && !panel.contains("Reset password…") && !panel.contains("name=\"fullName\""),
                "what it promises, and nothing the provider keeps: " + panel);
    }

    @Test
    void aTestSignInNeedsAnAdminAndRecordsTheSettingsItWorkedWith() {
        Response anonymous = viaProvider("/login/sso/test", "tess" + NEXT.incrementAndGet(), "radius-admins", Map.of());
        assertEquals(403, anonymous.statusCode());
        String ada = passwordSession("ada");
        Response tested = viaProvider("/login/sso/test", "tess" + NEXT.incrementAndGet(), "radius-viewers",
                Map.of(SessionTokens.COOKIE, ada));
        assertEquals(200, tested.statusCode());
        assertTrue(tested.asString().contains("It worked") && tested.asString().contains("<b>viewer</b>"), tested.asString());
        assertEquals(sso.fingerprint(), settings.text(SettingsRegistry.SSO_TESTED));
        assertTrue(sso.tested());
        Response noRole = viaProvider("/login/sso/test", "tess" + NEXT.incrementAndGet(), "guests", Map.of(SessionTokens.COOKIE, ada));
        assertTrue(noRole.asString().contains("none of the roles it sent is mapped"), noRole.asString());
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings").then().body(containsString("<span class=\"badge ok\">tested</span>"))
                .body(not(containsString("client-secret\" value=\"secret")));
    }

    @Test
    void loggingOutAMemberFromTheProviderLogsOutThereTooAndAConsoleAccountGoesToLogin() {
        String name = "lou" + NEXT.incrementAndGet();
        String session = viaProvider("/login/sso", name, "radius-viewers", Map.of()).getCookie(SessionTokens.COOKIE);
        String out = TestForms.form().cookie(SessionTokens.COOKIE, session).header("HX-Request", "true").redirects().follow(false)
                .when().post("/logout").then().statusCode(200).extract().header("HX-Redirect");
        String issuer = settings.text(SettingsRegistry.SSO_ISSUER).replaceAll("/+$", "");
        assertTrue(out.startsWith(issuer + "/logout?") && out.contains("client_id=quarkus-app")
                && out.contains("post_logout_redirect_uri=http%3A%2F%2Flocalhost%3A8081%2Flogin"), out);
        given().cookie(SessionTokens.COOKIE, session).redirects().follow(false).when().get("/").then().statusCode(302);

        String ada = passwordSession("ada");
        TestForms.form().cookie(SessionTokens.COOKIE, ada).header("HX-Request", "true").redirects().follow(false).when().post("/logout")
                .then().statusCode(200).header("HX-Redirect", "/login");
    }
}
