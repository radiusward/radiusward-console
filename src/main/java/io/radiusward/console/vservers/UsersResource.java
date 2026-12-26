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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
    @Location("user-password")
    Template passwordPage;

    @Inject
    @Location("users-confirm")
    Template confirmPage;

    private static final Map<String, String> DONE = Map.of(
            "added", "User {n} added. The RADIUS servers take it within seconds.",
            "saved", "User {n} saved. The RADIUS servers take it within seconds.",
            "unchanged", "Nothing changed in {n}: nothing was saved.",
            "disabled", "User {n} disabled: refused from the next login.",
            "enabled", "User {n} enabled again.",
            "deleted", "User {n} deleted.");

    // ---- the list and the drawer ----

    @GET
    public TemplateInstance list(@QueryParam("store") String storeId, @QueryParam("q") String q,
            @QueryParam("group") String group, @QueryParam("show") String show, @QueryParam("after") String after,
            @QueryParam("selected") String selected, @QueryParam("edit") String edit,
            @QueryParam("builtin") String builtIn, @QueryParam("done") String done,
            @QueryParam("name") String name, @QueryParam("note") String note, @QueryParam("problem") String problem) {
        Users.Stores all = users.stores();
        Users.Store store = shown(all, storeId);
        if (store != null && store.readOnly()) {
            return directory(all, store, q, "true".equals(builtIn), selected, done, name, note, problem);
        }
        String find = nz(q).strip();
        String from = after == null || after.isBlank() ? null : after;
        Users.Listing listing = store == null ? new Users.Listing(List.of(), 0, null, null)
                : users.list(store.id(), find, nz(group), PAGE, from);
        Users.Everyone everyone = store == null || listing.problem() != null ? new Users.Everyone(List.of(), false)
                : listing.next() == null && from == null ? new Users.Everyone(listing.users(), false)
                : users.everyone(store.id(), find, nz(group));
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        everyone.users().forEach(u -> names.add(u.name()));
        listing.users().forEach(u -> names.add(u.name()));
        if (selected != null) {
            names.add(selected);
        }
        LastLogins.Found last = store == null || names.isEmpty() ? LastLogins.Found.UNKNOWN
                : lastLogins.of(names, store.virtualServers());
        List<Quick> quick = quick(everyone, last, nz(show));
        if (quick.stream().anyMatch(Quick::on)) {
            listing = only(everyone, last, show, from);
        }
        List<Users.Group> settings = store == null ? List.of() : users.groupList(store.id()).groups();
        List<Row> rows = listing.users().stream().map(u -> new Row(u, UserGets.of(u, settings).vlanText(),
                last.of(u.name()))).toList();
        Users.User chosen = store == null || selected == null ? null : users.one(store.id(), selected).orElse(null);
        String doneText = done == null || !DONE.containsKey(done) ? null
                : DONE.get(done).replace("{n}", name == null ? "" : name) + (note == null ? "" : " " + note);
        return page.data("all", all)
                .data("store", store)
                .data("tabs", storeTabs.of(all, store, "people"))
                .data("listing", listing)
                .data("rows", rows)
                .data("quick", quick)
                .data("filtered", !find.isEmpty() || !nz(group).isEmpty() || quick.stream().anyMatch(Quick::on))
                .data("partly", everyone.more())
                .data("last", last)
                .data("show", nz(show))
                .data("keep", keep(find, nz(group), nz(show)))
                .data("gets", chosen == null ? null : UserGets.of(chosen, settings))
                .data("lastOne", chosen == null ? null : last.of(chosen.name()))
                .data("editing", "true".equals(edit) && identity.hasRole(Roles.ADMIN))
                .data("groups", store == null ? List.of() : users.groups(store.id()))
                .data("q", q == null ? "" : q)
                .data("group", group == null ? "" : group)
                .data("after", after == null ? "" : after)
                .data("chosen", chosen)
                .data("online", chosen == null ? List.of() : online(chosen.name()))
                .data("done", doneText)
                .data("problem", problem)
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("operator", identity.hasRole(Roles.OPERATOR));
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
            case "never" -> last.never(u.name());
            default -> true;
        };
    }

    /** A page of those a quick filter holds, after the name {@code after}. */
    private static Users.Listing only(Users.Everyone all, LastLogins.Found last, String show, String after) {
        List<Users.User> held = all.users().stream().filter(u -> holds(u, last, show)).toList();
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
    private static String keep(String q, String group, String show) {
        return (q.isEmpty() ? "" : "&q=" + enc(q)) + (group.isEmpty() ? "" : "&group=" + enc(group))
                + (show.isEmpty() ? "" : "&show=" + enc(show));
    }

    /** The writable store asked for, else the first; {@code null} without any. */
    private static Users.Store chosen(Users.Stores all, String id) {
        return all.writable().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElse(all.writable().isEmpty() ? null : all.writable().getFirst());
    }

    /** The store to show People of: a directory too. */
    private static Users.Store shown(Users.Stores all, String id) {
        Users.Store s = all.byId(id);
        return s != null ? s : chosen(all, id) != null ? chosen(all, id)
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
            LastLogins.Last l = newer(last.of(u.name()), last.of(u.principal()));
            if (l != null) {
                lasts.put(u.name(), l);
            }
        });
        String doneText = done == null ? null : switch (done) {
            case "blocked" -> name + " is blocked here: refused from the next login, while the directory still lets them in.";
            case "unblocked" -> name + " is unblocked: the directory decides again.";
            default -> null;
        };
        return directoryPage.data("tabs", storeTabs.of(all, store, "people")).data("last", last).data("lasts", lasts)
                .data("hidden", read.users().size() - people.size()).data("builtIn", builtIn)
                .data("lastOne", chosen == null ? null : lasts.get(chosen.name())).data("all", all).data("store", store).data("found", found).data("blocked", blocked)
                .data("in", in).data("chosen", chosen)
                .data("online", chosen == null ? List.of() : online(chosen.name()))
                .data("q", q == null ? "" : q)
                .data("done", doneText == null ? null : doneText + (note == null ? "" : " " + note))
                .data("problem", problem).data("admin", identity.hasRole(Roles.ADMIN));
    }

    /** Of a directory user's two names, the one used last: {@code c.dupont} and {@code c.dupont@example.org}. */
    private static LastLogins.Last newer(LastLogins.Last a, LastLogins.Last b) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        return latest(b).isAfter(latest(a)) ? b : a;
    }

    private static Instant latest(LastLogins.Last l) {
        return l.accepted() != null ? l.accepted() : l.refused();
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
            return Response.seeOther(URI.create("/users?store=" + enc(storeId == null ? "" : storeId) + "&problem="
                    + enc(in == null ? "No writable store is asked before " + storeId + " on every virtual server that"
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
            return Response.seeOther(URI.create("/users?problem=" + enc("No user " + name + " to block here."))).build();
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
            return blockForm(store, in, u, action, o.message() != null ? o.message() : problems(o));
        }
        String note = "";
        if (action.equals("block") && "on".equals(f.getFirst("disconnect"))) {
            List<String> said = new java.util.ArrayList<>();
            for (String vs : store.virtualServers()) {
                Realms.Done d = realms.disconnect(actor, name, vs, Users.AREA);
                if (d.ok()) {
                    said.add(d.message());
                }
            }
            note = said.isEmpty() ? "No session was open." : "Disconnect sent: " + String.join("; ", said) + ".";
        }
        return Response.seeOther(URI.create("/users?store=" + enc(store.id()) + "&selected=" + enc(name) + "&done="
                + (action.equals("block") ? "blocked" : "unblocked") + "&name=" + enc(name)
                + (note.isEmpty() ? "" : "&note=" + enc(note)))).build();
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
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        Users.User before = store == null ? null : users.one(store.id(), name).orElse(null);
        if (before == null) {
            return back(store, null, "problem=" + enc("No user " + name + " any more."));
        }
        UserForm was = UserForm.of(before);
        UserForm form = new UserForm(name, f.getFirst("fullName"), f.getFirst("groups"), was.logsInWith(),
                was.passwordWorksWith(), "", false, was.disabled(), f.getFirst("expiration"), f.getFirst("loginTime"),
                f.getFirst("simultaneousUse"), f.getFirst("poolName"), f.getFirst("replies"));
        if (UserForm.changes(was, form).isEmpty()) {
            return back(store, name, "done=unchanged&name=" + enc(name));
        }
        Users.Outcome o = users.replace(acting.actor(), store, was, form, version(f), false, "Changed user " + name);
        if (o.ok()) {
            return back(store, name, "done=saved&name=" + enc(name));
        }
        return back(store, name, "edit=true&problem=" + enc(o.message() != null ? o.message() : problems(o)));
    }

    // ---- add ----

    /** What the user being added will get, beside the form as it is filled in; nothing is written. */
    @POST
    @Path("preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance preview(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        return preview(previewPage.instance(), store, form(f));
    }

    private TemplateInstance preview(TemplateInstance t, Users.Store store, UserForm form) {
        List<Users.Group> settings = store == null ? List.of() : users.groupList(store.id()).groups();
        String until = form.expiration().isEmpty() ? "" : new Users.User("", "", List.of(), "none", false,
                form.expiration(), "", "", "", "", "", null, null, null, 0, false, "password").expirationText();
        return t.data("gets", UserGets.of(form, settings)).data("w", form).data("until", until);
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
        return form(all, chosen(all, storeId), UserForm.fresh(), Map.of(), null);
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object add(MultivaluedMap<String, String> f) {
        Users.Stores all = users.stores();
        Users.Store store = chosen(all, f.getFirst("store"));
        UserForm form = form(f);
        if (store == null) {
            return form(all, null, form, Map.of(), "No store the console may change: set auth.store.<name>.writable ="
                    + " true on the RADIUS servers.");
        }
        Users.Outcome o = users.create(acting.actor(), store, form);
        if (!o.ok()) {
            return form(all, store, form.withoutPassword(), byField(o), o.message());
        }
        if (o.password() != null) { // generated: shown once, here
            return passwordPage.data("store", store).data("name", form.name()).data("password", o.password())
                    .data("added", true).data("worksWith", form.passwordWorksWith()).data("ask", false)
                    .data("problem", null).data("needsCode", false);
        }
        return back(store, form.name(), "done=added&name=" + enc(form.name()));
    }

    private TemplateInstance form(Users.Stores all, Users.Store store, UserForm form, Map<String, String> problems,
            String message) {
        return preview(formPage.instance(), store, form).data("all", all).data("store", store).data("f", form).data("problems", problems)
                .data("message", message).data("groups", store == null ? List.of() : users.groups(store.id()));
    }

    // ---- reset password ----

    @GET
    @Path("{name}/password")
    @RolesAllowed(Roles.ADMIN)
    public Object resetPage(@PathParam("name") String name, @QueryParam("store") String storeId) {
        Users.Store store = chosen(users.stores(), storeId);
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + enc("No user " + name + " any more."));
        }
        return resetForm(store, u, null);
    }

    private TemplateInstance resetForm(Users.Store store, Users.User u, String problem) {
        return passwordPage.data("store", store).data("name", u.name()).data("password", null).data("added", false)
                .data("worksWith", u.password().equals("bcrypt") ? "pap" : "peap").data("ask", true)
                .data("version", u.version()).data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/password")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object reset(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + enc("No user " + name + " any more."));
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"),
                "reset the password of user " + name);
        if (!you.ok()) {
            return resetForm(store, u, you.problemOr(Acting.TYPE_IT));
        }
        UserForm was = UserForm.of(u);
        String typed = nz(f.getFirst("password"));
        UserForm form = new UserForm(name, was.fullName(), was.groups(), "password", f.getFirst("passwordWorksWith"),
                typed, typed.isEmpty(), was.disabled(), was.expiration(), was.loginTime(), was.simultaneousUse(),
                was.poolName(), was.replies());
        Users.Outcome o = users.replace(acting.actor(), store, was, form, u.version(), true, "Reset the password of user " + name);
        if (!o.ok()) {
            return resetForm(store, u, o.message() != null ? o.message() : problems(o));
        }
        if (o.password() != null) {
            return passwordPage.data("store", store).data("name", name).data("password", o.password())
                    .data("added", false).data("worksWith", form.passwordWorksWith()).data("ask", false)
                    .data("problem", null).data("needsCode", false);
        }
        return back(store, name, "done=saved&name=" + enc(name));
    }

    // ---- disable, enable, delete: the password every time, the sessions ended when asked ----

    @GET
    @Path("{name}/{action:disable|enable|delete}")
    @RolesAllowed(Roles.ADMIN)
    public Object confirm(@PathParam("name") String name, @PathParam("action") String action,
            @QueryParam("store") String storeId) {
        Users.Store store = chosen(users.stores(), storeId);
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + enc("No user " + name + " any more."));
        }
        return confirmPage(store, u, action, null);
    }

    private TemplateInstance confirmPage(Users.Store store, Users.User u, String action, String problem) {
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
        return confirmPage.data("store", store).data("u", u).data("action", action).data("points", points)
                .data("online", open.size()).data("canDisconnect", realms.canDisconnect()).data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/{action:disable|enable|delete}")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object act(@PathParam("name") String name, @PathParam("action") String action,
            MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        Users.User u = store == null ? null : users.one(store.id(), name).orElse(null);
        if (u == null) {
            return back(store, null, "problem=" + enc("No user " + name + " any more."));
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), action + " user " + name);
        if (!you.ok()) {
            return confirmPage(store, u, action, you.problemOr(Acting.TYPE_IT));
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
            return confirmPage(store, u, action, o.message() != null ? o.message() : problems(o));
        }
        String note = "";
        if (!action.equals("enable") && "on".equals(f.getFirst("disconnect"))) {
            List<String> said = new java.util.ArrayList<>();
            for (String vs : store.virtualServers()) {
                Realms.Done d = realms.disconnect(actor, name, vs, Users.AREA);
                if (d.ok()) {
                    said.add(d.message());
                } else if (!d.message().contains("no session")) {
                    said.add(vs + ": " + d.message());
                }
            }
            note = said.isEmpty() ? "Its sessions: none was open." : "Disconnect sent: " + String.join("; ", said) + ".";
        }
        String done = action.equals("delete") ? "deleted" : action.equals("disable") ? "disabled" : "enabled";
        String query = "done=" + done + "&name=" + enc(name) + (note.isEmpty() ? "" : "&note=" + enc(note));
        if (u.device()) {
            return DevicesResource.back(store, action.equals("delete") ? null : name, "done=device-" + done
                    + "&name=" + enc(name) + (note.isEmpty() ? "" : "&note=" + enc(note)));
        }
        return back(store, action.equals("delete") ? null : name, query);
    }

    // ---- helpers ----

    private static long version(MultivaluedMap<String, String> f) {
        try {
            return Long.parseLong(nz(f.getFirst("version")));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String problems(Users.Outcome o) {
        return String.join(" ", o.problems().stream().map(p -> (p.field().isEmpty() ? "" : p.field() + ": ")
                + p.message()).toList());
    }

    private static Map<String, String> byField(Users.Outcome o) {
        Map<String, String> out = new LinkedHashMap<>();
        o.problems().forEach(p -> out.merge(p.field(), p.message(), (a, b) -> a + "; " + b));
        return out;
    }

    private static Response back(Users.Store store, String selected, String query) {
        StringBuilder to = new StringBuilder("/users?");
        if (store != null) {
            to.append("store=").append(enc(store.id())).append('&');
        }
        if (selected != null) {
            to.append("selected=").append(enc(selected)).append('&');
        }
        return Response.seeOther(URI.create(to + query)).build();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static Instant now() {
        return Instant.now();
    }
}
