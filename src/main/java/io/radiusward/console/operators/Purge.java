/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import io.quarkus.scheduler.Scheduled;
import io.radiusward.console.operator.Operators;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import org.jboss.logging.Logger;

/** Every night (Quarkus' scheduler): operators deleted more than 30 days ago, and audit entries past their time. Safe on every replica. */
@ApplicationScoped
public class Purge {

    private static final Logger LOG = Logger.getLogger(Purge.class);

    @Inject
    Operators operators;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    @Inject
    io.radiusward.console.settings.Settings settings;

    @Scheduled(cron = "{console.operators.purge-cron:0 15 3 * * ?}", identity = "purge-deleted-operators")
    void purgeDeletedOperators() {
        var gone = operators.purge(Instant.now());
        if (!gone.isEmpty()) {
            LOG.infof("purged %d operator(s) deleted more than 30 days ago: %s", gone.size(), gone);
        }
    }

    @Inject
    io.radiusward.console.reset.PasswordReset resets;

    /** Every night: password reset links older than a day go. */
    @Scheduled(cron = "{console.password-reset.purge-cron:0 45 3 * * ?}", identity = "purge-reset-links")
    void purgeResetLinks() {
        resets.purge(Instant.now());
    }

    /** Every night: audit entries older than console.audit.keep (400 days) go; how many is itself recorded. */
    @Scheduled(cron = "{console.audit.purge-cron:0 30 3 * * ?}", identity = "purge-old-audit-entries")
    void purgeOldAuditEntries() {
        purgeAudit(Instant.now());
    }

    public int purgeAudit(Instant now) {
        java.time.Duration keepAudit = settings.duration(io.radiusward.console.settings.SettingsRegistry.AUDIT_KEEP);
        int gone = audit.purgeBefore(now.minus(keepAudit));
        if (gone > 0) {
            audit.record(new io.radiusward.console.audit.AuditEntry(now, "system", null,
                    io.radiusward.console.audit.AuditEntry.Kind.DELETE, "Audit log", null, null, null,
                    "Purged " + gone + " audit entries older than " + keepAudit.toDays() + " days", java.util.Map.of()));
            LOG.infof("purged %d audit entries older than %d days", gone, keepAudit.toDays());
        }
        return gone;
    }
}
