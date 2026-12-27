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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/**
 * Several sessions ticked in Active sessions, disconnected or changed: each as one alone is ({@link SessionCoa}), with
 * its NAS's answer on the page and an audit entry of its own. Every session a filter matches is {@link BulkCoa}'s.
 */
@Path("/sessions-selected")
@RolesAllowed(Roles.OPERATOR)
@Produces(MediaType.TEXT_HTML)
public class SelectedSessionsResource {

    /** Requests awaiting their NAS at once: a page of sessions whose NAS is silent takes two timeouts, not fifty. */
    private static final int AT_ONCE = 25;

    /** The list's filter, as its addresses carry it. */
    private static final Pattern BACK = Pattern.compile("[A-Za-z0-9%+._*&=-]*");

    @Inject
    Sessions sessions;

    @Inject
    SessionsResource list;

    @Inject
    SessionCoa coa;

    @Inject
    NasClients nasClients;

    @Inject
    Acting acting;

    @Inject
    @Location("sessions-selected")
    Template page;

    /** What became of one: {@code done}, {@code ended} before it was sent to, {@code failed} or {@code unsent}. */
    public record Result(Sessions.Session session, String result, String note, boolean closable) {}

    @POST
    @Path("{action:disconnect|change}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance choose(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        List<Sessions.Session> chosen = chosen(f);
        boolean form = action.equals("change") && (f.getFirst("kind") == null || f.getFirst("edit") != null);
        if (form || action.equals("disconnect")) {
            return page(action, f, chosen, null, null, null);
        }
        SessionCoa.Attributes a = attributes(f, chosen); // the review: what each will be sent
        return page(action, f, chosen, a.problem(), a.text(), null);
    }

    @POST
    @Path("{action:disconnect|change}/run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(@PathParam("action") String action, MultivaluedMap<String, String> f) {
        if (f.getFirst("edit") != null) { // Back from the review
            return choose(action, f);
        }
        boolean change = action.equals("change");
        List<Sessions.Session> chosen = chosen(f);
        SessionCoa.Attributes a = change ? attributes(f, chosen) : new SessionCoa.Attributes(null, null);
        if (chosen.isEmpty() || a.problem() != null || !coa.available()) {
            return page(action, f, chosen, a.problem(), null, null);
        }
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                action + " " + StoreTabs.count(chosen.size(), "session"));
        if (!you.ok()) {
            return page(action, f, chosen, null, a.text(), you.problemOr("Your password, to send it"));
        }
        // the first alone: what the servers refuse, or their silence, is the same for every one and said once
        SessionCoa.Sent first = send(you.actor(), chosen.getFirst(), a.text());
        List<Result> results = new ArrayList<>();
        results.add(result(chosen.getFirst(), first));
        List<Sessions.Session> others = chosen.subList(1, chosen.size());
        if (first.unsent()) {
            others.forEach(s -> results.add(new Result(s, "unsent", "Not tried: the RADIUS servers did not take the one"
                    + " before.", false)));
        } else {
            results.addAll(sendAll(you.actor(), others, a.text()));
        }
        return base(action, f).data("results", results).data("chosen", List.of()).data("gone", 0)
                .data("done", count(results, "done")).data("ended", count(results, "ended"))
                .data("failed", count(results, "failed") + count(results, "unsent")).data("preview", a.text())
                .data("problem", null).data("passwordProblem", null).data("stepUp", false).data("needsCode", false)
                .data("canSend", true).data("vendor", "").data("speedVendor", "");
    }

    private SessionCoa.Sent send(Operators.Actor actor, Sessions.Session s, String attributes) {
        return attributes == null ? coa.disconnect(actor, s) : coa.change(actor, s, attributes, false);
    }

    private List<Result> sendAll(Operators.Actor actor, List<Sessions.Session> all, String attributes) {
        List<Result> out = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE, Thread.ofVirtual().factory())) {
            List<Callable<SessionCoa.Sent>> requests = all.stream()
                    .map(s -> (Callable<SessionCoa.Sent>) () -> send(actor, s, attributes)).toList();
            List<Future<SessionCoa.Sent>> sent = threads.invokeAll(requests);
            for (int i = 0; i < sent.size(); i++) {
                out.add(result(all.get(i), sent.get(i).get()));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
        return out;
    }

    private static Result result(Sessions.Session s, SessionCoa.Sent sent) {
        return new Result(s, sent.ok() ? "done" : sent.unsent() ? "unsent" : sent.answers().isEmpty() ? "ended" : "failed",
                sent.message(), sent.gone());
    }

    private static int count(List<Result> results, String what) {
        return (int) results.stream().filter(r -> r.result().equals(what)).count();
    }

    private TemplateInstance page(String action, MultivaluedMap<String, String> f, List<Sessions.Session> chosen,
            String problem, String preview, String passwordProblem) {
        String vendor = action.equals("change") ? vendor(chosen) : "";
        int asked = keys(f).size();
        return base(action, f).data("chosen", chosen).data("results", List.of()).data("gone", asked - chosen.size())
                .data("done", 0).data("ended", 0).data("failed", 0).data("preview", preview).data("problem",
                        chosen.isEmpty() ? asked == 0 ? "No session is selected."
                                : "The selected sessions have ended: there is nothing to " + action + "." : problem)
                .data("passwordProblem", passwordProblem).data("stepUp", !acting.actor().stepUpFresh(Instant.now()))
                .data("needsCode", acting.needsCode()).data("canSend", coa.available()).data("vendor", vendor)
                .data("speedVendor", SessionCoa.speedVendor(vendor));
    }

    private TemplateInstance base(String action, MultivaluedMap<String, String> f) {
        String back = nz(f.getFirst("back"));
        return page.data("action", action).data("back", BACK.matcher(back).matches() ? back : "")
                .data("kind", nz(f.getFirst("kind"))).data("value", nz(value(f))).data("down", nz(f.getFirst("down")))
                .data("up", nz(f.getFirst("up"))).data("custom", nz(f.getFirst("custom")));
    }

    private SessionCoa.Attributes attributes(MultivaluedMap<String, String> f, List<Sessions.Session> chosen) {
        return coa.checked(f.getFirst("kind"), vendor(chosen), value(f), f.getFirst("down"), f.getFirst("up"),
                f.getFirst("custom"));
    }

    /** The form has a field per choice; the review sends the chosen one back as {@code value}. */
    private static String value(MultivaluedMap<String, String> f) {
        String reviewed = f.getFirst("value");
        return reviewed != null ? reviewed : "vlan".equals(f.getFirst("kind")) ? f.getFirst("vlan")
                : "timeout".equals(f.getFirst("kind")) ? f.getFirst("minutes") : null;
    }

    /** The vendor every one's NAS client has; {@code default} when they differ. */
    private String vendor(List<Sessions.Session> chosen) {
        Map<String, Map<String, String>> byServer = new HashMap<>();
        TreeSet<String> vendors = new TreeSet<>();
        for (Sessions.Session s : chosen) {
            vendors.add(byServer.computeIfAbsent(s.virtualServer(), vs -> {
                Map<String, String> of = new HashMap<>();
                nasClients.of(vs).entries().forEach(e -> of.put(e.name(), e.settings().getOrDefault("vendor", "default")));
                return of;
            }).getOrDefault(s.nas(), "default"));
        }
        return vendors.size() == 1 ? vendors.first() : "default";
    }

    private static List<String> keys(MultivaluedMap<String, String> f) {
        return f.getOrDefault("key", List.of()).stream().filter(k -> !k.isBlank()).distinct().limit(Sessions.PAGE).toList();
    }

    /** Those selected that are still open, as they are now. */
    private List<Sessions.Session> chosen(MultivaluedMap<String, String> f) {
        return sessions.open(keys(f), list.nasNames());
    }

    private static String nz(String s) {
        return s == null ? "" : s.strip();
    }
}
