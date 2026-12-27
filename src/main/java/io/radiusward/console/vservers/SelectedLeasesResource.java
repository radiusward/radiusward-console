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
import io.radiusward.console.vservers.SelectedUsersResource.Done;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Several held addresses of a pool released at once (ADR 0079). The servers decide each on its own: an address whose
 * session has started meanwhile stays, and the result says so. Each release is recorded in the audit log.
 */
@Path("/leases-selected/release")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class SelectedLeasesResource {

    /** As many as the servers list of a pool. */
    static final int MOST = 100;

    /** An IPv4 or IPv6 address, or a prefix, before it goes into a request's path. */
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f:][0-9A-Fa-f:.]*(?:/[0-9]{1,3})?");

    @Inject
    Realms realms;

    @Inject
    Acting acting;

    @Inject
    @Location("leases-selected")
    Template page;

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(MultivaluedMap<String, String> f) {
        return form(f, null, false);
    }

    /** What would be released, as it is now: an address no longer held is only named. */
    private TemplateInstance form(MultivaluedMap<String, String> f, String problem, boolean ask) {
        List<String> asked = addresses(f);
        Realms.Leases now = asked.isEmpty() ? new Realms.Leases(List.of(), null)
                : realms.leases(nz(f.getFirst("pool")), nz(f.getFirst("q")), virtualServer(f));
        List<Realms.Lease> held = now.leases().stream().filter(l -> l.held() && asked.contains(l.address())).toList();
        List<String> gone = asked.stream().filter(a -> held.stream().noneMatch(l -> l.address().equals(a))).toList();
        String why = now.problem() != null ? now.problem() : asked.isEmpty() ? "No address is selected."
                : held.isEmpty() ? "None of the selected addresses is held any more: there is nothing to release." : problem;
        return base(f).data("held", held).data("gone", now.problem() != null || held.isEmpty() ? List.of() : gone)
                .data("problem", why).data("done", List.of()).data("released", 0L).data("kept", 0L)
                .data("ask", ask || !acting.actor().stepUpFresh(Instant.now())).data("needsCode", acting.needsCode());
    }

    @POST
    @Path("run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(MultivaluedMap<String, String> f) {
        List<String> addresses = addresses(f);
        if (addresses.isEmpty()) {
            return form(f, null, false);
        }
        String pool = nz(f.getFirst("pool"));
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                "release " + (addresses.size() == 1 ? "1 address" : addresses.size() + " addresses") + " of pool " + pool);
        if (!you.ok()) {
            return form(f, you.problemOr(Acting.TYPE_IT), true);
        }
        List<Done> done = new ArrayList<>();
        boolean silent = false; // then the others are not tried: each would wait for its own timeout
        for (String a : addresses) {
            Realms.Done d = silent ? null : realms.release(you.actor(), pool, a, virtualServer(f));
            silent = silent || Realms.NO_ANSWER.equals(d.message());
            done.add(d == null ? new Done(a, "refused", "Not tried: the servers did not answer for the one before.")
                    : new Done(a, d.ok() ? "changed" : "refused", d.ok() ? "" : d.message()));
        }
        long released = done.stream().filter(d -> d.result().equals("changed")).count();
        return base(f).data("held", List.of()).data("gone", List.of()).data("problem", null).data("done", done)
                .data("released", released).data("kept", done.size() - released).data("ask", false).data("needsCode", false);
    }

    private TemplateInstance base(MultivaluedMap<String, String> f) {
        String pool = nz(f.getFirst("pool"));
        String q = nz(f.getFirst("q"));
        String back = nz(f.getFirst("back"));
        return page.data("pool", pool).data("q", q).data("vs", nz(f.getFirst("vs"))).data("back", back)
                .data("list", RealmsPages.leases(back, pool, q));
    }

    private static String virtualServer(MultivaluedMap<String, String> f) {
        String vs = nz(f.getFirst("vs"));
        return vs.isEmpty() ? null : vs;
    }

    private static List<String> addresses(MultivaluedMap<String, String> f) {
        return new LinkedHashSet<>(f.getOrDefault("address", List.of())).stream()
                .filter(a -> ADDRESS.matcher(a).matches()).limit(MOST).toList();
    }

    private static String nz(String s) {
        return s == null ? "" : s.strip();
    }
}
