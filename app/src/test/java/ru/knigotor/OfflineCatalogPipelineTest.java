package ru.knigotor;

import android.content.Context;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.SparseZip;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class OfflineCatalogPipelineTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void importsIndexFindsBookAndExtractsItsContents() throws IOException {
        // Original fictional test data; the ZIP/INPX files only exist while this test runs.
        String title = "Лунный переплёт";
        byte[] book = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\">"
                + "<body><section><p>Библиотекарь привёз на Луну запасной переплёт.</p>"
                + "</section></body></FictionBook>").getBytes(StandardCharsets.UTF_8);
        File archive = temporary.newFile("fixture-books.zip");
        writeZip(archive, "fixture.fb2", book);

        File index = temporary.newFile("fixture.inpx");
        // Standard INPX column order. The .inp entry name selects the payload archive.
        String row = String.join("\u0004", "Лунная,Мира,", "sf", title, "", "", "fixture",
                Integer.toString(book.length), "1", "0", "fb2", "2026-01-01", "ru", "", "");
        writeZip(index, "fixture-books.inp", (row + "\n").getBytes(StandardCharsets.UTF_8));

        Context context = RuntimeEnvironment.getApplication();
        String source = "synthetic-catalog";
        // An in-memory Android SQLite/FTS4 database; no application state or network is needed.
        try (CatalogDb database = new CatalogDb(context, null)) {
            assertEquals(1L, database.replaceCatalog(source, index));
            assertTrue(database.search(source, "несуществующееслово", 10, 0).isEmpty());

            List<Inpx.Book> matches = database.search(source, "ЛУННЫЙ", 10, 0);
            assertEquals(1, matches.size());
            Inpx.Book found = matches.get(0);
            assertEquals(title, found.title);
            assertEquals(archive.getName(), found.archive);
            assertEquals("fixture.fb2", found.file);
            assertEquals("ru", found.language);
            assertEquals(book.length, found.size);

            ByteArrayOutputStream extracted = new ByteArrayOutputStream();
            File selectedArchive = new File(temporary.getRoot(), found.archive);
            try (RandomAccessFile file = new RandomAccessFile(selectedArchive, "r")) {
                SparseZip.extract((offset, bytes, start, length) -> {
                    file.seek(offset);
                    file.readFully(bytes, start, length);
                }, file.length(), found.file, extracted);
            }
            assertArrayEquals(book, extracted.toByteArray());
        }
    }

    @Test public void findsLastEntryInLargeIndex() throws IOException {
        File index = temporary.newFile("large.inpx");
        int count = 10000;
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(index))) {
            zip.putNextEntry(new ZipEntry("large.inp"));
            for (int i = 1; i <= count; i++) {
                String id = Integer.toString(i);
                String title = i == count ? "Лунный маяк" : "Том " + id;
                String row = String.join("\u0004", "Лунная,Мира,", "sf", title, "", "", id,
                        "100", id, "0", "fb2", "2026-01-01", "ru", "", "");
                zip.write((row + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        try (CatalogDb database = new CatalogDb(RuntimeEnvironment.getApplication(), null)) {
            long[] last = {0, 0};
            assertEquals(count, database.replaceCatalog("large", index, Collections.emptyList(), (n, bytes, total) -> {
                assertTrue(n >= last[0]);
                if (total > 0) {
                    assertTrue(bytes >= last[1] && bytes <= total);
                    last[1] = bytes;
                } else assertEquals(count, n);
                last[0] = n;
            }));
            assertEquals(count, last[0]);
            assertTrue(last[1] > 0);
            org.junit.Assert.assertThrows(java.io.InterruptedIOException.class, () ->
                    database.replaceCatalog("replacement", index, Collections.emptyList(), (n, bytes, total) -> {
                        throw new java.io.InterruptedIOException();
                    }));
            List<Inpx.Book> matches = database.search("large", "маяк", 10, 0);
            assertEquals(1, matches.size());
            assertEquals(count + ".fb2", matches.get(0).file);
        }
    }

    @Test public void groupsKnownOmnibusAcrossPagesButKeepsStandalone() throws IOException {
        String title = "Отказ всех систем";
        String author = "Уэллс Марта";
        Inpx.Book first = new Inpx.Book(title + " [сборник litres]", author, "Дневники КиллерБота",
                "sf", "ru", "a.zip", "1.fb2", 100);
        Inpx.Book second = new Inpx.Book(title + "[сборник][All Systems Red][Artificial Condition]",
                author, "Fanzon. Наш выбор", "sf", "ru", "b.zip", "2.fb2", 200);
        Inpx.Book standalone = new Inpx.Book(title, author, "", "sf", "ru", "a.zip", "3.fb2", 90);
        Context context = RuntimeEnvironment.getApplication();
        try (CatalogDb a = new CatalogDb(context, null); CatalogDb b = new CatalogDb(context, null)) {
            a.replaceDirect("flib", Collections.singletonList(first));
            b.replaceDirect("lib", Collections.singletonList(second));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("flib", a),
                    new CatalogSearch.Source("lib", b));
            CatalogSearch.Query query = new CatalogSearch.Query("отказ всех систем", "", "", "", null,
                    CatalogDb.ORDER_DEFAULT, 0);
            CatalogSearch.Pages pages = new CatalogSearch.Pages(sources, query);
            CatalogSearch.Hit hit = pages.next(1).get(0);
            assertTrue(pages.next(1).isEmpty());
            assertEquals(title, hit.workTitle);
            assertTrue(hit.workIsCollection);
            assertEquals(2, CatalogSearch.variants(sources, hit).size());
            assertEquals(1, CatalogSearch.variants(Collections.singletonList(hit.source), hit).size());
            a.replaceDirect("flib", Arrays.asList(first, standalone));
            assertEquals(2, new CatalogSearch.Pages(sources, query).next(10).size());
        }
    }

    @Test public void rankedSearchAndScopedDownloads() throws IOException {
        UiLanguage.initialize(RuntimeEnvironment.getApplication());
        Context context = RuntimeEnvironment.getApplication();
        UiLanguage.setPreference(context, "ru");
        String title = "Капитанская дочка";
        String author = "Александр Пушкин";
        Inpx.Book exact = new Inpx.Book(title, author, "", "sf", "ru", "a.zip", "1.fb2", 123);
        Inpx.Book other = new Inpx.Book(title, author, "", "sf", "en", "b.zip", "2.fb2", 200);
        Inpx.Book volume = new Inpx.Book(title + " и другие", author, "", "sf", "ru", "b.zip", "3.fb2", 300);
        try (CatalogDb first = new CatalogDb(context, null); CatalogDb second = new CatalogDb(context, null)) {
            first.replaceDirect("flib", Arrays.asList(volume, other, exact));
            second.replaceDirect("lib", Arrays.asList(volume, exact));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("flib", first),
                    new CatalogSearch.Source("lib", second));
            for (String text : Arrays.asList("Пушкин " + title, title + " Пушкин")) {
                assertEquals("1.fb2", first.search("flib", text, 1, 0).get(0).file);
                CatalogSearch.Query query = new CatalogSearch.Query(text, "", "", "", null, CatalogDb.ORDER_DEFAULT, 0);
                CatalogSearch.Hit hit = new CatalogSearch.Pages(sources, query).next(1).get(0);
                assertEquals("1.fb2", hit.book.file);
                List<CatalogSearch.Source> selected = CatalogSearch.cardSources(sources, hit.sourceId, hit);
                assertEquals(1, selected.size());
                for (CatalogSearch.Hit variant : CatalogSearch.variants(selected, hit))
                    assertEquals(hit.sourceId, variant.sourceId);
                assertTrue(CatalogSearch.cardSources(sources, "stale", hit).isEmpty());
                assertEquals(2, CatalogSearch.cardSources(sources, null, hit).size());
            }
        }
    }

    @Test public void preservesExtensionsAndHandlesHiddenOriginals() {
        assertEquals("Книга (12).fb2", SavedNames.withExtensionLast("Книга.fb2", "Книга.fb2 (12)"));
        assertEquals("Книга (1).fb2", SavedNames.withExtensionLast("Книга.fb2", "Книга (1).fb2"));
        assertEquals("Книга.txt", SavedNames.withExtensionLast("Книга.fb2", "Книга.txt"));
        assertEquals("Книга (1).fb2", SavedNames.normalized("Книга.fb2 (1)"));
        assertEquals("Книга (1).fb2", SavedNames.normalized("Книга (1).fb2"));
        assertEquals("Книга (2).fb2", SavedNames.unique("Книга.fb2", new java.util.HashSet<>(
                Arrays.asList("Книга.fb2", "Книга (1).fb2"))));
        assertEquals("Книга.fb2", SavedNames.unique("Книга.fb2", Collections.emptySet()));
        assertEquals("Книга (5).fb2", SavedNames.unique("Книга.fb2", Collections.singleton("Книга (4).fb2")));
        assertEquals("Книга.fb2", SavedNames.unique("Книга.fb2", Collections.singleton("Книга (1).epub")));
    }

    @Test public void showsEstimatesAfterReadingEnoughData() {
        UiLanguage.initialize(RuntimeEnvironment.getApplication());
        String early = AutomaticIndex.importStatus(800, 1, 100, 4000);
        assertTrue(early, early.endsWith(UiLanguage.text(R.string.index_read_percent, 1)));
        String minutes = AutomaticIndex.importStatus(800, 25, 100, 40000);
        assertTrue(minutes, minutes.contains(UiLanguage.text(R.string.index_minutes, 2)));
        String status = AutomaticIndex.importStatus(800, 25, 100, 4000);
        for (String part : Arrays.asList("800", "25%", "200", "12")) assertTrue(status, status.contains(part));
    }

    private static void writeZip(File file, String name, byte[] contents) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(contents);
            zip.closeEntry();
        }
    }
}
