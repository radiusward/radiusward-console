/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.LaunchMode;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StoresTest {

    @Test
    void productionNeverRunsInMemory() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> Stores.refuseInProduction(Stores.Store.MEMORY, Map.of(), LaunchMode.NORMAL));
        assertTrue(e.getMessage().contains("console.store=jdbc"), e.getMessage());
    }

    @Test
    void productionNeverHasOperatorsWhosePasswordIsTheirName() {
        assertThrows(IllegalStateException.class,
                () -> Stores.refuseInProduction(Stores.Store.JDBC, Map.of("ada", "admin"), LaunchMode.NORMAL));
    }

    @Test
    void developmentAndTestsMayUseMemoryAndProductionPostgres() {
        assertDoesNotThrow(() -> Stores.refuseInProduction(Stores.Store.MEMORY, Map.of("ada", "admin"), LaunchMode.DEVELOPMENT));
        assertDoesNotThrow(() -> Stores.refuseInProduction(Stores.Store.MEMORY, Map.of("ada", "admin"), LaunchMode.TEST));
        assertDoesNotThrow(() -> Stores.refuseInProduction(Stores.Store.JDBC, Map.of(), LaunchMode.NORMAL));
    }
}
