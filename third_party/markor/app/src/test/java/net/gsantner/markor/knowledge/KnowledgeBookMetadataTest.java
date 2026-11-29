/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class KnowledgeBookMetadataTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void fb2ReadsOnlyDeclaredBibliographicFields() throws Exception {
        final File book = write("book.fb2", "<?xml version='1.0'?><FictionBook>"
                + "<description><title-info>"
                + "<book-title>  Книга   о   мире </book-title>"
                + "<author><first-name>Анна</first-name><last-name>Иванова</last-name></author>"
                + "<lang>ru</lang></title-info><publish-info><publisher>Издательство</publisher>"
                + "<year>2024</year></publish-info></description>"
                + "<body><section><title><p>Ложное название</p></title>"
                + "<p>Текст книги</p></section></body></FictionBook>");
        final KnowledgeBookMetadata.Fields metadata = KnowledgeBookMetadata.read(book, "fb2");
        assertTrue(metadata.hasFields());
        assertEquals("Книга о мире", metadata.title);
        assertEquals("Анна Иванова", metadata.authors);
        assertEquals("ru", metadata.language);
        assertEquals("Издательство", metadata.publisher);
        assertEquals("2024", metadata.date);
        assertFalse(metadata.title.contains("Ложное"));
    }

    @Test public void epubReadsOpfMetadataInActualContainerWithoutNetwork() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<?xml version='1.0'?><container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package xmlns:dc='http://purl.org/dc/elements/1.1/'>"
                + "<metadata><dc:title>Sample &amp; Text</dc:title>"
                + "<dc:creator>Alice</dc:creator><dc:creator>Bob</dc:creator>"
                + "<dc:language>en</dc:language><dc:publisher>Local</dc:publisher>"
                + "<dc:date>2026-11-29</dc:date></metadata>"
                + "<manifest><item id='a' href='chapter.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/chapter.xhtml", "<html><body><p>Text</p></body></html>");
        final File book = zip("book.epub", entries);
        final KnowledgeBookMetadata.Fields metadata = KnowledgeBookMetadata.read(book, "epub");
        assertEquals("Sample & Text", metadata.title);
        assertEquals("Alice, Bob", metadata.authors);
        assertEquals("en", metadata.language);
        assertEquals("Local", metadata.publisher);
        assertEquals("2026-11-29", metadata.date);
        assertEquals(1, KnowledgeBookText.extract(book, "epub").passages.size());
    }

    @Test public void docxOptionalCorePropertiesAndTextOnlyFallback() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("word/document.xml", "<w:document xmlns:w='urn:test'><w:body><w:p>"
                + "<w:t>Hi</w:t></w:p></w:body></w:document>");
        entries.put("docProps/core.xml", "<cp:coreProperties xmlns:cp='urn:core' "
                + "xmlns:dc='urn:dc'><dc:title>Manual</dc:title>"
                + "<dc:creator>Author</dc:creator><cp:lastModifiedBy>Not author</cp:lastModifiedBy>"
                + "</cp:coreProperties>");
        final KnowledgeBookMetadata.Fields metadata = KnowledgeBookMetadata.read(
                zip("book.docx", entries), "docx");
        assertEquals("Manual", metadata.title);
        assertEquals("Author", metadata.authors);
        assertFalse(metadata.authors.contains("Not author"));
        entries.remove("docProps/core.xml");
        assertFalse(KnowledgeBookMetadata.read(zip("plain.docx", entries), "docx").hasFields());
        assertFalse(KnowledgeBookMetadata.read(write("plain.md", "# Hi\nText"), "md").hasFields());
    }

    @Test public void rejectExternalEntitiesOversizedFieldsAndZipTraversal() throws Exception {
        reject(write("attack.fb2", "<?xml version='1.0'?>"
                + "<!DOCTYPE FictionBook [<!ENTITY spy SYSTEM 'file:///etc/passwd'>]>"
                + "<FictionBook><description><title-info><book-title>&spy;</book-title>"
                + "</title-info></description></FictionBook>"), "fb2");
        reject(write("huge.fb2", "<FictionBook><description><title-info><book-title>"
                + "x".repeat(241) + "</book-title></title-info></description></FictionBook>"), "fb2");
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("../outside", "malicious");
        entries.put("docProps/core.xml", "<coreProperties><title>title</title></coreProperties>");
        reject(zip("unsafe.docx", entries), "docx");
    }


    @Test public void untrustedPdfFieldsAreBoundedAndSafeForDisplay() throws Exception {
        assertEquals("ABC Title", KnowledgeBookMetadata.cleanEmbeddedField(
                "  ABC\u202e\n Title  "));
        assertNull(KnowledgeBookMetadata.cleanEmbeddedField(" \u202e "));
        assertNull(KnowledgeBookMetadata.cleanEmbeddedField(null));
        try {
            KnowledgeBookMetadata.cleanEmbeddedField("X".repeat(241));
            fail("Overlong PDF title accepted");
        } catch (IOException expected) { /* Fail closed. */ }
    }

    private File write(final String name, final String text) throws Exception {
        final File file = temp.newFile(name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private File zip(final String name, final Map<String, String> entries) throws Exception {
        final File file = temp.newFile(name);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            for (final Map.Entry<String, String> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }

    private static void reject(final File file, final String extension) throws Exception {
        try { KnowledgeBookMetadata.read(file, extension); fail("Unsafe metadata accepted"); }
        catch (IOException expected) { /* Fail closed. */ }
    }
}
