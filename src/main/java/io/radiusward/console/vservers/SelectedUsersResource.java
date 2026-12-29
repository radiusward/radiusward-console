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
import io.radiusward.console.vservers.Bulk.Done;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import java.util.List;

/**
 * Several users of the list changed at once: added to a group, given an expiry, disabled or enabled. Each is written, and
 * recorded in the audit log, on its own: one refused leaves the others changed, and the result says which.
 */
@Path("/users-selected")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class SelectedUsersResource {

    /** The most users at once: four pages of the list. */
    static final int MOST = 200;

    @Inject
    Users users;

    @Inject
    Realms realms;

    @Inject
    Acting acting;

    @Inject
    @Location("users-selected")
    Template page;

    @POST
    @Path("{action:group|expiry|disable|enable}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        return form(action, f, null, false);
    }

    private TemplateInstance form(String action, MultivaluedMap<String, String> f, String problem, boolean ask) {
        Users.Store store = store(f);
        Users.Picked picked = picked(store, f);
        List<Users.User> chosen = picked.users();
        return base(store, action, f, List.of()).data("chosen", chosen)
                .data("gone", chosen.isEmpty() ? List.of() : picked.gone())
                .data("groups", store == null ? List.of() : users.groupList(store.id()).groups().stream()
                        .filter(g -> !g.undefined()).map(Users.Group::name).toList())
                .data("group", Bulk.text(f, "group")).data("expiration", Bulk.text(f, "expiration"))
                .data("problem", picked.problem() != null ? picked.problem()
                        : !chosen.isEmpty() ? problem : picked.gone().isEmpty() ? "No user is selected."
                        : "None of the selected users is in the store any more.")
                .data("ask", Bulk.asks(acting, ask || everyTime(action)))
                .data("needsCode", acting.needsCode()).data("canDisconnect", realms.canDisconnect());
    }

    /** The list's search, filters and sort order, as its addresses carry them. */
    private static final java.util.regex.Pattern KEEP =
            java.util.regex.Pattern.compile("(?:&(?:q|group|show|sort)=[A-Za-z0-9%+._*-]*+)*+");

    private TemplateInstance base(Users.Store store, String action, MultivaluedMap<String, String> f, List<Done> done) {
        String keep = Bulk.kept(f, "keep", KEEP);
        String after = Bulk.text(f, "after");
        return Bulk.results(page.data("keep", keep).data("after", after).data("back", keep + (after.isEmpty() ? ""
                        : "&after=" + java.net.URLEncoder.encode(after, java.nio.charset.StandardCharsets.UTF_8)))
                .data("store", store).data("action", action), done);
    }

    @POST
    @Path("{action:group|expiry|disable|enable}/run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        Users.Store store = store(f);
        Users.Picked picked = picked(store, f);
        List<Users.User> chosen = picked.users();
        String group = Bulk.text(f, "group");
        String day = Bulk.text(f, "expiration");
        if (chosen.isEmpty()) {
            return form(action, f, null, false);
        }
        if (action.equals("group") && users.groupList(store.id()).groups().stream()
                .noneMatch(g -> g.name().equals(group) && !g.undefined())) {
            return form(action, f, "Choose a group.", false);
        }
        if (action.equals("expiry") && (!UserImport.day(day) || Users.passed(day))) {
            return form(action, f, "Choose a day from today on.", false);
        }
        String people = StoreTabs.count(chosen.size(), "user");
        String what = switch (action) {
            case "group" -> "add " + people + " to group " + group;
            case "expiry" -> "set the expiry of " + people + " to " + day;
            default -> action + " " + people;
        };
        Acting.Confirmation you = Bulk.confirm(acting, f, everyTime(action), what);
        if (!you.ok()) {
            return form(action, f, you.problemOr(Acting.TYPE_IT), true);
        }
        Operators.Actor actor = you.actor();
        boolean disconnect = action.equals("disable") && "on".equals(f.getFirst("disconnect"));
        List<Done> done = Bulk.each(chosen, Users.User::name, u -> {
            Done d = change(actor, store, u, action, group, day);
            return !disconnect || !d.changed() ? d : Done.changed(d.name(),
                    realms.disconnectOn(actor, u.name(), store.virtualServers(), Users.AREA));
        });
        picked.gone().forEach(n -> done.add(Done.refused(n, "Not in the store any more.")));
        return base(store, action, f, done).data("chosen", List.of()).data("gone", List.of()).data("groups", List.of())
                .data("group", group).data("expiration", Users.dayText(day)).data("problem", null).data("ask", false)
                .data("needsCode", false).data("canDisconnect", false);
    }

    /** Disable and Enable ask for the password every time, as for one user; the others when it was not typed lately. */
    private static boolean everyTime(String action) {
        return action.equals("disable") || action.equals("enable");
    }

    private Done change(Operators.Actor actor, Users.Store store, Users.User u, String action, String group, String day) {
        UserForm was = UserForm.of(u);
        boolean there = switch (action) {
            case "group" -> u.groups().contains(group);
            case "expiry" -> day.equals(u.expiration());
            case "disable" -> u.disabled();
            default -> !u.disabled();
        };
        if (there) {
            return Done.unchanged(u.name(), switch (action) {
                case "group" -> "already in it";
                case "expiry" -> "expires that day already";
                case "disable" -> "disabled already";
                default -> "was not disabled";
            });
        }
        UserForm form = new UserForm(u.name(), was.fullName(), action.equals("group")
                ? String.join(", ", java.util.stream.Stream.concat(u.groups().stream(), java.util.stream.Stream.of(group)).toList())
                : was.groups(), was.logsInWith(), was.passwordWorksWith(), "", false,
                action.equals("disable") || was.disabled() && !action.equals("enable"), action.equals("expiry") ? day : was.expiration(), was.loginTime(),
                was.simultaneousUse(), was.poolName(), was.replies());
        Users.Outcome o = users.replace(actor, store, was, form, u.version(), false,
                (action.equals("disable") ? "Disabled user " : action.equals("enable") ? "Enabled user " : "Changed user ") + u.name());
        return written(u.name(), "", o);
    }

    /** What the store made of a write, for the result's row. */
    static Done written(String name, String note, Users.Outcome o) {
        String why = o.message() != null ? o.message() : Users.said(o);
        return o.ok() ? Done.changed(name, note) : Users.silent(o) ? Done.silent(name, why) : Done.refused(name, why);
    }

    private Users.Store store(MultivaluedMap<String, String> f) {
        return users.stores().writable().stream().filter(s -> s.id().equals(f.getFirst("store"))).findFirst().orElse(null);
    }

    /** Those selected, people only, as they are now. */
    private Users.Picked picked(Users.Store store, MultivaluedMap<String, String> f) {
        return store == null ? new Users.Picked(List.of(), List.of(), users.stores().problem())
                : users.picked(store.id(), names(f), false);
    }

    static List<String> names(MultivaluedMap<String, String> f) {
        return f.getOrDefault("name", List.of()).stream().distinct().limit(MOST).toList();
    }
}
