/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
import io.radiusward.console.session.SessionMechanism;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.List;
import java.util.regex.Pattern;

/** What every page of a virtual server starts with: which one, whether it may be changed here, and who asks. */
@RequestScoped
class VirtualServerLookup {

    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,30}");

    @Inject
    VirtualServers servers;

    @Inject
    SecurityIdentity identity;

    /** A virtual server that exists (its NAS clients' pages); 404 otherwise. */
    VirtualServers.VirtualServer existing(String name) {
        checked(name);
        return read(name);
    }

    /** Gone is a 404; when nobody could say, the list, which tells why. */
    private VirtualServers.VirtualServer read(String name) {
        VirtualServers.Reading reading = servers.one(name);
        if (reading.ok()) {
            return reading.servers().getFirst();
        }
        if (VirtualServers.NONE_SUCH.equals(reading.problem())) {
            throw new NotFoundException();
        }
        throw new WebApplicationException(Response.seeOther(URI.create("/vservers")).build());
    }

    /** The field's problem when the password was wrong; none when it was not typed yet: the form asks for it. */
    static List<VirtualServerForm.Problem> wrong(String field, Acting.Confirmation you) {
        return you.problem() == null ? List.of() : List.of(new VirtualServerForm.Problem(field, you.problem()));
    }

    static String conflict(String name) {
        return "Someone changed " + name + " while you were editing it. Your changes are below and were not saved:"
                + " open it again to see theirs.";
    }

    /** A virtual server the console may change: one of the configuration database, all of whose settings it sees. */
    VirtualServers.VirtualServer editable(String name) {
        checked(name);
        VirtualServers.VirtualServer v = read(name);
        if (!v.fromDatabase() || v.hasHiddenSettings()) {
            throw new NotFoundException(); // the page offers no Edit or Delete for these
        }
        return v;
    }

    /** {@code host} when it is a loopback address, which no NAS reaches; {@code null} otherwise. */
    static String loopback(String host) {
        return host != null && (host.startsWith("127.") || host.equals("::1") || host.equals("localhost")) ? host : null;
    }

    static void checked(String name) {
        if (!NAME.matcher(name).matches()) {
            throw new NotFoundException();
        }
    }

    boolean admin() {
        return identity.hasRole(Roles.ADMIN);
    }

    String session() {
        return identity.getAttribute(SessionMechanism.SESSION);
    }
}
