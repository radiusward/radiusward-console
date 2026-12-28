/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.vertx.ext.mail.LoginOption;
import io.vertx.ext.mail.MailConfig;
import io.vertx.ext.mail.StartTLSOptions;
import io.vertx.mutiny.core.Vertx;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/** Mail as it goes out, to a mail server inside the test, and what Settings says when it does not. */
class VertxMailSenderTest {

    private static final Vertx VERTX = Vertx.vertx();
    private static final MailMessage HELLO = new MailMessage("jade@example.org", "Your link", "in text", "<p>in html</p>");

    private final AtomicReference<MailServer> settings = new AtomicReference<>();
    private final VertxMailSender mail = new VertxMailSender(VERTX, settings::get);

    @AfterAll
    static void stop() {
        VERTX.close().await().atMost(Duration.ofSeconds(10));
    }

    private static MailServer at(int port, String security, String user, String password) {
        return new MailServer("127.0.0.1", port, security, user, password, "console@example.org");
    }

    private MailSender.Status outcomeAfter(Instant before) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            MailSender.Status s = mail.lastResult().orElse(null);
            if (s != null && !s.at().isBefore(before)) {
                return s;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no outcome within 10 s");
    }

    @Test
    void aMailArrivesWithBothPartsAndNoLoginWithoutAUser() throws Exception {
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.TAKES)) {
            settings.set(at(smtp.port(), "none", " ", null));
            assertTrue(mail.lastResult().isEmpty(), "none sent yet");
            Instant t = Instant.now();
            mail.send(HELLO);
            MailSender.Status s = outcomeAfter(t);
            assertTrue(s.ok() && s.message().equals("accepted by 127.0.0.1"), s.toString());
            String told = smtp.told();
            assertTrue(told.contains("MAIL FROM:<console@example.org>") && told.contains("RCPT TO:<jade@example.org>")
                    && told.contains("Subject: Your link") && told.contains("in text") && told.contains("<p>in html</p>"), told);
            assertFalse(told.contains("AUTH "), told);
        }
    }

    @Test
    void aChangeInSettingsHoldsFromTheNextMail() throws Exception {
        try (FakeSmtp first = new FakeSmtp(FakeSmtp.Mood.TAKES);
                FakeSmtp second = new FakeSmtp(FakeSmtp.Mood.TAKES)) {
            settings.set(at(first.port(), "none", null, null));
            Instant t = Instant.now();
            mail.send(HELLO);
            outcomeAfter(t);
            settings.set(at(second.port(), "none", "relay", "s3cret"));
            t = Instant.now();
            mail.send(HELLO);
            assertTrue(outcomeAfter(t).ok());
            assertEquals(1, first.lines.stream().filter(l -> l.startsWith("RCPT")).count(), first.told());
            assertTrue(second.told().contains("RCPT TO:<jade@example.org>"), second.told());
            String login = Base64.getEncoder().encodeToString("\0relay\0s3cret".getBytes());
            assertTrue(second.told().contains(login), "logs in as the user in Settings: " + second.told());
        }
    }

    @Test
    void aRefusedMailIsRememberedWithTheServersReason() throws Exception {
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.NO_RECIPIENT)) {
            settings.set(at(smtp.port(), "none", null, null));
            Instant t = Instant.now();
            mail.send(HELLO);
            MailSender.Status s = outcomeAfter(t);
            assertTrue(!s.ok() && s.message().contains("no such mailbox"), s.toString());
        }
    }

    @Test
    void withoutAMailServerNothingIsTried() {
        settings.set(new MailServer(" ", 587, "starttls", "", "", "console@example.org"));
        mail.send(HELLO);
        assertTrue(mail.lastResult().isEmpty());
        assertEquals("not sent: enter the mail server and the From address first",
                mail.test(new MailServer("mail.example.org", 587, "starttls", "", "", null), HELLO));
    }

    @Test
    void theTestInSettingsSaysWhatTheServerSaid() throws Exception {
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.TAKES)) {
            assertEquals("accepted by 127.0.0.1:" + smtp.port(), mail.test(at(smtp.port(), "none", "", ""), HELLO));
            assertEquals("test accepted by 127.0.0.1", mail.lastResult().orElseThrow().message());
        }
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.NO_LOGIN)) {
            String said = mail.test(at(smtp.port(), "none", "relay", "wrong-pass"), HELLO);
            assertTrue(said.startsWith("not sent: ") && said.contains("wrong user or password"), said);
            assertFalse(said.contains("wrong-pass"), said);
            assertTrue(mail.lastResult().orElseThrow().message().startsWith("test not sent: "));
        }
    }

    @Test
    void aServerWithoutEncryptionGetsNoPasswordWhenStarttlsIsAsked() throws Exception {
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.TAKES)) {
            String said = mail.test(at(smtp.port(), "starttls", "relay", "s3cret"), HELLO);
            assertTrue(said.startsWith("not sent: "), said);
            assertFalse(smtp.told().contains("AUTH") || smtp.told().contains("RCPT"), smtp.told());
        }
    }

    @Test
    void aServerThatIsNotThereOrSaysNothing() throws Exception {
        int free;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            free = s.getLocalPort();
        }
        String refused = mail.test(at(free, "none", "", ""), HELLO);
        assertTrue(refused.startsWith("not sent: ") && refused.toLowerCase().contains("refused"), refused);
        try (FakeSmtp smtp = new FakeSmtp(FakeSmtp.Mood.SILENT)) {
            assertEquals("not sent: 127.0.0.1 did not answer within 2 seconds",
                    // a short wait only here: a busy machine may need longer to be refused
                    new VertxMailSender(VERTX, settings::get, Duration.ofSeconds(2)).test(at(smtp.port(), "none", "", ""), HELLO));
        }
    }

    @Test
    void howItIsEncrypted() {
        MailConfig tls = VertxMailSender.config(at(465, "tls", "relay", null));
        assertTrue(tls.isSsl() && tls.getStarttls() == StartTLSOptions.DISABLED);
        assertTrue(tls.getLogin() == LoginOption.REQUIRED && tls.getPassword().isEmpty(), "a user without a password");
        MailConfig start = VertxMailSender.config(at(587, "starttls", null, null));
        assertTrue(!start.isSsl() && start.getStarttls() == StartTLSOptions.REQUIRED && start.getLogin() == LoginOption.DISABLED);
        assertNull(start.getUsername());
        MailConfig plain = VertxMailSender.config(at(25, "none", "", ""));
        assertTrue(!plain.isSsl() && plain.getStarttls() == StartTLSOptions.DISABLED);
    }

    @Test
    void theLogNamesTheServerWithoutItsPassword() {
        assertEquals("MailServer[127.0.0.1:587 starttls as relay]", at(587, "starttls", "relay", "s3cret").toString());
        assertEquals("MailServer[127.0.0.1:25 none]", at(25, "none", "", "s3cret").toString());
    }
}
