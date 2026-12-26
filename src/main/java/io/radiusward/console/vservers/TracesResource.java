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
import io.radiusward.console.session.SessionMechanism;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Monitor → Traces (the mockups traces.html, traces-start.html, trace.html): the traces running on the RADIUS servers
 * (ADR 0052), every login they caught with how far it got, and the form that starts one for a user, a device or a
 * NAS client. Everyone who may read the login log reads them; operators and admins start and stop them.
 */
@Path("/traces")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class TracesResource {

    @Inject
    Traces traces;

    @Inject
    TraceLog log;

    @Inject
    VirtualServers servers;

    @Inject
    NasClients nasClients;

    @Inject
    Operators operators;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    io.vertx.core.http.HttpServerRequest request;

    @Inject
    @Location("traces")
    Template page;

    @Inject
    @Location("trace")
    Template tracePage;

    @Inject
    @Location("trace-form")
    Template formPage;

    /** A running trace with how many logins it caught so far. */
    public record RunningRow(Traces.Running trace, long caught) {}

    /** A NAS client the form offers, and today's logins through it when it had some. */
    public record NasChoice(String name, String label) {}

    @GET
    public TemplateInstance list(@QueryParam("q") String q, @QueryParam("vs") String vs,
            @QueryParam("result") String result, @QueryParam("stop") String stop, @QueryParam("window") String window,
            @QueryParam("trace") String trace, @QueryParam("before") Long before, @QueryParam("selected") Long selected,
            @QueryParam("done") String done, @QueryParam("name") String name, @QueryParam("problem") String problem) {
        TraceLog.Filter f = new TraceLog.Filter(q, vs, result, stop, window, trace, before);
        TraceLog.Page p = log.read(f, Times.zone());
        Traces.Reading reading = traces.running();
        Map<String, Long> caught = log.caught(reading.running().stream().map(Traces.Running::id)
                .filter(java.util.Objects::nonNull).toList());
        List<Traces.Kept> rounds = selected == null ? List.of() : rounds(selected);
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        String query = query(f, false);
        return page.data("p", p).data("f", f).data("reading", reading)
                .data("running", reading.running().stream()
                        .map(r -> new RunningRow(r, r.id() == null ? 0 : caught.getOrDefault(r.id(), 0L))).toList())
                .data("stops", stops())
                .data("virtualServers", names)
                .data("chosen", rounds.isEmpty() ? null : rounds.getLast())
                .data("view", rounds.isEmpty() ? null : TraceView.of(rounds))
                .data("login", rounds.isEmpty() ? null : Traces.logins(rounds.reversed()).getFirst())
                .data("copyText", text(rounds))
                .data("operator", identity.hasRole(Roles.OPERATOR))
                .data("query", query)
                .data("olderQuery", p.rows().isEmpty() ? "" : (query.isEmpty() ? "" : query + "&") + "before="
                        + p.rows().getLast().id())
                .data("done", done(done, name)).data("problem", problem == null || problem.isBlank() ? null : problem);
    }

    /** The steps the list can be narrowed to, as {@code [stage, words]}. */
    static List<String[]> stops() {
        List<String[]> out = new ArrayList<>();
        for (TraceView.Stop s : TraceView.Stop.values()) {
            out.add(new String[] {s.stage, new Traces.Step(s.stage, "").stageText()});
        }
        return out;
    }

    private static String done(String done, String name) {
        String n = name == null ? "" : name;
        return "started".equals(done) ? "Tracing " + n + ": its next logins appear here as they come."
                : "stopped".equals(done) ? "Stopped tracing " + n + "." : null;
    }

    static String query(TraceLog.Filter f, boolean older) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("q", f.q());
        m.put("vs", f.vs());
        m.put("result", f.result());
        m.put("stop", f.stop());
        m.put("window", f.window());
        m.put("trace", f.trace());
        return LoginsResource.text(m);
    }

    /** Every round of the login that round {@code id} belongs to, in order; empty when it is not kept (any more). */
    private List<Traces.Kept> rounds(long id) {
        Traces.Kept k = traces.one(id);
        if (k == null) {
            return List.of();
        }
        List<Traces.Kept> all = k.conversation() == null ? List.of(k) : traces.conversation(k.conversation());
        return all.isEmpty() ? List.of(k) : all;
    }

    /** The login as text, for a support ticket. */
    static String text(List<Traces.Kept> rounds) {
        StringBuilder text = new StringBuilder();
        for (Traces.Kept r : rounds) {
            text.append(rounds.size() > 1 ? "Round " + r.round() + " · " : "").append(r.text()).append('\n');
        }
        return text.toString();
    }

    /** One traced login: how far it got, then round by round. */
    @GET
    @Path("{id:\\d+}")
    public TemplateInstance one(@PathParam("id") long id, @QueryParam("back") String back) {
        List<Traces.Kept> rounds = rounds(id);
        if (rounds.isEmpty()) {
            throw new NotFoundException();
        }
        Traces.Kept last = rounds.getLast();
        String condition = rounds.getFirst().conditionId();
        String to = back(back);
        return tracePage.data("t", last).data("first", rounds.getFirst()).data("view", TraceView.of(rounds))
                .data("login", Traces.logins(rounds.reversed()).getFirst())
                .data("copyText", text(rounds))
                .data("by", condition == null ? null : traces.running().running().stream()
                        .filter(r -> condition.equals(r.id())).findFirst().orElse(null))
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("back", to).data("backText", to.startsWith("/logins") ? "Login log" : "Traces");
    }

    // ---- start and stop ----

    @GET
    @Path("new")
    @RolesAllowed(Roles.OPERATOR)
    public TemplateInstance form(@QueryParam("kind") String kind, @QueryParam("name") String name,
            @QueryParam("back") String back) {
        return form(Traces.Kind.of(kind), name == null ? "" : name, "15m", "", back, null, null);
    }

    private TemplateInstance form(Traces.Kind kind, String name, String duration, String reason, String back,
            String nameProblem, String message) {
        List<NasChoice> nas = new ArrayList<>();
        if (kind == Traces.Kind.NAS) {
            Map<String, Long> today = log.loginsToday(Times.zone());
            nasClients.of(null).entries().stream().map(NasClients.Entry::name).distinct().sorted().forEach(n -> {
                long logins = today.getOrDefault(n, 0L);
                nas.add(new NasChoice(n, n + (logins == 0 ? "" : " · " + String.format(java.util.Locale.ROOT, "%,d", logins)
                        + (logins == 1 ? " login today" : " logins today"))));
            });
        }
        Traces.Reading reading = traces.running();
        return formPage.data("kind", kind.id()).data("name", name).data("duration", duration).data("reason", reason)
                .data("nasClients", nas).data("nameProblem", nameProblem).data("message", message)
                .data("unavailable", reading.problem()).data("maxPerSecond", reading.maxPerSecond())
                .data("back", back(back))
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    /** Starts a trace: operators and admins, the password again, since it records whoever logs in. */
    @POST
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object start(@FormParam("kind") String kindText, @FormParam("name") String nameText,
            @FormParam("duration") String duration, @FormParam("reason") String reason,
            @FormParam("confirmPassword") String password, @FormParam("code") String code,
            @FormParam("back") String back) {
        Traces.Kind kind = Traces.Kind.of(kindText);
        String name = nameText == null ? "" : nameText.strip();
        String why = reason == null ? "" : reason.strip();
        String problem = problem(kind, name);
        if (problem != null) {
            return form(kind, name, duration, why, back, problem, null);
        }
        if (kind == Traces.Kind.DEVICE) {
            name = DeviceLog.colons(DeviceLog.hex(name));
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) {
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return form(kind, name, duration, why, back, null, password == null || password.isEmpty()
                        ? "Your password, to start the trace." : "That password or code is not right.");
            }
        }
        String refused = traces.start(actor, kind, name, duration, why);
        if (refused != null) {
            return form(kind, name, duration, why, back, null, refused);
        }
        return to("/traces?done=started&name=" + encode((kind == Traces.Kind.NAS ? "NAS client "
                : kind == Traces.Kind.DEVICE ? "device " : "") + name));
    }

    /** What is wrong with whom to trace; {@code null} when it is right. */
    private String problem(Traces.Kind kind, String name) {
        return switch (kind) {
            case USER -> name.isEmpty() ? "Whose logins to trace?"
                    : name.length() > 253 || name.chars().anyMatch(Character::isISOControl)
                            ? "a user name, at most 253 characters" : null;
            case DEVICE -> DeviceLog.hex(name) == null
                    ? "a MAC address: aa:bb:cc:dd:ee:ff, AA-BB-CC-DD-EE-FF, aabb.ccdd.eeff or aabbccddeeff" : null;
            case NAS -> nasClients.of(null).entries().stream().anyMatch(e -> e.name().equals(name)) ? null
                    : "one of the NAS clients";
        };
    }

    @POST
    @Path("{id}/stop")
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response stop(@PathParam("id") String id, @FormParam("whom") String whom) {
        String w = whom == null || whom.isBlank() ? id : whom;
        String problem = traces.stop(actor(), id, w);
        return to("/traces?" + (problem == null ? "done=stopped&name=" + encode(w) : "problem=" + encode(problem)));
    }

    private static Response to(String path) {
        return Response.seeOther(URI.create(path)).build();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Back to Traces or the Login log as it was left, and nowhere else. */
    static String back(String back) {
        return back != null && back.matches("/(logins|traces)(\\?[A-Za-z0-9_.~%&=:+\\-]*)?") ? back : "/traces";
    }

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(), identity.getAttribute(SessionMechanism.SESSION),
                address, identity.getAttribute(SessionMechanism.STEP_UP_AT));
    }
}
