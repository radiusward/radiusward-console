/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.quarkus.oidc.OidcRequestContext;
import io.quarkus.oidc.OidcTenantConfig;
import io.quarkus.oidc.TenantConfigResolver;
import io.quarkus.oidc.runtime.OidcTenantConfig.ApplicationType;
import io.quarkus.oidc.runtime.OidcTenantConfig.Roles.Source;
import io.smallrye.mutiny.Uni;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The provider for Quarkus' OIDC code flow, built from Settings: only for {@code /login/sso} (sign-in, while it is on)
 * and {@code /login/sso/test} (an admin's test sign-in). The tenant's id carries the settings' fingerprint, so a
 * change in Settings is a new tenant and Quarkus never keeps using the old one.
 */
@ApplicationScoped
public class SsoTenants implements TenantConfigResolver {

    public static final String SIGN_IN = "/login/sso";
    public static final String TEST = "/login/sso/test";

    @Inject
    SsoConfig sso;

    @Override
    public Uni<OidcTenantConfig> resolve(RoutingContext context, OidcRequestContext<OidcTenantConfig> requestContext) {
        String path = context.normalizedPath();
        boolean test = path.equals(TEST);
        if (!(test || path.equals(SIGN_IN)) || !sso.configured() || (!test && !sso.enabled())) {
            return Uni.createFrom().nullItem(); // the default tenant, which is off: no sign-on here
        }
        return Uni.createFrom().item(config(test));
    }

    /** "realm_access.roles", as people write it, in Quarkus' form "realm_access/roles" (a claim inside a claim). */
    static String claimPath(String claim) {
        return claim.strip().replace('.', '/');
    }

    OidcTenantConfig config(boolean test) {
        String id = (test ? "sso-test-" : "sso-") + sso.fingerprint().substring(0, 16);
        return OidcTenantConfig.authServerUrl(sso.issuer())
                .tenantId(id)
                .clientId(sso.clientId())
                .credentials(sso.secret())
                .applicationType(ApplicationType.WEB_APP)
                .roles(Source.accesstoken, claimPath(sso.rolesClaim()))
                .authentication()
                .redirectPath(test ? TEST : SIGN_IN)
                .restorePathAfterRedirect(false)
                .removeRedirectParameters(true)
                .verifyAccessToken(true)
                .scopes("profile", "email")
                .end()
                .build();
    }
}
