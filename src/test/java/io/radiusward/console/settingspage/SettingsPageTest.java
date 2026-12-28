/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settingspage;

import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.mail.MailSender;
import io.radiusward.console.mail.MemoryMailSender;
import io.radiusward.console.session.SessionConfig;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.radiusward.console.signin.LoginConfig;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The Settings page in its own console (settings changed here must not reach other tests); one value fixed by configuration. */
@QuarkusTest
@TestProfile(SettingsPageTest.Own.class)
class SettingsPageTest {

    public static class Own implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("console.login.lock-after", "8");
        }
    }

    @Inject
    Settings settings;

    @Inject
    SessionConfig sessions;

    @Inject
    LoginConfig login;

    @Inject
    MailSender mail;

    @Inject
    AuditLog audit;

    private static String page(String session) {
        return given().cookie(SessionTokens.COOKIE, session).when().get("/settings").then().statusCode(200).extract().asString();
    }

    private static long version(String html) {
        Matcher m = Pattern.compile("name=\"version\" value=\"(-?\\d+)\"").matcher(html);
        assertTrue(m.find(), "the page carries its version");
        return Long.parseLong(m.group(1));
    }

    private static Response save(String session, long version, String... kv) {
        var form = TestForms.form().cookie(SessionTokens.COOKIE, session).formParam("version", version).redirects().follow(false);
        for (int i = 0; i < kv.length; i += 2) {
            form = form.formParam(kv[i], kv[i + 1]);
        }
        return form.when().post("/settings");
    }

    @Test
    void onlyAdminsSeeSettingsAndAValueFixedByTheConfigurationIsReadOnly() {
        given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/settings").then().statusCode(403);
        String html = page(session("ada"));
        assertTrue(html.contains("<h2>Sign-in and security</h2>") && html.contains("<h2>Mail server</h2>"), html);
        assertTrue(html.contains("href=\"/settings\""), "in the navigation");
        Matcher lockAfter = Pattern.compile("<input[^>]*name=\"console\\.login\\.lock-after\"[^>]*>").matcher(html);
        assertTrue(lockAfter.find() && lockAfter.group().contains("disabled"), "fixed: not editable");
        assertTrue(html.contains("wrong passwords before the lock: set by the configuration (CONSOLE_LOGIN_LOCK_AFTER), so it can&#39;t be changed here"), html);
    }

    @Test
    void onOffSettingsAreSwitchesAndSignInShowsItsChoiceRedirectsAndWhatAsksForThePassword() {
        String html = page(session("ada"));
        assertTrue(html.contains("class=\"switch\" role=\"switch\" name=\"console.password.reset.enabled\"")
                || html.contains("aria-label=\"Password reset by e-mail\""), "reset is a switch");
        assertTrue(html.contains("class=\"switch\" role=\"switch\"") && !html.contains("aria-label=\"One-time code for admins\"")
                && html.contains("admins: never, another admin resets them") && !html.contains("<input type=\"checkbox\" disabled>"),
                "a switch turns something on, a checkbox picks who: " + html);
        assertTrue(html.contains("Team members log in with") && html.contains("value=\"false\" checked") && html.contains(
                "> console accounts</label>") && html.contains("(OpenID Connect)</label>"), "a choice, as the mockup: " + html);
        assertTrue(html.contains("id=\"sso-redirect\"") && html.contains("data-copy=\"sso-redirect-test\"")
                && html.matches("(?s).*value=\"https?://[^\"<>]+/login/sso\" readonly.*")
                && html.matches("(?s).*value=\"https?://[^\"<>]+/login/sso/test\" readonly.*")
                && html.contains("Taken from this page's address"), "both redirect addresses, to copy: " + html);
        assertTrue(html.contains("Confirm the password before") && html.contains("<span class=\"badge ok\">always on</span>")
                && html.contains("disconnecting sessions"), "what asks for the password");
    }

    @Test
    void aSaveAppliesAtOnceAndIsInTheAuditLog() {
        String ada = session("ada");
        save(ada, version(page(ada)), SettingsRegistry.LOCK_FOR, "20M", SettingsRegistry.LOCK_AFTER, "3").then()
                .statusCode(303).header("Location", endsWith("/settings?saved=1"));
        assertEquals(Duration.ofMinutes(20), login.lockFor(), "the sign-in lock follows at once");
        assertEquals(8, login.lockAfter(), "the fixed value stays");
        assertEquals("Changed lock after wrong passwords: 15 min → 20 min",
                audit.recent(5).stream().filter(e -> "Settings".equals(e.area())).findFirst().orElseThrow().sentence());
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings?saved=1").then()
                .body(containsString("Saved 1 change; it applies now")).body(containsString("title=\"saved by ada")).body(containsString("lock after wrong passwords: default 15 min"));
    }

    @Test
    void weakeningAsksForThePasswordFirst() {
        String ada = session("ada");
        Duration before = sessions.idleTimeout();
        String html = save(ada, version(page(ada)), SettingsRegistry.IDLE, "2H").then().statusCode(200).extract().asString();
        assertTrue(html.contains("Confirm it's you") && html.contains("<b>session ends when unused</b>"), html);
        assertTrue(html.contains("value=\"2H\""), "the typed value is kept");
        assertEquals(before, sessions.idleTimeout(), "not saved yet");
        save(ada, version(html), SettingsRegistry.IDLE, "2H", "confirmPassword", "wrong").then().statusCode(200)
                .body(containsString("That password or code is not right."));
        save(ada, version(html), SettingsRegistry.IDLE, "2H", "confirmPassword", "ada").then().statusCode(303);
        assertEquals(Duration.ofHours(2), sessions.idleTimeout());
    }

    @Test
    void badValuesKeepWhatWasTypedAndAnOutdatedPageIsRefused() {
        String ada = session("ada");
        long v = version(page(ada));
        String html = save(ada, v, SettingsRegistry.BCRYPT, "20").then().statusCode(400).extract().asString();
        assertTrue(html.contains("between 10 and 14") && html.contains("value=\"20\"") && html.contains("Nothing was saved"), html);
        save(ada, v - 1, SettingsRegistry.MAIL_PORT, "2525").then().statusCode(409)
                .body(containsString("Another admin saved Settings while you were editing"));
    }

    @Test
    void theMailTestUsesTheTypedServerWithoutSavingAndASecretIsNeverShown() {
        String ada = session("ada");
        long v = version(page(ada));
        String html = TestForms.form().cookie(SessionTokens.COOKIE, ada).formParam("version", v)
                .formParam(SettingsRegistry.MAIL_HOST, "smtp.typed.example").formParam(SettingsRegistry.MAIL_PORT, "2525")
                .formParam("testTo", "ada@example.org").when().post("/settings/mail-test").then().statusCode(200).extract().asString();
        assertTrue(html.contains("To ada@example.org: kept in memory (development): would go through smtp.typed.example:2525"), html);
        assertTrue(html.contains("value=\"smtp.typed.example\""), "the typed value stays on the page");
        MemoryMailSender memory = (MemoryMailSender) ClientProxy.unwrap(mail);
        assertEquals("smtp.typed.example", memory.tests().getLast().host());
        assertEquals("localhost", settings.text(SettingsRegistry.MAIL_HOST), "nothing saved");

        save(ada, version(page(ada)), SettingsRegistry.MAIL_PASSWORD, "hunter2-mail").then().statusCode(303);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings").then()
                .body(not(containsString("hunter2"))).body(containsString("set · type to replace"));
        assertEquals("hunter2-mail", settings.secret(SettingsRegistry.MAIL_PASSWORD).orElseThrow());
    }

    @Test
    void aTestMailTakesTheSavedPasswordOnlyToTheSavedServer() {
        String ada = session("ada");
        save(ada, version(page(ada)), SettingsRegistry.MAIL_PASSWORD, "saved-mail-pw", SettingsRegistry.MAIL_USER, "relay")
                .then().statusCode(303);
        MemoryMailSender memory = (MemoryMailSender) ClientProxy.unwrap(mail);
        assertTrue(mailTest(ada).contains("kept in memory"));
        assertEquals("saved-mail-pw", memory.tests().getLast().password(), "the saved server");
        int tests = memory.tests().size();
        String port = String.valueOf(settings.integer(SettingsRegistry.MAIL_PORT) + 1);
        String security = settings.text(SettingsRegistry.MAIL_SECURITY).equals("none") ? "tls" : "none";
        for (String[] typed : new String[][] {{SettingsRegistry.MAIL_HOST, "smtp.other.example"},
            {SettingsRegistry.MAIL_PORT, port}, {SettingsRegistry.MAIL_SECURITY, security}}) {
            String html = mailTest(ada, typed);
            assertTrue(html.contains("not sent: type the mail password too"), typed[0] + ": " + html);
        }
        assertEquals(tests, memory.tests().size(), "nothing went out");
        mailTest(ada, SettingsRegistry.MAIL_HOST, "smtp.other.example", SettingsRegistry.MAIL_PASSWORD, "typed-pw");
        assertEquals("typed-pw", memory.tests().getLast().password());
        mailTest(ada, SettingsRegistry.MAIL_HOST, "smtp.other.example", SettingsRegistry.MAIL_USER, "");
        assertEquals("", memory.tests().getLast().password(), "no login: tried without the password");
    }

    private static String mailTest(String session, String... typed) {
        var form = TestForms.form().cookie(SessionTokens.COOKIE, session).formParam("version", version(page(session)))
                .formParam("testTo", "ada@example.org");
        for (int i = 0; i < typed.length; i += 2) {
            form.formParam(typed[i], typed[i + 1]);
        }
        return form.when().post("/settings/mail-test").then().statusCode(200).extract().asString();
    }

    @Test
    void keepingDataAndModulesWithAModuleSwitchedOffOnlyAfterARestart() {
        String ada = session("ada");
        String html = page(ada);
        assertTrue(html.contains("<h2>Keeping data</h2>") && html.contains("<h2>Modules</h2>"), html);
        assertTrue(html.contains("name=\"console.audit.keep\" value=\"400D\""), html);
        assertTrue(html.contains("<td>Team</td>") && html.contains("always on: a core page"), "core modules have no switch");
        save(ada, version(html), "present.console.modules.analytics.enabled", "1").then().statusCode(303)
                .header("Location", endsWith("/settings?saved=1&restart=1"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings?saved=1&restart=1").then()
                .body(containsString("Saved 1 change; it applies after a restart of the console."));
        assertTrue(!settings.bool("console.modules.analytics.enabled"), "saved off");
        String after = page(ada);
        assertTrue(after.contains("<td>Analytics</td>") && after.contains("on <span class=\"badge warn\">off after a restart</span>"), after);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/analytics").then().statusCode(200); // still on until a restart
        given().cookie(SessionTokens.COOKIE, ada).when().get("/audit").then().body(containsString("Kept for 400 days."));
    }

    @Test
    void aSecretTypedWithAChangeThatAsksForThePasswordIsNotLostOnTheWay() {
        String ada = session("ada");
        String confirm = save(ada, version(page(ada)), SettingsRegistry.MAIL_PASSWORD, "typed-before-confirm",
                SettingsRegistry.MAIL_SECURITY, "none").then().statusCode(200).header("Cache-Control", "no-store").extract().asString();
        assertTrue(confirm.contains("Confirm it&#39;s you") || confirm.contains("Confirm it's you"), confirm);
        Matcher secret = Pattern.compile("<input[^>]*name=\"console\\.mail\\.password\"[^>]*>").matcher(confirm);
        assertTrue(secret.find() && secret.group().contains("value=\"typed-before-confirm\"") && secret.group().contains("type=\"password\""),
                "kept, hidden, in its password field for the confirming save");
        save(ada, version(confirm), SettingsRegistry.MAIL_PASSWORD, "typed-before-confirm", SettingsRegistry.MAIL_SECURITY, "none",
                "confirmPassword", "ada").then().statusCode(303);
        assertEquals("typed-before-confirm", settings.secret(SettingsRegistry.MAIL_PASSWORD).orElseThrow());
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings").then()
                .body(not(containsString("typed-before-confirm"))); // a saved secret is never in the page
    }

    @Test
    void aChangedSettingOffersResetToDefaultAndTheMailCardShowsTheLastMail() {
        String ada = session("ada");
        String before = page(ada);
        assertTrue(!before.contains("data-reset-for=\"console.report.none\""));
        save(ada, version(before), SettingsRegistry.MAIL_PORT, "2525").then().statusCode(303);
        String after = page(ada);
        assertTrue(after.contains("data-reset-for=\"console.mail.port\" data-reset-to=\"587\""), "beside the changed one");
        assertTrue(!after.contains("data-reset-for=\"console.mail.host\""), "not beside one at its default");
        TestForms.form().cookie(SessionTokens.COOKIE, ada).formParam("version", version(after)).formParam("testTo", "ada@example.org")
                .when().post("/settings/mail-test").then().statusCode(200);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/settings").then().body(containsString("last mail sent "));
    }

    @Test
    void connectionsAreCheckedForAdminsAndSayWhatAnswers() {
        given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/settings/connections").then().statusCode(403);
        String html = given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/settings/connections").then().statusCode(200)
                .extract().asString();
        assertTrue(html.contains("The console&#39;s database") || html.contains("The console's database"), html);
        assertTrue(html.contains("development only: nothing is kept across a restart"), "the memory store says so");
        assertTrue(html.contains("RADIUS servers&#39; API") || html.contains("RADIUS servers' API"));
        assertTrue(html.contains(">Mail server</td>") && html.contains("Check again"), html);
        assertTrue(!html.contains("<html"), "a part of the page, loaded into it");
    }

    @Test
    void aConnectionThatFailsSaysWhyInPlainWords() {
        assertEquals("connection refused: nothing listens there",
                Connections.reason(new java.net.ConnectException(null)));
        assertEquals("connection refused: nothing listens there",
                Connections.reason(new java.io.IOException(new java.net.ConnectException())));
        assertEquals("no answer within 3 s", Connections.reason(new java.net.http.HttpConnectTimeoutException("x")));
        assertEquals("unknown host name", Connections.reason(new java.net.UnknownHostException("db.example")));
    }
}
