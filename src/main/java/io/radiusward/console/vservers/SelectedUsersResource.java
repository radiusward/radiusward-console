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
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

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

    /** What became of one: changed, unchanged or refused, and why. */
    public record Done(String name, String result, String note) {

        /** A device's name as the list shows it: {@code aa:bb:cc:dd:ee:ff}. */
        public String macText() {
            return DeviceLog.shown(name);
        }
    }

    @POST
    @Path("{action:group|expiry|disable|enable}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        return form(action, f, null, false);
    }

    private TemplateInstance form(String action, MultivaluedMap<String, String> f, String problem, boolean ask) {
        Users.Store store = store(f);
        List<Users.User> chosen = store == null ? List.of() : chosen(store, f);
        boolean confirm = ask || everyTime(action) || !acting.actor().stepUpFresh(Instant.now());
        return base(store, action, f).data("chosen", chosen).data("done", List.of())
                .data("groups", store == null ? List.of() : users.groupList(store.id()).groups().stream()
                        .filter(g -> !g.undefined()).map(Users.Group::name).toList())
                .data("group", nz(f.getFirst("group"))).data("expiration", nz(f.getFirst("expiration")))
                .data("problem", chosen.isEmpty() ? "No user is selected." : problem).data("ask", confirm)
                .data("needsCode", acting.needsCode()).data("canDisconnect", realms.canDisconnect());
    }

    /** The list's search, filters and sort order, as its addresses carry them. */
    private static final java.util.regex.Pattern KEEP =
            java.util.regex.Pattern.compile("(?:&(?:q|group|show|sort)=[A-Za-z0-9%+._*-]*)*");

    private TemplateInstance base(Users.Store store, String action, MultivaluedMap<String, String> f) {
        String keep = nz(f.getFirst("keep"));
        String after = nz(f.getFirst("after"));
        return page.data("keep", KEEP.matcher(keep).matches() ? keep : "").data("after", after)
                .data("back", (KEEP.matcher(keep).matches() ? keep : "") + (after.isEmpty() ? ""
                        : "&after=" + java.net.URLEncoder.encode(after, java.nio.charset.StandardCharsets.UTF_8)))
                .data("store", store).data("action", action).data("changed", 0L).data("unchanged", 0L).data("refused", 0L);
    }

    @POST
    @Path("{action:group|expiry|disable|enable}/run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        Users.Store store = store(f);
        List<Users.User> chosen = store == null ? List.of() : chosen(store, f);
        String group = nz(f.getFirst("group"));
        String day = nz(f.getFirst("expiration"));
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
        Acting.Confirmation you = everyTime(action)
                ? acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), what)
                : acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"), what);
        if (!you.ok()) {
            return form(action, f, you.problemOr(Acting.TYPE_IT), true);
        }
        Operators.Actor actor = you.actor();
        boolean disconnect = action.equals("disable") && "on".equals(f.getFirst("disconnect"));
        List<Done> done = new ArrayList<>();
        for (Users.User u : chosen) {
            Done d = change(actor, store, u, action, group, day);
            done.add(!disconnect || !d.result().equals("changed") ? d
                    : new Done(d.name(), d.result(), realms.disconnectOn(actor, u.name(), store.virtualServers(), Users.AREA)));
        }
        return base(store, action, f).data("chosen", List.of()).data("done", done).data("groups", List.of())
                .data("group", group).data("expiration", Users.dayText(day)).data("problem", null).data("ask", false)
                .data("needsCode", false).data("canDisconnect", false).data("changed", count(done, "changed"))
                .data("unchanged", count(done, "unchanged")).data("refused", count(done, "refused"));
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
            return new Done(u.name(), "unchanged", switch (action) {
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
        return o.ok() ? new Done(u.name(), "changed", "")
                : new Done(u.name(), "refused", o.message() != null ? o.message() : Users.said(o));
    }

    private static long count(List<Done> done, String result) {
        return done.stream().filter(d -> d.result().equals(result)).count();
    }

    private Users.Store store(MultivaluedMap<String, String> f) {
        return users.stores().writable().stream().filter(s -> s.id().equals(f.getFirst("store"))).findFirst().orElse(null);
    }

    /** Those selected that the store still has, people only, as they are now. */
    private List<Users.User> chosen(Users.Store store, MultivaluedMap<String, String> f) {
        Set<String> names = new java.util.LinkedHashSet<>(f.getOrDefault("name", List.of()));
        return names.stream().limit(MOST).map(n -> users.one(store.id(), n).orElse(null))
                .filter(u -> u != null && !u.device()).toList();
    }

    private static String nz(String s) {
        return s == null ? "" : s.strip();
    }
}
