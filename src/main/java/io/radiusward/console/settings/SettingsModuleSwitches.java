/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import io.radiusward.console.common.ModuleSwitches;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;

/** Which modules are on, from Settings (saved there unless the configuration fixes it); read once, at start. */
@ApplicationScoped
public class SettingsModuleSwitches implements ModuleSwitches {

    @Inject
    Settings settings;

    @Override
    public Optional<Boolean> enabled(String id) {
        String key = SettingsRegistry.MODULE_PREFIX + id + SettingsRegistry.MODULE_SUFFIX;
        return settings.def(key).map(d -> settings.bool(key));
    }
}
