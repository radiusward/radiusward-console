/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

/** How a session ended, as its Stop says it (RFC 2866 §5.10), and which endings count as bad. */
final class TerminateCauses {

    private TerminateCauses() {}

    /** What "ended badly" means: the Stop lost, the NAS restarted, an operator closed it, or a bad reason. */
    static final String BADLY = "(close_cause IN (" + VirtualServerAccounting.IDLE_TIMEOUT + ", "
            + VirtualServerAccounting.NAS_RESTART + ", " + VirtualServerAccounting.OPERATOR + ")"
            + " OR terminate_cause IN (2, 3, 6, 7, 8, 9, 15))";

    /** RFC 2866 end reasons that say something went wrong: Lost-Carrier, Lost-Service, Admin-Reset, Admin-Reboot,
     * Port-Error, NAS-Error, Service-Unavailable. */
    static boolean badCause(int terminateCause) {
        return switch (terminateCause) {
            case 2, 3, 6, 7, 8, 9, 15 -> true;
            default -> false;
        };
    }

    /** Acct-Terminate-Cause (RFC 2866 §5.10) in words. */
    static String cause(int value) {
        return switch (value) {
            case 1 -> "User-Request";
            case 2 -> "Lost-Carrier";
            case 3 -> "Lost-Service";
            case 4 -> "Idle-Timeout";
            case 5 -> "Session-Timeout";
            case 6 -> "Admin-Reset";
            case 7 -> "Admin-Reboot";
            case 8 -> "Port-Error";
            case 9 -> "NAS-Error";
            case 10 -> "NAS-Request";
            case 11 -> "NAS-Reboot";
            case 12 -> "Port-Unneeded";
            case 13 -> "Port-Preempted";
            case 14 -> "Port-Suspended";
            case 15 -> "Service-Unavailable";
            case 16 -> "Callback";
            case 17 -> "User-Error";
            case 18 -> "Host-Request";
            default -> "cause " + value;
        };
    }
}
