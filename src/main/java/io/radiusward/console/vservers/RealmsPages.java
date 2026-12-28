/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.operator.Acting;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** What the pages of realms and pools share: where they can be added, the confirm pages, and the way back to the list. */
@RequestScoped
class RealmsPages {

    @Inject
    VirtualServers servers;

    @Inject
    Acting acting;

    @Inject
    @Location("realms-confirm")
    Template confirmPage;

    /** A field the confirm page sends with its form. */
    public record Hidden(String name, String value) {}

    /** A page that says what an action does and asks to confirm it: no browser dialog (every client answers it). */
    TemplateInstance confirm(String title, String what, String action, String button, String cancel,
            List<Hidden> fields) {
        return confirmPage.data("title", title).data("what", what).data("action", action).data("button", button)
                .data("cancel", cancel).data("fields", fields).data("warn", false).data("password", false)
                .data("problem", null).data("needsCode", false).data("points", List.of());
    }

    /** A delete's page: what goes, point by point, and your password every time, as for a NAS client or certificate. */
    TemplateInstance deletePage(String title, List<String> points, String action, String button, String cancel,
            List<Hidden> fields, String problem) {
        return confirm(title, "", action, button, cancel, fields).data("points", points).data("password", true)
                .data("problem", problem).data("needsCode", acting.needsCode());
    }

    /** Back to pool {@code pool}'s addresses, with their search. */
    static String leases(String back, String pool, String q) {
        return list(back, "pool:" + pool) + (q == null || q.isBlank() ? "" : "&q="
                + URLEncoder.encode(q.strip(), StandardCharsets.UTF_8)) + "#leases";
    }

    static String list(String back, String selected) {
        String q = (selected == null ? "" : "selected=" + URLEncoder.encode(selected, StandardCharsets.UTF_8))
                + (back == null || back.isBlank() ? "" : (selected == null ? "" : "&") + "vs="
                        + URLEncoder.encode(back, StandardCharsets.UTF_8));
        return "/realms" + (q.isEmpty() ? "" : "?" + q);
    }

    /** {@code vs=<back>&} for a list filtered to a virtual server, else nothing. */
    static String filter(String back) {
        return back == null || back.isBlank() ? "" : "vs=" + URLEncoder.encode(back, StandardCharsets.UTF_8) + "&";
    }

    static jakarta.ws.rs.core.Response answer(String to, Realms.Done d, String done) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(to + (d.ok() ? "done=" + done
                : "problem=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)))).build();
    }

    /** The virtual servers a pool can be added to: of the database, with their own authentication settings. */
    List<VirtualServers.VirtualServer> poolOwners() {
        VirtualServers.Reading all = servers.all();
        return !all.ok() ? List.of() : all.servers().stream()
                .filter(v -> v.fromDatabase() && v.ownAuthentication())
                .toList();
    }

    /** {@code changes} as the save bar lists them: each one changed, in the form's words. */
    static List<AuthChanges.Change> listed(java.util.Map<String, String> changes) {
        return changes.entrySet().stream().map(e -> new AuthChanges.Change(e.getValue().contains(" → ") ? "changed"
                : e.getValue().equals("removed") ? "removed" : "added", e.getKey() + ": " + e.getValue())).toList();
    }

    /** Virtual server {@code name} read alone (with its version, settings and secret names); null when it cannot be. */
    VirtualServers.VirtualServer one(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        VirtualServers.Reading r = servers.one(name);
        return r.ok() && !r.servers().isEmpty() && r.servers().getFirst().fromDatabase() ? r.servers().getFirst() : null;
    }

    /** Why {@link #one} had nothing for {@code name}: the servers could not say, or else {@code otherwise}. */
    String why(String name, String otherwise) {
        if (name == null || name.isBlank()) {
            return otherwise;
        }
        VirtualServers.Reading r = servers.one(name);
        return r.ok() || VirtualServers.NONE_SUCH.equals(r.problem()) ? otherwise : r.problem();
    }

    static jakarta.ws.rs.core.Response to(String done, String selected) {
        return to(done, selected, null);
    }

    /** Back to the list, with the virtual server it was filtered to ({@code back}) kept. */
    static jakarta.ws.rs.core.Response to(String done, String selected, String back) {
        return to(done, selected, back, selected == null ? null : selected.substring(selected.indexOf(':') + 1));
    }

    static jakarta.ws.rs.core.Response to(String done, String selected, String back, String name) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create("/realms?done=" + done
                + (name == null ? "" : "&name=" + URLEncoder.encode(name, StandardCharsets.UTF_8))
                + (selected == null ? "" : "&selected=" + URLEncoder.encode(selected, StandardCharsets.UTF_8))
                + (back == null || back.isBlank() ? "" : "&vs=" + URLEncoder.encode(back, StandardCharsets.UTF_8))))
                .build();
    }

    static jakarta.ws.rs.core.Response problem(String message) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(
                "/realms?problem=" + URLEncoder.encode(message, StandardCharsets.UTF_8))).build();
    }

    /** What to say when the servers stored a write but did not apply it; {@code null} when they applied it. */
    static String notApplied(VirtualServerWrites.Outcome o) {
        VirtualServerWrites.Written w = o.written();
        return w == null || w.applied() ? null
                : "Saved as version " + w.version() + " of " + w.name() + ", but the RADIUS servers did not apply it"
                        + (w.refused() == null ? "" : ": " + w.refused()) + ". Change it again, or undo it.";
    }

    static jakarta.ws.rs.core.Response done(VirtualServerWrites.Outcome o, String done, String selected) {
        return done(o, done, selected, null);
    }

    static jakarta.ws.rs.core.Response done(VirtualServerWrites.Outcome o, String done, String selected,
            String back) {
        String problem = notApplied(o);
        return problem != null ? problem(problem) : to(done, selected, back);
    }

    /** A delete done: back to the list without a selection, its name in the notice. */
    static jakarta.ws.rs.core.Response gone(VirtualServerWrites.Outcome o, String done, String name,
            String back) {
        String problem = notApplied(o);
        return problem != null ? problem(problem) : to(done, null, back, name);
    }

    static String refusal(VirtualServerWrites.Outcome o, String vs) {
        return o.conflict() ? vs + " was changed meanwhile: look again, then try once more" : o.why();
    }

    /**
     * A form's problems by its fields ({@code fieldOf}: the field of a setting), and under {@code ""} what no field of
     * it is about, named by its setting.
     */
    static java.util.Map<String, String> refused(VirtualServerWrites.Outcome o,
            java.util.function.UnaryOperator<String> fieldOf) {
        return byField(o.bySetting().stream().map(p -> {
            String field = fieldOf.apply(p.field());
            return new VirtualServerForm.Problem(field, (field.isEmpty() && !p.field().isEmpty() ? p.field() + ": " : "")
                    + p.message());
        }).toList());
    }

    /** The virtual servers a realm can be added to: those of the database. */
    List<String> realmOwners() {
        VirtualServers.Reading all = servers.all();
        return !all.ok() ? List.of() : all.servers().stream()
                .filter(VirtualServers.VirtualServer::fromDatabase)
                .map(VirtualServers.VirtualServer::name)
                .toList();
    }

    static java.util.Map<String, String> byField(List<VirtualServerForm.Problem> problems) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        problems.forEach(p -> out.merge(p.field(), p.message(), (a, b) -> a + " " + b));
        return out;
    }
}
