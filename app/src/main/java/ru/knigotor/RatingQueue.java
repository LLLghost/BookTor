package ru.knigotor;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.function.BiFunction;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.TorrentRanges;

/** One book of lookahead. FantLab handles the next book while this thread tries Open Library. */
final class RatingQueue implements CatalogRatingBatch.Lookup, AutoCloseable {
    interface Source {
        CatalogDb.Rating find(String key, Inpx.Book book, RatingsProvider.Stage stage) throws IOException;
    }

    private final Source source;
    private final ExecutorService primary = Executors.newSingleThreadExecutor();
    // Queue lifetime is bounded to one foreground pass or one Android job.
    private final Map<List<String>, Future<CatalogDb.Rating>> pending = new HashMap<>();
    private final Map<List<String>, CatalogDb.Rating> completed = new HashMap<>();
    private final BiFunction<String, Inpx.Book, String> isbn;

    RatingQueue(BookDetailsStore details, RatingsProvider.Connection opener) {
        this((key, book, stage) -> BookRatings.fetch(details, key, book, opener, stage), details::isbn);
    }

    RatingQueue(Source source, BiFunction<String, Inpx.Book, String> isbn) {
        this.source = source;
        this.isbn = isbn;
    }

    private List<String> identity(String key, Inpx.Book book) {
        return Arrays.asList(book.title, book.author, book.rawAuthors, book.language, book.series,
                book.seriesNumber, isbn.apply(key, book));
    }

    @Override public void prepare(String key, Inpx.Book book) {
        List<String> id = identity(key, book);
        if (!completed.containsKey(id)) pending.computeIfAbsent(id, ignored ->
                primary.submit(() -> source.find(key, book, RatingsProvider.Stage.FANTLAB)));
    }

    @Override public CatalogDb.Rating fetch(String key, Inpx.Book book) throws IOException {
        TorrentRanges.checkInterrupted();
        List<String> id = identity(key, book);
        CatalogDb.Rating known = completed.get(id);
        if (known != null) {
            return new CatalogDb.Rating(book.archive, book.file, known.score, known.votes,
                    known.provider, known.url, known.checkedAt);
        }
        Future<CatalogDb.Rating> task = pending.remove(id);
        if (task == null) task = primary.submit(() -> source.find(key, book, RatingsProvider.Stage.FANTLAB));
        CatalogDb.Rating result = resolve(task, key, book);
        completed.put(id, result);
        return result;
    }

    private CatalogDb.Rating resolve(Future<CatalogDb.Rating> task, String key, Inpx.Book book) throws IOException {
        IOException failed = null;
        try {
            CatalogDb.Rating result = task.get();
            if (result != null) return result;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException unavailable) {
            Throwable cause = unavailable.getCause();
            if (!(cause instanceof IOException)) throw new IOException(cause);
            failed = (IOException) cause;
        }
        TorrentRanges.checkInterrupted();
        CatalogDb.Rating fallback = source.find(key, book, RatingsProvider.Stage.OPEN_LIBRARY);
        if (failed != null && fallback.score == null) throw failed;
        return fallback;
    }

    @Override public void close() {
        for (Future<?> task : pending.values()) task.cancel(true);
        primary.shutdownNow();
    }
}
