/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Whether the address pools a user or a group names are there: a virtual server refuses every login that names a pool
 * it does not have, so a slip of the pen locks people out. A warning, not an error: the pool may be made afterwards.
 */
@ApplicationScoped
public class PoolCheck {

    @Inject
    Realms realms;

    /** {@code named}: Pool-Name values, each one name or several with commas. Nothing when the pools cannot be read. */
    public List<String> warnings(Collection<String> named, Users.Store store) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String value : named) {
            for (String name : value.split(",")) {
                if (!name.isBlank()) {
                    names.add(name.strip());
                }
            }
        }
        Map<String, List<String>> pools = names.isEmpty() || store == null ? null : realms.poolServers();
        return pools == null ? List.of() : warnings(names, store.virtualServers(), pools);
    }

    static List<String> warnings(Collection<String> names, List<String> virtualServers, Map<String, List<String>> pools) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            List<String> on = pools.get(name);
            if (on == null) {
                out.add("Address pool " + name + " does not exist: every login that names it is refused.");
                continue;
            }
            List<String> without = virtualServers.stream().filter(v -> !on.contains(v)).toList();
            if (!without.isEmpty()) {
                String where = without.size() <= 3 ? String.join(", ", without)
                        : without.size() + " of the " + virtualServers.size() + " virtual servers that ask this store";
                out.add("Address pool " + name + " is not on " + where + ": logins that name it are refused there.");
            }
        }
        return List.copyOf(out);
    }
}
