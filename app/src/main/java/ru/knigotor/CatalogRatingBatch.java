package ru.knigotor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.TorrentRanges;

/** One foreground pass through the current results. Never walks the whole catalog. */
final class CatalogRatingBatch {
    static final int LIMIT = 12;
    private static final long RETRY_AFTER = TimeUnit.DAYS.toMillis(7);

    interface Lookup {
        default void prepare(String key, Inpx.Book book) {}
        CatalogDb.Rating fetch(String key, Inpx.Book book) throws IOException;
    }

    private final Map<String, CatalogSearch.Hit> candidates = new LinkedHashMap<>();
    int checked, found, errors;

    private void add(CatalogSearch.Hit hit) {
        if (hit == null || candidates.size() >= LIMIT || hit.book.author.trim().isEmpty()
                || CatalogDb.normalize(hit.book.title).isEmpty()) return;
        if (!eligible(hit.rating)) return;
        candidates.putIfAbsent(hit.workKey, hit);
    }

    private static boolean eligible(CatalogDb.Rating rating) {
        if (rating == null) return true;
        if (rating.score != null || "collection".equals(rating.provider) || "edition".equals(rating.provider)) {
            return false;
        }
        long age = System.currentTimeMillis() - rating.checkedAt;
        return rating.provider.isEmpty() || CatalogDb.LEGACY_UNMATCHED_RATING.equals(rating.provider)
                || age < 0 || age >= RETRY_AFTER;
    }

    // Only the explicit "more" action goes beyond the loaded page.
    private void extend(List<CatalogSearch.Source> sources, CatalogSearch.Query query) throws IOException {
        List<List<Inpx.Book>> rows = new ArrayList<>();
        for (CatalogSearch.Source source : sources) {
            TorrentRanges.checkInterrupted();
            rows.add(source.database.unrated(source.sourceKey, query.text, query.author, query.language,
                    query.genre, query.excluded, query.media, LIMIT * 3));
        }
        for (int i = 0; i < LIMIT * 3 && candidates.size() < LIMIT; i++) {
            for (int j = 0; j < sources.size(); j++) {
                if (i < rows.get(j).size()) add(CatalogSearch.hit(sources.get(j), rows.get(j).get(i), null));
            }
        }
    }

    void run(List<CatalogSearch.Hit> page, List<CatalogSearch.Source> sources, CatalogSearch.Query query,
             Lookup lookup, BiConsumer<Integer, Integer> progress) throws IOException {
        for (CatalogSearch.Hit hit : page) add(hit);
        if (!sources.isEmpty() && candidates.size() < LIMIT) extend(sources, query);
        int failedInRow = 0;
        List<CatalogSearch.Hit> pending = new ArrayList<>();
        for (CatalogSearch.Hit hit : candidates.values()) {
            if (eligible(hit.source.database.rating(hit.sourceKey, hit.book))) pending.add(hit);
        }
        for (int i = 0; i < pending.size(); i++) {
            TorrentRanges.checkInterrupted();
            CatalogSearch.Hit hit = pending.get(i);
            CatalogDb db = hit.source.database;
            progress.accept(i + 1, pending.size());
            lookup.prepare(hit.sourceKey, hit.book);
            if (i + 1 < pending.size()) {
                CatalogSearch.Hit next = pending.get(i + 1);
                lookup.prepare(next.sourceKey, next.book);
            }
            try {
                CatalogDb.Rating rating = lookup.fetch(hit.sourceKey, hit.book);
                TorrentRanges.checkInterrupted();
                if (db.saveRating(hit.sourceKey, rating) > 0 && rating.score != null) found++;
                checked++;
                failedInRow = 0;
            } catch (IOException unavailable) {
                TorrentRanges.checkInterrupted();
                // Do not turn a transient failure into a cached "no match".
                errors++;
                if (++failedInRow >= 3) break;
            }
        }
    }
}
