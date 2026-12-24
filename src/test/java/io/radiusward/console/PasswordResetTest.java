/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.radiusward.console.mail.MailMessage;
import io.radiusward.console.mail.MailSender;
import io.radiusward.console.mail.MemoryMailSender;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Password reset by e-mail, turned on: the request, the link, saving, and every way a link stops working. */
@QuarkusTest
@TestProfile(PasswordResetTest.On.class)
class PasswordResetTest {

    public static class On implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "console.password-reset.enabled", "true",
                    "console.public-url", "https://console.example.org/",
                    "console.password-reset.per-address-per-hour", "5");
        }
    }

    private static final AtomicInteger NEXT = new AtomicInteger();
    private static final Pattern LINK = Pattern.compile("https://console\\.example\\.org/reset/([A-Za-z0-9_-]{43})");

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    MailSender mailer;

    @Inject
    AuditLog audit;

    /** A member whose password is their name, with an e-mail address unless {@code email} is null. */
    private String member(String role, String email) {
        String name = "m" + NEXT.incrementAndGet();
        ((MemoryConsoleUsers) ClientProxy.unwrap(users))
                .create(new NewOperator(name, "Mia Example", role, hashes.rehash(name + "-password"), false, null, "test"), Instant.now());
        if (email != null) {
            users.setEmail(name, email.replace("NAME", name));
        }
        return name;
    }

    /** Each request from its own address, so the per-address limit only counts where a test means it to. */
    private static Response ask(String name) {
        return ask(name, "198.51.100." + (NEXT.incrementAndGet() % 250 + 1));
    }

    private static Response ask(String name, String address) {
        return TestForms.form().header("X-Forwarded-For", address).formParam("name", name).redirects().follow(false)
                .when().post("/login/forgot");
    }

    private List<MailMessage> mailsTo(String address, int atLeast) {
        return ((MemoryMailSender) ClientProxy.unwrap(mailer)).sentTo(address);
    }

    private static String token(MailMessage mail) {
        Matcher m = LINK.matcher(mail.text());
        assertTrue(m.find(), mail.text());
        assertTrue(mail.html().contains(m.group()), "the same link in the HTML part");
        return m.group(1);
    }

    private String lastSentenceAbout(String name) {
        return audit.recent(200).stream().filter(e -> name.equals(e.objectId())).findFirst().map(AuditEntry::sentence).orElse("");
    }

    private static String logIn(String name, String password) {
        Response r = TestForms.form().header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", password).redirects().follow(false).when().post("/login");
        String location = r.getHeader("Location");
        return location != null && location.contains("error") ? null : r.getCookie(SessionTokens.COOKIE);
    }

    @Test
    void aLinkGoesToTheMembersAddressFromTheConfiguredUrlNeverFromTheRequest() {
        String name = member("operator", "NAME@example.org");
        Response r = TestForms.form().header("X-Forwarded-For", "198.51.100.7").header("Host", "evil.example")
                .formParam("name", name).redirects().follow(false).when().post("/login/forgot");
        r.then().statusCode(303).header("Location", endsWith("/login/forgot?sent=" + name));
        List<MailMessage> mails = mailsTo(name + "@example.org", 1);
        assertEquals(1, mails.size());
        MailMessage mail = mails.getFirst();
        assertEquals("Set a new password for the radiusward console", mail.subject());
        token(mail);
        assertFalse(mail.text().contains("evil.example"));
        assertTrue(mail.text().contains("Hello Mia,") && mail.text().contains("from 198.51.100.7"), mail.text());
        assertEquals("Sent a password reset link to the e-mail address of " + name, lastSentenceAbout(name));
        given().when().get("/login/forgot?sent=" + name).then().body(containsString("If <b>" + name + "</b> exists"));
    }

    @Test
    void everyNameGetsTheSameAnswerAndOnlyTheAuditLogSaysWhy() {
        String admin = member("admin", "NAME@example.org");
        String noAddress = member("viewer", null);
        String disabled = member("viewer", "NAME@example.org");
        users.setStatus(disabled, io.radiusward.console.operator.Account.Status.DISABLED);
        String unknown = "nobody" + NEXT.incrementAndGet();
        for (String name : List.of(admin, noAddress, disabled, unknown)) {
            ask(name).then().statusCode(303).header("Location", endsWith("/login/forgot?sent=" + name));
        }
        assertTrue(mailsTo(admin + "@example.org", 1).isEmpty() && mailsTo(disabled + "@example.org", 1).isEmpty());
        assertTrue(lastSentenceAbout(admin).endsWith(": admins don't reset by e-mail (another admin or the admin tool does)"));
        assertTrue(lastSentenceAbout(noAddress).endsWith(": no e-mail address"));
        assertTrue(lastSentenceAbout(disabled).endsWith(": the account is disabled"));
        assertTrue(lastSentenceAbout(unknown).endsWith(": no such team member"));
    }

    @Test
    void openingChangesNothingSavingSetsThePasswordEndsSessionsAndMailsTheMember() {
        String name = member("viewer", "NAME@example.org");
        String before = logIn(name, name + "-password");
        assertTrue(before != null);
        ask(name);
        String token = token(mailsTo(name + "@example.org", 1).getFirst());
        String hash = users.find(name).orElseThrow().passwordHash();

        given().when().get("/reset/" + token).then().statusCode(200).header("Cache-Control", "no-store")
                .body(containsString("For <b>" + name + "</b> (Mia Example)"));
        assertEquals(hash, users.find(name).orElseThrow().passwordHash(), "opening the link changed nothing");

        TestForms.form().formParam("password", "a long new phrase").formParam("again", "another long phrase")
                .when().post("/reset/" + token).then().statusCode(400).body(containsString("The two passwords differ."));
        TestForms.form().formParam("password", "short").formParam("again", "short")
                .when().post("/reset/" + token).then().statusCode(400).body(containsString("12"));
        TestForms.form().formParam("password", "a long new phrase").formParam("again", "a long new phrase").redirects().follow(false)
                .when().post("/reset/" + token).then().statusCode(303).header("Location", endsWith("/login?changed=1"));

        assertEquals("Set a new password with an e-mail link (1 session ended)", lastSentenceAbout(name));
        given().cookie(SessionTokens.COOKIE, before).redirects().follow(false).when().get("/").then().statusCode(302);
        assertTrue(logIn(name, "a long new phrase") != null, "the new password works");
        assertTrue(logIn(name, name + "-password") == null, "the old one does not");
        List<MailMessage> mails = mailsTo(name + "@example.org", 2);
        assertEquals("Your radiusward console password was changed", mails.get(1).subject());
        given().when().get("/login?changed=1").then().body(containsString("Your password is changed."));

        given().when().get("/reset/" + token).then().body(containsString("This link has expired"));
        TestForms.form().formParam("password", "yet another phrase").formParam("again", "yet another phrase")
                .when().post("/reset/" + token).then().body(containsString("This link has expired"));
    }

    @Test
    void aNewerLinkAPasswordChangedAnotherWayOrARemovedAddressEndTheLink() {
        String name = member("operator", "NAME@example.org");
        ask(name);
        String first = token(mailsTo(name + "@example.org", 1).getFirst());
        ask(name);
        String second = token(mailsTo(name + "@example.org", 2).get(1));
        given().when().get("/reset/" + first).then().body(containsString("This link has expired"));
        given().when().get("/reset/" + second).then().body(containsString("Set a new password"));

        users.setPassword(name, hashes.hashNew("changed by an admin"), true, Instant.now().plus(Duration.ofDays(7)), Instant.now());
        given().when().get("/reset/" + second).then().body(containsString("This link has expired"));

        ask(name);
        String third = token(mailsTo(name + "@example.org", 3).get(2));
        users.setEmail(name, null);
        given().when().get("/reset/" + third).then().body(containsString("This link has expired"));
        given().when().get("/reset/not-a-token").then().body(containsString("This link has expired"));
    }

    @Test
    void atMostThreeLinksAnHourPerNameAndFiveRequestsPerAddress() {
        String name = member("viewer", "NAME@example.org");
        for (int i = 0; i < 4; i++) {
            ask(name).then().statusCode(303);
        }
        assertEquals(3, mailsTo(name + "@example.org", 4).size());
        assertTrue(lastSentenceAbout(name).endsWith(": already 3 links in the last hour"));

        String other = member("viewer", "NAME@example.org");
        for (int i = 0; i < 5; i++) {
            ask("nobody-from-one-address", "192.0.2.99");
        }
        ask(other, "192.0.2.99").then().statusCode(303).header("Location", endsWith("/login/forgot?sent=" + other));
        assertTrue(mailsTo(other + "@example.org", 1).isEmpty(), "the address is over its limit");
        assertTrue(lastSentenceAbout(other).endsWith(": too many requests from this address"));
    }

    @Test
    void theForgotPageAsksForTheNameWhenResetsAreOn() {
        given().when().get("/login/forgot").then().statusCode(200).body(containsString("Send the link"))
                .body(not(containsString("Ask an admin of this console to reset it")));
    }

    @Test
    void myAccountSaysWhenTheAddressCanResetAForgottenPassword() {
        String viewer = member("viewer", "NAME@example.org");
        String admin = member("admin", "NAME@example.org");
        String cookie = logIn(viewer, viewer + "-password");
        given().cookie(SessionTokens.COOKIE, cookie).when().get("/account").then()
                .body(containsString(viewer + "@example.org")).body(containsString("a forgotten password can be reset through it"));
        String adminCookie = logIn(admin, admin + "-password");
        given().cookie(SessionTokens.COOKIE, adminCookie).when().get("/account").then()
                .body(containsString(admin + "@example.org")).body(not(containsString("reset through it")));
    }
}
