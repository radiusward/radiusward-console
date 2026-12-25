/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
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
    Operators operators;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @jakarta.ws.rs.core.Context
    io.vertx.core.http.HttpServerRequest request;

    @Inject
    @Location("users-groups")
    Template page;

    @Inject
    @Location("group-form")
    Template formPage;

    @Inject
    @Location("group-delete")
    Template deletePage;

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
            @QueryParam("done") String done, @QueryParam("name") String name, @QueryParam("problem") String problem) {
        Users.Stores all = users.stores();
        Users.Store store = chosen(all, storeId);
        Users.Groups groups = store == null ? new Users.Groups(List.of(), null) : users.groupList(store.id());
        Users.Group chosen = selected == null ? null
                : groups.groups().stream().filter(g -> g.name().equals(selected)).findFirst().orElse(null);
        return page.data("all", all).data("store", store).data("groups", groups).data("chosen", chosen)
                .data("f", chosen == null ? null : GroupForm.of(chosen))
                .data("done", done == null || !DONE.containsKey(done) ? null
                        : DONE.get(done).replace("{n}", name == null ? "" : name))
                .data("problem", problem).data("admin", identity.hasRole(Roles.ADMIN)).data("problems", Map.of());
    }

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newGroup(@QueryParam("store") String storeId) {
        Users.Stores all = users.stores();
        return formPage.data("store", chosen(all, storeId)).data("f", GroupForm.fresh()).data("problems", Map.of())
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
            return formPage.data("store", null).data("f", form).data("problems", Map.of())
                    .data("message", "No store the console may change.");
        }
        Users.Outcome o = users.createGroup(actor(), store, form);
        if (!o.ok()) {
            return formPage.data("store", store).data("f", form).data("problems", byField(o)).data("message", o.message());
        }
        return back(store, form.name(), "done=added&name=" + enc(form.name()));
    }

    @POST
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response save(@PathParam("name") String name, MultivaluedMap<String, String> f) {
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
        Users.Outcome o = users.replaceGroup(actor(), store, was, form, version);
        if (o.ok()) {
            return back(store, name, "done=saved&name=" + enc(name));
        }
        return back(store, name, "problem=" + enc(o.message() != null ? o.message() : String.join(" ", o.problems()
                .stream().map(p -> (p.field().isEmpty() ? "" : p.field() + ": ") + p.message()).toList())));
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
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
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
        String password = f.getFirst("confirmPassword");
        if (!operators.confirm(actor(), password == null ? "" : password, f.getFirst("code"), "delete group " + name)) {
            return deleteForm(store, g, "That password or code is not right.");
        }
        Users.Outcome o = users.deleteGroup(actor(), store, name, g.version(), g.members());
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
        o.problems().forEach(p -> out.merge(p.field(), p.message(), (a, b) -> a + "; " + b));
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

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(),
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.SESSION), address,
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.STEP_UP_AT));
    }
}
