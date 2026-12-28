package ru.knigotor;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import ru.knigotor.core.Inpx;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class CatalogRatingBatchTest {
    private final CatalogSearch.Query query = new CatalogSearch.Query("", "", "ru", "", null, CatalogDb.ORDER_RATING, 0);

    private static Inpx.Book book(String name, String id) {
        return new Inpx.Book(name, "Лунная Мира", "", "sf", "ru", "books.zip", id + ".fb2", 900);
    }

    private static CatalogDb.Rating score(Inpx.Book book, double value) {
        return new CatalogDb.Rating(book.archive, book.file, value, 12, "Фантлаб", "", System.currentTimeMillis());
    }

    @Test public void visibleScoresDoNotMixSourcesOrAdvanceThePager() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        try (CatalogDb left = new CatalogDb(app, null); CatalogDb right = new CatalogDb(app, null)) {
            Inpx.Book a = book("Апрель", "1"), b = book("Весна", "1");
            left.replaceDirect("left", Arrays.asList(a, book("Зима", "2")));
            right.replaceDirect("right", Collections.singletonList(b));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("left", left),
                    new CatalogSearch.Source("right", right));
            CatalogSearch.Pages pages = new CatalogSearch.Pages(sources, query);
            List<CatalogSearch.Hit> visible = pages.next(2);
            right.saveRating("right", score(b, 9.5));
            java.util.Map<CatalogSearch.Hit, CatalogSearch.Hit> changes = CatalogSearch.ratingUpdates(visible);
            assertEquals(1, changes.size());
            assertNull(changes.get(visible.get(0)));
            CatalogSearch.Hit updated = changes.get(visible.get(1));
            assertSame(visible.get(1).book, updated.book);
            assertEquals("right", updated.sourceKey);
            assertEquals(9.5, updated.rating.score, 0.001);
            assertTrue(CatalogSearch.ratingUpdates(Arrays.asList(visible.get(0), updated)).isEmpty());
            assertEquals("Зима", pages.next(1).get(0).book.title);
            assertEquals("Весна", new CatalogSearch.Pages(sources, query).next(1).get(0).book.title);
        }
    }

    @Test public void visibleResultsFromTwoSourcesGetSortedWithoutOpeningCards() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        try (CatalogDb left = new CatalogDb(app, null); CatalogDb right = new CatalogDb(app, null)) {
            Inpx.Book known = book("Морская пена", "1");
            Inpx.Book a = book("Апрельская капель", "2");
            Inpx.Book b = book("Белый иней", "3");
            Inpx.Book missing = book("Весенняя буря", "4");
            left.replaceDirect("left", Arrays.asList(known, a, missing));
            right.replaceDirect("right", Arrays.asList(b, book("Апрельская капель", "5")));
            left.saveRating("left", score(known, 7.5));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("left", left),
                    new CatalogSearch.Source("right", right));
            List<CatalogSearch.Hit> page = new CatalogSearch.Pages(sources, query).next(60);
            CatalogRatingBatch batch = new CatalogRatingBatch();
            List<String> order = new ArrayList<>();
            batch.run(page, Collections.emptyList(), query, (key, book) -> {
                order.add(book.title);
                if (book.title.equals(missing.title)) throw new IOException("temporarily offline");
                return score(book, book.title.equals(b.title) ? 9 : 8);
            }, (i, total) -> assertEquals(3, (int) total));
            assertEquals(Arrays.asList(a.title, b.title, missing.title), order);
            assertEquals(2, batch.found);
            assertEquals(1, batch.errors);
            assertNull(left.rating("left", missing));
            List<CatalogSearch.Hit> sorted = new CatalogSearch.Pages(sources, query).next(60);
            assertEquals(b.title, sorted.get(0).book.title);
            assertEquals(9, sorted.get(0).rating.score, 0.0001);
            assertEquals(7.5, sorted.get(2).rating.score, 0.0001);
            assertNull(sorted.get(3).rating);
        }
    }

    @Test public void batchesAreBoundedAndManualContinuationHonorsFiltersAndRecentMisses() throws Exception {
        try (CatalogDb db = new CatalogDb(RuntimeEnvironment.getApplication(), null)) {
            List<Inpx.Book> books = new ArrayList<>();
            for (int i = 0; i < 16; i++) books.add(book("Свет " + i, "" + i));
            books.add(new Inpx.Book("Elsewhere", "A Book", "", "", "en", "lib.zip", "en.fb2", 90));
            db.replaceDirect("one", books);
            List<CatalogSearch.Source> sources = Collections.singletonList(new CatalogSearch.Source("one", db));
            CatalogRatingBatch batch = new CatalogRatingBatch();
            batch.run(new CatalogSearch.Pages(sources, query).next(60), Collections.emptyList(), query,
                    (key, book) -> new CatalogDb.Rating(book.archive, book.file, null, 0,
                            CatalogDb.UNMATCHED_RATING, "", System.currentTimeMillis()), (i, total) -> {});
            assertEquals(12, batch.checked);
            CatalogRatingBatch next = new CatalogRatingBatch();
            next.run(Collections.emptyList(), sources, query, (key, book) -> score(book, 8), (i, total) -> {});
            assertEquals(4, next.found);
        }
    }

    @Test public void starterMatchesTitleAndFullAuthorAndPreservesExistingRatings() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (CatalogDb db = new CatalogDb(context, null)) {
            Inpx.Book a = book("Осколки тишины", "1");
            Inpx.Book b = book("Осколки тишины", "2");
            Inpx.Book other = new Inpx.Book(a.title, "Лунная Соня", "", "", "ru", "books.zip", "3.fb2", 200);
            db.replaceDirect("test", Arrays.asList(a, b, other));
            db.saveRating("test", score(b, 9.5));
            String rows = "[\"2026-11-30\"]\n[\"OL21W\",17,4,\"Осколки тишины\",\"Мира Лунная\"]\n";
            OpenLibraryRatings ratings = OpenLibraryRatings.get(context);
            assertEquals(1, ratings.applyStarter(db, "test", db.offlineRatingState("test"),
                    new ByteArrayInputStream(rows.getBytes(StandardCharsets.UTF_8))));
            assertEquals(8.5, db.rating("test", a).score, 0.001);
            assertEquals(9.5, db.rating("test", b).score, 0.001);
            assertNull(db.rating("test", other));
            assertEquals(0, ratings.applyStarter(db, "test"));
            assertNull(ratings.current());
        }
    }
}
