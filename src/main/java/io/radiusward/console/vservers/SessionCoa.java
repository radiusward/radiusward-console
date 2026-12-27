/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Operators;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Active sessions' change of authorization (the mockup sessions.html; ADR 0036): Disconnect and CoA-Requests to one
 * session by its key, or to every session of its user, through the servers' CoA API; what each NAS answered in words,
 * every send in the audit log.
 */
@ApplicationScoped
public class SessionCoa {

    static final String AREA = "Active sessions";

    /** What {@link Sent} says of a session that ended before it was sent to. */
    private static final String ENDED = "the session has ended already: nothing was sent";

    @RestClient
    CoaApi coa;

    @ConfigProperty(name = "radiusward.api.token")
    Optional<String> token;

    @Inject
    AuditLog audit;

    /**
     * What was asked of the NAS(es), and what each said; {@code ok} when at least one did it; {@code gone} when a NAS
     * said it has no such session (Error-Cause 503) or did not answer: the session may be one only the cluster has.
     */
    public record Sent(boolean ok, String message, List<String> answers, String fieldProblem, boolean gone) {

        /** The servers did not take it: no NAS was asked, and the next one would fare alike. */
        public boolean unsent() {
            return !ok && answers.isEmpty() && !ENDED.equals(message);
        }

        public Sent(boolean ok, String message, List<String> answers, String fieldProblem) {
            this(ok, message, answers, fieldProblem, false);
        }
    }

    /** How long a NAS's "no such session" (or its silence) makes a close available for that session. */
    static final java.time.Duration GONE_FOR = java.time.Duration.ofMinutes(15);

    /** Sessions whose NAS answered a Disconnect with Error-Cause 503, or not at all: when, by key. */
    private final Map<String, Instant> gone = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether the NAS of {@code key} said, in the last {@link #GONE_FOR}, that it has no such session (ADR 0082). */
    public boolean goneLately(String key) {
        Instant at = gone.get(key);
        if (at != null && at.plus(GONE_FOR).isBefore(Instant.now())) {
            gone.remove(key, at);
            return false;
        }
        return at != null;
    }

    /** How a close ended: {@code ok} when the cluster closed it; the message in words. */
    public record Closed(boolean ok, String message) {}

    /**
     * Closes the session in the cluster, without asking its NAS, which no longer has it (ADR 0082): its user's
     * Simultaneous-Use place and its pool address are free again.
     */
    public Closed close(Operators.Actor actor, Sessions.Session s) {
        if (!available()) {
            return new Closed(false, "The console has no token for the servers' CoA API: set RADIUSWARD_COA_API_TOKEN"
                    + " to their coa.api.token.");
        }
        int status;
        String body;
        try (Response r = coa.closeKey(s.key())) {
            status = r.getStatus();
            body = r.hasEntity() ? r.readEntity(String.class) : "";
        } catch (ProcessingException e) {
            return new Closed(false, "The RADIUS servers' management API does not answer.");
        }
        Closed c = switch (status) {
            case 200 -> body.contains("\"closed\"")
                    ? new Closed(true, "Closed in radiusward: its user's place and its address are free again")
                    // an older server takes /coa/close for a Disconnect: it sent one, and closed nothing
                    : new Closed(false, "The RADIUS servers are from before closing a session (ADR 0082): they sent a"
                            + " Disconnect-Request instead, and closed nothing.");
            case 404 -> new Closed(false, "That session is not open any more: it ended, or was closed already.");
            case 409 -> new Closed(false, "The cluster does not close sessions yet: it does once every member runs"
                    + " state version 13.");
            case 401 -> new Closed(false, "The RADIUS server refused the token: RADIUSWARD_COA_API_TOKEN must be the"
                    + " servers' coa.api.token.");
            default -> new Closed(false, "The RADIUS servers answered " + status + ": " + error(body));
        };
        if (c.ok()) {
            gone.remove(s.key());
        }
        if (status == 200 || status == 404) {
            audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.CHANGE, AREA,
                    "Session", (s.user() == null ? "no name" : s.user()) + " on " + s.virtualServer(), null,
                    "Closed session " + id(s) + " in radiusward, its NAS no longer having it: " + c.message(),
                    Map.of()));
        }
        return c;
    }

    public boolean available() {
        return token.isPresent() && !token.get().isBlank();
    }

    /** A Disconnect-Request to the session with {@code key}. */
    public Sent disconnect(Operators.Actor actor, Sessions.Session s) {
        return send(actor, () -> coa.disconnectKey(s.key()), true, "Disconnected session " + id(s), s);
    }

    /** A CoA-Request with {@code attributes} to the session, or to every session of its user when {@code all}. */
    public Sent change(Operators.Actor actor, Sessions.Session s, String attributes, boolean all) {
        Supplier<Response> request = all
                ? () -> coa.updateUser(s.user(), s.virtualServer(), attributes)
                : () -> coa.updateKey(s.key(), attributes);
        return send(actor, request, false, (all ? "Changed every session of " + s.user() : "Changed session " + id(s))
                + " (" + attributes + ")", s);
    }

    private static String id(Sessions.Session s) {
        return (s.sessionId() == null ? s.key() : s.sessionId()) + " of " + (s.user() == null ? "no name" : s.user())
                + " on NAS " + s.nas();
    }

    private Sent send(Operators.Actor actor, Supplier<Response> request, boolean disconnect, String sentence,
            Sessions.Session s) {
        if (!available()) {
            return new Sent(false, "The console has no token for the servers' CoA API: set RADIUSWARD_COA_API_TOKEN to"
                    + " their coa.api.token.", List.of(), null);
        }
        int status;
        String body;
        try (Response r = request.get()) {
            status = r.getStatus();
            body = r.hasEntity() ? r.readEntity(String.class) : "";
        } catch (ProcessingException e) {
            return new Sent(false, "The RADIUS servers' management API does not answer.", List.of(), null);
        }
        if (status == 401) {
            return new Sent(false, "The RADIUS server refused the token: RADIUSWARD_COA_API_TOKEN must be the servers'"
                    + " coa.api.token.", List.of(), null);
        }
        if (status == 404) {
            return new Sent(false, "The RADIUS servers have no CoA API: set coa.enabled and coa.api.token on them.",
                    List.of(), null);
        }
        if (status == 400) {
            String why = error(body);
            if (why.contains("session-key")) {
                return new Sent(false, "The RADIUS servers cannot reach one session by its key yet: they need"
                        + " radiusward with ADR 0036 amended (session-key).", List.of(), null);
            }
            return new Sent(false, "The RADIUS servers refused it: " + why, List.of(), why); // an attribute they lack
        }
        if (status != 200) {
            return new Sent(false, "The RADIUS servers answered " + status + ": " + error(body), List.of(), null);
        }
        List<String> answers = new ArrayList<>();
        boolean any = false;
        boolean lost = false;
        try {
            JsonArray sessions = new JsonObject(body).getJsonArray("sessions", new JsonArray());
            for (int i = 0; i < sessions.size(); i++) {
                JsonObject a = sessions.getJsonObject(i);
                answers.add(answer(a.getString("result", ""), a.getString("nas"), a.getInteger("errorCause"),
                        disconnect));
                any |= "ack".equals(a.getString("result"));
                lost |= "timeout".equals(a.getString("result"))
                        || "nak".equals(a.getString("result")) && Integer.valueOf(503).equals(a.getInteger("errorCause"));
            }
        } catch (RuntimeException e) {
            return new Sent(false, "The RADIUS servers' answer could not be read.", List.of(), null);
        }
        String message = answers.isEmpty() ? ENDED
                : String.join("; ", answers);
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.CHANGE, AREA,
                "Session", (s.user() == null ? "no name" : s.user()) + " on " + s.virtualServer(), null,
                outcome(sentence, any) + ": " + message, Map.of()));
        boolean closable = disconnect && !any && lost;
        if (closable) {
            gone.put(s.key(), Instant.now());
        }
        return new Sent(any, message, List.copyOf(answers), null, closable);
    }

    /** {@code Disconnected session …} when a NAS did it, else {@code Not disconnected: session …}. */
    static String outcome(String sentence, boolean done) {
        int verb = sentence.indexOf(' ');
        return done ? sentence : "Not " + sentence.substring(0, verb).toLowerCase(Locale.ROOT) + ":" + sentence.substring(verb);
    }

    /** One NAS's answer in words, as the mockup says it. */
    static String answer(String result, String nas, Integer errorCause, boolean disconnect) {
        String from = nas == null ? "the NAS" : nas;
        return switch (result) {
            case "ack" -> (disconnect ? "Disconnect-ACK" : "CoA-ACK") + " from " + from;
            case "nak" -> (disconnect ? "Disconnect-NAK" : "CoA-NAK") + " from " + from
                    + (errorCause == null ? "" : " · Error-Cause " + errorCause + " " + errorCause(errorCause));
            case "timeout" -> "no answer from " + from + " after its retries";
            case "unreachable" -> from + " cannot be reached for CoA (no address or port for it)";
            default -> result + " from " + from;
        };
    }

    /** Error-Cause (RFC 5176 §3.5) in words. */
    static String errorCause(int value) {
        return switch (value) {
            case 201 -> "Residual-Session-Context-Removed";
            case 202 -> "Invalid-EAP-Packet";
            case 401 -> "Unsupported-Attribute";
            case 402 -> "Missing-Attribute";
            case 403 -> "NAS-Identification-Mismatch";
            case 404 -> "Invalid-Request";
            case 405 -> "Unsupported-Service";
            case 406 -> "Unsupported-Extension";
            case 407 -> "Invalid-Attribute-Value";
            case 501 -> "Administratively-Prohibited";
            case 502 -> "Request-Not-Routable";
            case 503 -> "Session-Context-Not-Found";
            case 504 -> "Session-Context-Not-Removable";
            case 505 -> "Other-Proxy-Processing-Error";
            case 506 -> "Resources-Unavailable";
            case 507 -> "Request-Initiated";
            case 508 -> "Multiple-Session-Selection-Unsupported";
            default -> "";
        };
    }

    private static String error(String body) {
        try {
            return new JsonObject(body).getString("error", body);
        } catch (RuntimeException e) {
            return body;
        }
    }

    // ---- what to change, as attributes ----

    /** No session has this key: a change of it is checked by the servers, and sent to no NAS. */
    private static final String NO_SESSION = "00000000-0000-0000-0000-000000000000";

    /**
     * {@link #attributes}, those typed ({@code custom}) also checked against the servers' dictionaries, so the review
     * refuses what sending would. When the servers do not answer, sending says so.
     */
    public Attributes checked(String kind, String vendor, String value, String down, String up, String custom) {
        Attributes a = attributes(kind, vendor, value, down, up, custom);
        if (a.problem() != null || !"custom".equals(kind) || !available()) {
            return a;
        }
        try (Response r = coa.updateKey(NO_SESSION, a.text())) {
            if (r.getStatus() == 400) {
                String why = error(r.readEntity(String.class));
                return why.contains("session-key") ? a : new Attributes(null, why);
            }
        } catch (ProcessingException e) {
            return a;
        }
        return a;
    }

    /** The attributes to send for a change, or why they cannot be made. */
    public record Attributes(String text, String problem) {}

    /**
     * The attributes for {@code kind}: {@code vlan} (RFC 3580), {@code timeout} (minutes), {@code speed} (Mbit/s down
     * and up, for the vendors with a number for it), {@code reauth} (Cisco), {@code custom} (lines as typed).
     */
    static Attributes attributes(String kind, String vendor, String value, String down, String up, String custom) {
        String v = value == null ? "" : value.trim();
        String vendorName = vendor == null ? "" : vendor.trim().toLowerCase(Locale.ROOT);
        return switch (kind == null ? "" : kind) {
            case "vlan" -> v.matches("[0-9]{1,4}") && Integer.parseInt(v) >= 1 && Integer.parseInt(v) <= 4094
                            || v.matches("[A-Za-z0-9_.-]{1,32}") && !v.matches("[0-9]+")
                    ? new Attributes("Tunnel-Type = VLAN, Tunnel-Medium-Type = IEEE-802, Tunnel-Private-Group-Id = \""
                            + v + "\"", null)
                    : new Attributes(null, "A VLAN number from 1 to 4094, or its name (letters, digits, - _ .)");
            case "timeout" -> {
                if (!v.matches("[0-9]{1,6}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 525_600) {
                    yield new Attributes(null, "Minutes, from 1 to 525,600 (a year)");
                }
                yield new Attributes("Session-Timeout = " + Integer.parseInt(v) * 60L, null);
            }
            case "speed" -> {
                String d = down == null ? "" : down.trim();
                String u = up == null ? "" : up.trim();
                if (!d.matches("[0-9]{1,6}") || !u.matches("[0-9]{1,6}") || Integer.parseInt(d) < 1
                        || Integer.parseInt(u) < 1) {
                    yield new Attributes(null, "Mbit/s down and up, whole numbers from 1");
                }
                yield switch (speedVendor(vendorName)) {
                    // MikroTik: rx/tx as the router sees them, so the user's upload first
                    case "mikrotik" -> new Attributes("Mikrotik-Rate-Limit = \"" + u + "M/" + d + "M\"", null);
                    // Huawei: input is what the user sends, in bits per second
                    case "huawei" -> new Attributes("Huawei-Input-Average-Rate = " + Long.parseLong(u) * 1_000_000L
                            + ", Huawei-Output-Average-Rate = " + Long.parseLong(d) * 1_000_000L, null);
                    default -> new Attributes(null, "This NAS's vendor has no speed attribute here: use Custom with its"
                            + " own (Cisco and Juniper name a QoS profile rather than a number)");
                };
            }
            case "reauth" -> "cisco".equals(vendorName)
                    ? new Attributes("Cisco-AVPair = \"subscriber:command=reauthenticate\"", null)
                    : new Attributes(null, "Reauthentication by CoA is offered for Cisco only; Disconnect makes the"
                            + " device log in again");
            case "custom" -> {
                String lines = custom == null ? "" : custom.trim();
                if (lines.isEmpty()) {
                    yield new Attributes(null, "One attribute or more, such as Filter-Id = \"guests\"");
                }
                yield new Attributes(String.join(", ", lines.lines().map(String::trim).filter(l -> !l.isEmpty())
                        .map(l -> l.endsWith(",") ? l.substring(0, l.length() - 1) : l).toList()), null);
            }
            default -> new Attributes(null, "Choose what to change");
        };
    }

    /** The vendor whose speed attribute the console knows: {@code mikrotik}, {@code huawei}, else empty. */
    static String speedVendor(String vendor) {
        return vendor.startsWith("mikrotik") ? "mikrotik" : vendor.equals("huawei") ? "huawei" : "";
    }
}
