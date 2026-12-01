/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class KnowledgeBookTextTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void markdownSearchUsesExactChapterAndParagraph() throws Exception {
        final File file = write("book.md", "# Первая\nКосмос велик.\nЗемля круглая.\n# Вторая\nКосмос другой.");
        final KnowledgeBookText.Result result = KnowledgeBookText.extract(file, "md");
        final List<KnowledgeBookText.Passage> hits = result.search("КОСМОС", 10);
        assertEquals(2, hits.size());
        assertEquals("Первая", hits.get(0).section);
        assertEquals("Вторая", hits.get(1).section);
        assertEquals(1, hits.get(1).number);
        assertEquals("book.md — Вторая, абзац 1", hits.get(1).citation("book.md"));
        assertEquals(0, result.search("", 5).size());
    }

    @Test public void perBookSearchCountsAllMatchesButBoundsDisplayedHits() throws Exception {
        final StringBuilder markdown = new StringBuilder("# Повторы\n");
        for (int i = 0; i < 93; i++) markdown.append("Космос ").append(i).append('\n');
        markdown.append("Земля\n");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                write("many.md", markdown.toString()), "md");
        final KnowledgeBookText.Result.SearchSummary results =
                book.searchWithCount("КОСМОС", 80);
        assertEquals(93, results.totalMatches);
        assertEquals(80, results.hits.size());
        assertTrue(results.truncated());
        assertEquals("Космос 0", results.hits.get(0).text);
        assertEquals("Космос 79", results.hits.get(79).text);
        assertEquals(1, book.searchWithCount("Земля", 80).totalMatches);
        assertFalse(book.searchWithCount("Земля", 80).truncated());
        assertEquals(0, book.searchWithCount("", 80).totalMatches);
    }

    @Test public void perBookSearchPagesReachLaterMatchesWithoutChangingOrder() throws Exception {
        final StringBuilder markdown = new StringBuilder("# Страница\n");
        for (int i = 0; i < 103; i++) {
            markdown.append(i % 2 == 0 ? "Искомое " : "Пропустить ").append(i).append('\n');
        }
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                write("paged.md", markdown.toString()), "md");
        final KnowledgeBookText.Result.SearchSummary first = book.searchPage("ИСКОМОЕ", 0, 20);
        final KnowledgeBookText.Result.SearchSummary second = book.searchPage("искомое", 1, 20);
        final KnowledgeBookText.Result.SearchSummary last = book.searchPage("искомое", 2, 20);
        assertEquals(52, first.totalMatches);
        assertEquals(52, second.totalMatches);
        assertEquals(52, last.totalMatches);
        assertEquals(20, first.hits.size());
        assertEquals("Искомое 0", first.hits.get(0).text);
        assertEquals("Искомое 38", first.hits.get(19).text);
        assertEquals("Искомое 40", second.hits.get(0).text);
        assertEquals("Искомое 102", last.hits.get(11).text);
        assertEquals(12, last.hits.size());
        assertTrue(book.searchPage("искомое", 3, 20).hits.isEmpty());
        assertEquals(52, book.searchPage("искомое", 3, 20).totalMatches);
        assertTrue(book.searchPage("искомое", Integer.MAX_VALUE, Integer.MAX_VALUE)
                .hits.isEmpty());
        assertEquals(0, book.searchPage("искомое", -1, 20).totalMatches);
        assertEquals(0, book.searchPage("искомое", 0, 0).totalMatches);
        assertEquals(0, book.searchPage("", 0, 20).totalMatches);
    }

    @Test public void epubSpineControlsCitationOrderAndIgnoresScripts() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<?xml version='1.0'?><container>"
                + "<rootfiles><rootfile full-path='OPS/content.opf'/></rootfiles></container>");
        entries.put("OPS/content.opf", "<package><manifest>"
                + "<item id='a' href='text/a.xhtml' media-type='application/xhtml+xml'/>"
                + "<item id='b' href='text/b.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='b'/><itemref idref='a'/></spine></package>");
        entries.put("OPS/text/a.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                + "<body><h2>Конец</h2><p>Финальный текст</p></body></html>");
        entries.put("OPS/text/b.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                + "<body><h1>Начало</h1><script>secret</script>"
                + "<p>Первый <em>абзац</em> книги.</p></body></html>");
        final File epub = writeZip("sample.epub", entries);
        final KnowledgeBookText.Result result = KnowledgeBookText.extract(epub, "epub");
        assertEquals(2, result.passages.size());
        assertEquals("Начало", result.passages.get(0).section);
        assertEquals("Первый абзац книги.", result.passages.get(0).text);
        assertEquals("Конец", result.passages.get(1).section);
        assertTrue(result.search("secret", 10).isEmpty());
    }

    @Test public void nestedEpubListKeepsTrailingTextAndOnlyVerifiableAnchors()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/content.opf'/></rootfiles></container>");
        entries.put("OPS/content.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='text' href='text.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='text'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='text.xhtml#outer'>Внешний пункт</a></li>"
                + "<li><a href='text.xhtml#inner'>Вложенный пункт</a></li>"
                + "<li><a href='text.xhtml#innerParagraph'>Внутренний абзац</a></li>"
                + "<li><a href='text.xhtml#next'>Следующий пункт</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/text.xhtml", "<html><body><h2>Раздел</h2><ul>"
                + "<li id='outer'>До<p id='innerParagraph'>Отдельный абзац</p><ul>"
                + "<li id='inner'>Внутри</li></ul>После</li>"
                + "<li id='next'>Следующий</li></ul><p>Завершение</p></body></html>");
        final KnowledgeBookText.Result result = KnowledgeBookText.extract(
                writeZip("nested-list.epub", entries), "epub");

        assertEquals(3, result.passages.size());
        assertEquals("До Отдельный абзац Внутри После", result.passages.get(0).text);
        assertEquals("Следующий", result.passages.get(1).text);
        assertEquals("Завершение", result.passages.get(2).text);
        assertEquals(4, result.tocDeclaredEntries);
        assertEquals(2, result.toc.size());
        assertEquals(0, result.toc.get(0).firstPassageIndex);
        assertEquals(1, result.toc.get(1).firstPassageIndex);
    }

    @Test public void nestedStandaloneXhtmlListDoesNotSwallowFollowingParagraph()
            throws Exception {
        final KnowledgeBookText.Result result = KnowledgeBookText.extract(
                write("nested-list.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                        + "<body><ul><li>Первый<ol><li>Второй</li></ol>Третий</li></ul>"
                        + "<p>После списка</p></body></html>"), "xhtml");
        assertEquals(2, result.passages.size());
        assertEquals("Первый Второй Третий", result.passages.get(0).text);
        assertEquals("После списка", result.passages.get(1).text);
    }

    @Test public void xhtmlListItemSeparatesAdjacentNestedBlocksWithoutLosingText()
            throws Exception {
        final KnowledgeBookText.Result result = KnowledgeBookText.extract(
                write("list-blocks.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'>"
                        + "<body><ul><li id='entry'>До<p>Первый</p><p>Второй</p>"
                        + "<blockquote><p>Цитата</p></blockquote>"
                        + "<ol><li>Внутри<div>Глубже</div>Конец</li></ol>После</li>"
                        + "<li>Соседний</li></ul></body></html>"), "xhtml");
        assertEquals(2, result.passages.size());
        assertEquals("До Первый Второй Цитата Внутри Глубже Конец После",
                result.passages.get(0).text);
        assertEquals("Соседний", result.passages.get(1).text);
        assertEquals(0, result.search("ПервыйВторой", 10).size());
        assertEquals(1, result.search("Первый Второй", 10).size());
    }

    @Test public void epub3TocNamesOnlyUniqueWholeFilesAndBodyHeadingTakesPrecedence()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/content.opf'/></rootfiles></container>");
        entries.put("OPS/content.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"
                + "<item id='a' href='text/a.xhtml' media-type='application/xhtml+xml'/>"
                + "<item id='b' href='text/b.xhtml' media-type='application/xhtml+xml'/>"
                + "<item id='c' href='text/c.xhtml' media-type='application/xhtml+xml'/>"
                + "<item id='d' href='text/d.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/><itemref idref='b'/>"
                + "<itemref idref='c'/><itemref idref='d'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml' "
                + "xmlns:epub='http://www.idpf.org/2007/ops'><body>"
                + "<nav epub:type='landmarks'><a href='text/a.xhtml'>Неверное меню</a></nav>"
                + "<nav epub:type='toc'><ol>"
                + "<li><a href='text/a.xhtml'>Издательский <span>раздел</span></a></li>"
                + "<li><a href='text/b.xhtml'>Заголовок навигации</a></li>"
                + "<li><a href='text/c.xhtml#second'>Только якорь</a></li>"
                + "<li><a href='text/d.xhtml'>Первый</a></li>"
                + "<li><a href='text/d.xhtml'>Второй</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/text/a.xhtml", "<html><body><p>Абзац А</p></body></html>");
        entries.put("OPS/text/b.xhtml", "<html><body><h2>Заголовок текста</h2>"
                + "<p>Абзац Б</p></body></html>");
        entries.put("OPS/text/c.xhtml", "<html><body><p>Абзац В</p></body></html>");
        entries.put("OPS/text/d.xhtml", "<html><body><p>Абзац Г</p></body></html>");

        final List<KnowledgeBookText.Passage> passages = KnowledgeBookText.extract(
                writeZip("nav.epub", entries), "epub").passages;
        assertEquals(4, passages.size());
        assertEquals("Издательский раздел", passages.get(0).section);
        assertEquals("nav.epub — Издательский раздел, абзац 1",
                passages.get(0).citation("nav.epub"));
        assertEquals("Заголовок текста", passages.get(1).section);
        assertEquals("Глава 3", passages.get(2).section);
        assertEquals("Глава 4", passages.get(3).section);
    }

    @Test public void epub2NcxCanNameUniqueSpineFilesWithoutInventingPageNumbers()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OEBPS/book.opf'/></rootfiles></container>");
        entries.put("OEBPS/book.opf", "<package><manifest>"
                + "<item id='ncx' href='nav/toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='text/a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OEBPS/nav/toc.ncx", "<ncx><navMap><navPoint>"
                + "<navLabel><text>Вступление автора</text></navLabel>"
                + "<content src='../text/a.xhtml'/></navPoint></navMap></ncx>");
        entries.put("OEBPS/text/a.xhtml", "<html><body><p>Текст вступления</p></body></html>");

        final List<KnowledgeBookText.Passage> passages = KnowledgeBookText.extract(
                writeZip("ncx.epub", entries), "epub").passages;
        assertEquals(1, passages.size());
        assertEquals("Вступление автора", passages.get(0).section);
        assertEquals(1, passages.get(0).number);
    }

    @Test public void maliciousOptionalTocFallsBackWithoutLoadingExternalEntities()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='content.opf'/></rootfiles></container>");
        entries.put("content.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("nav.xhtml", "<!DOCTYPE html [<!ENTITY leak SYSTEM 'file:///etc/passwd'>]>"
                + "<html><body><nav epub:type='toc' xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<a href='a.xhtml'>&leak;</a></nav></body></html>");
        entries.put("a.xhtml", "<html><body><p>Проверяемый текст</p></body></html>");

        final List<KnowledgeBookText.Passage> passages = KnowledgeBookText.extract(
                writeZip("unsafe-nav.epub", entries), "epub").passages;
        assertEquals(1, passages.size());
        assertEquals("Глава 1", passages.get(0).section);
        assertEquals("Проверяемый текст", passages.get(0).text);
    }

    @Test public void epub3NestedTocLinksOnlyToExactHeadingParagraphAndInlineAnchors()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml'>Вся глава</a><ol>"
                + "<li><a href='a.xhtml#intro'>Начало</a></li>"
                + "<li><a href='a.xhtml#sub'>Раздел</a><ol>"
                + "<li><a href='a.xhtml#p2'>Абзац</a></li></ol></li>"
                + "<li><a href='a.xhtml#inline'>Внутри абзаца</a></li>"
                + "<li><a href='a.xhtml#missing'>Нет якоря</a></li>"
                + "<li><a href='a.xhtml#dupe'>Повтор ID</a></li>"
                + "<li><a href='a.xhtml#empty'>Пустой раздел</a></li>"
                + "<li><a href='a.xhtml#emptySame'>Пустой раздел с тем же названием</a></li>"
                + "<li><a href='https://example.com/a.xhtml'>Внешняя ссылка</a></li>"
                + "</ol></li></ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<h1 id='intro'>Настоящее начало</h1><p>Первый текст.</p>"
                + "<h2 id='sub'>Настоящий подраздел</h2><p id='p2'>Второй текст.</p>"
                + "<p><a id='inline'/>Третий текст.</p>"
                + "<p id='dupe'>Четвёртый текст.</p><p id='dupe'>Пятый текст.</p>"
                + "<h2 id='empty'>Без текста</h2>"
                + "<h2 id='emptySame'>Последний раздел</h2><h2>Последний раздел</h2>"
                + "<p>Шестой текст.</p></body></html>");

        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("nested.epub", entries), "epub");
        assertEquals(6, book.passages.size());
        assertEquals(5, book.toc.size());
        assertEquals(10, book.tocDeclaredEntries);
        assertEquals("Вся глава", book.toc.get(0).title);
        assertEquals(0, book.toc.get(0).level);
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertFalse(book.toc.get(0).anchor);
        assertEquals("Начало", book.toc.get(1).title);
        assertEquals(1, book.toc.get(1).level);
        assertEquals(0, book.toc.get(1).firstPassageIndex);
        assertTrue(book.toc.get(1).anchor);
        assertEquals("Раздел", book.toc.get(2).title);
        assertEquals(1, book.toc.get(2).firstPassageIndex);
        assertEquals(2, book.toc.get(3).level);
        assertEquals(1, book.toc.get(3).firstPassageIndex);
        assertEquals("Внутри абзаца", book.toc.get(4).title);
        assertEquals(2, book.toc.get(4).firstPassageIndex);
        assertEquals("Настоящий подраздел", book.passages.get(1).section);
        try {
            book.toc.clear();
            fail("Navigation list must be immutable");
        } catch (UnsupportedOperationException expected) { /* Source-backed snapshot. */ }
    }

    @Test public void epubDeepHeadingsAndAsideFootnoteRemainSourceLinkedWithHonestTocCount()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#deep4'>Четвёртый уровень</a></li>"
                + "<li><a href='a.xhtml#deep5'>Пятый уровень</a></li>"
                + "<li><a href='a.xhtml#deep6'>Шестой уровень</a></li>"
                + "<li><a href='a.xhtml#footnote'>Сноска</a></li>"
                + "<li><a href='a.xhtml#missing'>Нет текста</a></li>"
                + "<li><a href='https://example.org'>Внешняя цель</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<h4 id='deep4'>Подтема</h4><p>Первый текст</p>"
                + "<h5 id='deep5'>Деталь</h5><p>Второй текст</p>"
                + "<h6 id='deep6'>Нюанс</h6><p>Третий текст</p>"
                + "<aside id='footnote'><h6>Примечание издателя</h6>"
                + "<p>Содержание сноски</p></aside></body></html>");

        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("deep.epub", entries), "epub");
        assertEquals(4, book.passages.size());
        assertEquals("Подтема", book.passages.get(0).section);
        assertEquals("Деталь", book.passages.get(1).section);
        assertEquals("Нюанс", book.passages.get(2).section);
        assertEquals("Примечание издателя", book.passages.get(3).section);
        assertEquals(6, book.tocDeclaredEntries);
        assertEquals(4, book.toc.size());
        for (int i = 0; i < book.toc.size(); i++) {
            assertEquals(i, book.toc.get(i).firstPassageIndex);
            assertTrue(book.toc.get(i).anchor);
        }
    }

    @Test public void epubInlineSpansNamedAnchorsAndBlockquotesResolveToContainedText()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#heading'>Заголовок</a></li>"
                + "<li><a href='a.xhtml#span'>Строка</a></li>"
                + "<li><a href='a.xhtml#legacy'>Старое имя</a></li>"
                + "<li><a href='a.xhtml#modern'>Новый ID</a></li>"
                + "<li><a href='a.xhtml#alias'>Старый псевдоним</a></li>"
                + "<li><a href='a.xhtml#quote'>Цитата</a></li>"
                + "<li><a href='a.xhtml#detached'>Пустой якорь</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<h2><span id='heading'>Раздел</span></h2><p>Первый абзац</p>"
                + "<p><span id='span'>Вложенный</span> текст</p>"
                + "<p><a name='legacy'>Старое</a> имя</p>"
                + "<p><a id='modern' name='alias'>Двойной</a> якорь</p>"
                + "<blockquote id='quote'><p>Дословная цитата</p></blockquote>"
                + "<span id='detached'></span><p>Отдельный абзац</p>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("inline-anchors.epub", entries), "epub");
        assertEquals(6, book.passages.size());
        assertEquals(7, book.tocDeclaredEntries);
        assertEquals(6, book.toc.size());
        assertEquals("Раздел", book.passages.get(0).section);
        for (int i = 0; i < book.toc.size(); i++) {
            assertEquals(i == 4 ? 3 : i == 5 ? 4 : i, book.toc.get(i).firstPassageIndex);
            assertTrue(book.toc.get(i).anchor);
        }
    }

    @Test public void emptyAndRepeatedInlineAnchorsNeverPointToAnUnrelatedPassage()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#empty'>Пустой</a></li>"
                + "<li><a href='a.xhtml#dupe'>Повтор</a></li>"
                + "<li><a href='a.xhtml#outside'>Вне абзаца</a></li>"
                + "<li><a href='a.xhtml#quoteEmpty'>Пустая цитата</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<p>Первый</p><p><span id='dupe'>Один</span></p>"
                + "<p><a name='dupe'>Два</a></p>"
                + "<p><a id='empty' name='empty'/></p>"
                + "<blockquote id='quoteEmpty'></blockquote>"
                + "<span id='outside'></span><p>Последний</p>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("unsafe-inline-anchors.epub", entries), "epub");
        assertEquals(4, book.passages.size());
        assertEquals(4, book.tocDeclaredEntries);
        assertTrue(book.toc.isEmpty());
    }

    @Test public void epub2NcxResolvesNamedAnchorInsideHeadingAndSpanInsideParagraph()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OEBPS/book.opf'/></rootfiles></container>");
        entries.put("OEBPS/book.opf", "<package><manifest>"
                + "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OEBPS/toc.ncx", "<ncx><navMap>"
                + "<navPoint><navLabel><text>Заголовок</text></navLabel>"
                + "<content src='a.xhtml#legacy-head'/></navPoint>"
                + "<navPoint><navLabel><text>Второй текст</text></navLabel>"
                + "<content src='a.xhtml#span-text'/></navPoint>"
                + "</navMap></ncx>");
        entries.put("OEBPS/a.xhtml", "<html><body>"
                + "<h3><a name='legacy-head'>Глава</a></h3><p>Первый</p>"
                + "<p><span id='span-text'>Второй</span> абзац</p>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("named-ncx.epub", entries), "epub");
        assertEquals(2, book.passages.size());
        assertEquals(2, book.tocDeclaredEntries);
        assertEquals(2, book.toc.size());
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertEquals(1, book.toc.get(1).firstPassageIndex);
    }

    @Test public void epub3PublisherPageListUsesOnlyVerifiedTextAnchors() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li><a href='a.xhtml'>Глава</a></li>"
                + "</ol></nav><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#p1'>12</a></li>"
                + "<li><a href='a.xhtml#p2'>13</a></li>"
                + "<li><a href='a.xhtml#missing'>14</a></li>"
                + "<li><a href='a.xhtml#dupe'>15</a></li>"
                + "<li><a href='a.xhtml'>16</a></li>"
                + "<li><a href='https://example.org/page'>17</a></li>"
                + "<li><a href='a.xhtml#p1'>&#x202E;18</a></li>"
                + "<li><a href='a.xhtml#outside'>19</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<p id='p1'>Первый</p><p><span id='p2'>Второй</span> абзац</p>"
                + "<p id='dupe'>Третий</p><p id='dupe'>Четвёртый</p>"
                + "<span id='outside'/><p>Пятый текст</p>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("pages-epub3.epub", entries), "epub");
        assertEquals(1, book.tocDeclaredEntries);
        assertEquals(1, book.toc.size());
        assertEquals(8, book.pageDeclaredEntries);
        assertEquals(2, book.publisherPages.size());
        assertEquals("12", book.publisherPages.get(0).label);
        assertEquals(0, book.publisherPages.get(0).firstPassageIndex);
        assertEquals("13", book.publisherPages.get(1).label);
        assertEquals(1, book.publisherPages.get(1).firstPassageIndex);
        try {
            book.publisherPages.clear();
            fail("Publisher page markers must be immutable");
        } catch (UnsupportedOperationException expected) { /* Source snapshot. */ }
    }

    @Test public void epub2NcxPageTargetsAreDistinctFromTocAndRejectRepeatedDestinations()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OPS/toc.ncx", "<ncx><navMap><navPoint>"
                + "<navLabel><text>Глава</text></navLabel><content src='a.xhtml'/>"
                + "</navPoint></navMap><pageList>"
                + "<pageTarget><navLabel><text>i</text></navLabel>"
                + "<content src='a.xhtml#start'/></pageTarget>"
                + "<pageTarget><navLabel><text>ii</text></navLabel>"
                + "<content src='a.xhtml#again'/></pageTarget>"
                + "<pageTarget><navLabel><text>iii</text></navLabel>"
                + "<content src='a.xhtml#again'/></pageTarget>"
                + "</pageList></ncx>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<a role='doc-pagebreak' id='start'/><h2>Глава</h2><p>Начало</p>"
                + "<p id='again'>Продолжение</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("pages-epub2.epub", entries), "epub");
        assertEquals(1, book.toc.size());
        assertEquals(3, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals("i", book.publisherPages.get(0).label);
        assertEquals(0, book.publisherPages.get(0).firstPassageIndex);
    }

    @Test public void epub3PageListSurvivesFallbackToExplicitEpub2NcxToc()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='page-list'><ol><li>"
                + "<a href='a.xhtml#start'>5</a></li></ol></nav></body></html>");
        entries.put("OPS/toc.ncx", "<ncx><navMap><navPoint>"
                + "<navLabel><text>Глава NCX</text></navLabel><content src='a.xhtml'/>"
                + "</navPoint></navMap></ncx>");
        entries.put("OPS/a.xhtml", "<html><body><p id='start'>Текст</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("mixed-page-list.epub", entries), "epub");
        assertEquals(1, book.toc.size());
        assertEquals("Глава NCX", book.toc.get(0).title);
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals("5", book.publisherPages.get(0).label);
    }

    @Test public void duplicateEpub3PageListCannotClaimVerifiedPageCoverage()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='a.xhtml'>Глава</a></li></ol></nav>"
                + "<nav epub:type='page-list'><ol><li>"
                + "<a href='a.xhtml#start'>1</a></li></ol></nav>"
                + "<nav epub:type='page-list'><ol><li>"
                + "<a href='a.xhtml#start'>2</a></li></ol></nav>"
                + "</body></html>");
        entries.put("OPS/a.xhtml", "<html><body><p id='start'>Текст</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("duplicate-page-list.epub", entries), "epub");
        assertEquals(1, book.toc.size());
        assertEquals(2, book.pageDeclaredEntries);
        assertTrue(book.publisherPages.isEmpty());
    }

    @Test public void epub3PublisherPageListWorksWithoutAnyTableOfContents()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='page-list'><ol><li>"
                + "<a href='a.xhtml#first'>A1</a></li></ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><p id='first'>Текст</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("pages-only.epub", entries), "epub");
        assertEquals(0, book.tocDeclaredEntries);
        assertTrue(book.toc.isEmpty());
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals("A1", book.publisherPages.get(0).label);
    }

    @Test public void epub3TocCanUseLegacyNcxPublisherPageListAsFallback()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='a.xhtml'>Оглавление EPUB 3</a></li></ol></nav></body></html>");
        entries.put("OPS/toc.ncx", "<ncx><navMap><navPoint>"
                + "<navLabel><text>Старое оглавление</text></navLabel>"
                + "<content src='a.xhtml'/></navPoint></navMap><pageList><pageTarget>"
                + "<navLabel><text>7</text></navLabel><content src='a.xhtml#p7'/>"
                + "</pageTarget></pageList></ncx>");
        entries.put("OPS/a.xhtml", "<html><body><p id='p7'>Текст</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("ncx-page-fallback.epub", entries), "epub");
        assertEquals(1, book.toc.size());
        assertEquals("Оглавление EPUB 3", book.toc.get(0).title);
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals("7", book.publisherPages.get(0).label);
    }

    @Test public void standaloneSemanticPagebreaksResolveOnlyToDirectNextParagraph()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#semantic'>12</a></li>"
                + "<li><a href='a.xhtml#aria'>13</a></li>"
                + "<li><a href='a.xhtml#headingPage'>14</a></li>"
                + "<li><a href='a.xhtml#sectionHeading'>15</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><p>Вступление</p>"
                + "<span epub:type='pagebreak note' id='semantic'/>\n  <p>Страница двенадцать</p>"
                + "<a role='doc-pagebreak' id='aria'/>\n  <p>Страница тринадцать</p>"
                + "<span epub:type='pagebreak' id='headingPage'/>\n"
                + "<h4>Новая глава</h4>\n<p>Страница четырнадцать</p>"
                + "<section><a role='doc-pagebreak' id='sectionHeading'/>"
                + "<h5>Внутренний раздел</h5><p>Страница пятнадцать</p></section>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("detached-pagebreak.epub", entries), "epub");
        assertEquals(5, book.passages.size());
        assertEquals(4, book.pageDeclaredEntries);
        assertEquals(4, book.publisherPages.size());
        assertEquals(1, book.publisherPages.get(0).firstPassageIndex);
        assertEquals(2, book.publisherPages.get(1).firstPassageIndex);
        assertEquals(3, book.publisherPages.get(2).firstPassageIndex);
        assertEquals("Новая глава", book.passages.get(3).section);
        assertEquals(4, book.publisherPages.get(3).firstPassageIndex);
        assertEquals("Внутренний раздел", book.passages.get(4).section);
    }

    @Test public void detachedPagebreakCannotLeapAcrossContentOrStructuralBoundary()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#plain'>Нет семантики</a></li>"
                + "<li><a href='a.xhtml#nested'>Другая глубина</a></li>"
                + "<li><a href='a.xhtml#intervening'>Посторонний текст</a></li>"
                + "<li><a href='a.xhtml#empty'>Пустой абзац</a></li>"
                + "<li><a href='a.xhtml#visible'>Непустая метка</a></li>"
                + "<li><a href='a.xhtml#cross'>Закрыт контейнер</a></li>"
                + "<li><a href='a.xhtml#heading'>Между заголовком</a></li>"
                + "<li><a href='a.xhtml#dupe'>Повтор ID</a></li>"
                + "<li><a href='a.xhtml#head'>Вне body</a></li>"
                + "<li><a href='a.xhtml#fake'>Неверный токен</a></li>"
                + "<li><a href='a.xhtml#emptyHead'>Пустой заголовок</a></li>"
                + "<li><a href='a.xhtml#nestedHead'>Вложенный заголовок</a></li>"
                + "<li><a href='a.xhtml#twoHeads'>Два заголовка</a></li>"
                + "<li><a href='a.xhtml#afterHeadText'>Текст после заголовка</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<head><span epub:type='pagebreak' id='head'/><p>Недопустимая метка</p></head>"
                + "<body><p>Первый</p>"
                + "<span id='plain'/><p>Второй</p>"
                + "<span epub:type='notpagebreak' id='fake'/><p>Не метка</p>"
                + "<span epub:type='pagebreak' id='nested'/><div><p>Третий</p></div>"
                + "<span epub:type='pagebreak' id='intervening'/>X<p>Четвёртый</p>"
                + "<span epub:type='pagebreak' id='empty'/><p/><p>Пятый</p>"
                + "<span epub:type='pagebreak' id='visible'>Текст</span><p>Шестой</p>"
                + "<div><span epub:type='pagebreak' id='cross'/></div><p>Седьмой</p>"
                + "<span epub:type='pagebreak' id='heading'/><h2>Глава</h2>"
                + "<div><p>Восьмой</p></div>"
                + "<span epub:type='pagebreak' id='emptyHead'/><h3/><p>После пустого</p>"
                + "<span epub:type='pagebreak' id='nestedHead'/>"
                + "<h3><em>Заголовок с разметкой</em></h3><p>После вложенного</p>"
                + "<span epub:type='pagebreak' id='twoHeads'/>"
                + "<h3>Первый заголовок</h3><h4>Второй заголовок</h4><p>После двух</p>"
                + "<span epub:type='pagebreak' id='afterHeadText'/>"
                + "<h3>Последний заголовок</h3>X<p>После текста</p>"
                + "<span epub:type='pagebreak' id='dupe'/><p>Девятый</p>"
                + "<span id='dupe'/>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("unsafe-detached.epub", entries), "epub");
        assertEquals(14, book.pageDeclaredEntries);
        assertTrue(book.publisherPages.isEmpty());
        assertEquals("Девятый", book.passages.get(book.passages.size() - 1).text);
    }

    @Test public void allInvalidPublisherLinksRemainVisibleAsIncompleteTocCoverage()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='https://example.org/other.xhtml'>Недоверенная ссылка</a>"
                + "</li></ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><p>Безопасный текст</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("invalid-toc.epub", entries), "epub");
        assertEquals(1, book.passages.size());
        assertEquals(1, book.tocDeclaredEntries);
        assertTrue(book.toc.isEmpty());
    }

    @Test public void twoEpub3NavigationDocumentsDoNotPickAnArbitraryPublisherToc()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav1' href='nav1.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='nav2' href='nav2.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav1.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='a.xhtml'>Одно название</a></li></ol></nav></body></html>");
        entries.put("OPS/nav2.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='a.xhtml'>Другое название</a></li></ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><p>Проверяемый текст</p></body></html>");

        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("two-nav.epub", entries), "epub");
        assertEquals(1, book.passages.size());
        assertEquals("Глава 1", book.passages.get(0).section);
        assertEquals(0, book.tocDeclaredEntries);
        assertTrue(book.toc.isEmpty());
    }

    @Test public void epub2NestedNcxKeepsPublisherOrderAndSkipsMissingTargets()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OEBPS/book.opf'/></rootfiles></container>");
        entries.put("OEBPS/book.opf", "<package><manifest>"
                + "<item id='ncx' href='nav/toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='text/a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OEBPS/nav/toc.ncx", "<ncx><navMap>"
                + "<navPoint><navLabel><text>Родитель</text></navLabel>"
                + "<content src='../text/a.xhtml'/>"
                + "<navPoint><navLabel><text>Дочерний</text></navLabel>"
                + "<content src='../text/a.xhtml#part'/></navPoint></navPoint>"
                + "<navPoint><navLabel><text>Нет такой главы</text></navLabel>"
                + "<content src='../text/b.xhtml'/></navPoint>"
                + "</navMap></ncx>");
        entries.put("OEBPS/text/a.xhtml", "<html><body><p>Начало книги.</p>"
                + "<h2 id='part'>Часть</h2><p>Текст части.</p></body></html>");

        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("ordered.epub", entries), "epub");
        assertEquals(2, book.toc.size());
        assertEquals(3, book.tocDeclaredEntries);
        assertEquals("Родитель", book.toc.get(0).title);
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertEquals(0, book.toc.get(0).level);
        assertEquals("Дочерний", book.toc.get(1).title);
        assertEquals(1, book.toc.get(1).firstPassageIndex);
        assertEquals(1, book.toc.get(1).level);
        assertEquals("Часть", book.passages.get(1).section);
    }

    @Test public void epub3ContainerAnchorsResolveOnlyWithinTheirOwnReadableDescendants()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#chapter'>Глава</a></li>"
                + "<li><a href='a.xhtml#sub'>Раздел</a></li>"
                + "<li><a href='a.xhtml#article'>Статья</a></li>"
                + "<li><a href='a.xhtml#empty'>Пустой контейнер</a></li>"
                + "<li><a href='a.xhtml#duplicate'>Дублированный ID</a></li>"
                + "<li><a href='a.xhtml#shadow'>Поздний пустой дубль</a></li>"
                + "<li><a href='a.xhtml#nontext'>Только script</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body>"
                + "<div id='chapter'><h1>Первая глава</h1><p>Вступление</p>"
                + "<section id='sub'><h2>Подраздел</h2><p>Деталь</p></section>"
                + "<article id='article'><p>Третий текст</p></article></div>"
                + "<div id='empty'><h2>Пустая глава</h2></div><p>После пустой</p>"
                + "<div id='duplicate'><p>Первый дубль</p></div>"
                + "<section id='duplicate'><h2>Дубль без абзаца</h2></section>"
                + "<div id='nontext'><script><p>Скрытый текст</p></script></div>"
                + "<p>После скрипта</p><p id='shadow'>Есть текст</p>"
                + "<div id='shadow'/></body></html>");

        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("containers.epub", entries), "epub");
        assertEquals(7, book.passages.size());
        assertEquals(3, book.toc.size());
        assertEquals("Глава", book.toc.get(0).title);
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertEquals("Раздел", book.toc.get(1).title);
        assertEquals(1, book.toc.get(1).firstPassageIndex);
        assertEquals("Статья", book.toc.get(2).title);
        assertEquals(2, book.toc.get(2).firstPassageIndex);
        assertEquals("После пустой", book.passages.get(3).text);
        assertEquals("После скрипта", book.passages.get(5).text);
    }

    @Test public void epub2NcxContainerIdOpensFirstContainedParagraph() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='ncx' href='toc.ncx' media-type='application/x-dtbncx+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine toc='ncx'><itemref idref='a'/></spine></package>");
        entries.put("OPS/toc.ncx", "<ncx><navMap><navPoint>"
                + "<navLabel><text>Внутри div</text></navLabel>"
                + "<content src='a.xhtml#section'/></navPoint></navMap></ncx>");
        entries.put("OPS/a.xhtml", "<html><body><p>Ранний текст</p>"
                + "<div id='section'><h2>Глава</h2><p>Нужный текст</p></div>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("container-ncx.epub", entries), "epub");
        assertEquals(1, book.toc.size());
        assertEquals(1, book.toc.get(0).firstPassageIndex);
        assertTrue(book.toc.get(0).anchor);
    }

    @Test public void epubExcessiveIdsDisableAnchorNavigationButKeepTextReadable()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol><li>"
                + "<a href='a.xhtml#first'>Начало</a></li></ol></nav></body></html>");
        final StringBuilder xhtml = new StringBuilder("<html><body><p id='first'>Текст</p>");
        for (int i = 0; i < 10_001; i++) {
            xhtml.append("<span id='a").append(i).append("'/>");
        }
        entries.put("OPS/a.xhtml", xhtml.append("</body></html>").toString());
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("many-ids.epub", entries), "epub");
        assertEquals(1, book.passages.size());
        assertTrue(book.toc.isEmpty());
    }

    @Test public void fb2AndDocxExtractWithoutNetwork() throws Exception {
        final File fb2 = write("fiction.fb2", "<?xml version='1.0'?><FictionBook>"
                + "<description><title-info><book-title>Название</book-title></title-info></description>"
                + "<body><section><subtitle>Глава</subtitle><p>Текст книги</p>"
                + "<p>И ещё текст.</p></section></body></FictionBook>");
        final KnowledgeBookText.Result a = KnowledgeBookText.extract(fb2, "fb2");
        assertEquals(2, a.passages.size());
        assertEquals("Глава", a.passages.get(0).section);
        assertEquals(2, a.passages.get(1).number);
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("word/document.xml", "<w:document xmlns:w='urn:test'><w:body>"
                + "<w:p><w:r><w:t>Первый</w:t></w:r><w:r><w:t> текст</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>Второй</w:t></w:r></w:p></w:body></w:document>");
        final KnowledgeBookText.Result b = KnowledgeBookText.extract(
                writeZip("sample.docx", entries), "docx");
        assertEquals(2, b.passages.size());
        assertEquals("Первый текст", b.passages.get(0).text);
    }

    @Test public void xmlExternalEntitiesAndArchiveTraversalAreRejected() throws Exception {
        final File entity = write("bad.fb2", "<?xml version='1.0'?>"
                + "<!DOCTYPE FictionBook [<!ENTITY spy SYSTEM 'file:///etc/passwd'>]>"
                + "<FictionBook><body><p>&spy;</p></body></FictionBook>");
        reject(entity, "fb2");
        final Map<String, String> zip = new LinkedHashMap<>();
        zip.put("../escape", "bad");
        zip.put("word/document.xml", "<document><p>test</p></document>");
        reject(writeZip("bad.docx", zip), "docx");
    }

    @Test public void standaloneXhtmlImportsOnlyBodyTextWithVerifiableIdentity() throws Exception {
        final String xhtml = "<?xml version='1.0' encoding='UTF-8'?>"
                + "<html xmlns='http://www.w3.org/1999/xhtml'>"
                + "<head><title>Название страницы</title><p>Чужой текст заголовка</p></head>"
                + "<body><h2>Раздел книги</h2>"
                + "<p>Первый <em>дословный</em> абзац.</p>"
                + "<ul><li>Второй текстовый пункт</li></ul>"
                + "<script><p>Скрытый скрипт</p></script>"
                + "<p>Последний абзац</p></body></html>";
        final KnowledgeBookText.Result parsed = KnowledgeBookText.extract(
                write("manual.xhtml", xhtml), "xhtml");
        assertEquals(3, parsed.passages.size());
        assertEquals("Раздел книги", parsed.passages.get(0).section);
        assertEquals("Первый дословный абзац.", parsed.passages.get(0).text);
        assertEquals("Второй текстовый пункт", parsed.passages.get(1).text);
        assertEquals("Последний абзац", parsed.passages.get(2).text);
        assertTrue(parsed.search("Скрытый", 10).isEmpty());
        assertTrue(parsed.search("Чужой", 10).isEmpty());
        assertTrue(parsed.toc.isEmpty());
        assertTrue(parsed.publisherPages.isEmpty());

        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("xhtml-library"));
        final KnowledgeBookStore.Book imported = store.importBook(
                new ByteArrayInputStream(xhtml.getBytes(StandardCharsets.UTF_8)), "Руководство.xhtml");
        assertEquals("xhtml", imported.extension);
        assertEquals("Руководство.xhtml", imported.title);
        assertEquals(1, store.list().size());
        store.verify(imported);
        assertNotNull(KnowledgeBookReadingPosition.key(imported.file.getName()));
        assertTrue(KnowledgeBookReadingPosition.matchesSource(
                imported.file.getName(), imported.file.getName().substring(0, 64)));
        assertFalse(KnowledgeBookReadingPosition.matchesSource(
                imported.file.getName(), "0".repeat(64)));
    }

    @Test public void standaloneXhtmlRejectsHtml5DtdWrongNamespaceAndMissingBody()
            throws Exception {
        final String ns = "http://www.w3.org/1999/xhtml";
        reject(write("html-not-xhtml.xhtml", "<html><body><p>Текст</p></body></html>"), "xhtml");
        reject(write("malformed.xhtml", "<html xmlns='" + ns + "'><body><p>Текст"), "xhtml");
        reject(write("wrong-body.xhtml", "<html xmlns='" + ns + "'>"
                + "<body xmlns='urn:foreign'><p>Текст</p></body></html>"), "xhtml");
        reject(write("wrong-paragraph.xhtml", "<html xmlns='" + ns + "'>"
                + "<body><p xmlns='urn:foreign'>Текст</p></body></html>"), "xhtml");
        reject(write("head-only.xhtml", "<html xmlns='" + ns + "'>"
                + "<head><p>Не текст книги</p></head></html>"), "xhtml");
        reject(write("script-only.xhtml", "<html xmlns='" + ns + "'>"
                + "<body><script><p>Не читать</p></script></body></html>"), "xhtml");
        reject(write("xxe.xhtml", "<!DOCTYPE html [<!ENTITY spy SYSTEM 'file:///etc/passwd'>]>"
                + "<html xmlns='" + ns + "'><body><p>&spy;</p></body></html>"), "xhtml");
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("reject-xhtml"));
        try {
            store.importBook(new ByteArrayInputStream(("<html xmlns='" + ns + "'>"
                    + "<body><p>Текст</p></body></html>").getBytes(StandardCharsets.UTF_8)),
                    "untrusted.html");
            fail("Generic HTML must not be accepted as strict XHTML");
        } catch (IOException expected) { /* HTML5 importer is a separate backlog task. */ }
        try {
            store.importBook(new ByteArrayInputStream(("<html xmlns='" + ns + "'>"
                    + "<body><p>Не закрыт</body></html>").getBytes(StandardCharsets.UTF_8)),
                    "broken.xhtml");
            fail("Malformed XHTML must not be stored");
        } catch (IOException expected) { /* Staged invalid source must be removed. */ }
        assertTrue(store.list().isEmpty());
    }

    @Test public void standaloneXhtmlTableCellsAndCaptionAreDistinctCitablePassages()
            throws Exception {
        final String source = "<html xmlns='http://www.w3.org/1999/xhtml'><body>"
                + "<h2>Данные</h2><table id='table'>"
                + "<caption id='caption'>Таблица <em>1</em></caption>"
                + "<thead><tr><th>Показатель</th><th>Значение</th></tr></thead>"
                + "<tbody><tr><td id='name'>Масса <em>тела</em></td>"
                + "<td><p>Первый</p><p>Второй</p></td></tr>"
                + "<tr><td/><td>Третий<br/>элемент</td></tr></tbody>"
                + "</table><p>После таблицы</p></body></html>";
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                write("table.xhtml", source), "xhtml");
        assertEquals(7, book.passages.size());
        assertEquals("Данные", book.passages.get(0).section);
        assertEquals("подпись таблицы", book.passages.get(0).unit);
        assertEquals("Таблица 1", book.passages.get(0).text);
        assertEquals("ячейка", book.passages.get(1).unit);
        assertEquals("Показатель", book.passages.get(1).text);
        assertEquals("Значение", book.passages.get(2).text);
        assertEquals("Масса тела", book.passages.get(3).text);
        assertEquals("Первый Второй", book.passages.get(4).text);
        assertEquals("Третий элемент", book.passages.get(5).text);
        assertEquals("абзац", book.passages.get(6).unit);
        assertEquals("После таблицы", book.passages.get(6).text);
        assertEquals(7, book.passages.get(6).number);
        assertEquals(1, book.search("Третий", 5).size());
        assertEquals("table.xhtml — Данные, ячейка 6",
                book.passages.get(5).citation("table.xhtml"));
    }

    @Test public void epubTocCanResolveUniqueTableCellAndCaptionAnchors() throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#table'>Таблица целиком</a></li>"
                + "<li><a href='a.xhtml#cap'>Подпись</a></li>"
                + "<li><a href='a.xhtml#cell'>Ячейка</a></li>"
                + "<li><a href='a.xhtml#inside'>Внутри ячейки</a></li>"
                + "<li><a href='a.xhtml#duplicate'>Дубликат</a></li>"
                + "<li><a href='a.xhtml#emptyTable'>Пустая таблица</a></li>"
                + "</ol></nav><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#cell'>12</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><table id='table'>"
                + "<caption id='cap'>Измерения</caption>"
                + "<tr><td id='cell'>42<span id='inside'> единицы</span></td>"
                + "<td id='duplicate'>100</td></tr>"
                + "<tr><td id='duplicate'>Не выбирать</td></tr>"
                + "</table><table id='emptyTable'/><p>Дальше</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("table-toc.epub", entries), "epub");
        assertEquals(4, book.toc.size());
        assertEquals(6, book.tocDeclaredEntries);
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertEquals(0, book.toc.get(1).firstPassageIndex);
        assertEquals(1, book.toc.get(2).firstPassageIndex);
        assertEquals(1, book.toc.get(3).firstPassageIndex);
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals("12", book.publisherPages.get(0).label);
        assertEquals(1, book.publisherPages.get(0).firstPassageIndex);
        assertEquals("подпись таблицы", book.passages.get(0).unit);
        assertEquals("ячейка", book.passages.get(1).unit);
    }

    @Test public void nestedOrMalformedXhtmlTablesFailClosed() throws Exception {
        final String start = "<html xmlns='http://www.w3.org/1999/xhtml'><body>";
        final String end = "</body></html>";
        reject(write("nested-table.xhtml", start + "<table><tr><td>До"
                + "<table><tr><td>Внутри</td></tr></table></td></tr></table>"
                + end), "xhtml");
        reject(write("table-in-p.xhtml", start + "<p>До<table><tr><td>Нет</td>"
                + "</tr></table></p>" + end), "xhtml");
        reject(write("cell-outside-row.xhtml", start + "<table><td>Нет</td></table>"
                + end), "xhtml");
        reject(write("nested-row.xhtml", start + "<table><tr><tr><td>Нет</td>"
                + "</tr></tr></table>" + end), "xhtml");
        reject(write("foreign-cell.xhtml", start + "<table><tr>"
                + "<td xmlns='urn:foreign'>Нет</td></tr></table>" + end), "xhtml");
        reject(write("misplaced-caption.xhtml", start + "<table><tbody><caption>Нет</caption>"
                + "<tr><td>После</td></tr></tbody></table>" + end), "xhtml");
        final KnowledgeBookText.Result onlyParagraph = KnowledgeBookText.extract(
                write("no-table.xhtml", start + "<td>Не цитировать</td>"
                        + "<p>Только абзац</p>" + end), "xhtml");
        assertEquals(1, onlyParagraph.passages.size());
        assertEquals("Только абзац", onlyParagraph.passages.get(0).text);
    }

    @Test public void standaloneXhtmlFigureCaptionsAndDefinitionsAreSeparateSourceText()
            throws Exception {
        final String source = "<html xmlns='http://www.w3.org/1999/xhtml'><body>"
                + "<h2>Словарь</h2><figure id='illustration'><img alt='Не текст оригинала'/>"
                + "<figcaption id='figcaption'>Схема <span id='label'>потока</span>"
                + "<p>Пояснение</p></figcaption></figure>"
                + "<dl id='glossary'><dt id='term'>Энтропия</dt>"
                + "<dd id='definition'><p>Мера</p><p>неопределённости</p></dd>"
                + "<dt/><dd>Второе определение<br/>пример</dd></dl>"
                + "<p>Обычный абзац</p></body></html>";
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                write("figures.xhtml", source), "xhtml");
        assertEquals(5, book.passages.size());
        assertEquals("подпись иллюстрации", book.passages.get(0).unit);
        assertEquals("Схема потока Пояснение", book.passages.get(0).text);
        assertFalse(book.passages.get(0).text.contains("Не текст оригинала"));
        assertEquals("термин", book.passages.get(1).unit);
        assertEquals("Энтропия", book.passages.get(1).text);
        assertEquals("определение", book.passages.get(2).unit);
        assertEquals("Мера неопределённости", book.passages.get(2).text);
        assertEquals("определение", book.passages.get(3).unit);
        assertEquals("Второе определение пример", book.passages.get(3).text);
        assertEquals("абзац", book.passages.get(4).unit);
        assertEquals("Обычный абзац", book.passages.get(4).text);
        assertEquals("figures.xhtml — Словарь, термин 2",
                book.passages.get(1).citation("figures.xhtml"));
        assertEquals(1, book.search("неопределённости", 5).size());
    }

    @Test public void epubNavAndPublisherPageResolveOnlyRealFigureAndDefinitionAnchors()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#figure'>Рисунок</a></li>"
                + "<li><a href='a.xhtml#caption'>Подпись</a></li>"
                + "<li><a href='a.xhtml#glossary'>Глоссарий</a></li>"
                + "<li><a href='a.xhtml#term'>Термин</a></li>"
                + "<li><a href='a.xhtml#inside'>Внутри определения</a></li>"
                + "<li><a href='a.xhtml#duplicate'>Повтор ID</a></li>"
                + "<li><a href='a.xhtml#emptyFigure'>Пустой рисунок</a></li>"
                + "</ol></nav><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#inside'>18</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><figure id='figure'>"
                + "<img alt='Не использовать'/><figcaption id='caption'>Рис. 1</figcaption>"
                + "</figure><figure id='emptyFigure'><img alt='Без подписи'/></figure>"
                + "<dl id='glossary'><dt id='term'>Слово</dt><dd>"
                + "Значение <span id='inside'>слова</span></dd>"
                + "<dt id='duplicate'>Первое</dt><dd id='duplicate'>Второе</dd></dl>"
                + "<p>После</p></body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("figures-nav.epub", entries), "epub");
        assertEquals(7, book.tocDeclaredEntries);
        assertEquals(5, book.toc.size());
        assertEquals(0, book.toc.get(0).firstPassageIndex);
        assertEquals(0, book.toc.get(1).firstPassageIndex);
        assertEquals(1, book.toc.get(2).firstPassageIndex);
        assertEquals(1, book.toc.get(3).firstPassageIndex);
        assertEquals(2, book.toc.get(4).firstPassageIndex);
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals(2, book.publisherPages.get(0).firstPassageIndex);
        assertEquals("определение", book.passages.get(2).unit);
    }

    @Test public void malformedOrForeignFigureAndDefinitionsFailClosed() throws Exception {
        final String begin = "<html xmlns='http://www.w3.org/1999/xhtml'><body>";
        final String end = "</body></html>";
        reject(write("nested-figure.xhtml", begin + "<figure><figure>"
                + "<figcaption>Текст</figcaption></figure></figure>" + end), "xhtml");
        reject(write("figure-in-p.xhtml", begin + "<p>До<figure>"
                + "<figcaption>Текст</figcaption></figure></p>" + end), "xhtml");
        reject(write("misplaced-figcaption.xhtml", begin + "<figure><div>"
                + "<figcaption>Текст</figcaption></div></figure>" + end), "xhtml");
        reject(write("two-figcaptions.xhtml", begin + "<figure>"
                + "<figcaption>Одна</figcaption><figcaption>Две</figcaption>"
                + "</figure>" + end), "xhtml");
        reject(write("foreign-figcaption.xhtml", begin + "<figure>"
                + "<figcaption xmlns='urn:foreign'>Чужая</figcaption></figure>" + end), "xhtml");
        reject(write("nested-dl.xhtml", begin + "<dl><dt>Термин</dt><dd>"
                + "<dl><dt>Другой</dt><dd>Текст</dd></dl></dd></dl>" + end), "xhtml");
        reject(write("indirect-definition.xhtml", begin + "<dl><div>"
                + "<dt>Термин</dt></div></dl>" + end), "xhtml");
        reject(write("foreign-definition.xhtml", begin + "<dl><dd"
                + " xmlns='urn:foreign'>Текст</dd></dl>" + end), "xhtml");
        final KnowledgeBookText.Result withoutCaption = KnowledgeBookText.extract(
                write("image-only.xhtml", begin + "<figure><img alt='Скрытый'/>"
                        + "</figure><p>Только исходный текст</p>" + end), "xhtml");
        assertEquals(1, withoutCaption.passages.size());
        assertEquals("Только исходный текст", withoutCaption.passages.get(0).text);
    }

    @Test public void standaloneXhtmlPrePreservesSourceIndentationAndLineBreaks()
            throws Exception {
        final String source = "<html xmlns='http://www.w3.org/1999/xhtml'><body>"
                + "<h2>Код</h2><pre id='listing'>\n"
                + "  <code id='language'>if (x &lt; 2) {\n"
                + "    <span id='inner'>x++;</span>\n"
                + "  }</code><br/>done\n  \n</pre>"
                + "<p>Пример <code>в строке</code>.</p></body></html>";
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                write("code.xhtml", source), "xhtml");
        assertEquals(2, book.passages.size());
        assertEquals("Код", book.passages.get(0).section);
        assertEquals("код", book.passages.get(0).unit);
        assertEquals("  if (x < 2) {\n    x++;\n  }\ndone", book.passages.get(0).text);
        assertEquals("абзац", book.passages.get(1).unit);
        assertEquals("Пример в строке.", book.passages.get(1).text);
        assertEquals(1, book.search("x++;", 5).size());
        assertEquals("code.xhtml — Код, код 1", book.passages.get(0).citation("code.xhtml"));
    }

    @Test public void epubNavigationResolvesPreAndNestedCodeOnlyWhenTextExists()
            throws Exception {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml", "<container><rootfiles>"
                + "<rootfile full-path='OPS/book.opf'/></rootfiles></container>");
        entries.put("OPS/book.opf", "<package><manifest>"
                + "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>"
                + "<item id='a' href='a.xhtml' media-type='application/xhtml+xml'/>"
                + "</manifest><spine><itemref idref='a'/></spine></package>");
        entries.put("OPS/nav.xhtml", "<html xmlns:epub='http://www.idpf.org/2007/ops'>"
                + "<body><nav epub:type='toc'><ol>"
                + "<li><a href='a.xhtml#pre'>Блок кода</a></li>"
                + "<li><a href='a.xhtml#code'>Вложенный code</a></li>"
                + "<li><a href='a.xhtml#span'>Вложенный span</a></li>"
                + "<li><a href='a.xhtml#empty'>Пустой блок</a></li>"
                + "<li><a href='a.xhtml#outside'>Вне блока</a></li>"
                + "<li><a href='a.xhtml#duplicate'>Повтор ID</a></li>"
                + "</ol></nav><nav epub:type='page-list'><ol>"
                + "<li><a href='a.xhtml#code'>23</a></li>"
                + "</ol></nav></body></html>");
        entries.put("OPS/a.xhtml", "<html><body><pre id='pre'><code id='code'>"
                + "line 1\n<span id='span'>line 2</span></code></pre>"
                + "<pre id='empty'>\n  \n</pre><code id='outside'>Не блок</code>"
                + "<p id='duplicate'>Абзац</p><p id='duplicate'>Повтор</p>"
                + "</body></html>");
        final KnowledgeBookText.Result book = KnowledgeBookText.extract(
                writeZip("pre-nav.epub", entries), "epub");
        assertEquals(3, book.passages.size());
        assertEquals(6, book.tocDeclaredEntries);
        assertEquals(3, book.toc.size());
        for (final KnowledgeBookText.NavigationEntry item : book.toc) {
            assertEquals(0, item.firstPassageIndex);
            assertTrue(item.anchor);
        }
        assertEquals(1, book.pageDeclaredEntries);
        assertEquals(1, book.publisherPages.size());
        assertEquals(0, book.publisherPages.get(0).firstPassageIndex);
        assertEquals("код", book.passages.get(0).unit);
        assertEquals("line 1\nline 2", book.passages.get(0).text);
    }

    @Test public void unsafeOrUnboundedXhtmlPreIsRejected() throws Exception {
        final String begin = "<html xmlns='http://www.w3.org/1999/xhtml'><body>";
        final String end = "</body></html>";
        reject(write("pre-in-p.xhtml", begin + "<p>До<pre>Нет</pre></p>"
                + end), "xhtml");
        reject(write("nested-pre.xhtml", begin + "<pre>До<pre>Нет</pre></pre>"
                + end), "xhtml");
        reject(write("script-in-pre.xhtml", begin + "<pre>До<script>Нет</script>"
                + "после</pre>" + end), "xhtml");
        reject(write("style-in-pre.xhtml", begin + "<pre><style>Нет</style>"
                + "после</pre>" + end), "xhtml");
        reject(write("foreign-pre.xhtml", begin + "<pre xmlns='urn:foreign'>"
                + "Нет</pre>" + end), "xhtml");
        reject(write("too-large-pre.xhtml", begin + "<pre>" + "X".repeat(20_001)
                + "</pre>" + end), "xhtml");
        final StringBuilder breaks = new StringBuilder(begin).append("<pre>");
        for (int i = 0; i < 20_001; i++) breaks.append("<br/>");
        breaks.append("</pre>").append(end);
        reject(write("too-many-breaks.xhtml", breaks.toString()), "xhtml");
        final KnowledgeBookText.Result plain = KnowledgeBookText.extract(
                write("pre-literal.txt", "<pre>Это буквальный текст</pre>"), "txt");
        assertEquals("абзац", plain.passages.get(0).unit);
        assertEquals("<pre>Это буквальный текст</pre>", plain.passages.get(0).text);
    }

    @Test public void invalidUtf8AndOversizedTextAreRejected() throws Exception {
        final File invalid = temp.newFile("invalid.txt");
        try (FileOutputStream out = new FileOutputStream(invalid)) { out.write(new byte[]{(byte) 0xff}); }
        reject(invalid, "txt");
        final String huge = "X".repeat(2_000_010);
        reject(write("huge.md", huge), "md");
        reject(write("bad-heading.md", "# " + "H".repeat(241) + "\nОбычный текст"), "md");
        reject(write("bad-heading.fb2", "<FictionBook><body><section><title><p>"
                + "H".repeat(241) + "</p></title><p>Текст</p></section></body></FictionBook>"), "fb2");
    }

    @Test public void storedBooksAreDeduplicatedAndRemovable() throws Exception {
        final KnowledgeBookStore store = new KnowledgeBookStore(temp.newFolder("library"));
        final byte[] content = "# Книга\nЗаметка из книги".getBytes(StandardCharsets.UTF_8);
        final KnowledgeBookStore.Book first = store.importBook(new ByteArrayInputStream(content), "Оригинал.md");
        final KnowledgeBookStore.Book second = store.importBook(new ByteArrayInputStream(content), "Копия.md");
        assertEquals(first.file, second.file);
        assertEquals("Оригинал.md", second.title);
        assertEquals(1, store.list().size());
        store.remove(first);
        assertTrue(store.list().isEmpty());
        try {
            store.importBook(new ByteArrayInputStream("bad".getBytes(StandardCharsets.UTF_8)), "book.pdf");
            fail("Invalid PDF accepted");
        } catch (IOException expected) { /* Bogus PDF is never imported. */ }
    }

    private File write(final String name, final String content) throws Exception {
        final File file = temp.newFile(name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private File writeZip(final String name, final Map<String, String> entries) throws Exception {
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

    private static void reject(final File file, final String ext) throws Exception {
        try { KnowledgeBookText.extract(file, ext); fail("Invalid book accepted"); }
        catch (IOException expected) { /* Fail closed. */ }
    }
}
