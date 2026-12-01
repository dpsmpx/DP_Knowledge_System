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
    private static final int MAX_PREFORMATTED_CHARS = 20_000;
    private static final int MAX_SECTION_CHARS = 240;
    private static final int MAX_PASSAGES = 10_000;
    private static final int MAX_ZIP_ENTRIES = 2_000;
    private static final int MAX_EPUB_CONTAINER_DEPTH = 128;
    private static final String XHTML_NAMESPACE = "http://www.w3.org/1999/xhtml";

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
        /** Publisher-provided EPUB links resolved to actual extracted passages, not page numbers. */
        public final List<NavigationEntry> toc;
        /** Publisher TOC links examined, including those omitted as unverifiable. */
        public final int tocDeclaredEntries;
        /** Verified EPUB publisher page markers (not inferred physical or rendered pages). */
        public final List<PageEntry> publisherPages;
        /** All publisher page-list links declared, including unresolved targets. */
        public final int pageDeclaredEntries;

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
            this(items, Collections.emptyList(), 0);
        }

        Result(final List<Passage> items, final List<NavigationEntry> navigation) {
            this(items, navigation, navigation.size());
        }

        Result(final List<Passage> items, final List<NavigationEntry> navigation,
               final int declaredEntries) {
            this(items, navigation, declaredEntries, Collections.emptyList(), 0);
        }

        Result(final List<Passage> items, final List<NavigationEntry> navigation,
               final int declaredEntries, final List<PageEntry> pageMarkers,
               final int declaredPages) {
            passages = Collections.unmodifiableList(new ArrayList<>(items));
            toc = Collections.unmodifiableList(new ArrayList<>(navigation));
            tocDeclaredEntries = Math.max(declaredEntries, navigation.size());
            publisherPages = Collections.unmodifiableList(new ArrayList<>(pageMarkers));
            pageDeclaredEntries = Math.max(declaredPages, pageMarkers.size());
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

    public static final class NavigationEntry {
        public final String title;
        public final int level;
        public final int firstPassageIndex;
        public final boolean anchor;

        private NavigationEntry(final String title, final int level, final int index,
                                final boolean anchor) {
            this.title = title;
            this.level = level;
            firstPassageIndex = index;
            this.anchor = anchor;
        }
    }

    /** A publisher-declared label pointing to an actual extracted passage, not a page count. */
    public static final class PageEntry {
        public final String label;
        public final int firstPassageIndex;

        private PageEntry(final String label, final int index) {
            this.label = label;
            firstPassageIndex = index;
        }
    }

    private KnowledgeBookText() { }

    public static boolean supported(final String extension) {
        return "txt".equals(extension) || "md".equals(extension)
                || "markdown".equals(extension) || "fb2".equals(extension)
                || "epub".equals(extension) || "docx".equals(extension)
                || "pdf".equals(extension) || "xhtml".equals(extension);
    }

    public static Result extract(final File source, final String extension) throws IOException {
        if (!supported(extension) || !source.isFile() || source.length() > MAX_SOURCE_BYTES) {
            throw new IOException("Unsupported or oversized book");
        }
        final Collector items = new Collector();
        final List<NavigationEntry> navigation = new ArrayList<>();
        final List<PageEntry> pages = new ArrayList<>();
        final int[] declaredPages = {0};
        int declaredTocEntries = 0;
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
            case "xhtml":
                // Strict XHTML only. Generic HTML5 is not reliably parseable as XML.
                try (InputStream in = new FileInputStream(source)) {
                    parseXml(in, new ParagraphHandler(items, "standalone-xhtml",
                            "Документ", "document.xhtml"));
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
                declaredTocEntries = readEpub(source, items, navigation, pages, declaredPages);
                break;
            default: throw new IOException("Unsupported book format");
        }
        if (items.passages.isEmpty()) throw new IOException("No readable text in book");
        return new Result(items.passages, navigation, declaredTocEntries, pages,
                declaredPages[0]);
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

    private static int readEpub(final File source, final Collector out,
                                final List<NavigationEntry> navigation,
                                final List<PageEntry> pages, final int[] declaredPages)
            throws IOException {
        try (ZipFile zip = safeZip(source)) {
            final RootFile root = new RootFile();
            parseXml(new ByteArrayInputStream(readEntry(zip,
                    required(zip, "META-INF/container.xml"), 256_000)), root);
            if (root.path == null) throw new IOException("EPUB rootfile missing");
            final Manifest manifest = new Manifest();
            parseXml(new ByteArrayInputStream(readEntry(zip, required(zip, root.path),
                    MAX_ENTRY_BYTES)), manifest);
            if (manifest.spine.isEmpty()) throw new IOException("EPUB spine missing");
            final TocLabels toc = epubToc(zip, root.path, manifest);
            final Map<String, int[]> fileRanges = new HashMap<>();
            final Set<String> repeatedFiles = new HashSet<>();
            int chapter = 0;
            for (final String id : manifest.spine) {
                final Item entry = manifest.items.get(id);
                if (entry == null) throw new IOException("Unresolved EPUB spine item");
                if (!"application/xhtml+xml".equals(entry.type)) continue;
                final String path = resolve(root.path, entry.href);
                final ZipEntry chapterFile = required(zip, path);
                final String fallback = "Глава " + (++chapter);
                final String heading = toc.unique.getOrDefault(path, fallback);
                final int start = out.passages.size();
                parseXml(new ByteArrayInputStream(readEntry(zip, chapterFile, MAX_ENTRY_BYTES)),
                        new ParagraphHandler(out, "xhtml", heading, path));
                if (fileRanges.containsKey(path)) repeatedFiles.add(path);
                else if (out.passages.size() > start) {
                    fileRanges.put(path, new int[]{start, out.passages.size()});
                }
            }
            navigation.addAll(toc.resolve(out, fileRanges, repeatedFiles));
            pages.addAll(toc.pages.resolve(out, fileRanges, repeatedFiles));
            declaredPages[0] = toc.pages.count;
            return toc.count;
        }
    }

    /** Only unambiguous, whole-XHTML-file publisher labels can name cited passages. */
    private static TocLabels epubToc(final ZipFile zip, final String packagePath,
                                    final Manifest manifest) {
        String navHref = null;
        TocLabels epub3 = null;
        TocLabels unusableNav = null;
        boolean ambiguousNav = false;
        for (final Item item : manifest.items.values()) {
            if (item.nav && "application/xhtml+xml".equals(item.type)) {
                if (navHref != null) {
                    ambiguousNav = true;
                    break;
                }
                navHref = item.href;
            }
        }
        // OPF requires one navigation document: never choose an arbitrary HashMap winner.
        if (ambiguousNav) navHref = null;
        final Item ncx = manifest.items.get(manifest.tocId);
        final TocLabels ncxLabels = ncx != null
                && "application/x-dtbncx+xml".equals(ncx.type)
                ? readToc(zip, packagePath, ncx.href, false) : null;
        if (navHref != null) {
            epub3 = readToc(zip, packagePath, navHref, true);
            if (!epub3.links.isEmpty() || !epub3.unique.isEmpty()) {
                // An EPUB 3 TOC can coexist with page markers only in a legacy NCX.
                if (epub3.pages.count == 0 && ncxLabels != null) {
                    epub3.pages = ncxLabels.pages;
                }
                return epub3;
            }
            if (epub3.count > 0) unusableNav = epub3;
        }
        if (ncxLabels != null) {
            // EPUB 3 page-list remains authoritative even when EPUB 2 NCX supplies TOC.
            if (epub3 != null && epub3.pages.count > 0) ncxLabels.pages = epub3.pages;
            if (ncxLabels.count > 0 || unusableNav == null) return ncxLabels;
        }
        return unusableNav != null ? unusableNav
                : epub3 == null ? new TocLabels("") : epub3;
    }

    /** Optional navigation must never prevent safe extraction of otherwise readable text. */
    private static TocLabels readToc(final ZipFile zip, final String packagePath,
                                     final String href, final boolean epub3) {
        try {
            final String path = resolve(packagePath, href);
            final TocLabels labels = new TocLabels(path);
            parseXml(new ByteArrayInputStream(readEntry(zip, required(zip, path), MAX_ENTRY_BYTES)),
                    epub3 ? new Epub3Nav(labels) : new Epub2Ncx(labels));
            return labels;
        } catch (IOException invalidNavigation) {
            return new TocLabels("");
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
        final Map<String, AnchorRef> anchors = new HashMap<>();
        final Set<String> ambiguousAnchors = new HashSet<>();
        final Set<String> seenAnchorIds = new HashSet<>();
        boolean anchorBudgetExceeded;
        int chars;

        void add(final String section, final int number, final String text) throws IOException {
            add(section, number, text, "абзац");
        }

        void add(final String section, final int number, final String text,
                 final String unit) throws IOException {
            if (text.isEmpty()) return;
            chars += text.length();
            if (chars > MAX_TEXT_CHARS || passages.size() >= MAX_PASSAGES) {
                throw new IOException("Book text exceeds analysis limit");
            }
            passages.add(new Passage(section, number, text, unit));
        }

        /** Count XHTML IDs independently of readable passages: even an empty duplicate is unsafe. */
        void noteAnchorId(final String path, final String id) {
            if (path == null || id == null || id.isEmpty()
                    || id.length() > MAX_SECTION_CHARS) return;
            if (anchorBudgetExceeded) return;
            final String key = path + '\0' + id;
            if (!seenAnchorIds.add(key)) {
                anchors.remove(key);
                ambiguousAnchors.add(key);
            }
            if (seenAnchorIds.size() > MAX_PASSAGES) {
                // Keep book text available, but suppress all unbounded anchor navigation.
                anchorBudgetExceeded = true;
                anchors.clear();
                seenAnchorIds.clear();
                ambiguousAnchors.clear();
            }
        }

        void markAnchor(final String path, final String id, final int index,
                        final String expectedSection) {
            if (path == null || id == null || anchorBudgetExceeded) return;
            final String key = path + '\0' + id;
            if (seenAnchorIds.contains(key) && !ambiguousAnchors.contains(key)
                    && !anchors.containsKey(key) && anchors.size() < MAX_PASSAGES) {
                anchors.put(key, new AnchorRef(index, expectedSection));
            }
        }
    }

    private static final class AnchorRef {
        final int index;
        final String expectedSection;

        AnchorRef(final int index, final String section) {
            this.index = index;
            expectedSection = section;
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

    /** Optional publisher TOC: only resolvable, unambiguous references become navigation. */
    private static final class TocLabels {
        final String tocPath;
        final Map<String, String> unique = new HashMap<>();
        final Set<String> ambiguous = new HashSet<>();
        final List<RawTocLink> links = new ArrayList<>();
        PageLabels pages;
        int count;
        int sequence;

        TocLabels(final String tocPath) {
            this.tocPath = tocPath;
            pages = new PageLabels(tocPath);
        }

        int nextSequence() { return sequence++; }

        void add(final String href, final String text, final int level, final int order)
                throws SAXException {
            if (++count > MAX_ZIP_ENTRIES) throw new SAXException("Too many navigation links");
            if (href == null || text == null) return;
            final String title = text.trim().replaceAll("\\s+", " ");
            if (title.isEmpty() || title.length() > MAX_SECTION_CHARS || level > 12) return;
            try {
                final URI uri = new URI(href);
                if (uri.getRawQuery() != null || uri.getScheme() != null
                        || uri.getAuthority() != null
                        || uri.getPath() == null || uri.getPath().isEmpty()) return;
                final String fragment = uri.getFragment();
                if (fragment != null && (fragment.isEmpty()
                        || fragment.length() > MAX_SECTION_CHARS)) return;
                final String path = KnowledgeBookText.resolve(tocPath, href);
                links.add(new RawTocLink(title, path, fragment, level, order));
                if (fragment == null && !ambiguous.contains(path)) {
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

        List<NavigationEntry> resolve(final Collector source, final Map<String, int[]> ranges,
                                      final Set<String> repeatedFiles) {
            final Map<String, Integer> targets = new HashMap<>();
            for (final RawTocLink link : links) {
                targets.put(link.key(), targets.getOrDefault(link.key(), 0) + 1);
            }
            final List<RawTocLink> ordered = new ArrayList<>(links);
            ordered.sort((a, b) -> Integer.compare(a.order, b.order));
            final List<NavigationEntry> found = new ArrayList<>();
            for (final RawTocLink link : ordered) {
                final int[] range = ranges.get(link.path);
                if (range == null || repeatedFiles.contains(link.path)
                        || targets.get(link.key()) != 1) continue;
                int index = range[0];
                if (link.fragment != null) {
                    final AnchorRef marker = source.anchors.get(link.key());
                    if (marker == null) continue;
                    index = marker.index;
                    if (marker.expectedSection != null
                            && (index >= range[1]
                            || !marker.expectedSection.equals(source.passages.get(index).section)
                            || source.passages.get(index).number != 1)) continue;
                }
                if (index < range[0] || index >= range[1]) continue;
                found.add(new NavigationEntry(link.title, link.level, index,
                        link.fragment != null));
            }
            return found;
        }
    }

    /** Page-list markers are publisher claims, retained only at verified text anchors. */
    private static final class PageLabels {
        private static final int MAX_PAGE_LABEL_CHARS = 32;
        final String navigationPath;
        final List<RawTocLink> links = new ArrayList<>();
        int count;
        boolean ambiguous;

        PageLabels(final String navigationPath) { this.navigationPath = navigationPath; }

        void add(final String href, final String rawLabel) throws SAXException {
            if (++count > MAX_ZIP_ENTRIES) throw new SAXException("Too many EPUB page markers");
            if (href == null || rawLabel == null) return;
            final String label = rawLabel.trim().replaceAll("\\s+", " ");
            if (label.isEmpty() || label.length() > MAX_PAGE_LABEL_CHARS) return;
            for (int i = 0; i < label.length(); i++) {
                if (Character.isISOControl(label.charAt(i))
                        || Character.getType(label.charAt(i)) == Character.FORMAT) return;
            }
            try {
                final URI uri = new URI(href);
                if (uri.getRawQuery() != null || uri.getScheme() != null
                        || uri.getAuthority() != null || uri.getPath() == null
                        || uri.getPath().isEmpty() || uri.getFragment() == null
                        || uri.getFragment().isEmpty()
                        || uri.getFragment().length() > MAX_SECTION_CHARS) return;
                final String path = KnowledgeBookText.resolve(navigationPath, href);
                links.add(new RawTocLink(label, path, uri.getFragment(), 0, count));
            } catch (IOException | java.net.URISyntaxException invalid) {
                // Never interpret external, broken or escaping links as page coordinates.
            }
        }

        List<PageEntry> resolve(final Collector source, final Map<String, int[]> ranges,
                                final Set<String> repeatedFiles) {
            if (ambiguous || source.anchorBudgetExceeded) return Collections.emptyList();
            final Map<String, Integer> targets = new HashMap<>();
            for (final RawTocLink link : links) {
                targets.put(link.key(), targets.getOrDefault(link.key(), 0) + 1);
            }
            final List<PageEntry> found = new ArrayList<>();
            for (final RawTocLink link : links) {
                final int[] range = ranges.get(link.path);
                final AnchorRef marker = source.anchors.get(link.key());
                if (range == null || repeatedFiles.contains(link.path)
                        || targets.get(link.key()) != 1 || marker == null) continue;
                final int index = marker.index;
                if (index < range[0] || index >= range[1]
                        || (marker.expectedSection != null
                        && (!marker.expectedSection.equals(source.passages.get(index).section)
                        || source.passages.get(index).number != 1))) continue;
                found.add(new PageEntry(link.title, index));
            }
            return found;
        }
    }

    private static final class RawTocLink {
        final String title;
        final String path;
        final String fragment;
        final int level;
        final int order;

        RawTocLink(final String title, final String path, final String fragment,
                   final int level, final int order) {
            this.title = title;
            this.path = path;
            this.fragment = fragment;
            this.level = level;
            this.order = order;
        }

        String key() { return path + '\0' + (fragment == null ? "" : fragment); }
    }

    private static final class Epub3Nav extends DefaultHandler {
        final TocLabels labels;
        final StringBuilder text = new StringBuilder();
        String href;
        int depth;
        int navDepth;
        int linkDepth;
        int listDepth;
        boolean rootSeen;
        boolean pageNav;
        boolean pageListSeen;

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
                if ("toc".equals(type) || "toc".equals(fallback)) {
                    navDepth = depth;
                    pageNav = false;
                } else if ("page-list".equals(type) || "page-list".equals(fallback)) {
                    navDepth = depth;
                    pageNav = true;
                    if (pageListSeen) labels.pages.ambiguous = true;
                    pageListSeen = true;
                }
            } else if (navDepth > 0 && ("ol".equals(element) || "ul".equals(element))) {
                listDepth++;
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
                if (pageNav) labels.pages.add(href, text.toString());
                else labels.add(href, text.toString(), Math.max(0, listDepth - 1),
                        labels.nextSequence());
                linkDepth = 0;
            }
            if (navDepth > 0 && depth > navDepth
                    && ("ol".equals(tag(local, name)) || "ul".equals(tag(local, name)))) {
                listDepth--;
            }
            if (navDepth == depth && "nav".equals(tag(local, name))) {
                navDepth = 0;
                listDepth = 0;
                pageNav = false;
            }
            depth--;
        }
    }

    private static final class Epub2Ncx extends DefaultHandler {
        final TocLabels labels;
        final ArrayDeque<NcxPoint> points = new ArrayDeque<>();
        final StringBuilder pageLabel = new StringBuilder();
        int depth;
        int labelDepth;
        int pageListDepth;
        int pageTargetDepth;
        int pageTextDepth;
        boolean rootSeen;
        boolean pageListSeen;
        String pageHref;

        Epub2Ncx(final TocLabels labels) { this.labels = labels; }

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            if (!rootSeen) {
                rootSeen = true;
                if (!"ncx".equals(element)) throw new SAXException("Wrong EPUB NCX root");
            }
            depth++;
            if ("pageList".equals(element) && pageListDepth == 0) {
                pageListDepth = depth;
                if (pageListSeen) labels.pages.ambiguous = true;
                pageListSeen = true;
            } else if (pageListDepth > 0 && "pageTarget".equals(element)
                    && pageTargetDepth == 0) {
                pageTargetDepth = depth;
                pageHref = null;
                pageLabel.setLength(0);
            } else if (pageTargetDepth > 0 && "content".equals(element)) {
                pageHref = attrs.getValue("src");
            } else if (pageTargetDepth > 0 && "text".equals(element)
                    && pageTextDepth == 0) {
                pageTextDepth = depth;
            } else if ("navPoint".equals(element)) {
                if (points.size() >= MAX_ZIP_ENTRIES) throw new SAXException("Deep EPUB NCX");
                points.push(new NcxPoint(points.size(), labels.nextSequence()));
            } else if (!points.isEmpty() && "content".equals(element)) {
                points.peek().href = attrs.getValue("src");
            } else if (!points.isEmpty() && "text".equals(element) && labelDepth == 0) {
                labelDepth = depth;
            }
        }

        @Override public void characters(final char[] ch, final int start, final int length)
                throws SAXException {
            if (pageTextDepth > 0) {
                if (pageLabel.length() > MAX_SECTION_CHARS - length) {
                    throw new SAXException("Oversized EPUB page label");
                }
                pageLabel.append(ch, start, length);
            } else if (labelDepth > 0 && !points.isEmpty()) {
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
            if ("text".equals(element) && pageTextDepth == depth) pageTextDepth = 0;
            if ("pageTarget".equals(element) && pageTargetDepth == depth) {
                labels.pages.add(pageHref, pageLabel.toString());
                pageTargetDepth = 0;
            }
            if ("pageList".equals(element) && pageListDepth == depth) pageListDepth = 0;
            if ("navPoint".equals(element) && !points.isEmpty()) {
                final NcxPoint point = points.pop();
                labels.add(point.href, point.label.toString(), point.level, point.order);
            }
            depth--;
        }
    }

    private static final class NcxPoint {
        final int level;
        final int order;
        String href;
        final StringBuilder label = new StringBuilder();

        NcxPoint(final int level, final int order) {
            this.level = level;
            this.order = order;
        }
    }

    private static final class ParagraphHandler extends DefaultHandler {
        final Collector collector;
        final String type;
        final String xhtmlPath;
        String section;
        int number;
        String capturing;
        int capturingDepth;
        final StringBuilder text = new StringBuilder();
        final List<String> pendingAnchors = new ArrayList<>();
        final List<String> awaitingHeadingAnchors = new ArrayList<>();
        final ArrayDeque<ContainerAnchor> openContainers = new ArrayDeque<>();
        DetachedPagebreak detachedPagebreak;
        int xhtmlDepth;
        int xhtmlBodyDepth;
        int xhtmlTableDepth;
        int xhtmlRowDepth;
        int xhtmlFigureDepth;
        int xhtmlDefinitionListDepth;
        boolean figureCaptionSeen;
        int ignored;
        boolean rootSeen;
        boolean fbBody;
        boolean fbTitle;

        ParagraphHandler(final Collector collector, final String type, final String section) {
            this(collector, type, section, null);
        }

        ParagraphHandler(final Collector collector, final String type,
                         final String section, final String path) {
            this.collector = collector;
            this.type = type;
            this.section = section;
            xhtmlPath = path;
        }

        @Override public void startElement(final String uri, final String local,
                                           final String name, final Attributes attrs) throws SAXException {
            final String element = tag(local, name);
            String pagebreakForParagraph = null;
            if (!rootSeen) {
                rootSeen = true;
                if (("fb2".equals(type) && !"FictionBook".equals(element))
                        || ("docx".equals(type) && !"document".equals(element))
                        || (("xhtml".equals(type) || "standalone-xhtml".equals(type))
                        && !"html".equals(element))
                        || ("standalone-xhtml".equals(type)
                        && !XHTML_NAMESPACE.equals(uri))) {
                    throw new SAXException("Wrong book document root");
                }
            }
            if ("standalone-xhtml".equals(type)
                    && ("body".equals(element) || "p".equals(element)
                    || "li".equals(element) || element.matches("h[1-6]")
                    || "table".equals(element) || "caption".equals(element)
                    || "tr".equals(element) || "td".equals(element) || "th".equals(element)
                    || "figure".equals(element) || "figcaption".equals(element)
                    || "dl".equals(element) || "dt".equals(element) || "dd".equals(element)
                    || "pre".equals(element))
                    && !XHTML_NAMESPACE.equals(uri)) {
                throw new SAXException("Non-XHTML text structure");
            }
            if ("fb2".equals(type)) {
                if ("body".equals(element) && attrs.getValue("name") == null) fbBody = true;
                if (!fbBody) return;
                if ("title".equals(element)) fbTitle = true;
            }
            if (xhtmlPath != null) {
                xhtmlDepth++;
                if ("body".equals(element) && xhtmlBodyDepth == 0) {
                    xhtmlBodyDepth = xhtmlDepth;
                }
                if ("pre".equals(element) && xhtmlBodyDepth > 0 && ignored == 0
                        && capturing != null) {
                    throw new SAXException("XHTML pre inside readable text");
                }
                if ("pre".equals(capturing) && ("script".equals(element)
                        || "style".equals(element))) {
                    throw new SAXException("Executable or styled content inside XHTML pre");
                }
                if ("table".equals(element) && xhtmlBodyDepth > 0 && ignored == 0) {
                    if (xhtmlTableDepth != 0 || capturing != null) {
                        throw new SAXException("Nested table or table inside readable text");
                    }
                    xhtmlTableDepth = xhtmlDepth;
                } else if ("tr".equals(element) && xhtmlTableDepth > 0 && ignored == 0) {
                    if (xhtmlRowDepth != 0 || capturing != null) {
                        throw new SAXException("Nested XHTML table row");
                    }
                    xhtmlRowDepth = xhtmlDepth;
                }
                if ("figure".equals(element) && xhtmlBodyDepth > 0 && ignored == 0) {
                    if (xhtmlFigureDepth != 0 || capturing != null) {
                        throw new SAXException("Nested figure or figure inside readable text");
                    }
                    xhtmlFigureDepth = xhtmlDepth;
                    figureCaptionSeen = false;
                }
                if ("dl".equals(element) && xhtmlBodyDepth > 0 && ignored == 0) {
                    if (xhtmlDefinitionListDepth != 0 || capturing != null) {
                        throw new SAXException("Nested definition list or list inside readable text");
                    }
                    xhtmlDefinitionListDepth = xhtmlDepth;
                }
                if (xhtmlTableDepth != 0
                        && xhtmlDepth - xhtmlTableDepth > MAX_EPUB_CONTAINER_DEPTH) {
                    throw new SAXException("XHTML table nesting limit");
                }
                if ((xhtmlFigureDepth != 0
                        && xhtmlDepth - xhtmlFigureDepth > MAX_EPUB_CONTAINER_DEPTH)
                        || (xhtmlDefinitionListDepth != 0
                        && xhtmlDepth - xhtmlDefinitionListDepth > MAX_EPUB_CONTAINER_DEPTH)) {
                    throw new SAXException("XHTML structured text nesting limit");
                }
                if (xhtmlTableDepth != 0 && ("td".equals(element) || "th".equals(element))
                        && (xhtmlRowDepth == 0 || xhtmlDepth != xhtmlRowDepth + 1)) {
                    throw new SAXException("XHTML table cell outside direct row");
                }
                if (xhtmlTableDepth != 0 && "caption".equals(element)
                        && (xhtmlRowDepth != 0 || xhtmlDepth != xhtmlTableDepth + 1)) {
                    throw new SAXException("XHTML table caption outside direct table");
                }
                if ("figcaption".equals(element) && xhtmlBodyDepth > 0 && ignored == 0) {
                    if (xhtmlFigureDepth == 0 || xhtmlDepth != xhtmlFigureDepth + 1
                            || figureCaptionSeen || capturing != null) {
                        throw new SAXException("XHTML figure caption outside direct figure");
                    }
                    figureCaptionSeen = true;
                }
                if (("dt".equals(element) || "dd".equals(element))
                        && xhtmlBodyDepth > 0 && ignored == 0
                        && (xhtmlDefinitionListDepth == 0
                        || xhtmlDepth != xhtmlDefinitionListDepth + 1 || capturing != null)) {
                    throw new SAXException("XHTML definition outside direct list");
                }
                final String id = attrs.getValue("id");
                collector.noteAnchorId(xhtmlPath, id);
                if ("a".equals(element)) {
                    final String nameAnchor = attrs.getValue("name");
                    if (nameAnchor != null && !nameAnchor.equals(id)) {
                        collector.noteAnchorId(xhtmlPath, nameAnchor);
                    }
                }
                if (detachedPagebreak != null) {
                    if (detachedPagebreak.open || detachedPagebreak.headingOpen) {
                        // Nested markup in the marker or heading is not assumed harmless.
                        detachedPagebreak.invalid = true;
                    } else if (xhtmlDepth == detachedPagebreak.depth
                            && "p".equals(element) && capturing == null && ignored == 0) {
                        // Only a direct sibling paragraph (possibly after one heading) is safe.
                        pagebreakForParagraph = detachedPagebreak.id;
                        detachedPagebreak = null;
                    } else if (!detachedPagebreak.afterHeading
                            && xhtmlDepth == detachedPagebreak.depth
                            && element.matches("h[1-6]") && capturing == null && ignored == 0) {
                        detachedPagebreak.headingOpen = true;
                    } else {
                        detachedPagebreak = null;
                    }
                }
                if (detachedPagebreak == null && capturing == null && ignored == 0
                        && xhtmlBodyDepth > 0
                        && id != null && !id.isEmpty() && id.length() <= MAX_SECTION_CHARS
                        && xhtmlDepth <= MAX_EPUB_CONTAINER_DEPTH
                        && ("span".equals(element) || "a".equals(element))
                        && (hasToken(attrs.getValue("http://www.idpf.org/2007/ops", "type"),
                                "pagebreak")
                        || hasToken(attrs.getValue("epub:type"), "pagebreak")
                        || hasToken(attrs.getValue("role"), "doc-pagebreak"))) {
                    detachedPagebreak = new DetachedPagebreak(id, xhtmlDepth);
                }
                // A container ID points to its first *contained* readable paragraph only.
                // Empty containers cannot silently point to the next unrelated passage.
                if (ignored == 0 && capturing == null && id != null
                        && ("div".equals(element) || "section".equals(element)
                        || "article".equals(element) || "aside".equals(element)
                        || "blockquote".equals(element) || "table".equals(element)
                        || "figure".equals(element) || "dl".equals(element))
                        && xhtmlDepth <= MAX_EPUB_CONTAINER_DEPTH
                        && openContainers.size() < MAX_EPUB_CONTAINER_DEPTH) {
                    openContainers.push(new ContainerAnchor(id, xhtmlDepth));
                }
            }
            if ("script".equals(element) || "style".equals(element)) ignored++;
            final boolean tableCell = xhtmlPath != null && xhtmlRowDepth > 0
                    && xhtmlDepth == xhtmlRowDepth + 1
                    && ("td".equals(element) || "th".equals(element));
            final boolean tableCaption = xhtmlPath != null && xhtmlTableDepth > 0
                    && xhtmlDepth == xhtmlTableDepth + 1 && "caption".equals(element);
            final boolean figureCaption = xhtmlPath != null && xhtmlFigureDepth > 0
                    && xhtmlDepth == xhtmlFigureDepth + 1 && "figcaption".equals(element);
            final boolean definitionItem = xhtmlPath != null && xhtmlDefinitionListDepth > 0
                    && xhtmlDepth == xhtmlDefinitionListDepth + 1
                    && ("dt".equals(element) || "dd".equals(element));
            final boolean block = "docx".equals(type) ? "p".equals(element)
                    : "p".equals(element) || "v".equals(element) || "li".equals(element)
                    || "subtitle".equals(element) || element.matches("h[1-6]")
                    || (xhtmlPath != null && "pre".equals(element));
            if ((block || tableCell || tableCaption || figureCaption || definitionItem)
                    && capturing == null && ignored == 0
                    && (xhtmlPath == null || xhtmlBodyDepth > 0)) {
                if (xhtmlPath != null && ("subtitle".equals(element)
                        || element.matches("h[1-6]"))) awaitingHeadingAnchors.clear();
                capturing = element;
                capturingDepth = xhtmlDepth;
                text.setLength(0);
                pendingAnchors.clear();
                if (xhtmlPath != null && ignored == 0) addPendingAnchor(attrs.getValue("id"));
                if (pagebreakForParagraph != null) addPendingAnchor(pagebreakForParagraph);
            } else if (xhtmlPath != null && capturing != null && isStructuredTextUnit(capturing)
                    && ("p".equals(element) || "li".equals(element)
                    || "div".equals(element))) {
                text.append(' ');
            } else if (xhtmlPath != null && "li".equals(capturing)
                    && xhtmlDepth > capturingDepth && isNestedListBlock(element)
                    && ignored == 0) {
                // Nested blocks belong to the still-open outer list item.
                // Keep their text but separate adjacent words even when the
                // XHTML has no whitespace between structural elements.
                text.append(' ');
            } else if (xhtmlPath != null && capturing != null && ignored == 0
                    && ("a".equals(element) || "span".equals(element)
                    || ("pre".equals(capturing) && "code".equals(element)))) {
                // These anchors belong to the containing readable passage or heading.
                // Unlike a detached empty <a>, they do not guess the next passage.
                addPendingAnchor(attrs.getValue("id"));
                if ("a".equals(element)) addPendingAnchor(attrs.getValue("name"));
            } else if ("tab".equals(element) || "br".equals(element)) {
                if (capturing != null) {
                    if ("pre".equals(capturing) && text.length() >= MAX_PREFORMATTED_CHARS) {
                        throw new SAXException("Oversized XHTML preformatted text");
                    }
                    text.append("pre".equals(capturing) ? '\n' : ' ');
                }
            }
        }

        private void addPendingAnchor(final String id) {
            if (id != null && !id.isEmpty() && id.length() <= MAX_SECTION_CHARS
                    && pendingAnchors.size() < 32) pendingAnchors.add(id);
        }

        private static boolean hasToken(final String attribute, final String expected) {
            if (attribute == null || attribute.length() > MAX_SECTION_CHARS) return false;
            return (" " + attribute.trim().replaceAll("\\s+", " ") + " ")
                    .contains(" " + expected + " ");
        }

        private static boolean isStructuredTextUnit(final String element) {
            return "td".equals(element) || "th".equals(element)
                    || "caption".equals(element) || "figcaption".equals(element)
                    || "dt".equals(element) || "dd".equals(element);
        }

        private static boolean isNestedListBlock(final String element) {
            return "li".equals(element) || "p".equals(element)
                    || "div".equals(element) || "ul".equals(element)
                    || "ol".equals(element) || "blockquote".equals(element)
                    || "section".equals(element) || "article".equals(element)
                    || "pre".equals(element) || element.matches("h[1-6]");
        }

        @Override public void characters(final char[] ch, final int start, final int length)
                throws SAXException {
            if (detachedPagebreak != null) {
                for (int i = start; i < start + length; i++) {
                    if (!Character.isWhitespace(ch[i])) {
                        if (detachedPagebreak.open) {
                            detachedPagebreak.invalid = true;
                        } else if (detachedPagebreak.headingOpen) {
                            detachedPagebreak.headingHasText = true;
                        } else {
                            detachedPagebreak = null;
                        }
                        break;
                    }
                }
            }
            if (capturing != null && ignored == 0) {
                final int max = "pre".equals(capturing)
                        ? MAX_PREFORMATTED_CHARS : MAX_TEXT_CHARS;
                if (text.length() > max - length) {
                    throw new SAXException("Oversized book paragraph");
                }
                text.append(ch, start, length);
            }
        }

        @Override public void endElement(final String uri, final String local,
                                         final String name) throws SAXException {
            final String element = tag(local, name);
            if (capturing != null && capturing.equals(element)
                    && (xhtmlPath == null || capturingDepth == xhtmlDepth)) {
                final String value = "pre".equals(element)
                        ? trimOuterBlankLines(text.toString())
                        : text.toString().trim().replaceAll("\\s+", " ");
                if (!value.isEmpty()) {
                    final boolean heading = "subtitle".equals(element)
                            || element.matches("h[1-6]") || ("fb2".equals(type) && fbTitle);
                    if (heading) {
                        if (value.length() > MAX_SECTION_CHARS) {
                            throw new SAXException("Book heading exceeds length limit");
                        }
                        section = value;
                        number = 0;
                        if (xhtmlPath != null) {
                            awaitingHeadingAnchors.addAll(pendingAnchors);
                        }
                    } else {
                        final String unit = "caption".equals(element) ? "подпись таблицы"
                                : ("td".equals(element) || "th".equals(element))
                                ? "ячейка" : "figcaption".equals(element)
                                ? "подпись иллюстрации" : "dt".equals(element)
                                ? "термин" : "dd".equals(element)
                                ? "определение" : "pre".equals(element)
                                ? "код" : "абзац";
                        try { collector.add(section, ++number, value, unit); }
                        catch (IOException limit) { throw new SAXException(limit); }
                        if (xhtmlPath != null) {
                            final int index = collector.passages.size() - 1;
                            for (final String id : awaitingHeadingAnchors) {
                                collector.markAnchor(xhtmlPath, id, index, section);
                            }
                            awaitingHeadingAnchors.clear();
                            for (final String id : pendingAnchors) {
                                collector.markAnchor(xhtmlPath, id, index, null);
                            }
                            for (final ContainerAnchor container : openContainers) {
                                if (!container.resolved) {
                                    collector.markAnchor(xhtmlPath, container.id, index, null);
                                    container.resolved = true;
                                }
                            }
                        }
                    }
                }
                capturing = null;
                capturingDepth = 0;
                text.setLength(0);
                pendingAnchors.clear();
            } else if (capturing != null && isStructuredTextUnit(capturing)
                    && ("p".equals(element) || "li".equals(element)
                    || "div".equals(element))) {
                text.append(' ');
            } else if (xhtmlPath != null && "li".equals(capturing)
                    && xhtmlDepth > capturingDepth && isNestedListBlock(element)) {
                text.append(' ');
            }
            if (("script".equals(element) || "style".equals(element)) && ignored > 0) ignored--;
            if ("fb2".equals(type) && "title".equals(element)) fbTitle = false;
            if ("fb2".equals(type) && "body".equals(element)) fbBody = false;
            if (xhtmlPath != null) {
                if (detachedPagebreak != null) {
                    if (detachedPagebreak.open && detachedPagebreak.depth == xhtmlDepth) {
                        if (detachedPagebreak.invalid) detachedPagebreak = null;
                        else detachedPagebreak.open = false;
                    } else if (detachedPagebreak.headingOpen
                            && detachedPagebreak.depth == xhtmlDepth
                            && element.matches("h[1-6]")) {
                        if (detachedPagebreak.invalid || !detachedPagebreak.headingHasText) {
                            detachedPagebreak = null;
                        } else {
                            detachedPagebreak.headingOpen = false;
                            detachedPagebreak.afterHeading = true;
                        }
                    } else if (!detachedPagebreak.open && !detachedPagebreak.headingOpen
                            && detachedPagebreak.depth == xhtmlDepth + 1) {
                        // The parent closed without a directly adjacent readable paragraph.
                        detachedPagebreak = null;
                    }
                }
                if (!openContainers.isEmpty() && openContainers.peek().depth == xhtmlDepth) {
                    openContainers.pop();
                }
                if ("body".equals(element) && xhtmlBodyDepth == xhtmlDepth) {
                    xhtmlBodyDepth = 0;
                }
                if ("tr".equals(element) && xhtmlRowDepth == xhtmlDepth) {
                    xhtmlRowDepth = 0;
                }
                if ("table".equals(element) && xhtmlTableDepth == xhtmlDepth) {
                    xhtmlTableDepth = 0;
                }
                if ("figure".equals(element) && xhtmlFigureDepth == xhtmlDepth) {
                    xhtmlFigureDepth = 0;
                    figureCaptionSeen = false;
                }
                if ("dl".equals(element) && xhtmlDefinitionListDepth == xhtmlDepth) {
                    xhtmlDefinitionListDepth = 0;
                }
                xhtmlDepth--;
            }
        }

        /** Preserve source indentation within code lines, discarding only outer blank lines. */
        private static String trimOuterBlankLines(final String source) {
            final String[] lines = source.replace("\r\n", "\n")
                    .replace('\r', '\n').split("\n", -1);
            int first = 0;
            int last = lines.length;
            while (first < last && lines[first].trim().isEmpty()) first++;
            while (last > first && lines[last - 1].trim().isEmpty()) last--;
            final StringBuilder out = new StringBuilder();
            for (int i = first; i < last; i++) {
                if (i > first) out.append('\n');
                out.append(lines[i]);
            }
            return out.toString();
        }

        private static final class ContainerAnchor {
            final String id;
            final int depth;
            boolean resolved;

            ContainerAnchor(final String id, final int depth) {
                this.id = id;
                this.depth = depth;
            }
        }

        private static final class DetachedPagebreak {
            final String id;
            final int depth;
            boolean open = true;
            boolean invalid;
            boolean headingOpen;
            boolean headingHasText;
            boolean afterHeading;

            DetachedPagebreak(final String id, final int depth) {
                this.id = id;
                this.depth = depth;
            }
        }
    }
}
