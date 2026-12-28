package ru.knigotor;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.Base64;
import ru.knigotor.core.OpdsClient;
import android.graphics.Bitmap;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.SeriesOrder;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BookCoversTest {
    @Test public void savedFileIsUsedOnShelfAndCatalogOffline() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        BookCovers.setEnabled(context, false);
        BookCovers covers = BookCovers.get(context);
        Uri uri = Uri.parse("content://books/saved.fb2");
        Inpx.Book book = book("Сохранённая книга");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        assertTrue(Bitmap.createBitmap(58, 83, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, data));
        shadowOf(context.getContentResolver()).registerInputStream(uri,
                EmbeddedCoverTest.fb2("#front", Base64.getEncoder().encodeToString(data.toByteArray())));
        ShelfFiles.record(context, uri, "saved.fb2", "application/x-fictionbook+xml", book.title, book.author, "ru");
        CompletableFuture<Bitmap> shelf = new CompletableFuture<>();
        covers.loadSaved(ShelfFiles.items(context).get(0), shelf::complete);
        Bitmap artwork = await(shelf);
        assertNotNull(artwork);
        assertEquals(58, artwork.getWidth());
        CompletableFuture<Bitmap> catalog = new CompletableFuture<>();
        covers.catalogPreviews().load(book, catalog::complete);
        assertSame(artwork, await(catalog));
    }

    @Test public void cardReadsCachedPiecesOnceAndOnlyForTheRightEdition() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        BookCovers.setEnabled(context, false);
        BookCovers covers = BookCovers.get(context);
        Inpx.Book book = book("Фрагменты");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        Bitmap.createBitmap(72, 93, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, data);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        BookCovers.PieceReader reader = (candidate, network) -> {
            assertFalse(network);
            assertSame(book, candidate);
            reads.incrementAndGet();
            return data.toByteArray();
        };
        CompletableFuture<Bitmap> card = new CompletableFuture<>();
        covers.loadCard("first", book, "", reader, card::complete);
        Bitmap art = await(card);
        assertEquals(72, art.getWidth());
        CompletableFuture<Bitmap> catalog = new CompletableFuture<>();
        covers.catalogPreviews().load("first", book, catalog::complete);
        assertSame(art, await(catalog));
        CompletableFuture<Bitmap> second = new CompletableFuture<>();
        covers.loadCard("first", book, "", reader, second::complete);
        assertSame(art, await(second));
        assertEquals(1, reads.get());
        CompletableFuture<Bitmap> other = new CompletableFuture<>();
        covers.cachedBook("second", book, other::complete);
        assertNull(await(other));
    }

    @Test public void missingOfflinePieceCanBeRetriedAndClosingCardCancelsReader() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        BookCovers.setEnabled(context, false);
        BookCovers covers = BookCovers.get(context);
        Inpx.Book book = book("Прерванная загрузка");
        CompletableFuture<Bitmap> missing = new CompletableFuture<>();
        covers.loadCard("fixture", book, "", (item, network) -> {
            assertFalse(network);
            throw new java.io.IOException("Not cached");
        }, missing::complete);
        assertNull(await(missing));
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch interrupted = new java.util.concurrent.CountDownLatch(1);
        CompletableFuture<Bitmap> reply = new CompletableFuture<>();
        BookCovers.Request pending = covers.loadCard("fixture", book, "", (item, network) -> {
            started.countDown();
            try {
                Thread.sleep(5000);
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                throw new java.io.InterruptedIOException();
            }
            return null;
        }, reply::complete);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        pending.cancel();
        assertTrue(interrupted.await(2, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(reply.isDone());
    }

    @Test public void additionalCatalogsRequireBothAuthorAndTitleAndSafeIds() throws Exception {
        BookCovers.Query query = new BookCovers.Query("The Time Machine", "H. G. Wells", "", "en",
                Collections.emptyList(), Collections.emptyList(), "", 0);
        JSONObject row = new JSONObject().put("identifier", "machine01").put("title", "The Time Machine")
                .put("creator", "Another Author");
        JSONArray items = new JSONArray().put(row);
        assertNull(BookCovers.matchArchive(items, query));
        row.put("creator", new JSONArray().put("Wells, H. G., 1866-1946"));
        assertEquals("machine01", BookCovers.matchArchive(items, query));
        row.put("identifier", "../other");
        assertNull(BookCovers.matchArchive(items, query));
        String feed = "<feed xmlns='http://www.w3.org/2005/Atom'><entry>"
                + "<id>https://www.gutenberg.org/ebooks/35.opds</id><title>The Time Machine</title>"
                + "<content type='text'>H. G. Wells</content><link type='application/atom+xml;profile=opds-catalog'"
                + " rel='subsection' href='/ebooks/35.opds'/></entry></feed>";
        assertEquals("35", BookCovers.matchGutenberg(parse(feed), query));
        assertNull(BookCovers.matchGutenberg(parse(feed.replace("Wells", "Other")), query));
        assertNull(BookCovers.matchGutenberg(parse(feed.replace("Time Machine", "Time")), query));
        assertNull(BookCovers.matchGutenberg(parse(feed.replace("www.gutenberg.org", "example.org")), query));
    }

    private static OpdsClient.Feed parse(String xml) throws Exception {
        return OpdsClient.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),
                URI.create("https://www.gutenberg.org/ebooks/search.opds/"));
    }

    @Test public void cardAndPreviewsReuseAnIsbnCoverOfflineWithoutMixingStandaloneAndCollection() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        BookCovers.setEnabled(context, false);
        BookCovers covers = BookCovers.get(context);
        String isbn = "9785041052386";
        StringBuilder key = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(("isbn\n" + isbn).getBytes(StandardCharsets.UTF_8)))
            key.append(String.format("%02x", b & 255));
        File directory = new File(context.getCacheDir(), "book-covers-v1");
        directory.mkdirs();
        try (FileOutputStream stream = new FileOutputStream(new File(directory, key + ".cover"))) {
            assertTrue(Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, stream));
        }

        CompletableFuture<Bitmap> card = new CompletableFuture<>();
        covers.loadBook(book("Отказ всех систем [сборник litres]"), isbn, null, card::complete);
        Bitmap art = await(card);
        assertNotNull(art);
        CompletableFuture<Bitmap> row = new CompletableFuture<>();
        covers.discovery().load(book("Отказ всех систем[сборник][All Systems Red][Artificial Condition]"), row::complete);
        assertSame(art, await(row));
        CompletableFuture<Bitmap> standalone = new CompletableFuture<>();
        covers.discovery().load(book("Отказ всех систем"), standalone::complete);
        assertNull(await(standalone));
    }

    @Test public void onlyConfirmedOmnibusesUseTheEditionImage() {
        assertEquals(253933L, edition("Отказ всех систем [сборник litres]", null));
        assertEquals(253933L, edition("Отказ всех систем[сборник][All Systems Red][Artificial Condition]", null));
        assertEquals(253933L, edition("Отказ всех систем", "9785041052386"));
        assertEquals(292244L, edition("Стратегия отхода [сборник]", null));
        assertEquals(414681L, edition("Коллапс системы [сборник]", null));
        assertEquals(372253L, edition("Дневники Киллербота [книги 1–6]", null));
        assertEquals(0L, edition("Отказ всех систем", null));
        assertEquals(0L, edition("Отказ всех систем", "9780765397539"));
        assertEquals(0L, edition("System Collapse", null));
    }

    private static long edition(String title, String isbn) {
        return BookCovers.editionId(SeriesOrder.confirmedCollection(book(title), isbn));
    }

    @Test public void searchAndAllSevenSeriesRowsHaveRoomAfterBrowsingShelves() {
        BookCovers covers = BookCovers.get(RuntimeEnvironment.getApplication());
        BookCovers.Discovery shelves = covers.discovery();
        for (int i = 0; i < 4; i++) assertTrue(shelves.reserve("row" + i));
        assertFalse(shelves.reserve("extra"));
        assertTrue(covers.searchPreviews().reserve("row0"));
        BookCovers.Discovery series = covers.seriesPreviews();
        for (int i = 0; i < 7; i++) assertTrue(series.reserve("row" + i));
        assertFalse(series.reserve("row6"));
        series.release("row6");
        assertTrue(series.reserve("row6"));
        assertFalse(covers.seriesPreviews().reserve("row6"));
        for (int i = 7; i < 12; i++) assertTrue(series.reserve("row" + i));
        assertFalse(covers.seriesPreviews().reserve("extra"));
    }

    @Test public void initialCatalogHasIndependentRollingBudgetAndCanContinueAfterScrolling() {
        BookCovers covers = BookCovers.get(RuntimeEnvironment.getApplication());
        BookCovers.Discovery shelves = covers.discovery();
        BookCovers.Discovery catalog = covers.catalogPreviews();
        for (int i = 0; i < 4; i++) assertTrue(shelves.reserve("cover-" + i));
        for (int i = 0; i < 24; i++) assertTrue(catalog.reserve("cover-" + i));
        assertFalse(catalog.reserve("over-limit"));
        assertTrue(covers.searchPreviews().reserve("cover-0"));
        shadowOf(Looper.getMainLooper()).idleFor(121, TimeUnit.SECONDS);
        assertTrue(catalog.reserve("another-page"));
    }

    private static JSONObject record(int id, String title, String author, int image) throws Exception {
        return new JSONObject().put("key", "/works/OL" + id + "W").put("title", title)
                .put("author_name", new JSONArray().put(author)).put("cover_i", image);
    }

    @Test public void exactIllustratedEditionsWinOverDuplicatesAndAmbiguousAlternatives() throws Exception {
        BookCovers.Query query = new BookCovers.Query("Sun and Moon", "Example Anne", "", "en",
                Collections.emptyList(), Collections.emptyList(), "", 0);
        JSONArray rows = new JSONArray()
                .put(record(1, "Sun and Moon", "Anne Other", 10))
                .put(record(2, "Sun and Moon", "Anne Example", 0))
                .put(record(3, "Anthology", "Anne Example", 30)
                        .put("alternative_title", new JSONArray().put("Sun and Moon")))
                .put(record(4, "Moon stories", "Anne Example", 40)
                        .put("alternative_title", new JSONArray().put("Sun and Moon")));
        assertEquals(0, BookCovers.matchOpenLibrary(rows, query));
        rows.put(record(5, "Sun & Moon", "Anne Example", 50)
                .put("author_name", new JSONArray().put("Anne Example").put("Example Anne")));
        rows.put(record(6, "Sun and Moon", "Anne Example", 60));
        assertEquals(50, BookCovers.matchOpenLibrary(rows, query));
    }

    @Test public void translatedCatalogTitlesAndAuthorAliasesAreScopedToTheBook() {
        Inpx.Book book = new Inpx.Book("Поўня[Full Moon - be]", "Иванов Пётр Сергеевич", "", "sf", "be",
                "books.zip", "1.fb2", 100);
        BookMetadataHints hints = BookMetadataHints.forCover(book, null);
        assertTrue(hints.titles.contains("Full Moon"));
        assertTrue(hints.authors.contains("Пётр Иванов"));
        assertFalse(BookMetadataHints.forBook(book, null).titles.contains("Full Moon"));
        Inpx.Book other = new Inpx.Book("Гары Потэр і вязень Азкабана", "Другой Автор", "", "sf", "be",
                "books.zip", "2.fb2", 100);
        assertTrue(BookMetadataHints.forCover(other, null).authors.isEmpty());
    }

    private static Bitmap await(CompletableFuture<Bitmap> result) throws Exception {
        for (int i = 0; i < 150 && !result.isDone(); i++) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        return result.get(1, TimeUnit.SECONDS);
    }

    private static Inpx.Book book(String title) {
        return new Inpx.Book(title, "Уэллс Марта", "", "sf", "ru", "books.zip", "1.fb2", 100);
    }
}
