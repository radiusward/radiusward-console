/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

/**
 * An operator to create.
 *
 * @param passwordHash bcrypt
 * @param temporary the password must be changed at the first login
 * @param passwordExpiresAt when a temporary password stops working; {@code null}: it does not
 * @param createdBy an operator, {@code system} or {@code admin tool}
 */
public record NewOperator(
        String name,
        String fullName,
        String role,
        String passwordHash,
        boolean temporary,
        java.time.Instant passwordExpiresAt,
        String createdBy) {}
