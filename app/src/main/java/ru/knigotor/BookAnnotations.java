package ru.knigotor;

import ru.knigotor.core.Fb2Metadata;
import ru.knigotor.core.Inpx;
import ru.knigotor.core.TorrentRanges;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Function;

import static ru.knigotor.UiLanguage.text;

/** Tries stored metadata, cached pieces and online providers before fetching torrent pieces. */
final class BookAnnotations {
    private final BookDetailsStore bookDetails;
    private final BookTransfers transfers;
    private final Function<String, CatalogDb> database;

    BookAnnotations(BookDetailsStore bookDetails, BookTransfers transfers, Function<String, CatalogDb> database) {
        this.bookDetails = bookDetails;
        this.transfers = transfers;
        this.database = database;
    }

    String find(Consumer<String> progress, String sourceId, String key, Inpx.Book book) throws IOException {
        String local = bookDetails.annotation(key, book);
        if (local != null && !local.isEmpty()) return local;
        BookDetailsStore.OnlineAnnotation cached = bookDetails.onlineAnnotation(key, book);
        if (cached != null) return annotationWithSource(cached.text, cached.provider);

        TorrentLibrary opened = null;
        boolean convertible = BookMedia.convertible(book);
        if (local == null && convertible) {
            progress.accept(text(R.string.book_desc_reading));
            try {
                opened = transfers.openDownloadSource(sourceId);
                Fb2Metadata metadata = transfers.readBookMetadata(opened, book, false,
                        new TorrentRanges.ReadBudget(0, 850, 850));
                TorrentRanges.checkInterrupted();
                bookDetails.saveMetadata(key, book, metadata);
                local = metadata.annotation;
                if (local != null && !local.isEmpty()) return local;
            } catch (IOException unavailable) {
                TorrentRanges.checkInterrupted();
            }
        }

        IOException serviceError = null;
        String isbn = bookDetails.isbn(key, book);
        if (BookRatings.blockedReason(book, isbn) == null) {
            progress.accept(text(R.string.book_desc_searching));
            BookMetadataHints hints = BookMetadataHints.forBook(book, isbn);
            String address = hints.fantlabUrl;
            if (address.isEmpty()) {
                CatalogDb.Rating rating = database.apply(key).rating(key, book);
                if (rating != null && rating.score != null) address = rating.url;
            }
            try {
                BookAnnotationProvider.Result found =
                        BookAnnotationProvider.lookup(book, hints.titles, hints.authors, address);
                TorrentRanges.checkInterrupted();
                if (found != null) {
                    bookDetails.saveOnlineAnnotation(key, book, found.text, found.source);
                    return annotationWithSource(found.text, found.source);
                }
            } catch (IOException unavailable) {
                TorrentRanges.checkInterrupted();
                serviceError = unavailable;
            }
        }
        if (convertible && local == null) {
            progress.accept(text(R.string.book_desc_waiting));
            if (opened == null) opened = transfers.openDownloadSource(sourceId);
            Fb2Metadata metadata = transfers.readBookMetadata(opened, book, true,
                    new TorrentRanges.ReadBudget(96L * 1024 * 1024, 12_000, 6_000));
            TorrentRanges.checkInterrupted();
            bookDetails.saveMetadata(key, book, metadata);
            return metadata.annotation;
        }
        if (serviceError != null) throw new IOException(text(R.string.main_the_description_service_is_temporarily_unavailable), serviceError);
        return "";
    }

    private static String annotationWithSource(String text, String source) {
        return source == null || source.isEmpty() ? text : text + text(R.string.main_n_nsource) + source;
    }
}
