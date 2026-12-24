/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.scheduler.Scheduled;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts a change of the TACACS+ rules file in the audit log: the file is changed on the RADIUS servers, outside the
 * console, so the console notes the new checksum it sees, with how many rules it has and which servers run it. The
 * first time, the file in use is noted as the starting point.
 */
@ApplicationScoped
public class TacacsRulesWatch {

    static final String AREA = "TACACS+";
    static final String OBJECT = "tacacs.rules";
    private static final Pattern CHECKSUM = Pattern.compile("checksum ([0-9a-f]{6,64})");

    @Inject
    Tacacs tacacs;

    @Inject
    AuditLog audit;

    @Scheduled(every = "{console.tacacs.rules-watch-every:1m}", delayed = "30s", identity = "watch-tacacs-rules")
    void run() {
        try {
            check(tacacs.page(), Instant.now());
        } catch (RuntimeException e) {
            // the servers do not answer: looked at again on the next run
        }
    }

    /** One look at {@code page}: an audit entry when its rules file is not the one last noted. */
    boolean check(Tacacs.Page page, Instant now) {
        if (page == null || page.problem() != null || page.reference() == null || page.reference().sha256() == null) {
            return false;
        }
        Tacacs.Server ref = page.reference();
        String was = lastNoted();
        String now12 = ref.shortSha();
        if (was != null && now12.startsWith(was)) {
            return false;
        }
        List<String> running = page.servers().stream()
                .filter(s -> s.rulesFile() && !s.stale() && ref.sha256().equals(s.sha256()))
                .map(Tacacs.Server::name)
                .toList();
        String where = running.isEmpty() ? "" : " on " + String.join(", ", running);
        String sentence = was == null
                ? "TACACS+ rules file in use" + where + ": " + ref.rules() + " rules, checksum " + now12
                : "TACACS+ rules file changed" + where + ": " + ref.rules() + " rules, checksum " + now12 + " (was "
                        + was + ")";
        audit.record(new AuditEntry(now, AuditLog.Query.SYSTEM, null, AuditEntry.Kind.CHANGE, AREA, "rules file",
                OBJECT, null, sentence, Map.of("checksum", ref.sha256(), "rules", Integer.toString(ref.rules()),
                        "loaded", ref.loadedAt() == null ? "" : ref.loadedAt().toString())));
        return true;
    }

    /** The checksum the last noted entry names; {@code null} when none was noted yet. */
    private String lastNoted() {
        List<AuditLog.Stored> last = audit.search(new AuditLog.Query(Set.of(AuditEntry.Kind.CHANGE),
                AuditLog.Query.SYSTEM, AREA, OBJECT, null, null, null, null, null, 1, null));
        if (last.isEmpty()) {
            return null;
        }
        Matcher m = CHECKSUM.matcher(last.getFirst().entry().sentence());
        return m.find() ? m.group(1) : null;
    }
}
