/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import io.radiusward.console.MacText;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The last changes for the Overview: no logins, password confirmations, tests or exports, and what somebody did to many
 * objects at once as one line ("Deleted 12 devices").
 */
public final class RecentChanges {

    /** Read at most: a bulk action writes an entry for each object. */
    static final int READ = 1000;

    private static final int PAGE = 200;

    /** Entries of one bulk action follow each other within this time. */
    private static final Duration TOGETHER = Duration.ofMinutes(1);

    private static final Set<AuditEntry.Kind> KINDS = EnumSet.complementOf(EnumSet.of(AuditEntry.Kind.SIGN_IN));

    /** Entries that record that something was looked at or asked, not changed. */
    private static final Set<String> NO_CHANGE = Set.of("Confirmed", "Wrong", "Tested", "Exported");

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    /** One line: when it began and ended, who and what. */
    public record Change(Instant since, Instant at, String who, AuditEntry.Kind kind, String sentence) {

        /** Its entries in the audit log: this person's of that kind, in those minutes of {@code zone}. */
        public String link(ZoneId zone) {
            String tab = AuditResource.TABS.stream().filter(t -> t.kinds().contains(kind)).findFirst()
                    .map(AuditResource.Tab::key).orElse("");
            return "/audit?who=" + URLEncoder.encode(who, StandardCharsets.UTF_8) + "&kind=" + tab + "&period=range&from="
                    + since.atZone(zone).format(MINUTE) + "&to=" + at.atZone(zone).format(MINUTE);
        }
    }

    private static final class Group {
        final AuditEntry newest;
        final Set<String> objects = new HashSet<>();
        Instant oldest;

        Group(AuditEntry e) {
            newest = e;
            add(e);
        }

        void add(AuditEntry e) {
            oldest = e.at();
            objects.add(e.objectId());
        }

        boolean takes(AuditEntry e) {
            return e.objectId() != null && newest.objectId() != null && near(e)
                    && newest.kind() == e.kind() && Objects.equals(newest.objectType(), e.objectType()) && verb(newest).equals(verb(e));
        }

        /** An import's own line says how many it added. */
        boolean imported(AuditEntry e) {
            return "import".equals(newest.objectType()) && near(e) && verb(e).equals("Added");
        }

        private boolean near(AuditEntry e) {
            return Objects.equals(newest.actor(), e.actor())
                    && Duration.between(e.at(), oldest).compareTo(TOGETHER) <= 0;
        }

        Change change(boolean cut) {
            String what = objects.size() == 1 ? MacText.shown(newest.sentence())
                    : verb(newest) + (cut ? " at least " : " ") + objects.size() + " " + newest.objectType() + "s";
            return new Change(oldest, newest.at(), newest.actor() == null ? "" : newest.actor(), newest.kind(), what);
        }
    }

    private RecentChanges() {}

    /** The newest {@code limit} changes of {@code who}, or of everyone when {@code null}. */
    public static List<Change> read(AuditLog audit, String who, int limit) {
        List<Group> groups = new ArrayList<>();
        Long before = null;
        int read = 0;
        while (read < READ) {
            List<AuditLog.Stored> page = audit.search(new AuditLog.Query(KINDS, who, null, null, null, null, null, null,
                    before, PAGE));
            for (AuditLog.Stored s : page) {
                AuditEntry e = s.entry();
                before = s.id();
                if (e.sentence() == null || NO_CHANGE.contains(verb(e))) {
                    continue;
                }
                Group last = groups.isEmpty() ? null : groups.getLast();
                if (last != null && last.imported(e)) {
                    last.oldest = e.at();
                } else if (last != null && last.takes(e)) {
                    last.add(e);
                } else if (groups.size() == limit) {
                    return changes(groups, false);
                } else {
                    groups.add(new Group(e));
                }
            }
            read += page.size();
            if (page.size() < PAGE) {
                return changes(groups, false);
            }
        }
        return changes(groups, true);
    }

    private static List<Change> changes(List<Group> groups, boolean cut) {
        List<Change> out = new ArrayList<>();
        for (Group g : groups) {
            out.add(g.change(cut && g == groups.getLast()));
        }
        return List.copyOf(out);
    }

    private static String verb(AuditEntry e) {
        int space = e.sentence().indexOf(' ');
        return space < 0 ? e.sentence() : e.sentence().substring(0, space);
    }
}
