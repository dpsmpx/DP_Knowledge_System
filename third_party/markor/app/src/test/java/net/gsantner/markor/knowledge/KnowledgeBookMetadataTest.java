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
                + "<year>2024</year><isbn>978-0-306-40615-7</isbn></publish-info></description>"
                + "<body><section><title><p>Ложное название</p></title>"
                + "<p>Текст книги</p></section></body></FictionBook>");
        final KnowledgeBookMetadata.Fields metadata = KnowledgeBookMetadata.read(book, "fb2");
        assertTrue(metadata.hasFields());
        assertEquals("Книга о мире", metadata.title);
        assertEquals("Анна Иванова", metadata.authors);
        assertEquals("ru", metadata.language);
        assertEquals("Издательство", metadata.publisher);
        assertEquals("2024", metadata.date);
        assertEquals("9780306406157", metadata.isbn);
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
                + "<dc:date>2026-11-29</dc:date>"
                + "<dc:identifier>urn:uuid:unrelated</dc:identifier>"
                + "<dc:identifier>urn:isbn:0-306-40615-2</dc:identifier></metadata>"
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
        assertEquals("0306406152", metadata.isbn);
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
        assertNull(metadata.isbn);
        assertFalse(metadata.authors.contains("Not author"));
        entries.remove("docProps/core.xml");
        assertFalse(KnowledgeBookMetadata.read(zip("plain.docx", entries), "docx").hasFields());
        assertFalse(KnowledgeBookMetadata.read(write("plain.md", "# Hi\nText"), "md").hasFields());
    }

    @Test public void xhtmlBibliographyUsesOnlyHeadAndDocumentDeclaredLanguage()
            throws Exception {
        final File source = write("manual.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml' "
                + "xmlns:xml='http://www.w3.org/XML/1998/namespace' lang='ru' xml:lang='ru'>"
                + "<head><title>  Руководство &amp; материалы </title>"
                + "<meta name='author' content=' Анна  Иванова '/>"
                + "<meta name='author' content='Борис\u202e Петров'/>"
                + "<meta name='author' content='Анна Иванова'/>"
                + "<meta name='viewport' content='unrelated'/>"
                + "<link rel='stylesheet' href='https://invalid.test/never-fetched.css'/></head>"
                + "<body><h1>Другое название</h1><p>Текст книги.</p>"
                + "<meta name='author' content='Не из head'/></body></html>");
        final KnowledgeBookMetadata.Fields metadata = KnowledgeBookMetadata.read(source, "xhtml");
        assertEquals("Руководство & материалы", metadata.title);
        assertEquals("Анна Иванова, Борис Петров", metadata.authors);
        assertEquals("ru", metadata.language);
        assertNull(metadata.publisher);
        assertNull(metadata.date);
        assertNull(metadata.isbn);
        assertEquals(1, KnowledgeBookText.extract(source, "xhtml").passages.size());
    }

    @Test public void xhtmlWithoutHeadDoesNotInventBibliography() throws Exception {
        final KnowledgeBookMetadata.Fields empty = KnowledgeBookMetadata.read(
                write("no-head.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                        + "<body><h2>Раздел</h2><p>Абзац</p></body></html>"), "xhtml");
        assertFalse(empty.hasFields());
        final KnowledgeBookMetadata.Fields languageOnly = KnowledgeBookMetadata.read(
                write("only-lang.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml' "
                        + "xml:lang='en-GB'><body><p>Text</p></body></html>"), "xhtml");
        assertEquals("en-GB", languageOnly.language);
        assertNull(languageOnly.title);
        assertNull(languageOnly.authors);
        assertNull(languageOnly.isbn);
    }

    @Test public void isbnChecksumAndExplicitIdentifierOnly() throws Exception {
        assertEquals("9780306406157", KnowledgeBookMetadata.normalizeDeclaredIsbn(
                "978-0-306-40615-7", true));
        assertEquals("0306406152", KnowledgeBookMetadata.normalizeDeclaredIsbn(
                "isbn:0-306-40615-2", false));
        assertEquals("080442957X", KnowledgeBookMetadata.normalizeDeclaredIsbn(
                "0-8044-2957-X", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("9780306406157", false));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("9780306406158", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("978030640615X", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("0306406153", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("9770306406157", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("9780\u202e306406157", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("978O306406157", true));
        assertNull(KnowledgeBookMetadata.normalizeDeclaredIsbn("urn:uuid:123456", true));
    }

    @Test public void epubIsbnSchemeIsOptionalAndConflictingClaimsRemainUnknown()
            throws Exception {
        final Map<String, String> parts = new LinkedHashMap<>();
        parts.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        parts.put("OPS/book.opf", "<package xmlns:dc='http://purl.org/dc/elements/1.1/' "
                + "xmlns:opf='http://www.idpf.org/2007/opf'><metadata>"
                + "<dc:identifier>9780306406157</dc:identifier>"
                + "<dc:identifier opf:scheme='ISBN'>978-0-306-40615-7</dc:identifier>"
                + "</metadata></package>");
        final File one = zip("one-isbn.epub", parts);
        assertEquals("9780306406157", KnowledgeBookMetadata.read(one, "epub").isbn);

        parts.put("OPS/book.opf", "<package xmlns:dc='http://purl.org/dc/elements/1.1/'>"
                + "<metadata><dc:identifier>urn:isbn:9780306406157</dc:identifier>"
                + "<dc:identifier>urn:isbn:9783161484100</dc:identifier>"
                + "</metadata></package>");
        assertNull(KnowledgeBookMetadata.read(zip("conflict.epub", parts), "epub").isbn);
        parts.put("OPS/book.opf", "<package xmlns:dc='http://purl.org/dc/elements/1.1/'>"
                + "<metadata><dc:identifier>urn:isbn:9780306406158</dc:identifier>"
                + "<dc:identifier>urn:uuid:unrelated</dc:identifier></metadata></package>");
        assertNull(KnowledgeBookMetadata.read(zip("invalid.epub", parts), "epub").isbn);
    }

    @Test public void xhtmlAuthorListIsBoundedAndNeverReadsBodyMeta() throws Exception {
        final File book = write("authors.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                + "<head><meta name='author' content='A'/><meta name='author' content='B'/>"
                + "<meta name='author' content='C'/><meta name='author' content='D'/></head>"
                + "<body><meta name='author' content='Wrong'/><p>Text</p></body></html>");
        assertEquals("A, B, C, …", KnowledgeBookMetadata.read(book, "xhtml").authors);
    }

    @Test public void xhtmlMetadataRejectsConflictsOverflowAndUnsafeXml() throws Exception {
        final String ns = "http://www.w3.org/1999/xhtml";
        reject(write("foreign.xhtml", "<html><head><title>False</title></head>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("conflict.xhtml", "<html xmlns='" + ns + "' lang='en' xml:lang='ru'>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("duplicate-title.xhtml", "<html xmlns='" + ns + "'><head>"
                + "<title>First</title><title>Second</title></head>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("nested-title.xhtml", "<html xmlns='" + ns + "'><head>"
                + "<title>First <em>Second</em></title></head>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("huge-title.xhtml", "<html xmlns='" + ns + "'><head><title>"
                + "T".repeat(241) + "</title></head><body><p>Text</p></body></html>"), "xhtml");
        reject(write("huge-author.xhtml", "<html xmlns='" + ns + "'><head>"
                + "<meta name='author' content='" + "A".repeat(241) + "'/></head>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("no-body.xhtml", "<html xmlns='" + ns + "'>"
                + "<head><title>Unattached</title></head></html>"), "xhtml");
        reject(write("xxe-metadata.xhtml", "<!DOCTYPE html [<!ENTITY spy SYSTEM 'file:///etc/passwd'>]>"
                + "<html xmlns='" + ns + "'><head><title>&spy;</title></head>"
                + "<body><p>Text</p></body></html>"), "xhtml");
        reject(write("bad-xml.xhtml", "<html xmlns='" + ns + "'><head><title>Unclosed"), "xhtml");
        reject(write("deep-xhtml.xhtml", "<html xmlns='" + ns + "'><body>"
                + "<div>".repeat(257) + "<p>Text</p>" + "</div>".repeat(257)
                + "</body></html>"), "xhtml");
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
