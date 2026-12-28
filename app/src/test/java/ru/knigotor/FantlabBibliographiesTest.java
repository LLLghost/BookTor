package ru.knigotor;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.knigotor.core.Inpx;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class FantlabBibliographiesTest {
    private static final String AUTHOR = "лунная мира";

    private JSONObject work(int id, String title) throws Exception {
        return new JSONObject().put("work_id", id).put("work_name", title).put("work_type", "роман")
                .put("authors", new JSONArray("[{id:7,name:'Мира Лунная',type:'autor'}]"))
                .put("rating", new JSONObject("{rating:'8.71',voters:30}"));
    }

    private JSONObject bibliography(JSONObject... works) throws Exception {
        return new JSONObject().put("autor_id", 7).put("name", "Мира Лунная")
                .put("works_blocks", new JSONObject().put("6",
                        new JSONObject().put("list", new JSONArray(Arrays.asList(works)))));
    }

    @Test public void rejectsWrongAndAmbiguousAuthorIdentities() throws Exception {
        JSONArray names = new JSONArray("[{autor_id:7,rusname:'Мира Лунная'},{autor_id:5,rusname:'Мария Лунная'}]");
        assertEquals(7, FantlabBibliographies.authorId(AUTHOR, names));
        assertEquals(0, FantlabBibliographies.authorId("лунная", names));
        names.put(new JSONObject("{autor_id:3,rusname:'Мира Лунная'}"));
        assertEquals(0, FantlabBibliographies.authorId(AUTHOR, names));
        assertTrue(FantlabBibliographies.works(AUTHOR, 3, bibliography(work(1,"Снег"))).isEmpty());
        assertTrue(FantlabBibliographies.works("мария лунная", 7, bibliography(work(1,"Снег"))).isEmpty());
    }

    @Test public void matchesOriginalAndTranslatedTitlesWithoutGuessing() throws Exception {
        JSONObject data = bibliography(work(1, "Полёт").put("work_name_orig", "Flight"),
                work(2, "Дождь"), work(3, "Дождь").put("rating", JSONObject.NULL),
                work(4, "Зима").put("work_type", "цикл"),
                work(5, "Лето").put("authors", new JSONArray("[{id:2,name:'Мария Лунная',type:'autor'}]")),
                work(6, "Осень").put("authors", new JSONArray("[{id:7,name:'Мира Лунная',type:'autor'},{id:2}]")));
        Map<String, RatingsProvider.Result> scores = FantlabBibliographies.works(AUTHOR, 7, data);
        assertEquals(2, scores.size());
        assertEquals(8.71, scores.get("полет").score, 0.001);
        assertEquals(30, scores.get("flight").votes);
        assertEquals("https://fantlab.ru/work1", scores.get("flight").url);
    }

    @Test public void acceptsTranslationNotesButNotConflictsOrEditionNumbers() throws Exception {
        JSONObject data = bibliography(work(1, "Полёт").put("work_name_orig", "Flight")
                .put("work_name_alt", "В полете; Над землей"), work(2, "Дождь").put("work_name_orig", "Rain"),
                work(3, "Снег").put("rating", new JSONObject("{rating:80,voters:2}")));
        Map<String, RatingsProvider.Result> scores = FantlabBibliographies.works(AUTHOR, 7, data);
        assertEquals(30, FantlabBibliographies.matchTitle(scores, "Полёт / Flight[litres]").votes);
        assertEquals(30, FantlabBibliographies.matchTitle(scores, "Над землёй[Flight-ru]").votes);
        assertEquals("https://fantlab.ru/work1",
                FantlabBibliographies.matchTitle(scores, "В небе[= В полёте; Над землей] [Flight - ru]").url);
        assertNull(FantlabBibliographies.matchTitle(scores, "Полёт[Rain-ru]"));
        assertNull(FantlabBibliographies.matchTitle(scores, "Полёт[том 2]"));
        assertNull(FantlabBibliographies.matchTitle(scores, "Полёт[сборник]"));
        assertNull(scores.get("снег"));
    }

    private List<Inpx.Book> books(String author, int count) {
        List<Inpx.Book> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new Inpx.Book("Путь " + i, author, "", "sf", "ru", author + ".zip", i + ".fb2", 900));
        }
        return list;
    }

    @Test public void appliesOnceToTwoLibrariesAndResumesWithoutLosingExistingScores() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        SharedPreferences progress = app.getSharedPreferences("bibliography", Context.MODE_PRIVATE);
        try (CatalogDb left = new CatalogDb(app, null); CatalogDb right = new CatalogDb(app, null)) {
            List<Inpx.Book> rows = books(AUTHOR, 230);
            rows.addAll(books("солнце мира", 10));
            left.replaceDirect("left", rows);
            right.replaceDirect("right", books(AUTHOR, 8));
            Inpx.Book first = rows.get(0);
            right.saveRating("right", new CatalogDb.Rating(first.archive, first.file, 7.0, 2, "Fixture", "", 1));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("left", left),
                    new CatalogSearch.Source("right", right));
            AtomicInteger calls = new AtomicInteger();
            Map<String, RatingsProvider.Result> matches = FantlabBibliographies.works(AUTHOR, 7,
                    bibliography(work(1, "Путь 0"), work(2, "Путь 99")));
            FantlabBibliographies.Lookup lookup = name -> {
                calls.incrementAndGet();
                return name.equals(AUTHOR) ? matches : Collections.emptyMap();
            };
            assertTrue(FantlabBibliographies.run(sources, progress, lookup, () -> true, 1));
            assertEquals(2, left.ratedRussianCount("left"));
            assertEquals(1, right.ratedCount("right"));
            assertEquals(7, right.rating("right", first).score, 0.001);
            assertFalse(FantlabBibliographies.run(sources, progress, lookup, () -> true, 1));
            assertFalse(FantlabBibliographies.run(sources, progress, lookup, () -> true, 1));
            assertEquals(2, calls.get());
            right.replaceDirect("right", books(AUTHOR, 10));
            AtomicBoolean allowed = new AtomicBoolean(true);
            assertTrue(FantlabBibliographies.run(sources, progress, name -> {
                allowed.set(false);
                return matches;
            }, allowed::get, 1));
            assertTrue(FantlabBibliographies.run(sources, progress, lookup, () -> true, 1));
            assertEquals(3, calls.get());
        }
    }
}
