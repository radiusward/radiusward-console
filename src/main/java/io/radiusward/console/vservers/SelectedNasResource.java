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
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * NAS clients ticked in the list, of any virtual server: given a vendor or deleted, each as one alone is, with an audit
 * entry of its own. Those of the configuration file and the catch-alls are changed elsewhere. One that someone changed
 * since the page before is left as it is, and the result says so.
 */
@Path("/nas-selected")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class SelectedNasResource {

    /** At once: each is a write of its own, which the servers apply before they answer. */
    static final int MOST = 100;

    /** The list's filters, as {@link NasResource.Filter#query()} writes them. */
    private static final Pattern BACK = Pattern.compile("[A-Za-z0-9&=%+._*-]{0,1000}");

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Inject
    @Location("nas-selected")
    Template page;

    @POST
    @Path("{action:vendor|delete}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        return form(action, f, null, false);
    }

    /** What would be changed, as it is now; one that is gone, or not kept in the database, is only named. */
    private TemplateInstance form(String action, MultivaluedMap<String, String> f, String problem, boolean ask) {
        Set<String> names = names(f);
        boolean many = names.size() > MOST;
        NasClients.Listing now = names.isEmpty() || many ? new NasClients.Listing(List.of(), null) : nasClients.of(null);
        List<NasClients.Entry> chosen = now.entries().stream().filter(e -> e.editable() && names.contains(e.name()))
                .sorted(Comparator.comparing(NasClients.Entry::virtualServer).thenComparing(NasClients.Entry::name)).toList();
        String why = names.isEmpty() ? "No NAS client is selected."
                : many ? names.size() + " NAS clients are selected, and " + MOST + " can be changed at once: filter the list"
                        + " by virtual server or vendor, then select again."
                : now.problem() != null ? now.problem()
                : chosen.isEmpty() ? "None of the selected NAS clients is in the database any more." : problem;
        TreeSet<String> vendors = new TreeSet<>(VirtualServerNasResource.VENDORS);
        now.entries().stream().map(NasClients.Entry::vendor).filter(v -> !v.isEmpty() && !v.equals("default"))
                .forEach(vendors::add);
        return base(action, f, List.of()).data("chosen", chosen).data("problem", why)
                .data("gone", chosen.isEmpty() ? List.of() : names.stream()
                        .filter(n -> chosen.stream().noneMatch(e -> e.name().equals(n))).toList())
                .data("active", chosen.stream().filter(e -> e.activity().known() && !e.activity().never()
                        && !e.activity().silent()).count())
                .data("vendors", vendors).data("vendor", Bulk.text(f, "vendor"))
                .data("ask", Bulk.asks(acting, ask || action.equals("delete")))
                .data("needsCode", acting.needsCode());
    }

    @POST
    @Path("{action:vendor|delete}/run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        Set<String> names = names(f);
        String vendor = Bulk.text(f, "vendor");
        boolean delete = action.equals("delete");
        if (names.isEmpty() || names.size() > MOST) {
            return form(action, f, null, false);
        }
        if (!delete && !NasClientForm.NAME.matcher(vendor).matches()) {
            return form(action, f, "Choose a vendor.", false);
        }
        String clients = StoreTabs.count(names.size(), "NAS client");
        // deleting cuts devices off: the password every time, as for one
        Acting.Confirmation you = Bulk.confirm(acting, f, delete, (delete ? "delete " : "change the vendor of ") + clients);
        if (!you.ok()) {
            return form(action, f, you.problemOr(Acting.TYPE_IT), true);
        }
        NasClients.Listing now = nasClients.of(null);
        if (!now.ok()) {
            return form(action, f, now.problem(), false);
        }
        List<Done> done = Bulk.each(names, n -> n, name -> {
            NasClients.Entry e = now.entries().stream().filter(x -> x.editable() && x.name().equals(name)).findFirst()
                    .orElse(null);
            if (e == null) {
                return Done.refused(name, "Not in the database any more.");
            }
            if (!Long.toString(e.version()).equals(f.getFirst("version." + name))) {
                return Done.refused(name, CHANGED);
            }
            if (!delete && e.vendorText().equals(vendor.equals("default") ? "default vendor" : vendor)) {
                return Done.unchanged(name, "It has this vendor already.");
            }
            return done(name, delete ? nasClients.delete(you.actor(), e)
                    : nasClients.vendor(you.actor(), e, vendor.equals("default") ? "" : vendor));
        });
        return base(action, f, done).data("chosen", List.of()).data("gone", List.of()).data("active", 0L).data("problem", null)
                .data("vendors", List.of()).data("vendor", vendor).data("ask", false)
                .data("needsCode", false);
    }

    private static final String CHANGED = "Someone changed it meanwhile: look at it again first.";

    private static Done done(String name, NasClients.Outcome o) {
        if (o.ok()) {
            return Done.changed(name, o.applied() ? "" : "Stored, but the RADIUS servers did not apply it: "
                    + o.refused());
        }
        if (NasClients.NO_ANSWER.equals(o.message())) {
            return Done.silent(name, o.message());
        }
        return Done.refused(name, o.conflict() ? CHANGED : o.message() != null ? o.message()
                : String.join(" ", o.problems().stream().map(VirtualServerForm.Problem::message).toList()));
    }

    private TemplateInstance base(String action, MultivaluedMap<String, String> f, List<Done> done) {
        String back = Bulk.kept(f, "back", BACK);
        return Bulk.results(page.data("action", action).data("back", back).data("list", NasResource.Filter.list(back)), done);
    }

    private static Set<String> names(MultivaluedMap<String, String> f) {
        Set<String> out = new LinkedHashSet<>(f.getOrDefault("nas", List.of()));
        out.removeIf(n -> !NasClientForm.NAME.matcher(n).matches());
        return out;
    }
}
