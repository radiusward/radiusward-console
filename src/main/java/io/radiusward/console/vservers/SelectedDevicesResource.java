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
import io.radiusward.console.vservers.SelectedUsersResource.Done;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Several devices of Users → Devices at once: refused MACs registered into one group, or registered devices given
 * another group or none, blocked, unblocked or deleted. As {@link SelectedUsersResource}: each is written, and recorded in the audit log,
 * on its own, and the result says what became of it.
 */
@Path("/devices-selected")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class SelectedDevicesResource {

    /** The list's search, as its addresses carry it. */
    private static final Pattern KEEP = Pattern.compile("(?:&q=[A-Za-z0-9%+._*-]*)?");

    /** Change group's "none": no group is called so, a comma separates their names. */
    static final String NO_GROUP = ",";

    @Inject
    Users users;

    @Inject
    DeviceLog log;

    @Inject
    Realms realms;

    @Inject
    Acting acting;

    @Inject
    @Location("devices-selected")
    Template page;

    /** A refused MAC to register: the name typed for it, and where it was refused, if the log still says so. */
    public record Fresh(String mac, String label, DeviceLog.Refused refused) {}

    @POST
    @Path("{action:register|group|block|unblock|delete}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        return form(action, f, null, false);
    }

    private TemplateInstance form(String action, MultivaluedMap<String, String> f, String problem, boolean ask) {
        Users.Store store = store(f);
        boolean register = action.equals("register");
        List<Fresh> fresh = store == null || !register ? List.of() : fresh(store, f);
        List<Users.User> chosen = store == null || register ? List.of() : chosen(store, f);
        int count = fresh.size() + chosen.size();
        return base(store, action, f).data("chosen", chosen).data("fresh", fresh).data("count", count).data("done", List.of())
                .data("groups", store == null ? List.of() : groups(store)).data("group", nz(f.getFirst("group")))
                .data("problem", count == 0 ? "No device is selected." : problem)
                .data("ask", ask || everyTime(action) || !acting.actor().stepUpFresh(Instant.now()))
                .data("needsCode", acting.needsCode()).data("canDisconnect", realms.canDisconnect());
    }

    private TemplateInstance base(Users.Store store, String action, MultivaluedMap<String, String> f) {
        String keep = nz(f.getFirst("keep"));
        String kept = KEEP.matcher(keep).matches() ? keep : "";
        String after = nz(f.getFirst("after"));
        return page.data("keep", kept).data("after", after).data("back", kept + (after.isEmpty() ? "" : "&after="
                + java.net.URLEncoder.encode(after, java.nio.charset.StandardCharsets.UTF_8))).data("store", store).data("action", action)
                .data("changed", 0L).data("unchanged", 0L).data("refused", 0L);
    }

    @POST
    @Path("{action:register|group|block|unblock|delete}/run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        Users.Store store = store(f);
        boolean register = action.equals("register");
        List<Fresh> fresh = store == null || !register ? List.of() : fresh(store, f);
        List<Users.User> chosen = store == null || register ? List.of() : chosen(store, f);
        int count = fresh.size() + chosen.size();
        String group = nz(f.getFirst("group"));
        if (count == 0) {
            return form(action, f, null, false);
        }
        // registered without a group is allowed, as one by one; a change of group needs one
        if ((action.equals("group") && !group.equals(NO_GROUP) || register && !group.isEmpty())
                && groups(store).stream().noneMatch(g -> g.name().equals(group))) {
            return form(action, f, "Choose a group.", false);
        }
        String devices = StoreTabs.count(count, "device");
        String what = switch (action) {
            case "register" -> "register " + devices;
            case "group" -> group.equals(NO_GROUP) ? "take " + devices + " out of their group"
                    : "move " + devices + " to group " + group;
            default -> action + " " + devices;
        };
        Acting.Confirmation you = everyTime(action)
                ? acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), what)
                : acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"), what);
        if (!you.ok()) {
            return form(action, f, you.problemOr(Acting.TYPE_IT), true);
        }
        Operators.Actor actor = you.actor();
        boolean disconnect = everyTime(action) && !action.equals("unblock") && "on".equals(f.getFirst("disconnect"));
        List<Done> done = new ArrayList<>();
        fresh.forEach(d -> done.add(register(actor, store, d, group)));
        for (Users.User u : chosen) {
            Done d = change(actor, store, u, action, group);
            done.add(!disconnect || !d.result().equals("changed") ? d
                    : new Done(d.name(), d.result(), realms.disconnectOn(actor, u.name(), store.virtualServers(), Users.AREA)));
        }
        return base(store, action, f).data("chosen", List.of()).data("fresh", List.of()).data("count", 0).data("done", done)
                .data("groups", List.of()).data("group", group).data("problem", null).data("ask", false)
                .data("needsCode", false).data("canDisconnect", false).data("changed", count(done, "changed"))
                .data("unchanged", count(done, "unchanged")).data("refused", count(done, "refused"));
    }

    /** Block, Unblock and Delete ask for the password every time, as for one device; the others when not typed lately. */
    private static boolean everyTime(String action) {
        return action.equals("block") || action.equals("unblock") || action.equals("delete");
    }

    private Done register(Operators.Actor actor, Users.Store store, Fresh d, String group) {
        Users.Outcome o = users.create(actor, store,
                new UserForm(d.mac(), d.label(), group, "mac", "peap", "", false, false, "", "", "", "", ""));
        return o.ok() ? new Done(o.name() == null ? d.mac() : o.name(), "changed", d.label()) : refused(d.mac(), o);
    }

    private Done change(Operators.Actor actor, Users.Store store, Users.User u, String action, String group) {
        if (action.equals("delete")) {
            Users.Outcome o = users.delete(actor, store, u.name(), u.version(), true);
            return o.ok() ? new Done(u.name(), "changed", "") : refused(u.name(), o);
        }
        UserForm was = UserForm.of(u);
        UserForm form = new UserForm(u.name(), was.fullName(), action.equals("group") ? group : was.groups(),
                was.logsInWith(), was.passwordWorksWith(), "", false,
                action.equals("group") ? was.disabled() : action.equals("block"), was.expiration(), was.loginTime(),
                was.simultaneousUse(), was.poolName(), was.replies());
        if (UserForm.changes(was, form).isEmpty()) {
            return new Done(u.name(), "unchanged", switch (action) {
                case "group" -> group.equals(NO_GROUP) ? "in no group already" : "already in it";
                case "block" -> "blocked already";
                default -> "was not blocked";
            });
        }
        Users.Outcome o = users.replace(actor, store, was, form, u.version(), false,
                (action.equals("block") ? "Blocked device " : action.equals("unblock") ? "Unblocked device "
                        : "Changed device ") + u.name());
        return o.ok() ? new Done(u.name(), "changed", "") : refused(u.name(), o);
    }

    private static Done refused(String name, Users.Outcome o) {
        return new Done(name, "refused", o.message() != null ? o.message() : Users.said(o));
    }

    private static long count(List<Done> done, String result) {
        return done.stream().filter(d -> d.result().equals(result)).count();
    }

    private Users.Store store(MultivaluedMap<String, String> f) {
        return users.stores().writable().stream().filter(s -> s.id().equals(f.getFirst("store"))).findFirst().orElse(null);
    }

    private List<Users.Group> groups(Users.Store store) {
        return users.groupList(store.id()).groups().stream().filter(g -> !g.undefined()).toList();
    }

    /** The registered devices selected that the store still has, as they are now; never a person. */
    private List<Users.User> chosen(Users.Store store, MultivaluedMap<String, String> f) {
        return new LinkedHashSet<>(f.getOrDefault("name", List.of())).stream().limit(SelectedUsersResource.MOST)
                .map(n -> users.one(store.id(), n).orElse(null)).filter(u -> u != null && u.device()).toList();
    }

    /** The MACs selected to register, once each, with the name typed beside each ({@code label}, in the same order). */
    private List<Fresh> fresh(Users.Store store, MultivaluedMap<String, String> f) {
        List<String> macs = f.getOrDefault("name", List.of());
        List<String> labels = f.getOrDefault("label", List.of());
        Map<String, DeviceLog.Refused> seen = log.refused(store.virtualServers(), java.util.Set.of(), 7, 500).stream()
                .collect(Collectors.toMap(DeviceLog.Refused::mac, Function.identity()));
        Map<String, Fresh> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < macs.size() && out.size() < SelectedUsersResource.MOST; i++) {
            String hex = DeviceLog.hex(macs.get(i));
            if (hex != null) {
                out.putIfAbsent(hex, new Fresh(DeviceLog.colons(hex),
                        labels.size() == macs.size() ? nz(labels.get(i)) : "", seen.get(hex)));
            }
        }
        return List.copyOf(out.values());
    }

    private static String nz(String s) {
        return s == null ? "" : s.strip();
    }
}
