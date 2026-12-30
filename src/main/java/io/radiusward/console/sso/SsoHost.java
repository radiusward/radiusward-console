/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.radiusward.console.WebAddress;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.net.URI;

/**
 * Sign-on goes through the console's own address: the provider sends the browser back to the address it started from,
 * and only addresses its client lists are accepted. A visit to {@code /login/sso} on another address (127.0.0.1 for
 * localhost, an internal name) first goes to the console's address from Settings, before the code flow starts.
 */
@ApplicationScoped
public class SsoHost {

    @Inject
    Settings settings;

    void route(@Observes Router router) {
        router.route("/login/sso*").order(-1000).handler(this::toPublicAddress);
    }

    void toPublicAddress(RoutingContext context) {
        String configured = settings.text(SettingsRegistry.PUBLIC_URL).strip();
        URI target = target(configured, context.request().scheme(), context.request().authority() == null ? null
                : context.request().authority().toString(), context.request().uri());
        if (target == null) {
            context.next();
        } else {
            context.response().setStatusCode(302).putHeader("Location", target.toString()).end();
        }
    }

    /** Where to go first, or {@code null} to stay: only when the console's address is set and the request is elsewhere. */
    static URI target(String configured, String scheme, String authority, String uri) {
        if (configured.isEmpty() || authority == null) {
            return null;
        }
        URI pub = URI.create(WebAddress.withoutEndSlashes(configured));
        if (pub.getHost() == null || (pub.getScheme().equalsIgnoreCase(scheme) && pub.getRawAuthority().equalsIgnoreCase(authority))) {
            return null;
        }
        return URI.create(pub.getScheme() + "://" + pub.getRawAuthority() + uri);
    }
}
