/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import io.radiusward.console.mail.MailMessage;
import io.radiusward.console.mail.MailSender;
import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The two mails of a password reset, through the console's {@link MailSender} (the mail server in Settings). Sending
 * never holds up a page: it goes out in the background, and a failure is logged (never the link).
 */
@ApplicationScoped
public class ResetMails {

    @Inject
    MailSender mailer;

    @Inject
    @Location("mail/reset-link.txt")
    Template linkText;

    @Inject
    @Location("mail/reset-link.html")
    Template linkHtml;

    @Inject
    @Location("mail/password-changed.txt")
    Template changedText;

    @Inject
    @Location("mail/password-changed.html")
    Template changedHtml;

    /** What a mail says, besides the link. */
    public record About(String name, String greeting, String host, String when, String until, String from) {}

    void resetLink(String to, About about, String link) {
        mailer.send(new MailMessage(to, "Set a new password for the radiusward console",
                linkText.data("a", about).data("link", link).render(), linkHtml.data("a", about).data("link", link).render()));
    }

    void passwordChanged(String to, About about, String loginUrl) {
        mailer.send(new MailMessage(to, "Your radiusward console password was changed",
                changedText.data("a", about).data("login", loginUrl).render(),
                changedHtml.data("a", about).data("login", loginUrl).render()));
    }
}
