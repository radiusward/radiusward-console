/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

/** Sends the console's mails through the mail server in Settings. */
public interface MailSender {

    /** How the last mail (or test) went, on this console. */
    record Status(java.time.Instant at, boolean ok, String message) {}

    /** The last mail's outcome since the console started, if any. */
    default java.util.Optional<Status> lastResult() {
        return java.util.Optional.empty();
    }

    /** Sends in the background; never holds up a page. A failure is logged (never the mail's content). */
    void send(MailMessage message);

    /** Sends one test mail through {@code server} (settings as typed, maybe unsaved) and waits: what the server said. */
    String test(MailServer server, MailMessage message);
}
