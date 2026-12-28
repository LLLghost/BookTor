package ru.knigotor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import ru.knigotor.core.Inpx;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class BookMetadataTest {
    private static Inpx.Book book(String title, String author) {
        return new Inpx.Book(title, author, "", "sf_social:", "ru", "books.zip", "1.fb2", 900);
    }

    @Test public void bilingualTitleResolvesRatingAndDescriptionWithoutPriorCardVisit() throws Exception {
        Inpx.Book book = book("Десять негритят / And Then There Were None[litres]", "Кристи Агата");
        BookMetadataHints hints = BookMetadataHints.forBook(book, null);
        JSONArray hits = new JSONArray("[{work_id:7,rusname:'Десять негритят',name_show_im:'роман',"
                + "all_autor_rusname:'Агата Кристи',markcount:30,midmark_by_weight:[8.5]}]");
        RatingsProvider.Result rating = RatingsProvider.lookup(book.title, book.author, null, hints.titles,
                hints.authors, "", url -> new HttpURLConnection(url) {
                    public void connect() {}
                    public boolean usingProxy() { return false; }
                    public void disconnect() {}
                    public int getResponseCode() { return 200; }
                    public ByteArrayInputStream getInputStream() throws IOException {
                        assertTrue(URLDecoder.decode(url.getQuery(), "UTF-8").endsWith("q=Десять негритят Кристи Агата"));
                        return new ByteArrayInputStream(hits.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }, RatingsProvider.Stage.FANTLAB, book.genre);
        assertEquals(8.5, rating.score, 0.001);
        assertEquals("https://fantlab.ru/work7", rating.url);
        JSONObject details = new JSONObject("{work_id:7,work_name:'Десять негритят',work_type:'Роман',"
                + "authors:[{role:'autor',name:'Агата Кристи'}],work_description:'Описание'}");
        BookAnnotationProvider.Result result = BookAnnotationProvider.lookup(book, hints.titles, hints.authors, "",
                url -> url.endsWith("/work/7") ? details : hits);
        assertEquals("Описание", result.text);
        assertEquals(rating.url, result.url);
        assertEquals("Десять негритят / And Then There Were None[litres]", book.title);
    }

    @Test public void authorAndTypeMustAgreeEvenWithCachedWorkUrl() throws Exception {
        Inpx.Book book = book("Снег[рассказ] [Snow]", "Иванов Пётр Сергеевич");
        BookMetadataHints hints = BookMetadataHints.forBook(book, null);
        assertEquals(Collections.singletonList("Пётр Иванов"), hints.authors);
        assertEquals(Collections.singletonList("Снег"), hints.titles);
        JSONArray hits = new JSONArray("[{work_id:1,rusname:'Снег',name_show_im:'роман',all_autor_rusname:'Пётр Иванов'},"
                + "{work_id:2,rusname:'Снег',name_show_im:'рассказ',all_autor_rusname:'Пётр Иванов'}]");
        JSONObject novel = new JSONObject("{work_id:1,work_name:'Снег',work_type:'Роман',"
                + "authors:[{name:'Пётр Иванов'}],work_description:'Роман'}");
        JSONObject story = new JSONObject("{work_id:2,work_name:'Снег',work_type:'Рассказ',"
                + "authors:[{name:'Пётр Иванов'}],work_description:'Рассказ'}");
        BookAnnotationProvider.Request query = url -> url.endsWith("/1") ? novel : url.endsWith("/2") ? story : hits;
        assertEquals("Рассказ", BookAnnotationProvider.lookup(book, hints.titles, hints.authors,
                "https://fantlab.ru/work1", query).text);
        story.put("authors", new JSONArray("[{name:'Павел Иванов'}]"));
        assertNull(BookAnnotationProvider.lookup(book, hints.titles, hints.authors, "", query));
    }

    @Test public void ignoresOnlyRecognizableNotesAndRejectsFragments() {
        assertEquals("Машина времени", BookMetadataHints.searchTitle("Машина времени[The Time Machine — ru]"));
        for (String title : Arrays.asList("Север / Юг", "Север[том 2]", "Север[сборник]", "Север / Юг / North")) {
            assertEquals(title, BookMetadataHints.searchTitle(title));
        }
        BookMetadataHints.WorkType prose = new BookMetadataHints.WorkType("Север", "sf:");
        assertTrue(prose.accepts("роман"));
        assertFalse(prose.accepts("отрывок"));
        assertFalse(prose.accepts("графический роман"));
        assertTrue(new BookMetadataHints.WorkType("Север", "sf:comics:").accepts("графический роман"));
        assertFalse(new BookMetadataHints.WorkType("Север[роман][litres]", "").accepts("рассказ"));
        assertTrue(BookMetadataHints.jointByline(Arrays.asList("Стругацкий Аркадий Натанович",
                " Стругацкий Борис Натанович"), Collections.singletonList("Аркадий и Борис Стругацкие")));
        assertFalse(BookMetadataHints.jointByline(Collections.singletonList("Стругацкий Борис Натанович"),
                Collections.singletonList("Аркадий и Борис Стругацкие")));
    }

    @Test public void recognizesStackedTranslationNotesButKeepsVolumeNumbers() {
        for (String title : Arrays.asList("Зима[Winter-ru] [параллельный перевод]",
                "Зима[английский и русский параллельные тексты]", "Зима[= Зимушка; Мороз] [Winter; Snow]")) {
            assertEquals("Зима", BookMetadataHints.searchTitle(title));
        }
        assertEquals("Зима[Volume II]", BookMetadataHints.searchTitle("Зима[Volume II]"));
        assertEquals("Зима[том 2]", BookMetadataHints.searchTitle("Зима[том 2][Winter-ru]"));
    }

    @Test public void separatesProseFromAdaptationsAndChecksTheFullCredit() {
        BookMetadataHints.WorkType type = new BookMetadataHints.WorkType("Ночь", "sf_social:");
        assertTrue(type.accepts("повесть"));
        assertFalse(type.accepts("киносценарий"));
        assertFalse(type.accepts("сборник"));
        assertTrue(new BookMetadataHints.WorkType("Ночь [сборник]", "sf:").accepts("сборник"));
        assertTrue(BookMetadataHints.jointByline(Collections.singletonList("Дюма Александр"),
                Arrays.asList("Александр Дюма", "Огюст Маке")));
        assertFalse(BookMetadataHints.jointByline(Collections.singletonList("Дюма Александр"),
                Arrays.asList("Александр Дюма", "Другой Автор")));
        assertTrue(BookMetadataHints.forBook(book("Мастер и Маргарита [рукопись]", "Булгаков Михаил Афанасьевич"),
                null).fantlabUrl.isEmpty());
        assertTrue(BookMetadataHints.forBook(book("Мастер и Маргарита", "Смирнов Михаил Петрович"),
                null).fantlabUrl.isEmpty());
    }

    @Test public void oldMissCanBeRetriedButCurrentMissIsThrottled() throws Exception {
        Inpx.Book book = book("Зима", "Петров Пётр");
        try (CatalogDb db = new CatalogDb(RuntimeEnvironment.getApplication(), null)) {
            db.replaceDirect("test", Collections.singletonList(book));
            long now = System.currentTimeMillis();
            for (String provider : Arrays.asList("no-match-v2", "no-match-v3", CatalogDb.UNMATCHED_RATING)) {
                db.saveRating("test", new CatalogDb.Rating(book.archive, book.file, null, 0, provider, "", now++));
                boolean retry = !provider.equals(CatalogDb.UNMATCHED_RATING);
                assertEquals(retry, CatalogDb.legacyMiss(provider));
                assertEquals(retry, !db.unrated("test", "", "", "ru", "", null, 10).isEmpty());
            }
        }
    }

    @Test(expected = IOException.class) public void providerOutageIsNotAnEmptyDescription() throws Exception {
        BookAnnotationProvider.lookup(book("Туман", "Котов Олег"), Collections.emptyList(), "",
                url -> { throw new IOException("offline"); });
    }
}
