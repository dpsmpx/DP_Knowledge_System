/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Opaque book/citation links for Markdown and Obsidian. Links are only lookup requests:
 * callers must verify the original and re-extract an exact matching passage before display.
 */
public final class KnowledgeBookNoteLink {
    public static final String EXTRA_URI = "net.gsantner.markor.dpks.BOOK_SOURCE_URI";
    public static final String PREFIX = "dpksbook://source/";
    private static final String CITATION_LINK_LABEL =
            "[Открыть источник и проверить цитату в DPKS](";
    private static final int URI_LENGTH = PREFIX.length() + 64 + "?id=".length() + 64;

    public static final class Reference {
        public final String originalSha256;
        public final String citationSha256;
        public final String uri;

        private Reference(final String source, final String citation) {
            originalSha256 = source;
            citationSha256 = citation;
            uri = PREFIX + source + "?id=" + citation;
        }
    }

    private KnowledgeBookNoteLink() { }

    public static String create(final String originalSha256,
                                final KnowledgeBookText.Passage passage) throws IOException {
        if (!isHexSha(originalSha256)) throw new IOException("Invalid original book hash");
        return new Reference(originalSha256, fingerprint(passage)).uri;
    }

    public static Reference parse(final String uri) {
        if (uri == null || uri.length() != URI_LENGTH || !uri.startsWith(PREFIX)
                || !uri.regionMatches(PREFIX.length() + 64, "?id=", 0, 4)) return null;
        final String source = uri.substring(PREFIX.length(), PREFIX.length() + 64);
        final String citation = uri.substring(PREFIX.length() + 68);
        return isHexSha(source) && isHexSha(citation)
                ? new Reference(source, citation) : null;
    }

    /** Bounded extraction from an already-unlocked note; never treats an arbitrary URL as trusted. */
    public static Reference findFirst(final String markdown) {
        if (markdown == null || markdown.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES) return null;
        int start = markdown.indexOf(PREFIX);
        for (int inspected = 0; start >= 0 && inspected < 20; inspected++) {
            if (start <= markdown.length() - URI_LENGTH) {
                final Reference candidate = parse(markdown.substring(start, start + URI_LENGTH));
                if (candidate != null) return candidate;
            }
            start = markdown.indexOf(PREFIX, start + PREFIX.length());
        }
        return null;
    }

    /** Canonical generated citation link, not an incidental URI inside quoted book text. */
    static Reference findGeneratedCitation(final String markdown) {
        if (markdown == null || markdown.length() > KnowledgeNotesArchive.MAX_NOTE_BYTES) {
            return null;
        }
        final int label = markdown.indexOf(CITATION_LINK_LABEL);
        if (label < 0) return null;
        final int start = label + CITATION_LINK_LABEL.length();
        final int end = start + URI_LENGTH;
        if (end >= markdown.length() || markdown.charAt(end) != ')'
                || (end + 1 < markdown.length() && markdown.charAt(end + 1) != '\n')) {
            return null;
        }
        return parse(markdown.substring(start, end));
    }

    public static KnowledgeBookText.Passage findVerifiedPassage(
            final KnowledgeBookText.Result extracted, final Reference reference) throws IOException {
        if (extracted == null || reference == null) throw new IOException("No book evidence");
        KnowledgeBookText.Passage unique = null;
        for (final KnowledgeBookText.Passage passage : extracted.passages) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Book lookup cancelled");
            if (!reference.citationSha256.equals(fingerprint(passage))) continue;
            // Repeated headings can restart passage numbers; an opaque link
            // then identifies several positions despite matching the same text.
            if (unique != null) {
                throw new IOException("Ambiguous citation: multiple passages share the link");
            }
            unique = passage;
        }
        if (unique != null) return unique;
        throw new IOException("Citation not found in the verified original");
    }

    private static String fingerprint(final KnowledgeBookText.Passage passage) throws IOException {
        if (passage == null || passage.section == null || passage.text == null
                || passage.unit == null || passage.number <= 0
                || passage.section.length() > 500 || passage.text.length() > 20_000
                || !("абзац".equals(passage.unit) || "фрагмент".equals(passage.unit)
                || "ячейка".equals(passage.unit)
                || "подпись таблицы".equals(passage.unit)
                || "подпись иллюстрации".equals(passage.unit)
                || "термин".equals(passage.unit)
                || "определение".equals(passage.unit)
                || "код".equals(passage.unit))) {
            throw new IOException("Invalid citation source");
        }
        // Length-prefixed fields avoid ambiguous delimiters in untrusted book text.
        final String payload = passage.section.length() + ":" + passage.section
                + passage.unit.length() + ":" + passage.unit
                + passage.number + ":" + passage.text.length() + ":" + passage.text;
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] sum = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            final StringBuilder result = new StringBuilder(64);
            for (final byte b : sum) {
                result.append(Character.forDigit((b >>> 4) & 0x0f, 16));
                result.append(Character.forDigit(b & 0x0f, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("SHA-256 unavailable", missing);
        }
    }

    private static boolean isHexSha(final String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
