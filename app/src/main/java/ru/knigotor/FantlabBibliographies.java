package ru.knigotor;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.knigotor.core.Inpx;

/** One bibliography can supply scores for many editions in several local libraries. */
final class FantlabBibliographies {
    private static final Pattern NAME = Pattern.compile("[а-я]{2,}(?: [а-я]{2,}){1,3}");
    private static final Pattern GROUP = Pattern.compile(
            "(?:^| )(?:журнал|газета|автор|авторов|коллектив|неизвестен|народные|редакция)(?: |$)");
    private static final Pattern TITLE_NOTE = Pattern.compile("\\[([^\\[\\]]{1,512})\\]\\s*$");
    private static final Pattern TRANSLATION = Pattern.compile("(?i)^(.+?)\\s*-\\s*[a-z]{2,3}$");
    private static final String CATALOGS = "catalogs";
    private static final String NEXT = "next";
    private static final String FINISHED = "finished";

    private FantlabBibliographies() {}

    private static boolean sameName(String author, String name) {
        return MetadataNames.sameAuthors(Collections.singletonList(author), Collections.singletonList(name));
    }

    static long authorId(String author, JSONArray list) {
        long id = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null || !sameName(author, item.optString("rusname"))) continue;
            long candidate = item.optLong("autor_id");
            if (candidate <= 0 || (id != 0 && id != candidate)) return 0;
            id = candidate;
        }
        return id;
    }

    static Map<String, RatingsProvider.Result> works(String author, long id, JSONObject data) {
        JSONObject blocks = data.optJSONObject("works_blocks");
        if (id <= 0 || data.optLong("autor_id") != id || !sameName(author, data.optString("name"))
                || blocks == null) return Collections.emptyMap();
        Map<String, RatingsProvider.Result> result = new HashMap<>();
        Map<String, Long> identities = new HashMap<>();
        // cycles_blocks contains aggregate scores and repeats individual works.
        for (Iterator<String> it = blocks.keys(); it.hasNext();) {
            JSONObject block = blocks.optJSONObject(it.next());
            JSONArray list = block == null ? null : block.optJSONArray("list");
            if (list == null) continue;
            for (int i = 0; i < list.length(); i++) {
                JSONObject work = list.optJSONObject(i);
                if (work == null) continue;
                long workId = work.optLong("work_id");
                JSONArray authors = work.optJSONArray("authors");
                if (workId <= 0 || authors == null || authors.length() != 1) continue;
                JSONObject writer = authors.optJSONObject(0);
                if (writer == null || writer.optLong("id") != id || !sameName(author, writer.optString("name"))
                        || !"autor".equals(writer.optString("type"))) continue;
                String kind = CatalogDb.normalize(work.optString("work_type"));
                if (kind.equals("отрывок") || kind.equals("фрагмент") || kind.contains("цикл") || kind.contains("серия") || kind.equals("сборник")
                        || kind.equals("антология")) continue;
                RatingsProvider.Result score;
                try {
                    score = RatingsProvider.workRating(work, workId);
                } catch (IOException malformedScore) {
                    score = null;
                }
                List<String> names = new ArrayList<>();
                if (!work.isNull("work_name")) names.add(work.optString("work_name"));
                if (!work.isNull("work_name_orig")) names.add(work.optString("work_name_orig"));
                if (!work.isNull("work_name_alt")) {
                    Collections.addAll(names, work.optString("work_name_alt").split(";"));
                }
                for (String title : names) {
                    String key = CatalogDb.normalize(title);
                    if (key.isEmpty()) continue;
                    // An unrated namesake still makes the title ambiguous.
                    Long previous = identities.putIfAbsent(key, workId);
                    if (previous != null && previous != workId) {
                        identities.put(key, 0L);
                        result.remove(key);
                    } else if (score != null) {
                        result.put(key, score);
                    }
                }
            }
        }
        return result;
    }

    // INPX often appends "[Original title-ru]" or "[= Alternative; Other]".
    // Never strip arbitrary bracketed text such as a volume number or a collection label.
    static RatingsProvider.Result matchTitle(Map<String, RatingsProvider.Result> scores, String title) {
        RatingsProvider.Result found = null;
        for (int n = 0; n < 4; n++) {
            Matcher note = TITLE_NOTE.matcher(title);
            if (!note.find()) break;
            String value = note.group(1).trim();
            Matcher translated = TRANSLATION.matcher(value);
            if (value.equalsIgnoreCase("litres") || value.equalsIgnoreCase("литрес")) {
                title = title.substring(0, note.start()).trim();
                continue;
            }
            if (translated.matches()) value = translated.group(1);
            else if (value.startsWith("=")) value = value.substring(1);
            else return null;
            for (String alternative : value.split(";")) {
                RatingsProvider.Result hit = scores.get(CatalogDb.normalize(alternative));
                if (hit == null) continue;
                if (found != null && !found.url.equals(hit.url)) return null;
                found = hit;
            }
            title = title.substring(0, note.start()).trim();
        }
        if (title.isEmpty() || title.contains("[") || title.contains("]")) return null;
        RatingsProvider.Result main = scores.get(CatalogDb.normalize(BookMetadataHints.searchTitle(title)));
        if (main == null) return found;
        return found == null || found.url.equals(main.url) ? main : null;
    }

    interface Lookup {
        Map<String, RatingsProvider.Result> load(String author) throws IOException;
    }

    static boolean run(List<CatalogSearch.Source> sources, SharedPreferences progress, Lookup lookup,
                       BooleanSupplier allowed, int limit) {
        List<String> revisions = new ArrayList<>();
        for (CatalogSearch.Source source : sources) {
            CatalogDb.OfflineRatingState state = source.database.offlineRatingState(source.sourceKey);
            if (state == null) return false;
            revisions.add(source.sourceKey + "/" + state.revision);
        }
        Collections.sort(revisions);
        String catalogs = "v2:" + String.join(",", revisions);
        if (!catalogs.equals(progress.getString(CATALOGS, ""))) {
            progress.edit().clear().putString(CATALOGS, catalogs).apply();
        }
        long finished = progress.getLong(FINISHED, 0);
        if (finished > 0 && System.currentTimeMillis() - finished < TimeUnit.DAYS.toMillis(30)) return false;

        Map<String, Integer> counts = new HashMap<>();
        for (CatalogSearch.Source source : sources) {
            if (!allowed.getAsBoolean()) return true;
            source.database.prolificAuthors(source.sourceKey).forEach((name, count) -> {
                if (NAME.matcher(name).matches() && !GROUP.matcher(name).find()) {
                    counts.merge(name, count, Integer::sum);
                }
            });
        }
        List<String> authors = new ArrayList<>(counts.keySet());
        authors.sort((a, b) -> {
            int bySize = Integer.compare(counts.get(b), counts.get(a));
            return bySize != 0 ? bySize : a.compareTo(b);
        });
        int next = progress.getInt(NEXT, 0);
        boolean failed = false;
        while (next < authors.size() && limit-- > 0) {
            if (!allowed.getAsBoolean()) return true;
            String name = authors.get(next);
            try {
                Map<String, RatingsProvider.Result> scores = lookup.load(name);
                if (!allowed.getAsBoolean()) return true;
                if (!scores.isEmpty()) {
                    for (CatalogSearch.Source source : sources) {
                        if (!apply(source, name, scores, allowed)) return true;
                    }
                }
            } catch (IOException unavailable) {
                if (!allowed.getAsBoolean()) return true;
                // Do not block individual lookups or hammer a throttled service.
                if (progress.getInt("retry", -1) != next) {
                    progress.edit().putInt("retry", next).apply();
                    return false;
                }
                failed = true;
            }
            progress.edit().remove("retry").putInt(NEXT, ++next).apply();
            if (failed) return false;
        }
        if (next < authors.size()) return true;
        progress.edit().putInt(NEXT, 0).putLong(FINISHED, System.currentTimeMillis()).apply();
        return false;
    }

    private static boolean apply(CatalogSearch.Source source, String name,
                                 Map<String, RatingsProvider.Result> scores, BooleanSupplier allowed) {
        CatalogDb db = source.database;
        String key = source.sourceKey;
        CatalogDb.OfflineRatingState state = db.offlineRatingState(key);
        if (state == null) return false;
        int offset = 0;
        int changed = 0;
        try {
            while (allowed.getAsBoolean()) {
                List<CatalogDb.RankedRow> page = db.bibliographyPage(key, name, offset);
                if (page.isEmpty()) return true;
                List<CatalogDb.Rating> ratings = new ArrayList<>();
                for (CatalogDb.RankedRow row : page) {
                    Inpx.Book book = row.book;
                    if (row.ratingScore != null || book.authors.size() != 1) continue;
                    RatingsProvider.Result match = book.title.indexOf('[') < 0 && !book.title.contains(" / ")
                            ? scores.get(row.titleKey) : matchTitle(scores, book.title);
                    if (match == null || !sameName(name, book.authors.get(0))
                            || WorkIdentity.of("", book).collection || BookRatings.blockedReason(book, null) != null) continue;
                    ratings.add(new CatalogDb.Rating(book.archive, book.file, match.score, match.votes,
                            match.provider, match.url, System.currentTimeMillis()));
                }
                if (!allowed.getAsBoolean()) return false;
                int saved = db.saveOfflineRatings(key, state.revision, ratings);
                if (saved < 0) return false;
                changed += saved;
                offset += page.size();
            }
            return false;
        } finally {
            if (changed > 0) BackgroundRatings.scoresChanged();
        }
    }
}
