/*
 * Copyright 2026 DP Knowledge System contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package net.gsantner.markor.knowledge;

import java.io.File;
import java.io.IOException;

/** Capture canonical root identity once, never follow a subsequently changed alias.
 * A root comparison is not a journal namespace or filesystem authorization. */
final class KnowledgeVaultBinding {
    private KnowledgeVaultBinding() { }

    static File capture(final File selected) {
        if (selected == null) return null;
        try {
            return selected.getCanonicalFile();
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    static boolean matches(final File boundRoot, final File selected) {
        return boundRoot != null && boundRoot.equals(capture(selected));
    }
}
