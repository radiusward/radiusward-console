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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Users → Devices (the mockups users-devices.html, users-add-device.html): printers, cameras, door controllers let in
 * by their MAC address (ADR 0083: users named by the MAC with {@code Auth-Type := Accept}), and the MACs the
 * authentication log saw refused as unknown on the virtual servers that ask the store, to register. Block, Unblock
 * and Delete are the user pages', with the password and the sessions' disconnect.
 */
@Path("/users/devices")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class DevicesResource {

    @Inject
    Acting acting;

    @Inject
    Users users;

    @Inject
    DeviceLog log;

    @Inject
    UsersResource people;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    @Location("users-devices")
    Template page;

    @Inject
    @Location("device-form")
    Template formPage;

    @Inject
    StoreTabs storeTabs;

    private static final Map<String, String> DONE = Map.of(
            "added", "Device {n} registered: it is let in from its next try.",
            "saved", "Device {n} saved. A new group applies from its next login.",
            "unchanged", "Nothing changed in {n}: nothing was saved.",
            "device-disabled", "Device {n} blocked: refused from its next try.",
            "device-enabled", "Device {n} unblocked: let in from its next try.",
            "device-deleted", "Device {n} deleted: it is not registered any more.");

    private static Users.Store chosen(Users.Stores all, String id) {
        return all.writable().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElse(all.writable().isEmpty() ? null : all.writable().getFirst());
    }

    /** The MACs refused and not registered, newest first; {@code more}: there may be others besides. */
    record Unregistered(List<DeviceLog.Refused> list, boolean more) {}

    /** How many of them a page shows, and how many the servers are asked for at most to find those. */
    static final int REFUSED = 50;
    static final int ASKED = 200;

    /**
     * The refused MACs that no device of {@code store} has. {@code shown}: its devices read so far; {@code whole}:
     * those are all it has. Otherwise the servers are asked for each MAC, which they find in any notation.
     */
    private Unregistered unregistered(Users.Store store, List<Users.User> shown, boolean whole) {
        Set<String> registered = shown.stream().map(u -> DeviceLog.hex(u.name())).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        List<DeviceLog.Refused> refused = log.refused(store.virtualServers(), registered, 7, whole ? REFUSED + 1 : ASKED);
        List<DeviceLog.Refused> out = new ArrayList<>();
        for (DeviceLog.Refused r : refused) {
            if (out.size() == REFUSED) {
                return new Unregistered(List.copyOf(out), true);
            }
            if (whole || users.one(store.id(), r.mac()).isEmpty()) {
                out.add(r);
            }
        }
        return new Unregistered(List.copyOf(out), !whole && refused.size() == ASKED);
    }

    @GET
    public TemplateInstance list(@QueryParam("store") String storeId, @QueryParam("q") String q,
            @QueryParam("after") String after,
            @QueryParam("selected") String selected, @QueryParam("done") String done, @QueryParam("name") String name,
            @QueryParam("problem") String problem, @QueryParam("note") String note) {
        Users.Stores all = users.stores();
        Users.Store store = chosen(all, storeId);
        String find = nz(q);
        String from = nz(after).isEmpty() ? null : nz(after);
        ListPlace place = new ListPlace(find, "", "", "", nz(after));
        Users.Everyone known = store == null || from == null ? Users.Everyone.NONE
                : users.everyone(store.id(), find, "", "devices"); // to say which rows a later page shows
        Users.Listing listing = store == null ? new Users.Listing(List.of(), 0, null, null)
                : from == null ? users.list(store.id(), find, "", "devices", UsersResource.PAGE, null)
                : users.uncounted(store.id(), find, "", "devices", UsersResource.PAGE, from);
        long total = from == null ? listing.total() : known.total();
        // not when the store did not answer: then every one looks unregistered
        Unregistered refused = store == null || !find.isEmpty() || listing.problem() != null || known.problem() != null
                ? new Unregistered(List.of(), false)
                : from == null ? unregistered(store, listing.users(), listing.next() == null)
                : unregistered(store, known.users(), !known.more());
        Users.User chosen = store == null || selected == null ? null : users.one(store.id(), selected).orElse(null);
        Set<String> names = new java.util.LinkedHashSet<>();
        listing.users().forEach(u -> names.add(u.name()));
        if (chosen != null) {
            names.add(chosen.name()); // its panel is open though it is on another page
        }
        Map<String, DeviceLog.Seen> seen = log.lastSeen(List.copyOf(names));
        return page.data("ask", false).data("fresh", acting.actor().stepUpFresh(Instant.now()))
                .data("needsCode", chosen != null && acting.needsCode())
                .data("typedName", chosen == null ? "" : chosen.fullName())
                .data("typedGroup", chosen == null || chosen.groups().isEmpty() ? "" : chosen.groups().getFirst())
                .data("tabs", storeTabs.of(all, store, "devices",
                        store != null && listing.problem() == null && find.isEmpty() ? total : -1))
                .data("all", all).data("store", store).data("listing", listing)
                .data("refused", from == null ? refused.list() : List.of()).data("refusedCount", refused.list().size())
                .data("moreRefused", refused.more())
                .data("seen", seen).data("chosen", chosen)
                .data("refusedBefore", store == null ? Map.of() : log.lastRefused(store.virtualServers(), names.stream()
                        .filter(n -> !seen.containsKey(n)).toList()))
                .data("gets", chosen == null ? null : UserGets.of(chosen, users.groupList(store.id()).groups()))
                .data("online", chosen == null ? List.of() : people.online(chosen.name()))
                .data("groups", store == null ? List.of() : users.groups(store.id()))
                .data("q", q == null ? "" : q).data("keep", find.isEmpty() ? "" : "&q=" + enc(find))
                .data("after", nz(after)).data("back", place.query()).data("backParam", place.param())
                .data("total", total).data("pages", ListPlace.Pages.of(known.users().stream().map(Users.User::name).toList(),
                        from, listing.users().size(), total, UsersResource.PAGE))
                .data("done", done == null || !DONE.containsKey(done) ? null
                        : DONE.get(done).replace("{n}", name == null ? "" : DeviceLog.shown(name)) + (note == null ? "" : " " + note))
                .data("problem", problem == null || problem.isBlank() ? null : problem).data("admin", identity.hasRole(Roles.ADMIN))
                .data("operator", identity.hasRole(Roles.OPERATOR));
    }

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newDevice(@QueryParam("store") String storeId, @QueryParam("mac") String mac) {
        Users.Store store = chosen(users.stores(), storeId);
        return form(store, mac == null ? "" : mac, "", "", Map.of(), null);
    }

    private TemplateInstance form(Users.Store store, String mac, String name, String group, Map<String, String> problems,
            String message) {
        DeviceLog.Refused refused = store == null ? null : log.refusedOne(mac, store.virtualServers());
        return formPage.data("store", store).data("mac", mac).data("name", name).data("group", group)
                .data("groups", store == null ? List.of() : users.groups(store.id())).data("ask", !acting.actor().stepUpFresh(Instant.now())).data("needsCode", acting.needsCode())
                .data("problems", problems)
                .data("message", message).data("refused", refused).data("person", log.personOf(mac));
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object add(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        String mac = nz(f.getFirst("mac"));
        String name = nz(f.getFirst("name"));
        String group = nz(f.getFirst("group"));
        if (store == null) {
            return form(null, mac, name, group, Map.of(), "No store the console may change.");
        }
        UserForm form = new UserForm(mac, name, group, "mac", "peap", "", false, false, "", "", "", "", "");
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"), "add device " + mac);
        if (!you.ok()) {
            return form(store, mac, name, group, Map.of("confirmPassword", you.problemOr(Acting.TYPE_IT)), null);
        }
        Users.Outcome o = users.create(you.actor(), store, form);
        if (!o.ok()) {
            Map<String, String> problems = new java.util.LinkedHashMap<>();
            o.problems().forEach(p -> problems.merge(p.field().equals("name") ? "mac" : p.field(), p.message(),
                    (a, b) -> a + "; " + b));
            return form(store, mac, name, group, problems, o.message());
        }
        return back(store, null, "done=added&name=" + enc(name.isEmpty() ? mac : name), ListPlace.START);
    }

    @POST
    @Path("{mac}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object save(@PathParam("mac") String mac, MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        ListPlace place = ListPlace.of(f.getFirst("back"));
        Users.User before = store == null ? null : users.one(store.id(), mac).orElse(null);
        if (before == null) {
            return back(store, null, "problem=" + enc("No device " + mac + " any more."), place);
        }
        UserForm was = UserForm.of(before);
        UserForm form = new UserForm(mac, f.getFirst("name"), f.getFirst("group"), was.logsInWith(), was.passwordWorksWith(),
                "", false, was.disabled(), was.expiration(), was.loginTime(), was.simultaneousUse(), was.poolName(),
                was.replies());
        Map<String, String> changes = UserForm.changes(was, form);
        if (changes.isEmpty()) {
            return back(store, mac, "done=unchanged&name=" + enc(mac), place);
        }
        Operators.Actor actor = acting.actor();
        if (UsersResource.givesAccess(changes)) {
            Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                    "change what device " + mac + " gets");
            if (!you.ok()) {
                return list(store.id(), place.q(), place.after(), mac, null, null, you.problemOr(Acting.TYPE_IT), null).data("ask", true)
                        .data("typedName", form.fullName()).data("typedGroup", form.groups());
            }
            actor = you.actor();
        }
        Users.Outcome o = users.replace(actor, store, was, form, before.version(), false, "Changed device " + mac);
        return o.ok() ? back(store, mac, "done=saved&name=" + enc(form.fullName().isEmpty() ? mac : form.fullName()), place)
                : back(store, mac, "problem=" + enc(o.message() != null ? o.message() : "Not saved."), place);
    }

    static Response back(Users.Store store, String selected, String query, ListPlace place) {
        StringBuilder to = new StringBuilder("/users/devices?");
        if (store != null) {
            to.append("store=").append(enc(store.id())).append('&');
        }
        if (selected != null) {
            to.append("selected=").append(enc(selected)).append('&');
        }
        return Response.seeOther(URI.create(to + query + place.query())).build();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String nz(String s) {
        return s == null ? "" : s.strip();
    }

}
