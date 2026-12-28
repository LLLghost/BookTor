package ru.knigotor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.BaseAdapter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.OpdsClient;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class NavigationHierarchyTest {
    @Test
    public void cardBackFromASiblingReturnsToTheSeriesThenTheOpeningCard() throws Exception {
        UiLanguage.initialize(RuntimeEnvironment.getApplication());
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            Activity activity = controller.get();
            Inpx.Book first = book("First book", "first.fb2");
            Inpx.Book second = book("Second book", "second.fb2");
            Inpx.Book third = book("Third book", "third.fb2");
            BookCardDialog dialog = new BookCardDialog(activity, Appearance.resolve(activity),
                    (book, done) -> {}, (book, progress, done) -> () -> {}, (book, number, done) -> {},
                    (book, fetch, done) -> () -> {}, author -> {}, genre -> {}, (book, format) -> {}, false, () -> {});
            dialog.show(first, new BookCardDialog.WorkChoices(first.title, Collections.emptyList(), ""));
            Object openingCard = route(dialog);
            invoke(dialog, "openSeries", new Class<?>[]{openingCard.getClass()}, openingCard);
            Object series = route(dialog);
            invoke(dialog, "follow", new Class<?>[]{openingCard.getClass(), Inpx.Book.class}, openingCard, second);
            Object sibling = route(dialog);
            assertSame(second, get(sibling, "book"));
            invoke(dialog, "openSeries", new Class<?>[]{sibling.getClass()}, sibling);
            assertSame(series, route(dialog));
            invoke(dialog, "follow", new Class<?>[]{openingCard.getClass(), Inpx.Book.class}, openingCard, third);
            assertSame(third, get(route(dialog), "book"));

            cancelActiveDialog(dialog); // the same OnCancelListener used by hardware Back
            assertSame(series, route(dialog));
            cancelActiveDialog(dialog);
            assertSame(openingCard, route(dialog));
            cancelActiveDialog(dialog);
            assertNull(get(dialog, "active"));
        }
    }

    private static TextView findText(View view, String prefix) {
        if (view instanceof TextView && ((TextView) view).getText().toString().startsWith(prefix))
            return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView match = findText(group.getChildAt(i), prefix);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void magnetValidationStaysInlineAndClearsWhenEditing() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            invoke(activity, "askMagnet", new Class<?>[0]);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            TextView error = findText(dialog.getWindow().getDecorView(),
                    UiLanguage.text(R.string.main_paste_a_single_magnet_link));
            LinearLayout form = (LinearLayout) error.getParent();
            EditText input = (EditText) form.getChildAt(0);
            assertEquals(View.GONE, error.getVisibility());
            input.setText("invalid-link");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(dialog.isShowing());
            assertEquals(View.VISIBLE, error.getVisibility());
            assertNull(input.getError());
            input.setText("edited");
            assertEquals(View.GONE, error.getVisibility());
            dialog.dismiss();
        }
    }

    @Test public void genreTapOpensCatalogAndBackRestoresQuery() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            BookCovers.setEnabled(activity, false);
            EditText search = (EditText) get(activity, "search");
            search.setText("Earlier search");
            set(activity, "filterGenre", "sf");
            set(activity, "scopeId", "flib");
            set(activity, "excludedGenres", Set.of("det_classic", "poetry"));
            BookCardDialog dialog = new BookCardDialog(activity, Appearance.resolve(activity),
                    (book, done) -> {}, (book, progress, done) -> () -> {}, (book, number, done) -> {},
                    (book, fetch, done) -> () -> {}, author -> {}, activity::showGenre,
                    (book, format) -> {}, false, () -> {});
            Inpx.Book book = new Inpx.Book("Book", "Author", "", "sf:unknown:DET_CLASSIC:sf", "ru",
                    "a.zip", "1.fb2", 100);
            dialog.show(book, new BookCardDialog.WorkChoices(book.title, Collections.emptyList(), ""));
            Dialog window = (Dialog) get(get(dialog, "active"), "dialog");
            TextView value = findText(window.getWindow().getDecorView(), FilterLabels.genre("det_classic"));
            assertTrue(value != null);
            assertTrue(((View) value.getParent()).performClick());
            assertNull(get(dialog, "active"));
            assertEquals("det_classic", get(activity, "filterGenre"));
            assertEquals("flib", get(activity, "scopeId"));
            assertEquals(Set.of("poetry"), get(activity, "excludedGenres"));
            assertEquals("", search.getText().toString());
            activity.onBackPressed();
            assertEquals("Earlier search", search.getText().toString());
            assertEquals("sf", get(activity, "filterGenre"));
            assertEquals(Set.of("det_classic", "poetry"), get(activity, "excludedGenres"));
        }
    }

    @Test @SuppressWarnings("unchecked")
    public void backgroundRatingKeepsVisibleRowsCoversAndScrollPosition() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
             CatalogDb db = new CatalogDb(controller.get(), null)) {
            MainActivity activity = controller.get();
            BookCovers.setEnabled(activity, false);
            shadowOf(Looper.getMainLooper()).idle();
            set(activity, "catalogRefreshGeneration", 1000);
            set(activity, "sortOrder", CatalogDb.ORDER_RATING);
            List<Inpx.Book> books = (List<Inpx.Book>) get(activity, "books");
            java.util.Map<Inpx.Book, CatalogSearch.Hit> hits =
                    (java.util.Map<Inpx.Book, CatalogSearch.Hit>) get(activity, "bookHits");
            CatalogSearch.Source source = new CatalogSearch.Source("fixture", db);
            for (int i = 0; i < 30; i++) {
                Inpx.Book book = book("A long title that can wrap onto several lines " + i, i + ".fb2");
                books.add(book);
                hits.put(book, CatalogSearch.hit(source, book, null));
            }
            db.replaceDirect("fixture", books);
            ListView list = (ListView) get(activity, "list");
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
            invoke(activity, "showResults", new Class<?>[0]);
            // Let the activity lay out the real viewport before scrolling. Mixing a manually
            // resized ListView with the next window layout changes the selection by itself.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
            list.setSelectionFromTop(8, -9);
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
            View first = list.getChildAt(0);
            int top = first.getTop(), rowHeight = first.getHeight();
            int position = list.getFirstVisiblePosition();
            assertTrue(position > 0);
            Object row = first.getTag();
            Object cover = ((android.widget.ImageView) get(row, "cover")).getDrawable();
            TextView score = (TextView) get(row, "score");
            assertEquals(View.INVISIBLE, score.getVisibility());
            Inpx.Book target = books.get(position);
            db.saveRating("fixture", new CatalogDb.Rating(target.archive, target.file, 8.75, 120,
                    "Фантлаб", "", System.currentTimeMillis()));
            CatalogPager pager = (CatalogPager) get(activity, "pager");
            int generation = pager.generation();
            BackgroundRatings.scoresChanged();
            BackgroundRatings.scoresChanged();
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200));
            for (int i = 0; i < 100 && score.getVisibility() != View.VISIBLE; i++) {
                Thread.sleep(10);
                shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(View.VISIBLE, score.getVisibility());
            assertEquals(generation, pager.generation());
            assertSame(target, books.get(position));
            assertEquals(8.75, hits.get(target).rating.score, 0.001);
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
            assertEquals(position, list.getFirstVisiblePosition());
            assertEquals(top, list.getChildAt(0).getTop());
            assertEquals(rowHeight, list.getChildAt(0).getHeight());
            assertSame(cover, ((android.widget.ImageView) get(list.getChildAt(0).getTag(), "cover")).getDrawable());
        }
    }

    @Test public void discoverShowsUnratedBooksWithoutNetworkOrRecognizedThemes() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
             CatalogDb db = new CatalogDb(controller.get(), null)) {
            MainActivity activity = controller.get();
            BookCovers.setEnabled(activity, false);
            activity.getSharedPreferences("discovery-public-feeds-v1", 0).edit()
                    .putLong("serverRetryAt", System.currentTimeMillis() + 600000).commit();
            db.replaceDirect("fixture", List.of(
                    new Inpx.Book("Unrated One", "Author", "", "", "ru", "a.zip", "1.fb2", 1),
                    new Inpx.Book("Unrated Two", "Author", "", "", "ru", "a.zip", "2.fb2", 1)));
            SourceRegistry.Source source = new SourceRegistry.Source("fixture", "Test",
                    List.of("fixture"), List.of(), "", "", "");
            Constructor<?> constructor = Class.forName("ru.knigotor.MainActivity$IndexedSource")
                    .getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            set(activity, "catalogRefreshGeneration", 1000);
            set(activity, "indexedSources", List.of(constructor.newInstance(source, "fixture", db, 2L)));
            ((LinearLayout) get(activity, "navigation")).getChildAt(1).performClick();
            View pane = (View) get(activity, "collectionPane");
            for (int i = 0; i < 150 && findText(pane, "Unrated Two") == null; i++) {
                Thread.sleep(20);
                shadowOf(Looper.getMainLooper()).idle();
            }
            assertTrue(findText(pane, "Unrated One") != null);
            assertTrue(findText(pane, "Unrated Two") != null);
        }
    }

    @Test
    public void backingOutOfAnAuthorRestoresSearchScopeFiltersAndQuery() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            set(activity, "catalogSize", 1L);
            set(activity, "filterLanguage", "ru");
            set(activity, "filterGenre", "sf");
            set(activity, "excludedGenres", Collections.singleton("history"));
            set(activity, "scopeId", "test-source");
            set(activity, "mediaFilter", 1);
            EditText search = (EditText) get(activity, "search");
            search.setText("A book");
            invoke(activity, "showAuthor", new Class<?>[]{String.class}, "First author");
            assertEquals("", search.getText().toString());
            assertEquals("First author", get(activity, "authorFilter"));
            search.setText("Nested author query");
            invoke(activity, "showAuthor", new Class<?>[]{String.class}, "First author");
            assertEquals("", search.getText().toString());
            activity.onBackPressed();
            assertEquals("Nested author query", search.getText().toString());
            // Back recalculates the count from indexedSources. This navigation fixture has no database.
            set(activity, "catalogSize", 1L);
            invoke(activity, "showAuthor", new Class<?>[]{String.class}, "Second author");
            set(activity, "filterLanguage", "en");
            set(activity, "scopeId", "other-source");
            activity.onBackPressed();
            assertEquals("Nested author query", search.getText().toString());
            assertEquals("First author", get(activity, "authorFilter"));
            activity.onBackPressed();
            assertEquals("A book", search.getText().toString());
            assertEquals("", get(activity, "authorFilter"));
            assertEquals("ru", get(activity, "filterLanguage"));
            assertEquals("sf", get(activity, "filterGenre"));
            assertEquals(Set.of("history"), get(activity, "excludedGenres"));
            assertEquals("test-source", get(activity, "scopeId"));
            assertEquals(1, get(activity, "mediaFilter"));
            activity.onBackPressed();
            assertEquals("", search.getText().toString());
            assertEquals("test-source", get(activity, "scopeId"));
        }
    }

    @Test
    public void explicitTabSwitchDoesNotMakeThePreviouslySelectedTabItsParent() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            ((LinearLayout) get(activity, "navigation")).getChildAt(1).performClick();
            ((LinearLayout) get(activity, "navigation")).getChildAt(2).performClick();
            activity.onBackPressed();
            assertEquals(0, get(activity, "tab"));
        }
    }

    @Test
    public void discoveryDrillDownReturnsToDiscoveryAndRestoresPreviousCatalogQuery() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            EditText search = (EditText) get(activity, "search");
            search.setText("Earlier catalog query");
            ((LinearLayout) get(activity, "navigation")).getChildAt(1).performClick();
            invoke(activity, "goCatalog", new Class<?>[]{String.class, int.class, String.class, Integer.class, boolean.class},
                    "Book from Discover", 0, null, null, false);
            assertEquals(0, get(activity, "tab"));
            assertEquals("Book from Discover", search.getText().toString());
            activity.onBackPressed();
            assertEquals(1, get(activity, "tab"));
            assertEquals("Earlier catalog query", search.getText().toString());
        }
    }

    @Test public void authorFromDiscoveryIgnoresHiddenFiltersAndDismissesShelfList() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            set(activity, "scopeId", "old-library");
            set(activity, "filterLanguage", "en");
            set(activity, "filterGenre", "sf");
            ((LinearLayout) get(activity, "navigation")).getChildAt(1).performClick();
            invoke(activity, "showNamedDiscoveryShelf", new Class<?>[]{String.class, List.class},
                    "Test", Collections.emptyList());
            Dialog list = (Dialog) get(activity, "discoveryList");
            assertTrue(list.isShowing());
            invoke(activity, "showAuthor", new Class<?>[]{String.class}, "Author");
            assertTrue(!list.isShowing());
            assertEquals("Author", get(activity, "authorFilter"));
            assertNull(get(activity, "scopeId"));
            assertEquals("", get(activity, "filterLanguage"));
            assertEquals("", get(activity, "filterGenre"));
            activity.onBackPressed();
            assertEquals(1, get(activity, "tab"));
            assertEquals("old-library", get(activity, "scopeId"));
            assertEquals("sf", get(activity, "filterGenre"));
        }
    }

    @Test
    public void publicHttpCatalogWaitsForConsentAndCancelClosesIt() throws Exception {
        SourceRegistry registry = SourceRegistry.get(RuntimeEnvironment.getApplication());
        SourceRegistry.Source source = registry.addOpds("Public", "http://books.example/opds", "", "");
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), OpdsActivity.class)
                .putExtra(OpdsActivity.EXTRA_SOURCE_ID, source.id);
        try (ActivityController<OpdsActivity> controller = Robolectric.buildActivity(OpdsActivity.class, intent).setup()) {
            OpdsActivity activity = controller.get();
            Dialog consent = (Dialog) get(activity, "httpConsent");
            assertTrue(consent.isShowing());
            assertNull(get(activity, "working"));
            assertNull(get(activity, "startUri"));
            consent.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(activity.isFinishing());
        } finally {
            registry.disconnect(source.id);
        }
    }

    @Test
    public void opdsBackFromASecondSearchReturnsToItsSectionNotTheFirstSearch() throws Exception {
        try (ActivityController<OpdsActivity> controller = Robolectric.buildActivity(OpdsActivity.class).setup()) {
            OpdsActivity activity = controller.get();
            openOpdsPage(activity, "https://books.example/", "Catalog", false);
            Object catalog = get(activity, "page");
            openOpdsPage(activity, "https://books.example/section", "Section", true);
            Object section = get(activity, "page");
            opdsSearch(activity, "https://books.example/search?q=first", "First results");
            opdsSearch(activity, "https://books.example/search?q=second", "Second results");
            activity.onBackPressed();
            assertSame(section, get(activity, "page"));
            activity.onBackPressed();
            assertSame(catalog, get(activity, "page"));
        }
    }

    private static Inpx.Book book(String title, String file) {
        return new Inpx.Book(title, "Author", "Shared series", "sf", "en", "archive.zip", file, 12);
    }

    private static void openOpdsPage(OpdsActivity activity, String address, String title, boolean nested) throws Exception {
        invoke(activity, "accept", new Class<?>[]{URI.class, String.class, boolean.class, OpdsClient.Feed.class},
                URI.create(address), title, nested, feed(address, title));
    }

    private static void opdsSearch(OpdsActivity activity, String address, String title) throws Exception {
        Class<?> result = Class.forName("ru.knigotor.OpdsActivity$SearchResult");
        Constructor<?> constructor = result.getDeclaredConstructor(URI.class, OpdsClient.Feed.class);
        constructor.setAccessible(true);
        invoke(activity, "acceptSearch", new Class<?>[]{result}, constructor.newInstance(URI.create(address), feed(address, title)));
    }

    private static OpdsClient.Feed feed(String address, String title) throws Exception {
        Constructor<OpdsClient.Feed> constructor = OpdsClient.Feed.class.getDeclaredConstructor(
                URI.class, String.class, List.class, OpdsClient.Link.class, OpdsClient.Link.class);
        constructor.setAccessible(true);
        return constructor.newInstance(URI.create(address), title, Collections.emptyList(), null, null);
    }

    private static Object route(BookCardDialog dialog) throws Exception {
        return get(get(dialog, "active"), "route");
    }

    private static void cancelActiveDialog(BookCardDialog dialog) throws Exception {
        ((Dialog) get(get(dialog, "active"), "dialog")).cancel();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static Object invoke(Object owner, String name, Class<?>[] parameterTypes, Object... arguments) throws Exception {
        Method method = owner.getClass().getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method.invoke(owner, arguments);
    }

    private static Object get(Object owner, String name) throws Exception {
        return field(owner, name).get(owner);
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        field(owner, name).set(owner, value);
    }

    private static Field field(Object owner, String name) throws Exception {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }
}
