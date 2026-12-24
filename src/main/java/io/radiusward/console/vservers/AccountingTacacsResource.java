/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Accounting, its TACACS+ commands (the mockup accounting-tacacs.html): every record the devices sent, searched,
 * filtered and paged, and exported as CSV. The mockup's other tabs (ended sessions, records, usage) come later.
 */
@Path("/accounting/tacacs")
@RolesAllowed(Roles.VIEWER)
public class AccountingTacacsResource {

    @Inject
    TacacsCommands commands;

    @Inject
    Tacacs tacacs;

    @Inject
    VirtualServers servers;

    @Inject
    NasClients nasClients;

    @Inject
    SinkHealth sinkHealth;

    @Inject
    TacacsLog log;

    @Inject
    @Location("accounting-tacacs")
    Template page;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance list(@QueryParam("q") String q, @QueryParam("vs") String vs,
            @QueryParam("device") String device, @QueryParam("record") String record,
            @QueryParam("window") String window, @QueryParam("from") String from, @QueryParam("to") String to,
            @QueryParam("before") Long before, @QueryParam("selected") Long selected,
            @QueryParam("changes") String changes) {
        TacacsCommands.Filter f = filter(q, vs, device, record, window, from, to, before, changes);
        List<String> devices = devices();
        TacacsCommands.Page p = commands.read(f, Times.zone(), devices);
        TacacsCommands.Detail chosen = selected == null ? null : commands.one(selected, devices);
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        // the status line, as on the other tabs: today's counts (since midnight where the viewer is)
        TacacsLog.Log today = p.off() ? null : log.read(0, f.vs(), devices, Times.zone());
        return page.data("p", p)
                .data("today", today == null ? null : today.counts())
                .data("sinks", p.off() ? null : sinkHealth.read())
                .data("chosen", chosen)
                .data("here", query(f, f.before(), from, to))
                .data("f", f)
                .data("devices", devices)
                .data("virtualServers", names)
                .data("addresses", addresses(names))
                .data("kept", sinkHealth.retention())
                .data("query", query(f, null, from, to))
                .data("changesToggle", query(new TacacsCommands.Filter(f.q(), f.vs(), f.device(), f.record(), f.window(),
                        f.from(), f.to(), null, !f.changesOnly()), null, from, to))
                .data("olderQuery", p.rows().isEmpty() ? "" : query(f, p.rows().getLast().position(), from, to))
                .data("fromText", from == null ? "" : from)
                .data("toText", to == null ? "" : to);
    }

    /** The records the filters choose, newest first, as CSV: at most {@value TacacsCommands#EXPORT_MAX} rows. */
    @GET
    @Path("/export")
    @Produces("text/csv")
    public Response export(@QueryParam("q") String q, @QueryParam("vs") String vs, @QueryParam("device") String device,
            @QueryParam("record") String record, @QueryParam("window") String window, @QueryParam("from") String from,
            @QueryParam("to") String to, @QueryParam("changes") String changes) {
        TacacsCommands.Page p = commands.read(filter(q, vs, device, record, window, from, to, null, changes), Times.zone(),
                devices(), TacacsCommands.EXPORT_MAX);
        if (p.off() || p.problem() != null) {
            return Response.status(503).type(MediaType.TEXT_PLAIN)
                    .entity(p.off() ? "no accounting database configured" : p.problem()).build();
        }
        return Response.ok(TacacsCommands.csv(p.rows()))
                .type("text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"tacacs-commands.csv\"")
                .header("Cache-Control", "no-store")
                .build();
    }

    private List<String> devices() {
        return tacacs.rules().devices().stream().map(Tacacs.Device::name).sorted().toList();
    }

    private static TacacsCommands.Filter filter(String q, String vs, String device, String record, String window,
            String from, String to, Long before, String changes) {
        return new TacacsCommands.Filter(q, vs, device, record, window, local(from), local(to), before,
                "true".equals(changes));
    }

    /** {@code from} and {@code to} as a datetime-local field sends them, in the viewer's zone. */
    private static Instant local(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalDateTime.parse(s).atZone(Times.zone()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The filters as a query string (with {@code before} for the next page), for links that keep them. */
    static String query(TacacsCommands.Filter f, Long before, String from, String to) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("q", f.q());
        m.put("vs", f.vs());
        m.put("device", f.device());
        m.put("record", f.record());
        m.put("changes", f.changesOnly() ? "true" : "");
        m.put("window", f.window().equals("today") ? "" : f.window());
        if (f.window().equals("custom")) {
            m.put("from", from == null ? "" : from);
            m.put("to", to == null ? "" : to);
        }
        if (before != null) {
            m.put("before", Long.toString(before));
        }
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> {
            if (!v.isEmpty()) {
                b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        });
        return b.toString();
    }

    /** Each NAS entry's address (or range), by name: shown under its device. */
    private java.util.Map<String, String> addresses(List<String> virtualServers) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (String vs : virtualServers) {
            for (NasClients.Entry e : nasClients.of(vs).entries()) {
                if (!e.address().isEmpty()) {
                    out.put(e.name(), e.address());
                }
            }
        }
        return out;
    }
}
