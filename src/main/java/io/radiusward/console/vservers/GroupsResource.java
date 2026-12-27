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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Users → Groups (the mockups users-groups.html, users-add-group.html): the groups of the servers' writable SQL store
 * (ADR 0083), with their VLAN, limits, conditions and what they send; admins add, change and delete them, a delete
 * with the password.
 */
@Path("/users/groups")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class GroupsResource {

    @Inject
    Users users;

    @Inject
    Acting acting;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    @Location("users-groups")
    Template page;

    @Inject
    @Location("group-form")
    Template formPage;

    @Inject
    @Location("group-delete")
    Template deletePage;

    @Inject
    StoreTabs storeTabs;

    @Inject
    PoolCheck poolCheck;

    @Inject
    @Location("user-changes")
    Template changesPart;

    private static final Map<String, String> DONE = Map.of(
            "added", "Group {n} added. The RADIUS servers take it within seconds.",
            "saved", "Group {n} saved. The RADIUS servers take it from each member's next login.",
            "unchanged", "Nothing changed in {n}: nothing was saved.",
            "deleted", "Group {n} deleted.");

    private static Users.Store chosen(Users.Stores all, String id) {
        return all.writable().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElse(all.writable().isEmpty() ? null : all.writable().getFirst());
    }

    @GET
    public TemplateInstance list(@QueryParam("store") String storeId, @QueryParam("selected") String selected,
            @QueryParam("edit") String edit,
            @QueryParam("done") String done, @QueryParam("name") String name, @QueryParam("problem") String problem) {
        Users.Stores all = users.stores();
        Users.Store store = chosen(all, storeId);
        Users.Groups groups = store == null ? new Users.Groups(List.of(), null) : users.groupList(store.id());
        Users.Group chosen = selected == null ? null
                : groups.groups().stream().filter(g -> g.name().equals(selected)).findFirst().orElse(null);
        return page(all, store, groups, chosen, chosen == null ? null : GroupForm.of(chosen), Map.of(), "true".equals(edit))
                .data("version", chosen == null ? 0L : chosen.version()).data("problem", problem)
                .data("done", done == null || !DONE.containsKey(done) ? null
                        : DONE.get(done).replace("{n}", name == null ? "" : name));
    }

    /** The list with {@code chosen} open, its fields as in {@code f}: as saved, or as typed when a save was refused. */
    private TemplateInstance page(Users.Stores all, Users.Store store, Users.Groups groups, Users.Group chosen, GroupForm f,
            Map<String, String> problems, boolean edit) {
        boolean admin = identity.hasRole(Roles.ADMIN);
        Users.Listing members = chosen == null || (edit && admin) ? new Users.Listing(List.of(), 0, null, null)
                : users.list(store.id(), "", chosen.name(), "", MEMBERS, null);
        return page.data("ask", false).data("needsCode", edit && admin && acting.needsCode()).data("editing", edit && admin).data("members", members)
                .data("gets", chosen == null ? null : UserGets.ofGroup(chosen)).data("changes", chosen == null ? Map.of() : GroupForm.changes(GroupForm.of(chosen), f))
                .data("warnings", chosen == null ? List.of() : poolCheck.warnings(List.of(f.poolName()), store))
                .data("tabs", storeTabs.of(all, store, "groups",
                        store == null || groups.problem() != null ? -1 : groups.groups().size())).data("all", all).data("store", store)
                .data("groups", groups).data("chosen", chosen).data("f", f).data("problems", problems)
                .data("admin", admin);
    }

    /** The members named in a group's panel. */
    private static final int MEMBERS = 20;

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newGroup(@QueryParam("store") String storeId) {
        Users.Stores all = users.stores();
        return formPage.data("changes", Map.of()).data("warnings", List.of()).data("store", chosen(all, storeId)).data("f", GroupForm.fresh()).data("problems", Map.of())
                .data("message", null);
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object add(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        GroupForm form = form(f, f.getFirst("name"));
        if (store == null) {
            return formPage.data("changes", Map.of()).data("warnings", List.of()).data("store", null).data("f", form).data("problems", Map.of())
                    .data("message", "No store the console may change.");
        }
        Users.Outcome o = users.createGroup(acting.actor(), store, form);
        if (!o.ok()) {
            return formPage.data("changes", Map.of()).data("warnings", List.of()).data("store", store).data("f", form).data("problems", byField(o)).data("message", o.message());
        }
        return back(store, form.name(), "done=added&name=" + enc(form.name()));
    }

    /** What Create or Save would write, and what would then refuse logins, over the save bar; nothing is written. */
    @POST
    @Path("changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance changes(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        String editing = f.getFirst("editing");
        GroupForm was = store == null || editing == null ? null
                : users.group(store.id(), editing).map(GroupForm::of).orElse(null);
        GroupForm form = form(f, editing != null ? editing : f.getFirst("name"));
        Map<String, String> changes = GroupForm.changes(was, form);
        return changesPart.data("changes", changes)
                .data("ask", was != null && !changes.isEmpty() && !acting.actor().stepUpFresh(java.time.Instant.now()))
                .data("warnings",
                poolCheck.warnings(List.of(form.poolName()), store));
    }

    @POST
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object save(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        Users.Group before = store == null ? null : users.group(store.id(), name).orElse(null);
        if (before == null) {
            return back(store, null, "problem=" + enc("No group " + name + " any more."));
        }
        GroupForm was = GroupForm.of(before);
        GroupForm form = form(f, name);
        if (GroupForm.changes(was, form).isEmpty()) {
            return back(store, name, "done=unchanged&name=" + enc(name));
        }
        long version;
        try {
            version = Long.parseLong(f.getFirst("version"));
        } catch (NumberFormatException e) {
            version = -1;
        }
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                "change group " + name); // for every member at once
        if (!you.ok()) {
            return page(users.stores(), store, users.groupList(store.id()), before, form, Map.of(), true).data("version", version)
                    .data("ask", true).data("done", null).data("problem", you.problemOr(Acting.TYPE_IT));
        }
        Users.Outcome o = users.replaceGroup(you.actor(), store, was, form, version);
        if (o.ok()) {
            return back(store, name, "done=saved&name=" + enc(name));
        }
        if (o.message() == null && !o.problems().isEmpty()) { // what was typed stays, each problem at its field
            return page(users.stores(), store, users.groupList(store.id()), before, form, byField(o), true).data("version", version)
                    .data("done", null).data("problem", "Not saved. " + Users.said(o));
        }
        return back(store, name, "problem=" + enc(o.message() != null ? o.message() : Users.said(o)));
    }

    @GET
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public Object confirmDelete(@PathParam("name") String name, @QueryParam("store") String storeId) {
        Users.Store store = chosen(users.stores(), storeId);
        Users.Group g = store == null ? null : users.group(store.id(), name).orElse(null);
        if (g == null) {
            return back(store, null, "problem=" + enc("No group " + name + " any more."));
        }
        return deleteForm(store, g, null);
    }

    private TemplateInstance deleteForm(Users.Store store, Users.Group g, String problem) {
        return deletePage.data("store", store).data("g", g).data("problem", problem)
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object delete(@PathParam("name") String name, MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        Users.Group g = store == null ? null : users.group(store.id(), name).orElse(null);
        if (g == null) {
            return back(store, null, "problem=" + enc("No group " + name + " any more."));
        }
        Acting.Confirmation you = acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), "delete group " + name);
        if (!you.ok()) {
            return deleteForm(store, g, you.problemOr(Acting.TYPE_IT));
        }
        Users.Outcome o = users.deleteGroup(acting.actor(), store, name, g.version(), g.members());
        if (!o.ok()) {
            return deleteForm(store, g, o.message());
        }
        return back(store, null, "done=deleted&name=" + enc(name));
    }

    private static GroupForm form(MultivaluedMap<String, String> f, String name) {
        return new GroupForm(name, f.getFirst("vlan"), f.getFirst("loginTime"), f.getFirst("simultaneousUse"),
                f.getFirst("sessionTime"), f.getFirst("poolName"), f.getFirst("onlyWhen"), f.getFirst("replies"));
    }

    private static Map<String, String> byField(Users.Outcome o) {
        Map<String, String> out = new LinkedHashMap<>();
        o.problems().forEach(p -> out.merge(p.field(), Users.said(p), (a, b) -> a + "; " + b));
        return out;
    }

    private static Response back(Users.Store store, String selected, String query) {
        StringBuilder to = new StringBuilder("/users/groups?");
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

}
