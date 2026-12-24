/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jboss.logging.Logger;

/** Development and tests: mails stay in memory (and the log) instead of going out. */
public final class MemoryMailSender implements MailSender {

    private static final Logger LOG = Logger.getLogger(MemoryMailSender.class);

    private final List<MailMessage> sent = new CopyOnWriteArrayList<>();
    private final List<MailServer> tests = new CopyOnWriteArrayList<>();
    private volatile Status last;

    @Override
    public java.util.Optional<Status> lastResult() {
        return java.util.Optional.ofNullable(last);
    }

    @Override
    public void send(MailMessage message) {
        sent.add(message);
        last = new Status(java.time.Instant.now(), true, "kept in memory");
        LOG.infof("mail kept in memory, not sent: \"%s\" to %s", message.subject(), message.to());
    }

    @Override
    public String test(MailServer server, MailMessage message) {
        tests.add(server);
        sent.add(message);
        last = new Status(java.time.Instant.now(), true, "test kept in memory");
        return "kept in memory (development): would go through " + server.host() + ":" + server.port();
    }

    /** The mails sent to {@code to}, oldest first. */
    public List<MailMessage> sentTo(String to) {
        return sent.stream().filter(m -> m.to().equalsIgnoreCase(to)).toList();
    }

    /** The servers tests went through, oldest first. */
    public List<MailServer> tests() {
        return List.copyOf(tests);
    }
}
