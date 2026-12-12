/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class KnowledgePortableExportDestinationTest {
    private static final class MemoryDestination implements KnowledgeJournalExportWriter.Destination {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean opened, closed, corrupt;
        @Override public OutputStream openWrite() {
            opened = true;
            return new OutputStream() {
                @Override public void write(int value) { bytes.write(value); }
                @Override public void close() { closed = true; }
            };
        }
        @Override public InputStream openRead() {
            assertTrue(closed);
            final byte[] data = bytes.toByteArray();
            if (corrupt) data[0] ^= 1;
            return new ByteArrayInputStream(data);
        }
    }

    @Test public void readbackAfterCloseMatches() throws Exception {
        final MemoryDestination destination = new MemoryDestination();
        KnowledgePortableExportDestination.writeAndVerify(destination, () -> true, out -> {
            out.write(new byte[]{1, 2, 3});
            out.close();
        });
        assertArrayEquals(new byte[]{1, 2, 3}, destination.bytes.toByteArray());
    }

    @Test public void alteredProviderBytesAreRejected() throws Exception {
        final MemoryDestination destination = new MemoryDestination();
        destination.corrupt = true;
        try {
            KnowledgePortableExportDestination.writeAndVerify(destination, () -> true,
                    out -> out.write(new byte[]{1, 2, 3}));
            fail("Expected digest mismatch");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("does not match"));
        }
    }

    @Test public void staleApprovalDoesNotOpenDestination() throws Exception {
        final MemoryDestination destination = new MemoryDestination();
        try {
            KnowledgePortableExportDestination.writeAndVerify(destination, () -> false,
                    out -> out.write(1));
            fail("Expected access rejection");
        } catch (IOException expected) {
            assertFalse(destination.opened);
        }
    }

    @Test public void revokedAccessStopsFurtherWritesAndCloses() throws Exception {
        final MemoryDestination destination = new MemoryDestination();
        final AtomicBoolean allowed = new AtomicBoolean(true);
        try {
            KnowledgePortableExportDestination.writeAndVerify(destination, allowed::get, out -> {
                out.write(1);
                allowed.set(false);
                out.write(2);
            });
            fail("Expected cancellation");
        } catch (IOException expected) {
            assertTrue(destination.closed);
            assertArrayEquals(new byte[]{1}, destination.bytes.toByteArray());
        }
    }
}
