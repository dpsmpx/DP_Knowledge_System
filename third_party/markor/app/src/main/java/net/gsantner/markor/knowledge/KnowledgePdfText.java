/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.Writer;

/** PDF text-layer extraction only; never renders images, runs OCR or evaluates PDF scripts. */
public final class KnowledgePdfText {
    private static final long MAX_SCRATCH_BYTES = 64L * 1024 * 1024;
    private static volatile File privateCache;

    private KnowledgePdfText() { }

    /** Must be called on app startup before starting a background PDF extraction. */
    public static void initialize(final Context context) {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        privateCache = context.getCacheDir();
    }

    public static KnowledgeBookText.Result extract(final File source) throws IOException {
        if (source == null || !source.isFile() || source.length() < 8
                || source.length() > KnowledgeBookText.MAX_SOURCE_BYTES) {
            throw new IOException("Invalid or oversized PDF");
        }
        try (FileInputStream stream = new FileInputStream(source)) {
            final byte[] header = new byte[5];
            if (stream.read(header) != header.length || header[0] != '%'
                    || header[1] != 'P' || header[2] != 'D' || header[3] != 'F'
                    || header[4] != '-') throw new IOException("Not a PDF file");
        }
        final File cache = privateCache;
        if (cache == null || !cache.isDirectory()) {
            throw new IOException("PDF parser is not initialized");
        }
        final MemoryUsageSetting memory = MemoryUsageSetting
                .setupTempFileOnly(MAX_SCRATCH_BYTES).setTempDir(cache);
        try (PDDocument document = PDDocument.load(source, memory)) {
            if (document.isEncrypted() || !document.getCurrentAccessPermission().canExtractContent()) {
                throw new IOException("Password-protected or extraction-restricted PDF is unsupported");
            }
            final int pages = document.getNumberOfPages();
            if (pages < 1 || pages > KnowledgeBookPdfPages.MAX_PAGES) {
                throw new IOException("PDF page count exceeds supported limit");
            }
            final PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            final KnowledgeBookPdfPages collector = new KnowledgeBookPdfPages();
            for (int page = 1; page <= pages; page++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("PDF extraction cancelled");
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                final BoundedWriter pageText = new BoundedWriter(KnowledgeBookPdfPages.MAX_PAGE_CHARS);
                stripper.writeText(document, pageText);
                collector.addPage(page, pageText.toString());
            }
            return collector.result();
        } catch (OutOfMemoryError exhausted) {
            // Untrusted compressed PDF streams can be disproportionate to source size.
            throw new IOException("PDF extraction exhausted device memory", exhausted);
        }
    }

    private static final class BoundedWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        private final int limit;

        BoundedWriter(final int maxChars) { limit = maxChars; }

        @Override public void write(final char[] chars, final int off, final int len)
                throws IOException {
            if (len < 0 || off < 0 || off > chars.length - len || len > limit - text.length()) {
                throw new IOException("PDF page text exceeds safe limit");
            }
            text.append(chars, off, len);
        }

        @Override public void flush() { }
        @Override public void close() { }
        @Override public String toString() { return text.toString(); }
    }
}
