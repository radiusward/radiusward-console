/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.List;
import java.util.Map;

/** The access points behind a NAS client that tells them apart by MAC: register, block, rename, remove, import. */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerAccessPointsResource {

    static final Map<String, String> AP_DONE = Map.of(
            "registered", "Registered. The servers answer it within seconds.",
            "blocked", "Blocked. The servers answer it nothing from within seconds.",
            "unblocked", "Unblocked: registered again.",
            "renamed", "Renamed.",
            "removed", "Removed from the register: a new access point again.",
            "imported", "Imported. The servers apply it within seconds.");

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Inject
    AccessPoints accessPoints;

    /** The entries of a listing that tell their devices apart by the MAC in Called-Station-Id. */
    static List<NasClients.Entry> byMac(NasClients.Listing nas) {
        return nas.entries().stream()
                .filter(e -> e.settings().getOrDefault("identity", "").contains("called-station-id"))
                .toList();
    }

    /** One of {@code name}'s entries that lists access points; else 404. */
    private String apEntry(String name, String entry) {
        VirtualServerLookup.checked(name);
        NasClients.Listing nas = nasClients.of(name);
        if (nas == null || !nas.ok() || byMac(nas).stream().noneMatch(e -> e.name().equals(entry))) {
            throw new NotFoundException();
        }
        return entry;
    }

    private Response apAnswer(String name, AccessPoints.Result r, String done) {
        String to = "/vservers/" + name + "/nas?" + (r.ok() ? "ap=" + done
                : "apProblem=" + java.net.URLEncoder.encode(r.message(), java.nio.charset.StandardCharsets.UTF_8));
        return Response.seeOther(URI.create(to + "#access-points")).build();
    }

    @POST
    @Path("{name}/nas/access-points/{entry}/{mac}/{action:register|block|unblock|rename|remove}")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response accessPoint(@PathParam("name") String name, @PathParam("entry") String entry,
            @PathParam("mac") String mac, @PathParam("action") String action, @FormParam("apName") String apName) {
        String e = apEntry(name, entry);
        String n = apName == null ? "" : apName;
        AccessPoints.Result r = switch (action) {
            case "register" -> accessPoints.register(acting.actor(), name, e, mac, n);
            case "block" -> accessPoints.block(acting.actor(), name, e, mac, n);
            case "unblock" -> accessPoints.unblock(acting.actor(), name, e, mac, n);
            case "rename" -> accessPoints.rename(acting.actor(), name, e, mac, n);
            default -> accessPoints.forget(acting.actor(), name, e, mac);
        };
        return apAnswer(name, r, switch (action) {
            case "register" -> "registered";
            case "block" -> "blocked";
            case "unblock" -> "unblocked";
            case "rename" -> "renamed";
            default -> "removed";
        });
    }

    @POST
    @Path("{name}/nas/access-points/{entry}/import")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response importAccessPoints(@PathParam("name") String name, @PathParam("entry") String entry,
            @FormParam("csv") String csv) {
        return apAnswer(name, accessPoints.importCsv(acting.actor(), name, apEntry(name, entry), csv), "imported");
    }
}
