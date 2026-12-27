/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** The identity stores as short tabs with their count, the same on People, Devices and Groups. */
@ApplicationScoped
public class StoreTabs {

    /** Accounts Active Directory makes for itself: no one logs in to the network with them. */
    private static final Set<String> BUILT_IN = Set.of("guest", "krbtgt", "defaultaccount", "wdagutilityaccount");

    private static final int COUNTED = 100;
    private static final Duration KEPT = Duration.ofMinutes(1);

    @Inject
    Users users;

    /** A directory's count, kept a minute: a search of it for every page would be the directory's load, not ours. */
    private final Map<String, Count> counts = new ConcurrentHashMap<>();

    private record Count(String text, Instant until) {}

    /** {@code href}: {@code null} for a directory on Devices and Groups, where it has nothing to open. */
    public record Tab(String text, String href, boolean selected) {}

    static boolean builtIn(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return BUILT_IN.contains(n) || n.matches("krbtgt_\\d+");
    }

    /** {@code kind}: people, devices or groups; a directory has people only. */
    public List<Tab> of(Users.Stores all, Users.Store selected, String kind) {
        return of(all, selected, kind, -1);
    }

    /** {@code known}: how many the selected store has, when the page has counted them already; else negative. */
    public List<Tab> of(Users.Stores all, Users.Store selected, String kind, long known) {
        String path = kind.equals("people") ? "/users" : "/users/" + kind;
        return all.stores().stream().map(s -> s.readOnly() && !kind.equals("people")
                ? new Tab(s.name() + " · directory, people only", null, false)
                : new Tab(text(s, kind, selected != null && s.id().equals(selected.id()) ? known : -1), path + "?store="
                + java.net.URLEncoder.encode(s.id(), java.nio.charset.StandardCharsets.UTF_8),
                selected != null && s.id().equals(selected.id()))).toList();
    }

    private String text(Users.Store s, String kind, long known) {
        if (s.readOnly()) {
            String count = directoryCount(s);
            return s.name() + (s.directory() ? " · directory, read-only" : " · read-only")
                    + (count.isEmpty() ? "" : " · " + count);
        }
        if (known >= 0) {
            return s.name() + " · " + count(known, kind.equals("people") ? "user" : kind.substring(0, kind.length() - 1));
        }
        if (kind.equals("groups")) {
            Users.Groups g = users.groupList(s.id());
            return s.name() + (g.problem() != null ? "" : " · " + count(g.groups().size(), "group"));
        }
        Users.Listing l = users.list(s.id(), "", "", kind, 1, null);
        return s.name() + (l.problem() != null ? "" : " · " + count(l.total(), kind.equals("devices") ? "device" : "user"));
    }

    /** {@code 1 device}, {@code 1,203 devices}. */
    static String count(long n, String what) {
        return io.radiusward.console.Numbers.grouped(n) + " " + what + (n == 1 ? "" : "s");
    }

    private String directoryCount(Users.Store s) {
        Count c = counts.get(s.id());
        if (c == null || Instant.now().isAfter(c.until())) {
            Users.Found f = users.directory(s.id(), "", COUNTED);
            long n = f.users().stream().filter(u -> !builtIn(u.name())).count();
            c = new Count(f.problem() != null ? "" : n + (f.more() ? "+" : ""), Instant.now().plus(KEPT));
            counts.put(s.id(), c);
        }
        return c.text();
    }
}
