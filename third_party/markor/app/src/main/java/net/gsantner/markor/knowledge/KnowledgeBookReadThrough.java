/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Explicit human reading checkpoint, never inferred from opening or searching a passage. */
public final class KnowledgeBookReadThrough {
    public static final class Checked {
        public final KnowledgeBookText.Passage passage;
        public final int ordinal;
        public final int total;

        private Checked(final KnowledgeBookText.Passage passage, final int ordinal,
                        final int total) {
            this.passage = passage;
            this.ordinal = ordinal;
            this.total = total;
        }
    }

    private KnowledgeBookReadThrough() { }

    /** Only a content-addressed book identity goes into private preferences. */
    public static String key(final String bookFileName) {
        return KnowledgeBookReadingPosition.key(bookFileName) == null
                ? null : "read_through_" + bookFileName;
    }

    private static String reference(final String bookFileName,
                                    final KnowledgeBookText.Passage passage,
                                    final int index) throws IOException {
        if (key(bookFileName) == null) throw new IOException("Invalid book identity");
        return index < 0
                ? KnowledgeBookNoteLink.create(bookFileName.substring(0, 64), passage)
                : KnowledgeBookNoteLink.create(bookFileName.substring(0, 64), passage, index);
    }

    /** Save a versioned position, total and prefix integrity digest without source text. */
    public static String checkpoint(final String bookFileName,
                                    final KnowledgeBookText.Result text,
                                    final KnowledgeBookText.Passage passage) throws IOException {
        if (text == null || passage == null) throw new IOException("Invalid reading position");
        final int index = text.passages.indexOf(passage);
        if (index < 0 || text.passages.isEmpty()) throw new IOException("Passage not in book");
        final String saved = "v2:" + (index + 1) + ":" + text.passages.size()
                + ":" + prefixFingerprint(text, index + 1)
                + ":" + reference(bookFileName, passage, index);
        final Checked checked = resolve(bookFileName, text, saved);
        if (checked == null || checked.passage != passage) {
            throw new IOException("Ambiguous or outdated reading position");
        }
        return saved;
    }

    /** Reject changed parser order/count, stale originals, and ambiguous legacy checkpoints. */
    public static Checked resolve(final String bookFileName,
                                  final KnowledgeBookText.Result text,
                                  final String savedCheckpoint) throws IOException {
        if (key(bookFileName) == null || text == null) throw new IOException("Invalid book");
        if (savedCheckpoint == null || savedCheckpoint.length() > 260) return null;
        final String[] fields = savedCheckpoint.split(":", 5);
        if (fields.length != 5) return null;
        final boolean indexed = "v2".equals(fields[0]);
        if (!indexed && !"v1".equals(fields[0])) return null;
        final int ordinal;
        final int total;
        try {
            ordinal = Integer.parseInt(fields[1]);
            total = Integer.parseInt(fields[2]);
        } catch (NumberFormatException invalid) { return null; }
        if (ordinal < 1 || total < 1 || ordinal > total
                || total != text.passages.size()
                || !Integer.toString(ordinal).equals(fields[1])
                || !Integer.toString(total).equals(fields[2])) return null;
        if (!fields[3].matches("[0-9a-f]{64}")) return null;
        final KnowledgeBookNoteLink.Reference parsed =
                KnowledgeBookNoteLink.parse(fields[4]);
        if (parsed == null || !KnowledgeBookReadingPosition.matchesSource(
                bookFileName, parsed.originalSha256)) return null;
        final KnowledgeBookText.Passage passage = text.passages.get(ordinal - 1);
        if ((indexed ? parsed.passageIndex != ordinal - 1 : parsed.passageIndex != -1)
                || !fields[4].equals(reference(bookFileName, passage,
                        indexed ? ordinal - 1 : -1))
                || !fields[3].equals(prefixFingerprint(text, ordinal))) return null;
        if (!indexed) {
            // Legacy v1 lacks an indexed locator and cannot justify one of several matches.
            for (int i = 0; i < text.passages.size(); i++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
                if (i == ordinal - 1) continue;
                final KnowledgeBookText.Passage other = text.passages.get(i);
                if (passage.number == other.number && passage.unit.equals(other.unit)
                        && passage.section.equals(other.section)
                        && passage.text.equals(other.text)) return null;
            }
        }
        return new Checked(passage, ordinal, total);
    }

    /** Any change in the confirmed prefix invalidates the checkpoint, even at the same index. */
    private static String prefixFingerprint(final KnowledgeBookText.Result text,
                                            final int ordinal) throws IOException {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException missing) { throw new IOException(missing); }
        for (int i = 0; i < ordinal; i++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Scan cancelled");
            final KnowledgeBookText.Passage item = text.passages.get(i);
            if (item == null || item.section == null || item.unit == null || item.text == null) {
                throw new IOException("Invalid extracted passage");
            }
            final String record = item.section.length() + ":" + item.section
                    + item.unit.length() + ":" + item.unit + item.number + ":"
                    + item.text.length() + ":" + item.text;
            digest.update(record.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        final StringBuilder hex = new StringBuilder(64);
        for (final byte b : digest.digest()) {
            hex.append(Character.forDigit((b >>> 4) & 0x0f, 16));
            hex.append(Character.forDigit(b & 0x0f, 16));
        }
        return hex.toString();
    }
}
