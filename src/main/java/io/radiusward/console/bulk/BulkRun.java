/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.bulk;

import java.time.Duration;
import java.time.Instant;

/**
 * One bulk action of Active sessions: Disconnect or a change of authorization sent to every session a filter matched,
 * and how far it got. {@code state}: {@code running}, {@code done}, {@code stopped}; a run whose console stopped stays
 * {@code running} with an old {@code updatedAt}, and reads as interrupted.
 */
public record BulkRun(String id, String actor, String kind, String attributes, String filter, String virtualServer,
        int total, int sent, int ack, int nak, int noAnswer, int gone, String state, Instant startedAt,
        Instant updatedAt, Instant finishedAt, String note) {

    /** How long a running run may go without an update before it reads as interrupted. */
    static final Duration STALE = Duration.ofSeconds(30);

    public boolean running() {
        return "running".equals(state) && !interrupted();
    }

    /** Running, but not updated for a while: its console stopped (a restart ends a run). */
    public boolean interrupted() {
        return "running".equals(state) && Duration.between(updatedAt, Instant.now()).compareTo(STALE) > 0;
    }

    public boolean disconnect() {
        return "disconnect".equals(kind);
    }

    public int percent() {
        return total == 0 ? 100 : (int) (100L * sent / total);
    }

    public String stateText() {
        if (interrupted()) {
            return "interrupted: the console stopped after " + sent + " of " + total;
        }
        return switch (state) {
            case "running" -> "running";
            case "stopped" -> (note == null ? "stopped by an operator" : "stopped: " + note) + " after " + sent + " of "
                    + total;
            default -> "done";
        };
    }

    public BulkRun counted(int sent, int ack, int nak, int noAnswer, int gone, Instant now) {
        return new BulkRun(id, actor, kind, attributes, filter, virtualServer, total, sent, ack, nak, noAnswer, gone,
                state, startedAt, now, finishedAt, note);
    }

    public BulkRun ended(String state, Instant now, String why) {
        return new BulkRun(id, actor, kind, attributes, filter, virtualServer, total, sent, ack, nak, noAnswer, gone,
                state, startedAt, now, now, why);
    }
}
