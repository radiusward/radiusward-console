/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
import io.radiusward.console.operator.Operators;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Users pages (the mockups users.html, users-add.html, users-disable.html, users-delete.html, users-reset.html):
 * the people of the RADIUS servers' writable SQL stores (ADR 0083). Admins add, change, reset a password, disable,
 * enable and delete; each of the last four asks for the password every time, and disabling or deleting a user online
 * offers to disconnect its sessions (CoA).
 */
@Path("/users")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class UsersResource {

    static final int PAGE = 50;

    @Inject
    Users users;

    @Inject
    LastLogins lastLogins;

    @Inject
    StoreTabs storeTabs;

    @Inject
    UserSearch search;

    @Inject
    VirtualServerWrites writes;

    @Inject
    @Location("user-tested")
    Template testedPart;

    @Inject
    PoolCheck poolCheck;

    @Inject
    Sessions sessions;

    @Inject
    NasNames nasNames;

    @Inject
    Realms realms;

    @Inject
    Acting acting;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    @Location("users")
    Template page;

    @Inject
    @Location("user-form")
    Template formPage;

    @Inject
    @Location("user-preview")
    Template previewPage;

    @Inject
    @Location("user-changes")
    Template changesPart;

    @Inject
    @Location("user-password")
    Template passwordPage;

    @Inject
    @Location("users-confirm")
    Template confirmPage;

    private static final Map<String, String> DONE = Map.of(
            "added", "User {n} added. The RADIUS servers take it within seconds.",
            "saved", "User {n} saved. The RADIUS servers take it within seconds.",
            "reset", "The password of {n} is reset: the old one stops working at once.",
            "unchanged", "Nothing changed in {n}: nothing was saved.",
            "disabled", "User {n} disabled: refused from the next login.",
            "enabled", "User {n} enabled again.",
            "deleted", "User {n} deleted.");

    // ---- the list and the drawer ----

    @GET
    public TemplateInstance list(@QueryParam("store") String storeId, @QueryParam("q") String q,
            @QueryParam("group") String group, @QueryParam("show") String show,
            @QueryParam("sort") String sort, @QueryParam("after") String after,
            @QueryParam("selected") String selected, @QueryParam("edit") String edit,
            @QueryParam("builtin") String builtIn, @QueryParam("done") String done,
            @QueryParam("name") String name, @QueryParam("note") String note, @QueryParam("problem") String problem) {
        Users.Stores all = users.stores();
        Users.Store store = shown(all, storeId);
        if (store != null && store.readOnly()) {
            return directory(all, store, q, "true".equals(builtIn), selected, done, name, note, problem);
        }
        ListPlace asked = new ListPlace(nz(q).strip(), nz(group), nz(show), nz(sort), nz(after));
        String find = asked.q();
        String from = after == null || after.isBlank() ? null : after;
        Users.Everyone everyone = store == null ? Users.Everyone.NONE : users.everyone(store.id(), find, nz(group));
        People people = people(store, everyone, asked, from, selected);
        LastLogins.Found last = people.last();
        Sort by = people.by();
        Users.Listing listing = people.listing();
        ListPlace place = new ListPlace(find, nz(group), nz(show), by.id, nz(after));
        boolean everywhere = store != null && !find.isEmpty() && nz(group).isEmpty() && nz(show).isEmpty();
        UserSearch.Found elsewhere = everywhere && from == null ? search.besides(all, store, find) : UserSearch.Found.NONE;
        List<Users.Group> settings = store == null ? List.of() : users.groupList(store.id()).groups();
        List<Row> rows = listing.users().stream().map(u -> new Row(u, UserGets.of(u, settings).vlanText(),
                last.of(u.name()))).toList();
        boolean searched = !find.isEmpty() || !nz(group).isEmpty();
        TemplateInstance shown = page.data("all", all)
                .data("store", store)
                .data("tabs", storeTabs.of(all, store, "people", store != null && everyone.problem() == null && !searched
                        ? everyone.total() : -1))
                .data("listing", listing)
                .data("rows", rows)
                .data("quick", people.quick())
                .data("filtered", searched || people.quick().stream().anyMatch(Quick::on))
                .data("partly", everyone.more())
                .data("last", last)
                .data("show", nz(show))
                .data("sort", by.id)
                .data("heads", Sort.heads(by, last.known(), "/users?store=" + Texts.enc(store == null ? "" : store.id())
                        + keep(find, nz(group), nz(show), Sort.NAME)))
                .data("searched", everywhere && all.stores().size() > 1)
                .data("elsewhere", elsewhere)
                .data("keep", keep(find, nz(group), nz(show), by))
                .data("groups", store == null ? List.of() : users.groups(store.id()))
                .data("q", nz(q))
                .data("group", nz(group))
                .data("after", nz(after))
                .data("back", place.query())
                .data("backParam", place.param())
                .data("pages", ListPlace.Pages.of(people.known().stream().map(Users.User::name).toList(), from, rows.size(),
                        listing.total(), PAGE))
                .data("done", doneText(done, name, note))
                .data("problem", problem)
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("operator", identity.hasRole(Roles.OPERATOR));
        return panel(shown, store, store == null || selected == null ? null : users.one(store.id(), selected).orElse(null),
                settings, last, "true".equals(edit));
    }

    /**
     * The users of one page of the list: {@code listing} the rows, {@code known} those counted before it, {@code last}
     * when each logged in last, the quick filters over them and the order they are in.
     */
    private record People(Users.Listing listing, List<Users.User> known, LastLogins.Found last, List<Quick> quick, Sort by) {}

    private People people(Users.Store store, Users.Everyone everyone, ListPlace asked, String from, String selected) {
        Users.Listing listing = everyone.first(PAGE);
        if (from != null && listing.problem() == null) {
            Users.Listing later = users.uncounted(store.id(), asked.q(), asked.group(), PAGE, from);
            listing = new Users.Listing(later.users(), everyone.total(), later.next(), later.problem());
        }
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        everyone.users().forEach(u -> names.add(u.name()));
        listing.users().forEach(u -> names.add(u.name()));
        if (selected != null) {
            names.add(selected);
        }
        LastLogins.Found last = store == null || names.isEmpty() ? LastLogins.Found.UNKNOWN
                : lastLogins.of(names, store.virtualServers());
        List<Quick> quick = quick(everyone, last, asked.show());
        Sort by = Sort.of(asked.sort(), last.known());
        if (listing.problem() != null || quick.stream().noneMatch(Quick::on) && by == Sort.NAME) {
            return new People(listing, everyone.users(), last, quick, by);
        }
        List<Users.User> held = everyone.users().stream().filter(u -> holds(u, last, asked.show())).sorted(by.order(last))
                .toList();
        return new People(only(held, from), held, last, quick, by);
    }

    /** What the panel beside the list shows of {@code chosen}; nothing for null. */
    private TemplateInstance panel(TemplateInstance page, Users.Store store, Users.User chosen, List<Users.Group> settings,
            LastLogins.Found last, boolean edit) {
        UserGets gets = chosen == null ? null : UserGets.of(chosen, settings);
        return page.data("chosen", chosen)
                .data("f", chosen == null ? null : UserForm.of(chosen))
                .data("version", chosen == null ? 0L : chosen.version())
                .data("ask", false)
                .data("needsCode", chosen != null && acting.needsCode())
                .data("warnings", gets == null ? List.of() : warnings(store, gets))
                .data("gets", gets)
                .data("lastOne", chosen == null ? null : last.of(chosen.name()))
                .data("online", chosen == null ? List.of() : online(chosen.name()))
                .data("changes", Map.of())
                .data("editing", edit && identity.hasRole(Roles.ADMIN));
    }

    /** What the page says after a change of {@code name}; null for none. */
    private static String doneText(String done, String name, String note) {
        return done == null || !DONE.containsKey(done) ? null
                : DONE.get(done).replace("{n}", nz(name)) + (note == null ? "" : " " + note);
    }

    /** The list's order; any but the name's needs the whole store read, as the quick filters do. */
    enum Sort {
        NAME(""), LOGIN("login"), LOGIN_DESC("login-desc"), EXPIRES("expires"), EXPIRES_DESC("expires-desc");

        final String id;

        Sort(String id) {
            this.id = id;
        }

        static Sort of(String id, boolean logins) {
            for (Sort s : values()) {
                if (s.id.equals(nz(id)) && (logins || !s.id.startsWith("login"))) {
                    return s;
                }
            }
            return NAME;
        }

        /** Never logged in is the longest ago; without an expiry comes after every date, whichever way. */
        java.util.Comparator<Users.User> order(LastLogins.Found last) {
            java.util.Comparator<Users.User> login = java.util.Comparator.comparing(u -> {
                LastLogins.Last l = last.of(u.name());
                return l == null || l.accepted() == null ? Instant.MIN : l.accepted();
            });
            java.util.Comparator<Users.User> none = java.util.Comparator.comparing(u -> u.expiration().isEmpty());
            java.util.Comparator<Users.User> expires = java.util.Comparator.comparing(Users.User::expiration);
            return (switch (this) {
                case NAME -> java.util.Comparator.comparing(Users.User::name);
                case LOGIN -> login;
                case LOGIN_DESC -> login.reversed();
                case EXPIRES -> none.thenComparing(expires);
                case EXPIRES_DESC -> none.thenComparing(expires.reversed());
            }).thenComparing(Users.User::name);
        }

        static Map<String, Head> heads(Sort by, boolean logins, String base) {
            return Map.of("name", new Head(base, by == NAME ? "ascending" : null, true),
                    "login", new Head(base + "&sort=" + (by == LOGIN ? LOGIN_DESC : LOGIN).id,
                            by == LOGIN ? "ascending" : by == LOGIN_DESC ? "descending" : null, logins),
                    "expires", new Head(base + "&sort=" + (by == EXPIRES ? EXPIRES_DESC : EXPIRES).id,
                            by == EXPIRES ? "ascending" : by == EXPIRES_DESC ? "descending" : null, true));
        }
    }

    /** A column's head: where a click leads, and how it is sorted now, as aria-sort says it. */
    public record Head(String href, String sorted, boolean sortable) {

        public String arrow() {
            return sorted == null ? "" : sorted.equals("ascending") ? "↑" : "↓";
        }
    }

    /** A person in the list: with the VLAN it gets and its last login. */
    public record Row(Users.User u, String vlan, LastLogins.Last last) {}

    /** A quick filter over the list, with how many it holds; {@code on}: chosen now. */
    public record Quick(String id, String label, String count, boolean on) {}

    private static List<Quick> quick(Users.Everyone all, LastLogins.Found last, String show) {
        List<Quick> out = new java.util.ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("disabled", "Disabled");
        labels.put("soon", "Expires soon");
        labels.put("expired", "Expired");
        if (last.known()) {
            labels.put("never", "Never logged in");
        }
        labels.forEach((id, label) -> out.add(new Quick(id, label, all.users().stream().filter(u -> holds(u, last, id))
                .count() + (all.more() ? "+" : ""), id.equals(show))));
        return out;
    }

    private static boolean holds(Users.User u, LastLogins.Found last, String show) {
        return switch (show) {
            case "disabled" -> u.disabled();
            case "soon" -> u.status().equals("expiring");
            case "expired" -> u.expired();
            case "never" -> last.never(u.name());
            default -> true;
        };
    }

    /** A page of those a quick filter holds, in the chosen order, after the name {@code after}. */
    private static Users.Listing only(List<Users.User> held, String after) {
        int from = 0;
        for (int i = 0; after != null && i < held.size(); i++) {
            if (held.get(i).name().equals(after)) {
                from = i + 1;
            }
        }
        List<Users.User> page = held.subList(from, Math.min(from + PAGE, held.size()));
        return new Users.Listing(page, held.size(), from + PAGE < held.size() ? page.getLast().name() : null, null);
    }

    /** The filters as a link carries them on. */
    private static String keep(String q, String group, String show, Sort by) {
        return (q.isEmpty() ? "" : "&q=" + Texts.enc(q)) + (group.isEmpty() ? "" : "&group=" + Texts.enc(group))
                + (show.isEmpty() ? "" : "&show=" + Texts.enc(show)) + (by == Sort.NAME ? "" : "&sort=" + by.id);
    }

    /** The store to show People of: a directory too. */
    private static Users.Store shown(Users.Stores all, String id) {
        Users.Store s = all.byId(id);
        return s != null ? s : all.chosen(id) != null ? all.chosen(id)
                : all.stores().isEmpty() ? null : all.stores().getFirst();
    }

    @Inject
    @Location("users-directory")
    Template directoryPage;

    @Inject
    @Location("users-block")
    Template blockPage;

    /** People of a directory, read-only, with who is blocked here. */
    private TemplateInstance directory(Users.Stores all, Users.Store store, String q, boolean builtIn,
            String selected, String done, String name, String note, String problem) {
        Users.Found read = users.directory(store.id(), nz(q).strip(), PAGE);
        List<Users.DirectoryUser> people = builtIn ? read.users()
                : read.users().stream().filter(u -> !StoreTabs.builtIn(u.name())).toList();
        Users.Found found = new Users.Found(people, read.more(), read.problem());
        Users.Store in = store.blockIn() == null ? null : all.byId(store.blockIn());
        java.util.Set<String> blocked = new java.util.HashSet<>();
        if (in != null) {
            users.list(in.id(), "", "", "people", 500, null).users().stream().filter(Users.User::disabled)
                    .forEach(u -> blocked.add(u.name()));
        }
        Users.DirectoryUser chosen = selected == null ? null : users.directoryOne(store.id(), selected).orElse(null);
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        java.util.stream.Stream.concat(people.stream(), java.util.stream.Stream.ofNullable(chosen)).forEach(u -> {
            names.add(u.name());
            names.add(u.principal());
        });
        LastLogins.Found last = names.isEmpty() ? LastLogins.Found.UNKNOWN
                : lastLogins.of(names, store.virtualServers());
        Map<String, LastLogins.Last> lasts = new java.util.HashMap<>();
        java.util.stream.Stream.concat(people.stream(), java.util.stream.Stream.ofNullable(chosen)).forEach(u -> {
            LastLogins.Last l = LastLogins.newer(last.of(u.name()), last.of(u.principal()));
            if (l != null) {
                lasts.put(u.name(), l);
            }
        });
        String doneText = done == null ? null : switch (done) {
            case "blocked" -> name + " is blocked here: refused from the next login, while the directory still lets them in.";
            case "unblocked" -> name + " is unblocked: the directory decides again.";
            default -> null;
        };
        boolean everywhere = !nz(q).isBlank();
        return directoryPage.data("searched", everywhere && all.stores().size() > 1)
                .data("elsewhere", everywhere ? search.besides(all, store, q.strip()) : UserSearch.Found.NONE).data("tabs", storeTabs.of(all, store, "people")).data("last", last).data("lasts", lasts)
                .data("hidden", read.users().size() - people.size()).data("builtIn", builtIn)
                .data("lastOne", chosen == null ? null : lasts.get(chosen.name())).data("all", all).data("store", store).data("found", found).data("blocked", blocked)
                .data("in", in).data("chosen", chosen)
                .data("online", chosen == null ? List.of() : online(chosen.name()))
                .data("q", q == null ? "" : q)
                .data("done", doneText == null ? null : doneText + (note == null ? "" : " " + note))
                .data("problem", problem).data("admin", identity.hasRole(Roles.ADMIN));
    }

    @GET
    @Path("{name}/{action:block|unblock}")
    @RolesAllowed(Roles.ADMIN)
    public Object blockPage(@PathParam("name") String name, @PathParam("action") String action,
            @QueryParam("store") String storeId) {
        Users.Stores all = users.stores();
        Users.Store store = all.byId(storeId);
        Users.Store in = store == null || store.blockIn() == null ? null : all.byId(store.blockIn());
        Users.DirectoryUser u = store == null ? null : users.directoryOne(store.id(), name).orElse(null);
        if (u == null || in == null) {
            return Response.seeOther(URI.create("/users?store=" + Texts.enc(storeId == null ? "" : storeId) + "&problem="
                    + Texts.enc(in == null ? "No writable store is asked before " + storeId + " on every virtual server that"
                            + " asks it: blocking there would not hold everywhere." : "No user " + name + "."))).build();
        }
        return blockForm(store, in, u, action, null);
    }

    private TemplateInstance blockForm(Users.Store store, Users.Store in, Users.DirectoryUser u, String action,
            String problem) {
        return blockPage.data("store", store).data("in", in).data("u", u).data("action", action)
                .data("online", online(u.name()).size()).data("canDisconnect", realms.canDisconnect())
                .data("problem", problem).data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/{action:block|unblock}")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object block(@PathParam("name") String name, @PathParam("action") String action,
            MultivaluedMap<String, String> f) {
        Users.Stores all = users.stores();
        Users.Store store = all.byId(f.getFirst("store"));
        Users.Store in = store == null || store.blockIn() == null ? null : all.byId(store.blockIn());
        Users.DirectoryUser u = store == null ? null : users.directoryOne(store.id(), name).orElse(null);
        if (u == null || in == null) {
            return Response.seeOther(URI.create("/users?problem=" + Texts.enc("No user " + name + " to block here."))).build();
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"),
                action + " " + store.name() + " user " + name + " here");
        if (!you.ok()) {
            return blockForm(store, in, u, action, you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        Users.Outcome o;
        if (action.equals("block")) {
            o = users.block(actor, store, in, u);
        } else {
            Users.User entry = users.one(in.id(), name).orElse(null);
            o = entry == null ? Users.Outcome.failed("Not blocked here.") : users.unblock(actor, store, in, name,
                    entry.version());
        }
        if (!o.ok()) {
            return blockForm(store, in, u, action, o.message() != null ? o.message() : Users.said(o));
        }
        String note = "";
        if (action.equals("block") && "on".equals(f.getFirst("disconnect"))) {
            note = realms.disconnectOn(actor, name, store.virtualServers(), Users.AREA);
        }
        return Response.seeOther(URI.create("/users?store=" + Texts.enc(store.id()) + "&selected=" + Texts.enc(name) + "&done="
                + (action.equals("block") ? "blocked" : "unblocked") + "&name=" + Texts.enc(name)
                + (note.isEmpty() ? "" : "&note=" + Texts.enc(note)))).build();
    }

    /** {@code user}'s open sessions: the NAS and when, for the drawer and the pages that end them. */
    List<Sessions.Session> online(String user) {
        Sessions.Page p = sessions.read(new Sessions.Filter(user, "", "", "", 0), Times.zone(),
                nasNames.of(nasNames.virtualServers()));
        return p.sessions().stream().filter(s -> user.equals(s.user())).toList();
    }

    @POST
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object save(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        ListPlace place = ListPlace.of(f.getFirst("back"));
        Users.User before = store == null ? null : users.one(store.id(), name).orElse(null);
        if (before == null) {
            return back(store, null, "problem=" + Texts.enc(users.missing(store, "user", name)), place);
        }
        UserForm was = UserForm.of(before);
        UserForm form = edited(was, f);
        Map<String, String> changes = UserForm.changes(was, form);
        if (changes.isEmpty()) {
            return back(store, name, "done=unchanged&name=" + Texts.enc(name), place);
        }
        Operators.Actor actor = acting.actor();
        if (givesAccess(changes)) {
            Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                    "change what user " + name + " gets");
            if (!you.ok()) {
                return typed(store, form, changes, version(f), true, you.problemOr(Acting.TYPE_IT), place);
            }
            actor = you.actor();
        }
        Users.Outcome o = users.replace(actor, store, was, form, version(f), false, "Changed user " + name);
        if (o.ok()) {
            return back(store, name, "done=saved&name=" + Texts.enc(name), place);
        }
        if (o.message() == null && !o.problems().isEmpty()) {
            return typed(store, form, changes, version(f), false, "Not saved. " + Users.said(o), place);
        }
        return back(store, name, "edit=true&problem=" + Texts.enc(o.message() != null ? o.message() : Users.said(o)), place);
    }

    /** Whether {@link UserForm#changes} names other groups or reply items: another VLAN, perhaps a device's admin login. */
    static boolean givesAccess(Map<String, String> changes) {
        return changes.containsKey("groups") || changes.containsKey("sent on accept");
    }

    /** The panel again with what was typed: a save that was refused, or that needs the password ({@code ask}). */
    private TemplateInstance typed(Users.Store store, UserForm form, Map<String, String> changes, long version, boolean ask,
            String problem, ListPlace place) {
        return list(store.id(), place.q(), place.group(), place.show(), place.sort(), place.after(), form.name(), "true", null, null, null, null, problem)
                .data("f", form).data("version", version).data("changes", changes).data("ask", ask)
                .data("needsCode", acting.needsCode()).data("warnings",
                        warnings(store, form, UserGets.of(form, users.groupList(store.id()).groups())));
    }

    /** The user as the drawer's form changes it: the password and the status are changed elsewhere. */
    private static UserForm edited(UserForm was, MultivaluedMap<String, String> f) {
        return new UserForm(was.name(), f.getFirst("fullName"), f.getFirst("groups"), was.logsInWith(),
                was.passwordWorksWith(), "", false, was.disabled(), f.getFirst("expiration"), f.getFirst("loginTime"),
                f.getFirst("simultaneousUse"), f.getFirst("poolName"), f.getFirst("replies"));
    }

    /** What Save would change, over the drawer's save bar; nothing is written. */
    @POST
    @Path("{name}/changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance changes(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        UserForm was = store == null ? null : users.one(store.id(), name).map(UserForm::of).orElse(null);
        if (was == null) {
            return changesPart.data("changes", Map.of()).data("warnings", List.of());
        }
        UserForm form = edited(was, f);
        Map<String, String> changes = UserForm.changes(was, form);
        return changesPart.data("changes", changes)
                .data("ask", givesAccess(changes) && !acting.actor().stepUpFresh(Instant.now()))
                .data("warnings", changes.isEmpty() ? List.of()
                : warnings(store, form, UserGets.of(form, users.groupList(store.id()).groups())));
    }

    // ---- add ----

    /** What the user being added will get, beside the form as it is filled in; nothing is written. */
    @POST
    @Path("preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance preview(MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        return preview(previewPage.data("store", store), store, form(f));
    }

    private TemplateInstance preview(TemplateInstance t, Users.Store store, UserForm form) {
        List<Users.Group> settings = store == null ? List.of() : users.groupList(store.id()).groups();
        String until = form.expiration().isEmpty() ? "" : new Users.User("", "", List.of(), "none", false,
                form.expiration(), "", "", "", "", "", null, null, null, 0, false, "password").expirationText();
        Users.User taken = store == null || form.name().isEmpty() ? null : users.one(store.id(), form.name()).orElse(null);
        UserGets gets = UserGets.of(form, settings);
        return t.data("taken", taken).data("gets", gets).data("warnings", warnings(store, form, gets)).data("w", form).data("until", until);
    }

    private List<String> warnings(Users.Store store, UserGets gets) {
        List<String> out = new java.util.ArrayList<>(poolCheck.warnings(gets.pools(), store));
        gets.unknownGroups().forEach(g -> out.add("Group " + g + " does not exist in this store: the user gets nothing"
                + " from it."));
        return out;
    }

    /** What would refuse the user once saved, though the form is right. */
    private List<String> warnings(Users.Store store, UserForm form, UserGets gets) {
        List<String> out = new java.util.ArrayList<>();
        if (Users.passed(form.expiration())) {
            out.add("The expiry date has passed: the user is refused from the moment you save.");
        }
        out.addAll(warnings(store, gets));
        return out;
    }

    private static UserForm form(MultivaluedMap<String, String> f) {
        return new UserForm(f.getFirst("name"), f.getFirst("fullName"), f.getFirst("groups"),
                f.getFirst("logsInWith"), f.getFirst("passwordWorksWith"), f.getFirst("password"),
                "generate".equals(f.getFirst("passwordFrom")), false, f.getFirst("expiration"), f.getFirst("loginTime"),
                f.getFirst("simultaneousUse"), f.getFirst("poolName"), f.getFirst("replies"));
    }

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newUser(@QueryParam("store") String storeId) {
        Users.Stores all = users.stores();
        return form(all, all.chosen(storeId), UserForm.fresh(), Map.of(), null);
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object add(MultivaluedMap<String, String> f) {
        Users.Stores all = users.stores();
        Users.Store store = all.chosen(f.getFirst("store"));
        UserForm form = form(f);
        if (store == null) {
            return form(all, null, form, Map.of(), "No store the console may change: set auth.store.<name>.writable ="
                    + " true on the RADIUS servers.");
        }
        if (form.logsInWith().equals("password") && !form.generate() && Users.passwordProblem(form.password()) != null) {
            Map<String, String> problems = new LinkedHashMap<>(Map.of("password", Users.passwordProblem(form.password())));
            return form(all, store, form.withoutPassword(), named(store, form, problems), null);
        }
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                "add user " + form.name());
        if (!you.ok()) {
            return form(all, store, form.withoutPassword(), named(store, form, new LinkedHashMap<>(
                    Map.of("confirmPassword", you.problemOr(Acting.TYPE_IT)))), null);
        }
        Users.Outcome o = users.create(you.actor(), store, form);
        if (!o.ok()) {
            return form(all, store, form.withoutPassword(), named(store, form, byField(o)), o.message());
        }
        if (o.password() != null) { // generated: shown once, here
            return passwordPage.data("store", store).data("back", "").data("name", form.name()).data("password", o.password())
                    .data("added", true).data("worksWith", form.passwordWorksWith()).data("ask", false)
                    .data("problem", null).data("needsCode", false);
        }
        return back(store, form.name(), "done=added&name=" + Texts.enc(form.name()), ListPlace.START);
    }

    /** The servers look for the name only once the rest is right: said in the same round here. */
    private Map<String, String> named(Users.Store store, UserForm form, Map<String, String> problems) {
        if (!problems.isEmpty() && !problems.containsKey("name") && !form.name().isEmpty()
                && users.one(store.id(), form.name()).isPresent()) {
            problems.put("name", "a user " + form.name() + " exists already");
        }
        return problems;
    }

    private TemplateInstance form(Users.Stores all, Users.Store store, UserForm form, Map<String, String> problems,
            String message) {
        return preview(formPage.instance(), store, form).data("all", all).data("store", store).data("f", form).data("problems", problems)
                .data("message", message)
                .data("ask", !acting.actor().stepUpFresh(Instant.now())).data("needsCode", acting.needsCode()).data("groups", store == null ? List.of() : users.groups(store.id()));
    }

    // ---- a test login in the panel ----

    /** How a virtual server would decide a PAP login of the user, in the panel: nothing reaches a device. */
    @POST
    @Path("{name}/test-login")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance testLogin(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().byId(nz(f.getFirst("store")));
        String vs = nz(f.getFirst("virtualServer"));
        VirtualServerWrites.LoginResult result = store == null || !store.virtualServers().contains(vs)
                ? new VirtualServerWrites.LoginResult("", "", List.of(), "Choose a virtual server that asks this store.")
                : writes.testLogin(acting.actor(), vs, name, f.getFirst("testPassword"), "", Map.of());
        return testedPart.data("result", result).data("more", store == null ? null : "/vservers/" + Texts.enc(vs)
                + "/login-test?user=" + Texts.enc(name) + "&back=" + Texts.enc("/users?store=" + Texts.enc(store.id()) + "&selected=" + Texts.enc(name)));
    }

    // ---- reset password ----

    @GET
    @Path("{name}/password")
    @RolesAllowed(Roles.ADMIN)
    public Object resetPage(@PathParam("name") String name, @QueryParam("store") String storeId,
            @QueryParam("back") String back) {
        ListPlace place = ListPlace.of(back);
        Users.Store store = users.stores().chosen(storeId);
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + Texts.enc(users.missing(store, "user", name)), place);
        }
        return resetForm(store, u, null, place);
    }

    private TemplateInstance resetForm(Users.Store store, Users.User u, String problem, ListPlace place) {
        return passwordPage.data("store", store).data("back", place.query()).data("name", u.name()).data("password", null).data("added", false)
                .data("worksWith", u.password().equals("bcrypt") ? "pap" : "peap").data("ask", true)
                .data("version", u.version()).data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/password")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object reset(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        ListPlace place = ListPlace.of(f.getFirst("back"));
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + Texts.enc(users.missing(store, "user", name)), place);
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"),
                "reset the password of user " + name);
        if (!you.ok()) {
            return resetForm(store, u, you.problemOr(Acting.TYPE_IT), place);
        }
        UserForm was = UserForm.of(u);
        String typed = nz(f.getFirst("password"));
        if (!typed.isEmpty() && Users.passwordProblem(typed) != null) {
            return resetForm(store, u, "The new password: " + Users.passwordProblem(typed) + ".", place);
        }
        UserForm form = new UserForm(name, was.fullName(), was.groups(), "password", f.getFirst("passwordWorksWith"),
                typed, typed.isEmpty(), was.disabled(), was.expiration(), was.loginTime(), was.simultaneousUse(),
                was.poolName(), was.replies());
        Users.Outcome o = users.replace(acting.actor(), store, was, form, u.version(), true, "Reset the password of user " + name);
        if (!o.ok()) {
            return resetForm(store, u, o.message() != null ? o.message() : Users.said(o), place);
        }
        if (o.password() != null) {
            return passwordPage.data("store", store).data("back", place.query()).data("name", name).data("password", o.password())
                    .data("added", false).data("worksWith", form.passwordWorksWith()).data("ask", false)
                    .data("problem", null).data("needsCode", false);
        }
        return back(store, name, "done=reset&name=" + Texts.enc(name), place);
    }

    // ---- disable, enable, delete: the password every time, the sessions ended when asked ----

    @GET
    @Path("{name}/{action:disable|enable|delete}")
    @RolesAllowed(Roles.ADMIN)
    public Object confirm(@PathParam("name") String name, @PathParam("action") String action,
            @QueryParam("store") String storeId, @QueryParam("back") String back) {
        ListPlace place = ListPlace.of(back);
        Users.Store store = users.stores().chosen(storeId);
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + Texts.enc(users.missing(store, "user", name)), place);
        }
        return confirmPage(store, u, action, null, place);
    }

    private TemplateInstance confirmPage(Users.Store store, Users.User u, String action, String problem,
            ListPlace place) {
        List<Sessions.Session> open = online(u.name());
        List<String> points = new java.util.ArrayList<>();
        switch (action) {
            case "disable" -> points.add(u.device()
                    ? "refused from its next MAC authentication; its entry and group are kept, and Unblock lets it in again"
                    : u.name() + " is refused from the next login on every NAS client; the password and groups are kept,"
                            + " and Enable lets the user in again");
            case "enable" -> points.add(u.device() ? "let in again from its next try"
                    : u.name() + " may log in again from the next login");
            default -> points.add(u.device()
                    ? "its entry goes; at its next try it shows up as not registered; its login log and accounting stay"
                    : "the user goes from store " + store.name() + ": password, groups and what it is sent; its login log"
                            + " and accounting stay");
        }
        if (!action.equals("enable")) {
            points.add(open.isEmpty() ? "no open session"
                    : open.size() + (open.size() == 1 ? " open session" : " open sessions") + " ("
                            + String.join(", ", open.stream().map(s -> s.nas() + " since " + s.startedShort()).toList())
                            + "): it stays online until it ends unless it is disconnected");
        }
        return confirmPage.data("back", place.query()).data("store", store).data("u", u).data("action", action).data("points", points)
                .data("online", open.size()).data("canDisconnect", realms.canDisconnect()).data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/{action:disable|enable|delete}")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object act(@PathParam("name") String name, @PathParam("action") String action,
            MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        ListPlace place = ListPlace.of(f.getFirst("back"));
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + Texts.enc(users.missing(store, "user", name)), place);
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), action + " user " + name);
        if (!you.ok()) {
            return confirmPage(store, u, action, you.problemOr(Acting.TYPE_IT), place);
        }
        Operators.Actor actor = you.actor();
        Users.Outcome o;
        if (action.equals("delete")) {
            o = users.delete(actor, store, name, u.version(), u.device());
        } else {
            UserForm was = UserForm.of(u);
            UserForm form = new UserForm(name, was.fullName(), was.groups(), was.logsInWith(), was.passwordWorksWith(),
                    "", false, action.equals("disable"), was.expiration(), was.loginTime(), was.simultaneousUse(),
                    was.poolName(), was.replies());
            o = users.replace(actor, store, was, form, u.version(), false, u.device()
                    ? (action.equals("disable") ? "Blocked" : "Unblocked") + " device " + name
                    : (action.equals("disable") ? "Disabled" : "Enabled") + " user " + name);
        }
        if (!o.ok()) {
            return confirmPage(store, u, action, o.message() != null ? o.message() : Users.said(o), place);
        }
        String note = "";
        if (!action.equals("enable") && "on".equals(f.getFirst("disconnect"))) {
            note = realms.disconnectOn(actor, name, store.virtualServers(), Users.AREA);
        }
        String done = action.equals("delete") ? "deleted" : action.equals("disable") ? "disabled" : "enabled";
        String query = "done=" + done + "&name=" + Texts.enc(name) + (note.isEmpty() ? "" : "&note=" + Texts.enc(note));
        if (u.device()) {
            return DevicesResource.back(store, action.equals("delete") ? null : name, "done=device-" + done
                    + "&name=" + Texts.enc(name) + (note.isEmpty() ? "" : "&note=" + Texts.enc(note)), place);
        }
        return back(store, action.equals("delete") ? null : name, query, place);
    }

    // ---- helpers ----

    private static long version(MultivaluedMap<String, String> f) {
        try {
            return Long.parseLong(nz(f.getFirst("version")));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static Map<String, String> byField(Users.Outcome o) {
        Map<String, String> out = new LinkedHashMap<>();
        o.problems().forEach(p -> out.merge(p.field(), p.message(), (a, b) -> a + "; " + b));
        return out;
    }

    private static Response back(Users.Store store, String selected, String query, ListPlace place) {
        StringBuilder to = new StringBuilder("/users?");
        if (store != null) {
            to.append("store=").append(Texts.enc(store.id())).append('&');
        }
        if (selected != null) {
            to.append("selected=").append(Texts.enc(selected)).append('&');
        }
        return Response.seeOther(URI.create(to + query + place.query())).build();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static Instant now() {
        return Instant.now();
    }
}
