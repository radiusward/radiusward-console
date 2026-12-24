/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.vertx.mutiny.core.Vertx;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** The mail sender: the Vert.x client from Settings, or (console.mail.mock, development and tests) memory. */
public class Mail {

    @Produces
    @ApplicationScoped
    MailSender sender(Vertx vertx, Settings settings, @ConfigProperty(name = "console.mail.mock", defaultValue = "false") boolean mock) {
        return mock ? new MemoryMailSender() : new VertxMailSender(vertx, () -> server(settings));
    }

    /** The mail server as Settings say now. */
    public static MailServer server(Settings s) {
        return new MailServer(s.text(SettingsRegistry.MAIL_HOST), s.integer(SettingsRegistry.MAIL_PORT), s.text(SettingsRegistry.MAIL_SECURITY),
                s.text(SettingsRegistry.MAIL_USER), s.secret(SettingsRegistry.MAIL_PASSWORD).orElse(""), s.text(SettingsRegistry.MAIL_FROM));
    }
}
