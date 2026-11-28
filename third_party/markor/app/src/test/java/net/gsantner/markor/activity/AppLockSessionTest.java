/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.activity;

import org.junit.Test;

import static org.junit.Assert.*;

public class AppLockSessionTest {
    @Test public void disabledByDefaultButEnabledRequiresFreshDeviceAuthentication() {
        final AppLockSession session = new AppLockSession();
        assertFalse(session.needsAuthentication(false));
        assertTrue(session.needsAuthentication(true));
        session.authenticated();
        assertFalse(session.needsAuthentication(true));
        session.backgrounded();
        assertTrue(session.needsAuthentication(true));
        assertFalse(session.needsAuthentication(false));
    }

    @Test public void leavingAppInvalidatesOnlyInMemoryAuthentication() {
        final AppLockSession session = new AppLockSession();
        final int original = session.epoch();
        session.authenticated();
        session.backgrounded();
        assertTrue(session.epoch() > original);
        assertTrue(session.needsAuthentication(true));
        session.authenticated();
        assertFalse(session.needsAuthentication(true));
    }

    @Test public void confirmedSettingChangeStartsAnAuthenticatedSession() {
        final AppLockSession session = new AppLockSession();
        session.backgrounded();
        final int earlier = session.epoch();
        session.preferenceChanged();
        assertTrue(session.epoch() > earlier);
        assertFalse(session.needsAuthentication(true));
        session.backgrounded();
        assertTrue(session.needsAuthentication(true));
    }
}
