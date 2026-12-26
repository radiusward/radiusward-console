/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import io.quarkus.scheduler.Scheduled;
import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jboss.logging.Logger;

/**
 * Sums each finished UTC month's use per user from radiusward's sessions, in the background, so the Usage page reads a
 * month as one row per user. A month counts as finished three days after it ends (most of its sessions closed by
 * then); it is summed once, then again every day until 40 days after its end, for the records that arrive late (a
 * long session's last Interims, a Stop lost and closed by the idle timeout). Then it stays: when radiusward purges
 * the month's sessions, its use is still here, also when it purges them within those 40 days. At most three months each run, so a long history fills over a few
 * hours rather than in one heavy burst.
 */
@ApplicationScoped
public class UsageMonthsJob {

    private static final Logger LOG = Logger.getLogger(UsageMonthsJob.class);

    /** After its end, until a month counts as finished. */
    static final Duration SETTLE = Duration.ofDays(3);
    /** After its end, how long a month is summed again every day. */
    static final Duration RECENT = Duration.ofDays(40);
    static final Duration AGAIN = Duration.ofDays(1);
    static final int PER_RUN = 3;

    @Inject
    AccountingDatabase db;

    @Inject
    UsageMonths months;

    @Scheduled(every = "{console.usage.sum-every:1h}", delayed = "{console.usage.sum-delayed:2m}",
            identity = "sum-usage-months")
    void run() {
        try {
            int n = runOnce(Instant.now());
            if (n > 0) {
                LOG.infof("summed the use of %d month(s)", n);
            }
        } catch (RuntimeException e) {
            LOG.warnf("summing the use per month: %s", e.getMessage());
        }
    }

    /** One run at {@code now}; how many months it summed. */
    public int runOnce(Instant now) {
        if (!db.available()) {
            return 0;
        }
        List<LocalDate> due = due(now);
        int done = 0;
        try (Connection c = db.connection()) {
            for (LocalDate month : due) {
                if (done == PER_RUN) {
                    break;
                }
                months.store(month, sum(c, month), now);
                done++;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        return done;
    }

    /** The finished months to sum, the oldest first: never summed, or recent and summed a day ago or more. */
    List<LocalDate> due(Instant now) {
        LocalDate first = firstMonth();
        return first == null ? List.of() : due(first, months.summed(), now);
    }

    /** The months due from {@code first} on, given those {@code summed} and when. */
    static List<LocalDate> due(LocalDate first, Map<LocalDate, Instant> summed, Instant now) {
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate m = first; ; m = m.plusMonths(1)) {
            Instant end = m.plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (end.plus(SETTLE).isAfter(now)) {
                break;
            }
            Instant at = summed.get(m);
            if (at == null || (end.plus(RECENT).isAfter(now) && !at.plus(AGAIN).isAfter(now))) {
                out.add(m);
            }
        }
        return out;
    }

    private LocalDate firstMonth() {
        try (Connection c = db.connection();
                PreparedStatement st = c.prepareStatement("SELECT min(started_at) FROM accounting_session")) {
            st.setQueryTimeout(30);
            try (ResultSet r = st.executeQuery()) {
                Timestamp t = r.next() ? r.getTimestamp(1) : null;
                return t == null ? null : t.toInstant().atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1);
            }
        } catch (SQLException e) {
            db.failed("UsageMonthsJob.firstMonth", e);
            return null; // no sessions table yet
        }
    }

    /** {@code month}'s use per user, summed as the Usage page sums the sessions live. */
    public static List<UsageMonths.Row> sum(Connection c, LocalDate month) throws SQLException {
        List<UsageMonths.Row> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT user_name, coalesce(virtual_server, 'default'), count(*),"
                + " coalesce(sum(coalesce(session_seconds, extract(epoch FROM coalesce(stopped_at, last_received_at)"
                + " - started_at)::bigint)), 0), coalesce(sum(output_octets), 0), coalesce(sum(input_octets), 0)"
                + " FROM accounting_session WHERE started_at >= ? AND started_at < ? AND user_name IS NOT NULL"
                + " GROUP BY 1, 2")) {
            st.setQueryTimeout(300);
            st.setTimestamp(1, Timestamp.from(month.atStartOfDay(ZoneOffset.UTC).toInstant()));
            st.setTimestamp(2, Timestamp.from(month.plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new UsageMonths.Row(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4),
                            r.getLong(5), r.getLong(6)));
                }
            }
        }
        return out;
    }
}
