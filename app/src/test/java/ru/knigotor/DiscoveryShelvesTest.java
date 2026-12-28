package ru.knigotor;

import android.content.Context;
import android.net.Uri;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import ru.knigotor.core.Inpx;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class DiscoveryShelvesTest {
    @Test public void prioritizesGenreOfExistingShelfDownloadWithoutQueryingNetwork() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (CatalogDb db = new CatalogDb(context, null)) {
            Inpx.Book space = book("A Space Story", "Mira North", "sf_space", "space");
            Inpx.Book mystery = book("An Old Mystery", "Alice Reed", "det_classic", "detective");
            db.replaceDirect("local-catalog", Arrays.asList(space, mystery));
            ShelfFiles.record(context, Uri.parse("content://booktor.test/mystery"), "old.fb2",
                    "application/x-fictionbook+xml", mystery.title, mystery.author, "en");
            List<DiscoveryShelves.Shelf> shelves = DiscoveryShelves.local(context,
                    Collections.singletonList(new CatalogSearch.Source("catalog", "local-catalog", db)),
                    0, Collections.emptySet());
            assertFalse(shelves.isEmpty());
            assertEquals(R.string.disc_mystery, shelves.get(0).title);
            assertEquals("An Old Mystery", shelves.get(0).books.get(0).book.title);
            assertEquals(3, ReadingTaste.weights(context).get("det_classic").intValue());
        }
    }

    @Test public void combinesBothCatalogsAndRespectsExclusionsAndMedia() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (CatalogDb first = new CatalogDb(context, null); CatalogDb second = new CatalogDb(context, null)) {
            first.replaceDirect("flib", Arrays.asList(book("First", "Author", "sf_space", "1"),
                    book("Excluded", "Author", "sf_space:poetry", "2")));
            second.replaceDirect("lib", Arrays.asList(book("Second", "Author", "sf_space", "3"),
                    new Inpx.Book("Audio", "Author", "", "sf_space", "ru", "a.zip", "4.mp3", 100)));
            List<DiscoveryShelves.Shelf> shelves = DiscoveryShelves.local(context,
                    Arrays.asList(new CatalogSearch.Source("flib", first), new CatalogSearch.Source("lib", second)),
                    1, Collections.singleton("poetry"));
            assertEquals(1, shelves.size());
            assertEquals(2, shelves.get(0).books.size());
            assertEquals("flib", shelves.get(0).books.get(0).sourceKey);
            assertEquals("lib", shelves.get(0).books.get(1).sourceKey);
        }
    }

    @Test public void sameCollectionHasOneTileAndStandaloneStaysSeparate() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (CatalogDb db = new CatalogDb(context, null)) {
            String title = "Отказ всех систем";
            String author = "Уэллс Марта";
            db.replaceDirect("fixture", Arrays.asList(
                    book(title, author, "sf", "1"),
                    book(title + " [сборник litres]", author, "sf", "2"),
                    book(title + "[сборник][All Systems Red][Artificial Condition]", author, "sf", "3")));
            List<CatalogSearch.Source> sources = Collections.singletonList(new CatalogSearch.Source("fixture", db));
            List<DiscoveryShelves.Shelf> shelves = DiscoveryShelves.local(context, sources, 0, Collections.emptySet());
            assertEquals(2, shelves.get(0).books.size());
            assertEquals(1, DiscoveryCatalog.load(sources, 0, 8).more.size());
        }
    }

    private static Inpx.Book book(String title, String author, String genre, String filename) {
        return new Inpx.Book(title, author, "", genre, "en", "books.zip", filename + ".fb2", 80);
    }
}
