/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * How the first admin comes to be: {@code console.initial-admin.*}, or setup mode with a token in the data directory.
 * Read key by key (Stores): a mapping of the whole {@code console} prefix would refuse the console's other keys.
 */
public interface SetupConfig {

    /** {@code console.data-dir}: files only the console writes, such as the setup token. */
    Path dataDir();

    /** {@code console.initial-admin.*} */
    InitialAdmin initialAdmin();

    Setup setup();

    /** The first admin, made at start when there is no active admin; ignored once there is one. */
    interface InitialAdmin {

        /** The admin's name. */
        Optional<String> name();

        /** A file holding the admin's password (a Docker or Kubernetes secret); it must be changed at the first login. */
        Optional<Path> passwordFile();
    }

    interface Setup {

        /** {@code console.setup.token-valid}: how long the setup token works; a restart makes a new one. */
        Duration tokenValid();
    }
}
