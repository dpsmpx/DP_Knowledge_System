/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;

/** Bounded, offline-only book-to-citable-paragraph extraction. No WebView or network. */
public final class KnowledgeBookText {
    public static final long MAX_SOURCE_BYTES = 32L * 1024 * 1024;
    private static final int MAX_ENTRY_BYTES = 4 * 1024 * 1024;
    private static final long MAX_ZIP_UNCOMPRESSED = 64L * 1024 * 1024;
    private static final int MAX_TEXT_CHARS = 2_000_000;
    private static final int MAX_SECTION_CHARS = 240;
    private static final int MAX_PASSAGES = 10_000;
    private static final int MAX_ZIP_ENTRIES = 2_000;

    public static final class Passage {
        public final String section;
        public final int number;
        public final String text;
        public final String unit;

        Passage(final String section, final int number, final String text) {
            this(section, number, text, "абзац");
        }

        Passage(final String section, final int number, final String text, final String unit) {
            this.section = section;
            this.number = number;
            this.text = text;
            this.unit = unit;
        }

        public String citation(final String bookName) {
            return bookName + " — " + section + ", " + unit + " " + number;
        }
    }

    public static final class Result {
        public final List<Passage> passages;

        public static final class SearchSummary {
            public final List<Passage> hits;
            public final int totalMatches;

            private SearchSummary(final List<Passage> shown, final int total) {
                hits = Collections.unmodifiableList(new ArrayList<>(shown));
                totalMatches = total;
            }

            public boolean truncated() { return totalMatches > hits.size(); }
        }

        Result(final List<Passage> items) {
            passages = Collections.unmodifiableList(new ArrayList<>(items));
        }

        /** Literal case-insensitive matching, never an ungrounded AI answer. */
        public List<Passage> search(final String query, final int limit) {
            return searchWithCount(query, limit).hits;
        }

        /** Count all matches even when the UI can only show its first bounded page. */
        public SearchSummary searchWithCount(final String query, final int limit) {
            return searchPage(query, 0, limit);
        }

        /** Stable, bounded page of literal matches; a page never changes citation order. */
        public SearchSummary searchPage(final String query, final int pageIndex,
                                        final int pageSize) {
            final String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            if (needle.isEmpty() || pageIndex < 0 || pageSize <= 0) {
                return new SearchSummary(Collections.emptyList(), 0);
            }
            final long first = (long) pageIndex * pageSize;
            final long end = first + pageSize;
            final List<Passage> results = new ArrayList<>();
            int total = 0;
            for (final Passage part : passages) {
                if (part.text.toLowerCase(Locale.ROOT).contains(needle)) {
                    if (total >= first && total < end) results.add(part);
                    total++;
                }
            }
            return new SearchSummary(results, total);
        }
    }

    private KnowledgeBookText() { }

    public static boolean supported(final String extension) {
        return "txt".equals(extension) || "md".equals(extension)
                || "markdown".equals(extension) || "fb2".equals(extension)
                || "epub".equals(extension) || "docx".equals(extension)
                || "pdf".equals(extension);
    }

    public static Result extract(final File source, final String extension) throws IOException {
        if (!supported(extension) || !source.isFile() || source.length() > MAX_SOURCE_BYTES) {
            throw new IOException("Unsupported or oversized book");
        }
        final Collector items = new Collector();
        switch (extension) {
            case "txt":
            case "md":
            case "markdown":
                readPlain(source, items);
                break;
            case "fb2":
                try (InputStream in = new FileInputStream(source)) {
                    parseXml(in, new ParagraphHandler(items, "fb2", "Текст"));
                }
                break;
            case "docx":
                try (ZipFile zip = safeZip(source)) {
                    final ZipEntry body = required(zip, "word/document.xml");
                    parseXml(new ByteArrayInputStream(readEntry(zip, body, MAX_ENTRY_BYTES)),
                            new ParagraphHandler(items, "docx", "Документ"));
                }
                break;
            case "epub":
                readEpub(source, items);
                break;
            default: throw new IOException("Unsupported book format");
        }
        if (items.passages.isEmpty()) throw new IOException("No readable text in book");
        return new Result(items.passages);
    }

    private static void readPlain(final File source, final Collector out) throws IOException {
        final byte[] bytes;
        try (InputStream in = new FileInputStream(source)) {
            bytes = bounded(in, MAX_ENTRY_BYTES);
        }
        final String value;
        try {
            value = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("Text book is not UTF-8", invalid);
        }
        String section = "Текст";
        int number = 0;
        for (final String line : value.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            final String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("#") && trimmed.matches("^#{1,6}\\s+.*")) {
                section = trimmed.replaceFirst("^#{1,6}\\s+", "");
                if (section.length() > MAX_SECTION_CHARS) {
                    throw new IOException("Book heading exceeds length limit");
                }
                number = 0;
            } else {
                out.add(section, ++number, trimmed);
            }
        }
    }

    private static void readEpub(final File source, final Collector out) throws IOException {
        try (ZipFile zip = safeZip(source)) {
            final RootFile root = new RootFile();
            parseXml(new ByteArrayInputStream(readEntry(zip,
                    required(zip, "META-INF/container.xml"), 256_000)), root);
            if (root.path == null) throw new IOException("EPUB rootfile missing");
            final Manifest manifest = new Manifest();
            parseXml(new ByteArrayInputStream(readEntry(zip, required(zip, root.path),
                    MAX_ENTRY_BYTES)), manifest);
            if (manifest.spine.isEmpty()) throw new IOException("EPUB spine missing");
            final Map<String, String> titles = epubTocTitles(zip, root.path, manifest);
            int chapter = 0;
            for (final String id : manifest.spine) {
                final Item entry = manifest.items.get(id);
                if (entry == null) throw new IOException("Unresolved EPUB spine item");
                if (!"application/xhtml+xml".equals(entry.type)) continue;
                final String path = resolve(root.path, entry.href);
                final ZipEntry chapterFile = required(zip, path);
                final String fallback = "Глава " + (++chapter);
                final String heading = titles.getOrDefault(path, fallback);
                parseXml(new ByteArrayInputStream(readEntry(zip, chapterFile, MAX_ENTRY_BYTES)),
                        new ParagraphHandler(out, "xhtml", heading));
            }
        }
    }

    /** Only unambiguous, whole-XHTML-file publisher labels can name cited passages. */
    private static Map<String, String> epubTocTitles(final ZipFile zip, final String packagePath,
                                                      final Manifest manifest) {
        String navHref = null;
        for (final Item item : manifest.items.values()) {
            if (item.nav && "application/xhtml+xml".equals(item.type)) {
                navHref = item.href;
                break;
            }
        }
        if (navHref != null) {
            final Map<String, String> labels = readToc(zip, packagePath, navHref, true);
            if (!labels.isEmpty()) return labels;
        }
        final Item ncx = manifest.items.get(manifest.tocId);
        if (ncx != null && "application/x-dtbncx+xml".equals(ncx.type)) {
            return readToc(zip, packagePath, ncx.href, false);
        }
        return Collections.emptyMap();
    }

    /** Optional navigation must never prevent safe extraction of otherwise readable text. */
    private static Map<String, String> readToc(final ZipFile zip, final String packagePath,
                                                final String href, final boolean epub3) {
        try {
            final String path = resolve(packagePath, href);
            final TocLabels labels = new TocLabels(path);
            parseXml(new ByteArrayInputStream(readEntry(zip, required(zip, path), MAX_ENTRY_BYTES)),
                    epub3 ? new Epub3Nav(labels) : new Epub2Ncx(labels));
            return labels.unique;
        } catch (IOException invalidNavigation) {
            return Collections.emptyMap();
        }
    }

    /** Shared with bounded bibliographic metadata parsing; never open ZIPs unchecked. */
    static ZipFile safeZip(final File file) throws IOException {
        final ZipFile zip = new ZipFile(file);
        try {
            final Enumeration<? extends ZipEntry> entries = zip.entries();
            final Set<String> visited = new HashSet<>();
            int count = 0;
            long total = 0;
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                final String name = entry.getName();
                if (++count > MAX_ZIP_ENTRIES || !validZipPath(name)
                        || !visited.add(name) || entry.getSize() < 0) {
                    throw new IOException("Unsafe EPUB/DOCX ZIP structure");
                }
                total += entry.getSize();
                if (total > MAX_ZIP_UNCOMPRESSED) throw new IOException("Expanded book too large");
            }
            return zip;
        } catch (IOException | RuntimeException failed) {
            zip.close();
            throw failed;
        }
    }

    private static boolean validZipPath(final String path) {
        if (path == null || path.isEmpty() || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) return false;
        for (int i = 0; i < path.length(); i++) {
            final char c = path.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) {
                return false;
            }
        }
        for (final String segment : path.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) return false;
            if (segment.isEmpty() && !path.endsWith("/")) return false;
        }
        return true;
    }

    private static String resolve(final String packagePath, final String href) throws IOException {
        try {
            final URI uri = new URI(href);
            if (uri.getScheme() != null || uri.getAuthority() != null
                    || uri.getPath() == null || uri.getPath().startsWith("/")) {
                throw new IOException("External EPUB reference");
            }
            final String dir = packagePath.contains("/")
                    ? packagePath.substring(0, packagePath.lastIndexOf('/') + 1) : "";
            final ArrayDeque<String> path = new ArrayDeque<>();
            for (final String part : (dir + uri.getPath()).split("/")) {
                if (part.equals("..")) {
                    if (path.isEmpty()) throw new IOException("EPUB path escapes archive");
                    path.removeLast();
                } else if (!part.isEmpty() && !part.equals(".")) {
                    path.add(part);
                }
            }
            final StringBuilder resolved = new StringBuilder();
            for (final String part : path) {
                if (resolved.length() != 0) resolved.append('/');
                resolved.append(part);
            }
            final String result = resolved.toString();
            if (!validZipPath(result)) throw new IOException("Unsafe EPUB reference");
            return result;
        } catch (java.net.URISyntaxException invalid) {
            throw new IOException("Invalid EPUB reference", invalid);
        }
    }

    static ZipEntry required(final ZipFile zip, final String path) throws IOException {
        if (!validZipPath(path)) throw new IOException("Unsafe book path");
        final ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.isDirectory()) throw new IOException("Missing book part: " + path);
        return entry;
    }

    static byte[] readEntry(final ZipFile zip, final ZipEntry entry, final int limit)
            throws IOException {
        if (entry.getSize() > limit) throw new IOException("Book section is too large");
        try (InputStream in = zip.getInputStream(entry)) {
            return bounded(in, limit);
        }
    }

    private static byte[] bounded(final InputStream source, final int limit) throws IOException {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        final byte[] chunk = new byte[8192];
        int read;
        while ((read = source.read(chunk)) != -1) {
            if (Thread.currentThread().isInterrupted() || buffer.size() > limit - read) {
                throw new IOException("Book size limit or cancelled");
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    /** Hardened SAX parser: no DTD, external entities, network or file entity loading. */
    static void parseXml(final InputStream input, final DefaultHandler handler)
            throws IOException {
        try {
            final SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            final XMLReader parser = factory.newSAXParser().getXMLReader();
            parser.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            parser.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            parser.setContentHandler(handler);
            parser.parse(new InputSource(input));
        } catch (Exception invalid) {
            throw new IOException("Invalid or unsafe book XML", invalid);
        }
    }

    private static String tag(final String local, final String qname) {
        if (local != null && !local.isEmpty()) return local;
        final int colon = qname.lastIndexOf(':');
        return qname.substring(colon + 1);
    }

    private static final class Collector {
        final List<Passage> passages = new ArrayList<>();
        int chars;

        void add(final String section, final int number, final String text) throws IOException {
            if (text.isEmpty()) return;
            chars += text.length();
            if (chars > MAX_TEXT_CHARS || passages.size() >= MAX_PASSAGES) {
                throw new IOException("Book text exceeds analysis limit");
            }
            passages.add(new Passage(section, number, text));
        }
    }

    private static final class RootFile extends DefaultHandler {
        String path;

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) {
            if ("rootfile".equals(tag(local, name)) && path == null) {
                path = attrs.getValue("full-path");
            }
        }
    }

    private static final class Item {
        final String href;
        final String type;
        final boolean nav;

        Item(final String href, final String type, final String properties) {
            this.href = href;
            this.type = type;
            this.nav = properties != null
                    && (" " + properties.trim().replaceAll("\\s+", " ") + " ").contains(" nav ");
        }
    }

    private static final class Manifest extends DefaultHandler {
        final Map<String, Item> items = new HashMap<>();
        final List<String> spine = new ArrayList<>();
        String tocId;

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            if ("item".equals(element)) {
                final String id = attrs.getValue("id");
                final String href = attrs.getValue("href");
                if (id == null || href == null || items.put(id,
                        new Item(href, attrs.getValue("media-type"),
                                attrs.getValue("properties"))) != null) {
                    throw new SAXException("Duplicate or invalid manifest entry");
                }
            } else if ("spine".equals(element)) {
                tocId = attrs.getValue("toc");
            } else if ("itemref".equals(element)) {
                final String id = attrs.getValue("idref");
                if (id == null || spine.size() >= MAX_ZIP_ENTRIES) {
                    throw new SAXException("Invalid spine");
                }
                spine.add(id);
            }
        }
    }

    /** Keeps only a unique file-level link, not anchor targets or ambiguous subchapters. */
    private static final class TocLabels {
        final String tocPath;
        final Map<String, String> unique = new HashMap<>();
        final Set<String> ambiguous = new HashSet<>();
        int count;

        TocLabels(final String tocPath) { this.tocPath = tocPath; }

        void add(final String href, final String text) throws SAXException {
            if (++count > MAX_ZIP_ENTRIES) throw new SAXException("Too many navigation links");
            if (href == null || text == null) return;
            final String title = text.trim().replaceAll("\\s+", " ");
            if (title.isEmpty() || title.length() > MAX_SECTION_CHARS) return;
            try {
                final URI uri = new URI(href);
                // Fragment links may point to the middle of a file; naming the entire
                // file after such a target would make earlier citations misleading.
                if (uri.getFragment() != null || uri.getRawQuery() != null
                        || uri.getScheme() != null || uri.getAuthority() != null
                        || uri.getPath() == null || uri.getPath().isEmpty()) return;
                final String path = resolve(tocPath, href);
                if (!ambiguous.contains(path)) {
                    if (unique.containsKey(path)) {
                        unique.remove(path);
                        ambiguous.add(path);
                    } else {
                        unique.put(path, title);
                    }
                }
            } catch (IOException | java.net.URISyntaxException invalid) {
                // An external, broken or escaping TOC link never becomes a source label.
            }
        }
    }

    private static final class Epub3Nav extends DefaultHandler {
        final TocLabels labels;
        final StringBuilder text = new StringBuilder();
        String href;
        int depth;
        int navDepth;
        int linkDepth;
        boolean rootSeen;

        Epub3Nav(final TocLabels labels) { this.labels = labels; }

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            if (!rootSeen) {
                rootSeen = true;
                if (!"html".equals(element)) throw new SAXException("Wrong EPUB navigation root");
            }
            depth++;
            if (navDepth == 0 && "nav".equals(element)) {
                final String type = attrs.getValue("http://www.idpf.org/2007/ops", "type");
                final String fallback = attrs.getValue("epub:type");
                if ("toc".equals(type) || "toc".equals(fallback)) navDepth = depth;
            } else if (navDepth > 0 && linkDepth == 0 && "a".equals(element)) {
                linkDepth = depth;
                href = attrs.getValue("href");
                text.setLength(0);
            }
        }

        @Override public void characters(final char[] ch, final int start, final int length)
                throws SAXException {
            if (linkDepth > 0) {
                if (text.length() > MAX_SECTION_CHARS - length) {
                    throw new SAXException("Oversized EPUB navigation label");
                }
                text.append(ch, start, length);
            }
        }

        @Override public void endElement(final String uri, final String local,
                                         final String name) throws SAXException {
            if (linkDepth == depth && "a".equals(tag(local, name))) {
                labels.add(href, text.toString());
                linkDepth = 0;
            }
            if (navDepth == depth && "nav".equals(tag(local, name))) navDepth = 0;
            depth--;
        }
    }

    private static final class Epub2Ncx extends DefaultHandler {
        final TocLabels labels;
        final ArrayDeque<NcxPoint> points = new ArrayDeque<>();
        int depth;
        int labelDepth;
        boolean rootSeen;

        Epub2Ncx(final TocLabels labels) { this.labels = labels; }

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            if (!rootSeen) {
                rootSeen = true;
                if (!"ncx".equals(element)) throw new SAXException("Wrong EPUB NCX root");
            }
            depth++;
            if ("navPoint".equals(element)) {
                if (points.size() >= MAX_ZIP_ENTRIES) throw new SAXException("Deep EPUB NCX");
                points.push(new NcxPoint());
            } else if (!points.isEmpty() && "content".equals(element)) {
                points.peek().href = attrs.getValue("src");
            } else if (!points.isEmpty() && "text".equals(element) && labelDepth == 0) {
                labelDepth = depth;
            }
        }

        @Override public void characters(final char[] ch, final int start, final int length)
                throws SAXException {
            if (labelDepth > 0 && !points.isEmpty()) {
                final StringBuilder label = points.peek().label;
                if (label.length() > MAX_SECTION_CHARS - length) {
                    throw new SAXException("Oversized EPUB NCX label");
                }
                label.append(ch, start, length);
            }
        }

        @Override public void endElement(final String uri, final String local,
                                         final String name) throws SAXException {
            final String element = tag(local, name);
            if ("text".equals(element) && labelDepth == depth) labelDepth = 0;
            if ("navPoint".equals(element) && !points.isEmpty()) {
                final NcxPoint point = points.pop();
                labels.add(point.href, point.label.toString());
            }
            depth--;
        }
    }

    private static final class NcxPoint {
        String href;
        final StringBuilder label = new StringBuilder();
    }

    private static final class ParagraphHandler extends DefaultHandler {
        final Collector collector;
        final String type;
        String section;
        int number;
        String capturing;
        final StringBuilder text = new StringBuilder();
        int ignored;
        boolean rootSeen;
        boolean fbBody;
        boolean fbTitle;

        ParagraphHandler(final Collector collector, final String type, final String section) {
            this.collector = collector;
            this.type = type;
            this.section = section;
        }

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            if (!rootSeen) {
                rootSeen = true;
                if (("fb2".equals(type) && !"FictionBook".equals(element))
                        || ("docx".equals(type) && !"document".equals(element))
                        || ("xhtml".equals(type) && !"html".equals(element))) {
                    throw new SAXException("Wrong book document root");
                }
            }
            if ("fb2".equals(type)) {
                if ("body".equals(element) && attrs.getValue("name") == null) fbBody = true;
                if (!fbBody) return;
                if ("title".equals(element)) fbTitle = true;
            }
            if ("script".equals(element) || "style".equals(element)) ignored++;
            final boolean block = "docx".equals(type) ? "p".equals(element)
                    : "p".equals(element) || "v".equals(element) || "li".equals(element)
                    || "subtitle".equals(element) || "h1".equals(element)
                    || "h2".equals(element) || "h3".equals(element);
            if (block && capturing == null) {
                capturing = element;
                text.setLength(0);
            } else if ("tab".equals(element) || "br".equals(element)) {
                if (capturing != null) text.append(' ');
            }
        }

        @Override public void characters(final char[] ch, final int start, final int length)
                throws SAXException {
            if (capturing != null && ignored == 0) {
                if (text.length() > MAX_TEXT_CHARS - length) {
                    throw new SAXException("Oversized book paragraph");
                }
                text.append(ch, start, length);
            }
        }

        @Override public void endElement(final String uri, final String local,
                                         final String name) throws SAXException {
            final String element = tag(local, name);
            if (capturing != null && capturing.equals(element)) {
                final String value = text.toString().trim().replaceAll("\\s+", " ");
                if (!value.isEmpty()) {
                    if ("subtitle".equals(element) || element.matches("h[1-3]")
                            || ("fb2".equals(type) && fbTitle)) {
                        if (value.length() > MAX_SECTION_CHARS) {
                            throw new SAXException("Book heading exceeds length limit");
                        }
                        section = value;
                        number = 0;
                    } else {
                        try { collector.add(section, ++number, value); }
                        catch (IOException limit) { throw new SAXException(limit); }
                    }
                }
                capturing = null;
                text.setLength(0);
            }
            if (("script".equals(element) || "style".equals(element)) && ignored > 0) ignored--;
            if ("fb2".equals(type) && "title".equals(element)) fbTitle = false;
            if ("fb2".equals(type) && "body".equals(element)) fbBody = false;
        }
    }
}
