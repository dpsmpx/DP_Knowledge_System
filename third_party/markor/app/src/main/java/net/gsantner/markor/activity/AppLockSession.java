/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.activity;

/**
 * Only a successful system credential challenge unlocks the current process.
 * Authentication state never goes to preferences or saved instance state.
 */
final class AppLockSession {
    private boolean authenticated;
    private int epoch;

    synchronized boolean needsAuthentication(final boolean enabled) {
        return enabled && !authenticated;
    }

    synchronized int epoch() {
        return epoch;
    }

    synchronized void authenticated() {
        authenticated = true;
    }

    synchronized void backgrounded() {
        authenticated = false;
        epoch++;
    }

    synchronized void preferenceChanged() {
        // Only called after confirmed settings changes: enabling requires
        // a fresh successful system credential challenge first.
        authenticated = true;
        epoch++;
    }
}
