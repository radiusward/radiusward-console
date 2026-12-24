/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * NAS entry ids to their names, over every virtual server: the id the servers give an entry ({@code id}, else FNV-1a of
 * its name), as the sink stores it in {@code nas_id}. For pages that read the sink's tables.
 */
@ApplicationScoped
public class NasNames {

    @Inject
    NasClients nasClients;

    @Inject
    VirtualServers servers;

    /** The virtual servers' names, as the servers list them; empty when they do not answer. */
    public List<String> virtualServers() {
        VirtualServers.Reading all = servers.all();
        return all.ok() ? all.servers().stream().map(VirtualServers.VirtualServer::name).toList() : List.of();
    }

    public Map<Integer, String> of(List<String> virtualServers) {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (String vs : virtualServers) {
            for (NasClients.Entry e : nasClients.of(vs).entries()) {
                out.put(id(e.name(), e.settings().get("id")), e.name());
            }
        }
        return out;
    }

    static int id(String name, String id) {
        try {
            return id == null || id.isBlank() ? TacacsLog.fnv1a(name) : Integer.parseInt(id.trim());
        } catch (NumberFormatException e) {
            return TacacsLog.fnv1a(name);
        }
    }
}
