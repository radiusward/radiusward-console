/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonArray;
import java.util.List;
import java.util.ArrayList;
import io.vertx.core.json.JsonObject;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * What the RADIUS servers' management API answered to a request, as it came, or why there is no answer ({@code
 * problem}). {@code unsure}: the request was sent, so a change it asked for may have been made all the same.
 */
record Answer(int status, String body, String problem, boolean unsure) {

    static final String NO_ANSWER = "The RADIUS servers' management API does not answer.";

    static final String NO_CONFIG_TOKEN = "The console has no token for the servers' configuration API: set"
            + " RADIUSWARD_CONFIG_API_TOKEN to their config.api.token.";

    static final String WRONG_CONFIG_TOKEN = "The RADIUS server refused the token: RADIUSWARD_CONFIG_API_TOKEN must be"
            + " the servers' config.api.token.";

    static final String NO_COA_TOKEN = "The console has no token for the servers' CoA API: set RADIUSWARD_COA_API_TOKEN"
            + " to their coa.api.token.";

    static final String WRONG_COA_TOKEN = "The RADIUS server refused the token: RADIUSWARD_COA_API_TOKEN must be the"
            + " servers' coa.api.token.";

    static final String NOT_THEIRS = "What answers at the RADIUS servers' address is not their management API: look at"
            + " the address in Settings → Connections, and for a proxy in front of it.";

    /** Sends {@code request} when the console has the {@code token} it needs, else says {@code noToken}. */
    static Answer of(Optional<String> token, String noToken, Supplier<Response> request) {
        if (token.isEmpty() || token.get().isBlank()) {
            return new Answer(0, "", noToken, false);
        }
        try (Response r = request.get()) {
            String body = r.hasEntity() ? r.readEntity(String.class) : "";
            if (r.getStatus() == 401) { // the same for every request until the console has the right one
                return new Answer(401, body, noToken.equals(NO_COA_TOKEN) ? WRONG_COA_TOKEN : WRONG_CONFIG_TOKEN, false);
            }
            if (r.getStatus() == 200 && !json(body)) {
                return new Answer(200, "", NOT_THEIRS, false);
            }
            return new Answer(r.getStatus(), body, null, false);
        } catch (ProcessingException e) {
            return new Answer(0, "", NO_ANSWER, !neverSent(e));
        }
    }

    /** Whether {@code body} can be the servers' answer: JSON; they never answer 200 with nothing. */
    private static boolean json(String body) {
        String b = body.stripLeading();
        return b.startsWith("{") || b.startsWith("[");
    }

    private static boolean neverSent(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof UnknownHostException || t instanceof NoRouteToHostException) {
                return true;
            }
        }
        return false;
    }

    /** {@link #problem} of a change: whether it can have been made. */
    String problemOfChange() {
        return !silent(problem) ? problem : problem + (unsure
                ? " The change may have been made all the same: look before you repeat it." : " Nothing was changed.");
    }

    /** Whether {@code message} says that the servers did not answer: the next request would wait as long. */
    static boolean silent(String message) {
        return message != null && message.startsWith(NO_ANSWER);
    }

    /** The servers' words for a refusal, {@code {"error": …}}; empty when they gave none. */
    String error() {
        try {
            return new JsonObject(body).getString("error", "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** What a 422 finds wrong, by the setting's name; one problem without a name when it cannot be read or is empty. */
    List<VirtualServerForm.Problem> problems() {
        List<VirtualServerForm.Problem> out = new ArrayList<>();
        try {
            for (Object x : new JsonArray(body)) {
                JsonObject p = (JsonObject) x;
                out.add(new VirtualServerForm.Problem(p.getString("field", ""), ServerWords.plain(p.getString("message", ""))));
            }
        } catch (RuntimeException e) {
            out.clear();
        }
        return out.isEmpty() ? List.of(new VirtualServerForm.Problem("", "The RADIUS server refused it."))
                : List.copyOf(out);
    }
}
