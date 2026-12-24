/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.util.Set;

/** Fired on every replica once it has the new settings: the keys whose effective value changed. */
public record SettingsChanged(Set<String> keys) {}
