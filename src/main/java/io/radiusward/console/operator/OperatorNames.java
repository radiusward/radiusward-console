/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import java.util.Set;
import java.util.regex.Pattern;

/** What an operator's name and role may be; the same rule as the database's check. */
public final class OperatorNames {

    private static final Pattern NAME = Pattern.compile("[a-z0-9._-]{1,64}");

    /** The roles an operator can have, lowest first. */
    public static final Set<String> ROLES = Set.of("viewer", "operator", "admin");

    private OperatorNames() {}

    /** Why {@code name} may not be an operator's name, or {@code null} if it may. */
    public static String problemWith(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return "a name is 1 to 64 characters: lower case a–z, 0–9, dot, dash or underscore";
        }
        return null;
    }

    /** Why {@code role} is not a role, or {@code null} if it is. */
    public static String problemWithRole(String role) {
        return ROLES.contains(role) ? null : "the role is viewer, operator or admin";
    }
}
