/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

import io.vertx.ext.mail.LoginOption;
import io.vertx.ext.mail.MailConfig;
import io.vertx.ext.mail.StartTLSOptions;
import io.vertx.mutiny.core.Vertx;
import io.vertx.mutiny.ext.mail.MailClient;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.jboss.logging.Logger;

/**
 * Mail through the Vert.x mail client (the library Quarkus' mailer is built on), configured from Settings at run
 * time: Quarkus' mailer reads its settings only at start, Settings change while the console runs. The client is
 * rebuilt when the mail server settings change.
 */
public final class VertxMailSender implements MailSender {

    private static final Logger LOG = Logger.getLogger(VertxMailSender.class);
    private static final Duration TEST_WAIT = Duration.ofSeconds(20);

    private final Vertx vertx;
    private final Supplier<MailServer> current;
    private final Duration testWait;
    private MailServer built;
    private MailClient client;
    private volatile Status last;

    @Override
    public java.util.Optional<Status> lastResult() {
        return java.util.Optional.ofNullable(last);
    }

    public VertxMailSender(Vertx vertx, Supplier<MailServer> current) {
        this(vertx, current, TEST_WAIT);
    }

    VertxMailSender(Vertx vertx, Supplier<MailServer> current, Duration testWait) {
        this.vertx = vertx;
        this.current = current;
        this.testWait = testWait;
    }

    @Override
    public void send(MailMessage message) {
        MailServer server = current.get();
        if (!server.configured()) {
            LOG.errorf("mail \"%s\" not sent: no mail server in Settings", message.subject());
            return;
        }
        client(server).sendMail(mail(server, message)).subscribe().with(
                done -> {
                    last = new Status(java.time.Instant.now(), true, "accepted by " + server.host());
                    LOG.debugf("mail \"%s\" sent", message.subject());
                },
                failure -> {
                    last = new Status(java.time.Instant.now(), false, String.valueOf(failure.getMessage()));
                    LOG.errorf("mail \"%s\" not sent through %s: %s", message.subject(), server, failure.getMessage());
                });
    }

    @Override
    public String test(MailServer server, MailMessage message) {
        if (!server.configured()) {
            return "not sent: enter the mail server and the From address first";
        }
        MailClient once = MailClient.create(vertx, config(server));
        try {
            once.sendMail(mail(server, message)).await().atMost(testWait);
            last = new Status(java.time.Instant.now(), true, "test accepted by " + server.host());
            return "accepted by " + server.host() + ":" + server.port();
        } catch (RuntimeException e) {
            String why = e instanceof io.smallrye.mutiny.TimeoutException
                    ? server.host() + " did not answer within " + testWait.toSeconds() + " seconds"
                    : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            last = new Status(java.time.Instant.now(), false, "test not sent: " + why);
            return "not sent: " + why;
        } finally {
            once.close().subscribe().with(x -> {}, x -> {});
        }
    }

    /** The client for the current settings; a new one when they changed. */
    private synchronized MailClient client(MailServer server) {
        if (client == null || !server.equals(built)) {
            if (client != null) {
                client.close().subscribe().with(x -> {}, x -> {});
            }
            client = MailClient.create(vertx, config(server));
            built = server;
        }
        return client;
    }

    static MailConfig config(MailServer s) {
        MailConfig c = new MailConfig().setHostname(s.host().strip()).setPort(s.port());
        switch (s.security()) {
            case "tls" -> c.setSsl(true).setStarttls(StartTLSOptions.DISABLED);
            case "none" -> c.setSsl(false).setStarttls(StartTLSOptions.DISABLED);
            default -> c.setSsl(false).setStarttls(StartTLSOptions.REQUIRED);
        }
        if (s.username() != null && !s.username().isBlank()) {
            c.setUsername(s.username().strip()).setPassword(s.password() == null ? "" : s.password()).setLogin(LoginOption.REQUIRED);
        } else {
            c.setLogin(LoginOption.DISABLED);
        }
        return c;
    }

    private static io.vertx.ext.mail.MailMessage mail(MailServer s, MailMessage m) {
        return new io.vertx.ext.mail.MailMessage().setFrom(s.from()).setTo(List.of(m.to())).setSubject(m.subject())
                .setText(m.text()).setHtml(m.html());
    }
}
