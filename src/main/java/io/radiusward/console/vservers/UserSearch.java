/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** A search on People looks in every store: what the others hold, under the rows of the one shown. */
@ApplicationScoped
public class UserSearch {

    /** The most rows of one other store. */
    static final int MOST = 20;

    @Inject
    Users users;

    @Inject
    LastLogins lastLogins;

    /** A person of another store; {@code href} opens them there with the search kept. */
    public record Row(String store, String name, String fullName, String groups, String state, String tone,
            LastLogins.Last last, boolean known, String until, String href) {}

    /** {@code notes}: stores that did not answer, or that hold more than is shown. */
    public record Found(List<Row> rows, List<String> notes) {

        static final Found NONE = new Found(List.of(), List.of());
    }

    public Found besides(Users.Stores all, Users.Store shown, String q) {
        List<Row> rows = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (Users.Store s : all.stores()) {
            if (s.id().equals(shown.id())) {
                continue;
            }
            if (s.readOnly()) {
                Users.Found f = users.directory(s.id(), q, MOST);
                note(notes, s, f.problem(), f.more());
                List<Users.DirectoryUser> people = f.users().stream().filter(u -> !StoreTabs.builtIn(u.name())).toList();
                LastLogins.Found last = last(s, people.stream().flatMap(u -> Stream.of(u.name(), u.principal())));
                people.forEach(u -> rows.add(new Row(s.name(), u.name(), u.fullName(), u.groupsText(),
                        u.enabled() ? "" : "disabled in the directory", "bad",
                        LastLogins.newer(last.of(u.name()), last.of(u.principal())), last.known(), "", href(s, q, u.name()))));
            } else {
                Users.Listing l = users.uncounted(s.id(), q, "", MOST, null);
                note(notes, s, l.problem(), l.next() != null);
                LastLogins.Found last = last(s, l.users().stream().map(Users.User::name));
                l.users().forEach(u -> rows.add(new Row(s.name(), u.name(), u.fullName(), u.groupsText(),
                        u.status().equals("active") ? "" : u.status(), u.statusTone(), last.of(u.name()), last.known(),
                        u.expirationText(), href(s, q, u.name()))));
            }
        }
        return new Found(List.copyOf(rows), List.copyOf(notes));
    }

    private static void note(List<String> notes, Users.Store s, String problem, boolean more) {
        if (problem != null) {
            notes.add("Not searched: " + s.name() + ". " + problem);
        } else if (more) {
            notes.add("Store " + s.name() + " holds more than the " + MOST + " shown: type more of the name.");
        }
    }

    private LastLogins.Found last(Users.Store s, Stream<String> names) {
        Set<String> all = new LinkedHashSet<>();
        names.filter(n -> n != null && !n.isEmpty()).forEach(all::add);
        return all.isEmpty() ? LastLogins.Found.UNKNOWN : lastLogins.of(all, s.virtualServers());
    }

    private static String href(Users.Store s, String q, String name) {
        return "/users?store=" + enc(s.id()) + "&q=" + enc(q) + "&selected=" + enc(name);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
