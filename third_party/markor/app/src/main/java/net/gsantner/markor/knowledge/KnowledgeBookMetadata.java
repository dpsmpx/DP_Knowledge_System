/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Self-declared bibliographic fields only. Never a verified identity or external catalog lookup. */
public final class KnowledgeBookMetadata {
    private static final int MAX_PART_BYTES = 256_000;
    private static final int MAX_OPF_BYTES = 1_048_576;
    private static final int MAX_VALUE_CHARS = 240;
    private static final int MAX_XHTML_METADATA_DEPTH = 256;
    private static final String XHTML_NAMESPACE = "http://www.w3.org/1999/xhtml";

    public static final class Fields {
        public final String title;
        public final String authors;
        public final String language;
        public final String publisher;
        public final String date;
        /** Checksum-valid identifier claimed by the file, never catalog-verified. */
        public final String isbn;

        Fields(final String title, final String authors, final String language,
               final String publisher, final String date, final String isbn) {
            this.title = title;
            this.authors = authors;
            this.language = language;
            this.publisher = publisher;
            this.date = date;
            this.isbn = isbn;
        }

        public boolean hasFields() {
            return title != null || authors != null || language != null
                    || publisher != null || date != null || isbn != null;
        }
    }

    private KnowledgeBookMetadata() { }

    public static Fields read(final File source, final String extension) throws IOException {
        if (source == null || !source.isFile() || source.length() == 0
                || source.length() > KnowledgeBookText.MAX_SOURCE_BYTES
                || !KnowledgeBookText.supported(extension)) {
            throw new IOException("Invalid bibliographic source");
        }
        if ("fb2".equals(extension)) {
            final MetadataHandler handler = new MetadataHandler("FictionBook", "fb2");
            try (FileInputStream input = new FileInputStream(source)) {
                KnowledgeBookText.parseXml(input, handler);
            }
            return handler.result();
        }
        if ("xhtml".equals(extension)) {
            final XhtmlMetadataHandler handler = new XhtmlMetadataHandler();
            try (FileInputStream input = new FileInputStream(source)) {
                KnowledgeBookText.parseXml(input, handler);
            }
            return handler.result();
        }
        if ("epub".equals(extension)) {
            try (ZipFile zip = KnowledgeBookText.safeZip(source)) {
                final RootPath root = new RootPath();
                KnowledgeBookText.parseXml(new ByteArrayInputStream(KnowledgeBookText.readEntry(
                        zip, KnowledgeBookText.required(zip, "META-INF/container.xml"),
                        MAX_PART_BYTES)), root);
                if (root.path == null) throw new IOException("EPUB package location missing");
                final MetadataHandler handler = new MetadataHandler("package", "epub");
                KnowledgeBookText.parseXml(new ByteArrayInputStream(KnowledgeBookText.readEntry(
                        zip, KnowledgeBookText.required(zip, root.path), MAX_OPF_BYTES)), handler);
                return handler.result();
            }
        }
        if ("docx".equals(extension)) {
            try (ZipFile zip = KnowledgeBookText.safeZip(source)) {
                final ZipEntry properties = zip.getEntry("docProps/core.xml");
                if (properties == null) return empty(); // DOCX metadata is optional.
                if (properties.isDirectory()) throw new IOException("Invalid DOCX properties");
                final MetadataHandler handler = new MetadataHandler("coreProperties", "docx");
                KnowledgeBookText.parseXml(new ByteArrayInputStream(
                        KnowledgeBookText.readEntry(zip, properties, MAX_PART_BYTES)), handler);
                return handler.result();
            }
        }
        if ("pdf".equals(extension)) return KnowledgePdfText.readMetadata(source);
        // Plain text / Markdown have no standard embedded bibliography in this slice.
        return empty();
    }

    private static Fields empty() { return new Fields(null, null, null, null, null, null); }

    /** Only explicit ISBN declarations. A valid checksum is not proof of an edition. */
    static String normalizeDeclaredIsbn(final String raw, final boolean explicit) {
        if (raw == null || raw.length() > MAX_VALUE_CHARS) return null;
        String value = raw.trim();
        final String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("urn:isbn:")) value = value.substring(9);
        else if (lower.startsWith("isbn:")) value = value.substring(5);
        else if (lower.startsWith("isbn ")) value = value.substring(5);
        else if (!explicit) return null;
        final StringBuilder compact = new StringBuilder(13);
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '-' || c == ' ' || c == '\t') continue;
            if (c >= '0' && c <= '9') compact.append(c);
            else if ((c == 'X' || c == 'x') && i == value.length() - 1) compact.append('X');
            else return null; // No Unicode lookalikes, control chars, or bidi marks.
            if (compact.length() > 13) return null;
        }
        final String isbn = compact.toString();
        int checksum = 0;
        if (isbn.length() == 10) {
            for (int i = 0; i < 9; i++) checksum += (10 - i) * (isbn.charAt(i) - '0');
            checksum += isbn.charAt(9) == 'X' ? 10 : isbn.charAt(9) - '0';
            return checksum % 11 == 0 ? isbn : null;
        }
        if (isbn.length() == 13 && isbn.indexOf('X') < 0
                && (isbn.startsWith("978") || isbn.startsWith("979"))) {
            for (int i = 0; i < 13; i++) {
                checksum += (isbn.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
            }
            return checksum % 10 == 0 ? isbn : null;
        }
        return null;
    }

    /** Sanitize bounded, untrusted PDF properties exactly as XML bibliographic fields. */
    static String cleanEmbeddedField(final String value) throws IOException {
        if (value == null) return null;
        if (value.length() > MAX_VALUE_CHARS) {
            throw new IOException("Bibliographic field exceeds length limit");
        }
        return MetadataHandler.safeText(value);
    }

    private static String tag(final String local, final String qname) {
        if (local != null && !local.isEmpty()) return local;
        final int colon = qname.lastIndexOf(':');
        return qname.substring(colon + 1);
    }

    private static final class RootPath extends DefaultHandler {
        String path;

        @Override public void startElement(final String uri, final String local,
                                           final String qname, final Attributes attrs) {
            if ("rootfile".equals(tag(local, qname)) && path == null) {
                path = attrs.getValue("full-path");
            }
        }
    }

    /** Only document-declared XHTML head fields; not proof of the book's edition or author. */
    private static final class XhtmlMetadataHandler extends DefaultHandler {
        int depth;
        boolean inHead;
        boolean inTitle;
        boolean seenHead;
        boolean seenBody;
        boolean seenTitle;
        boolean moreAuthors;
        String title;
        String language;
        final StringBuilder titleText = new StringBuilder();
        final List<String> authors = new ArrayList<>();

        @Override public void startElement(final String uri, final String local,
                                           final String qname, final Attributes attrs)
                throws SAXException {
            depth++;
            if (depth > MAX_XHTML_METADATA_DEPTH) {
                throw new SAXException("XHTML bibliography nesting limit");
            }
            final String element = tag(local, qname);
            if (depth == 1) {
                if (!"html".equals(element) || !XHTML_NAMESPACE.equals(uri)) {
                    throw new SAXException("Wrong XHTML bibliography root");
                }
                final String regular = safeValue(attrs.getValue("lang"));
                final String xml = safeValue(attrs.getValue(
                        "http://www.w3.org/XML/1998/namespace", "lang"));
                if (regular != null && xml != null && !regular.equalsIgnoreCase(xml)) {
                    throw new SAXException("Conflicting XHTML languages");
                }
                language = xml == null ? regular : xml;
            } else if (inTitle) {
                throw new SAXException("XHTML title cannot contain markup");
            } else if (depth == 2 && "head".equals(element)) {
                if (seenHead || seenBody || !XHTML_NAMESPACE.equals(uri)) {
                    throw new SAXException("Invalid XHTML head");
                }
                seenHead = true;
                inHead = true;
            } else if (depth == 2 && "body".equals(element)) {
                if (seenBody || !XHTML_NAMESPACE.equals(uri)) {
                    throw new SAXException("Invalid XHTML body");
                }
                seenBody = true;
            } else if (depth == 3 && inHead && XHTML_NAMESPACE.equals(uri)) {
                if ("title".equals(element)) {
                    if (seenTitle) throw new SAXException("Duplicate XHTML title");
                    seenTitle = true;
                    inTitle = true;
                    titleText.setLength(0);
                } else if ("meta".equals(element)
                        && "author".equalsIgnoreCase(attrs.getValue("name"))) {
                    final String author = safeValue(attrs.getValue("content"));
                    if (author != null && !authors.contains(author)) {
                        if (authors.size() < 3) authors.add(author);
                        else moreAuthors = true;
                    }
                }
            }
        }

        @Override public void characters(final char[] chars, final int start, final int length)
                throws SAXException {
            if (!inTitle) return;
            if (length > MAX_VALUE_CHARS - titleText.length()) {
                throw new SAXException("XHTML title exceeds length limit");
            }
            titleText.append(chars, start, length);
        }

        @Override public void endElement(final String uri, final String local,
                                         final String qname) {
            if (inTitle && depth == 3) {
                title = MetadataHandler.safeText(titleText.toString());
                inTitle = false;
                titleText.setLength(0);
            } else if (inHead && depth == 2) {
                inHead = false;
            }
            depth--;
        }

        private static String safeValue(final String raw) throws SAXException {
            if (raw == null) return null;
            if (raw.length() > MAX_VALUE_CHARS) {
                throw new SAXException("XHTML bibliographic field exceeds length limit");
            }
            return MetadataHandler.safeText(raw);
        }

        Fields result() throws IOException {
            if (!seenBody) throw new IOException("XHTML body missing");
            final String authorText = authors.isEmpty() ? null
                    : String.join(", ", authors) + (moreAuthors ? ", …" : "");
            return new Fields(title, authorText, language, null, null, null);
        }
    }

    /** Parse only paths inside metadata; never read body text into bibliographic fields. */
    private static final class MetadataHandler extends DefaultHandler {
        final String root;
        final String type;
        final ArrayDeque<String> path = new ArrayDeque<>();
        final StringBuilder captured = new StringBuilder();
        final List<String> authorNames = new ArrayList<>();
        String capturePath;
        String title;
        String language;
        String publisher;
        String date;
        String isbn;
        boolean ambiguousIsbn;
        boolean explicitIsbnScheme;
        String first;
        String middle;
        String last;
        String nickname;
        boolean moreAuthors;

        MetadataHandler(final String root, final String type) {
            this.root = root;
            this.type = type;
        }

        @Override public void startElement(final String uri, final String local,
                                           final String qname, final Attributes attrs)
                throws SAXException {
            if (path.size() >= 16) throw new SAXException("Bibliography nesting limit");
            final String element = tag(local, qname);
            if (path.isEmpty() && !root.equals(element)) {
                throw new SAXException("Unexpected bibliography document root");
            }
            path.addLast(element);
            final String full = String.join("/", path);
            if (capturePath == null && fieldFor(full) != null) {
                capturePath = full;
                captured.setLength(0);
                String scheme = attrs.getValue("http://www.idpf.org/2007/opf", "scheme");
                if (scheme == null) scheme = attrs.getValue("opf:scheme");
                explicitIsbnScheme = "isbn".equalsIgnoreCase(scheme);
            }
        }

        @Override public void characters(final char[] chars, final int start, final int length)
                throws SAXException {
            if (capturePath == null) return;
            if (length > MAX_VALUE_CHARS - captured.length()) {
                throw new SAXException("Bibliographic field exceeds length limit");
            }
            captured.append(chars, start, length);
        }

        @Override public void endElement(final String uri, final String local,
                                         final String qname) throws SAXException {
            final String full = String.join("/", path);
            if (full.equals(capturePath)) {
                final String value = safeText(captured.toString());
                final String field = fieldFor(full);
                if (value != null) {
                    switch (field) {
                        case "title": if (title == null) title = value; break;
                        case "language": if (language == null) language = value; break;
                        case "publisher": if (publisher == null) publisher = value; break;
                        case "date": if (date == null) date = value; break;
                        case "isbn": addIsbn(captured.toString(),
                                "fb2".equals(type) || explicitIsbnScheme); break;
                        case "creator": addAuthor(value); break;
                        case "first": first = value; break;
                        case "middle": middle = value; break;
                        case "last": last = value; break;
                        case "nickname": nickname = value; break;
                        default: break;
                    }
                }
                capturePath = null;
                explicitIsbnScheme = false;
                captured.setLength(0);
            }
            if ("fb2".equals(type) && "FictionBook/description/title-info/author".equals(full)) {
                final String name = joinNames(first, middle, last);
                if (name != null) addAuthor(name);
                else if (nickname != null) addAuthor(nickname);
                first = middle = last = nickname = null;
            }
            path.removeLast();
        }

        private String fieldFor(final String full) {
            final String stem;
            switch (type) {
                case "fb2":
                    stem = "FictionBook/description/title-info/";
                    if (full.equals(stem + "book-title")) return "title";
                    if (full.equals(stem + "lang")) return "language";
                    if (full.equals("FictionBook/description/publish-info/publisher")) return "publisher";
                    if (full.equals("FictionBook/description/publish-info/year")) return "date";
                    if (full.equals("FictionBook/description/publish-info/isbn")) return "isbn";
                    if (full.equals(stem + "author/first-name")) return "first";
                    if (full.equals(stem + "author/middle-name")) return "middle";
                    if (full.equals(stem + "author/last-name")) return "last";
                    if (full.equals(stem + "author/nickname")) return "nickname";
                    break;
                case "epub":
                    stem = "package/metadata/";
                    if (full.equals(stem + "title")) return "title";
                    if (full.equals(stem + "creator")) return "creator";
                    if (full.equals(stem + "language")) return "language";
                    if (full.equals(stem + "publisher")) return "publisher";
                    if (full.equals(stem + "date")) return "date";
                    if (full.equals(stem + "identifier")) return "isbn";
                    break;
                case "docx":
                    stem = "coreProperties/";
                    if (full.equals(stem + "title")) return "title";
                    if (full.equals(stem + "creator")) return "creator";
                    if (full.equals(stem + "language")) return "language";
                    if (full.equals(stem + "lastModifiedBy")) return null; // Not an author.
                    if (full.equals(stem + "created")) return "date";
                    break;
                default: break;
            }
            return null;
        }

        private void addAuthor(final String value) {
            if (authorNames.size() < 3) authorNames.add(value);
            else moreAuthors = true;
        }

        private void addIsbn(final String source, final boolean explicit) {
            final String candidate = normalizeDeclaredIsbn(source, explicit);
            if (candidate == null || ambiguousIsbn) return;
            if (isbn == null) isbn = candidate;
            else if (!isbn.equals(candidate)) {
                ambiguousIsbn = true;
                isbn = null;
            }
        }

        private Fields result() {
            final String authors = authorNames.isEmpty() ? null
                    : String.join(", ", authorNames) + (moreAuthors ? ", …" : "");
            return new Fields(title, authors, language, publisher, date,
                    ambiguousIsbn ? null : isbn);
        }

        private static String joinNames(final String a, final String b, final String c) {
            final List<String> pieces = new ArrayList<>();
            if (a != null) pieces.add(a);
            if (b != null) pieces.add(b);
            if (c != null) pieces.add(c);
            return pieces.isEmpty() ? null : String.join(" ", pieces);
        }

        private static String safeText(final String source) {
            final StringBuilder clean = new StringBuilder();
            for (int i = 0; i < source.length(); i++) {
                final char ch = source.charAt(i);
                if (Character.getType(ch) == Character.FORMAT) continue;
                clean.append(Character.isISOControl(ch) ? ' ' : ch);
            }
            final String result = clean.toString().replaceAll("\\s+", " ").trim();
            return result.isEmpty() ? null : result;
        }
    }
}
