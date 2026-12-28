package ru.knigotor;

import android.util.Log;

import ru.knigotor.core.EmbeddedCover;
import ru.knigotor.core.Fb2Metadata;
import ru.knigotor.core.Inpx;
import ru.knigotor.core.SeriesOrder;
import ru.knigotor.core.SparseRar;
import ru.knigotor.core.SparseZip;
import ru.knigotor.core.TorrentMeta;
import ru.knigotor.core.TorrentRanges;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static ru.knigotor.UiLanguage.text;

/** Source selection, retry policy and range reads for downloads and previews. */
final class BookTransfers {
    static final long MAX_FB2_BYTES = 256L * 1024 * 1024;
    private final File cache;
    private final File torrents;
    private final SourceRegistry sourceRegistry;
    private final AutomaticIndex automaticIndex;
    private final BookDetailsStore bookDetails;
    private final Runnable sourcesChanged;

    BookTransfers(File cache, File torrents, SourceRegistry sourceRegistry, AutomaticIndex automaticIndex,
                  BookDetailsStore bookDetails, Runnable sourcesChanged) {
        this.cache = cache;
        this.torrents = torrents;
        this.sourceRegistry = sourceRegistry;
        this.automaticIndex = automaticIndex;
        this.bookDetails = bookDetails;
        this.sourcesChanged = sourcesChanged;
    }

    interface Save {
        void write(TorrentLibrary library, Inpx.Book book, MainActivity.Format format, String title) throws IOException;
    }

    void download(Progress task, DownloadOptions.Choice choice, String language,
                  SeriesOrder.CollectionEdition edition, Save save) throws IOException {
        Map<String, TorrentLibrary> libraries = openWorkSources(choice.candidates);
        List<CatalogSearch.Hit> candidates = choice.candidates;
        if (candidates.size() > 1) {
            boolean audio = BookMedia.audio(candidates.get(0).book);
            for (DownloadOptions.Choice option : DownloadOptions.choices(candidates, audio, bookRoute(libraries))) {
                if (option.extension.equals(choice.extension)) {
                    candidates = option.candidates;
                    break;
                }
            }
        }
        IOException failure = null;
        for (int i = 0; i < candidates.size(); i++) {
            TorrentRanges.checkInterrupted();
            CatalogSearch.Hit hit = candidates.get(i);
            if (i > 0) task.update(text(R.string.main_trying_another_source));
            task.startDownloadAttempt(i + 1 < candidates.size());
            try {
                TorrentLibrary opened = libraries.get(hit.sourceId);
                if (opened == null) opened = openDownloadSource(hit);
                String title = edition == null
                        ? editionTitle(hit.book, hit.sourceKey, language,
                                hit.workIsCollection ? hit.book.title : hit.workTitle)
                        : collectionFileTitle(edition);
                save.write(opened, hit.book, choice.operationFor(hit), title);
                return;
            } catch (IOException unavailable) {
                if (task.cancelled || Thread.currentThread().isInterrupted()) throw unavailable;
                failure = unavailable;
            }
        }
        if (choice.candidates.size() == 1 && failure != null) throw failure;
        throw new IOException(text(R.string.main_could_not_download_this_format_in_the_selected_language), failure);
    }

    private Map<String, TorrentLibrary> openWorkSources(List<CatalogSearch.Hit> variants) {
        Map<String, TorrentLibrary> sources = new LinkedHashMap<>();
        for (CatalogSearch.Hit candidate : variants) {
            if (sources.containsKey(candidate.sourceId)) continue;
            TorrentLibrary opened = null;
            try {
                opened = openDownloadSource(candidate);
            } catch (IOException error) {
                Log.w("KnigoTorrent", "Work variant metadata unavailable");
            }
            sources.put(candidate.sourceId, opened);
        }
        return sources;
    }

    private static Predicate<CatalogSearch.Hit> bookRoute(Map<String, TorrentLibrary> sources) {
        return candidate -> {
            TorrentLibrary source = sources.get(candidate.sourceId);
            return source != null && source.hasBookRoute(candidate.book);
        };
    }

    private TorrentLibrary openDownloadSource(CatalogSearch.Hit hit) throws IOException {
        return openDownloadSource(hit.sourceId);
    }

    TorrentLibrary openDownloadSource(String sourceId) throws IOException {
        SourceRegistry.Source source = sourceRegistry.find(sourceId);
        if (source == null) throw new IOException(text(R.string.main_this_book_s_source_has_been_removed));
        return new TorrentLibrary(source, torrents);
    }

    static String collectionFileTitle(SeriesOrder.CollectionEdition edition) {
        String span = edition.first == edition.last ? "книга " + edition.first
                : "книги " + edition.first + "–" + edition.last;
        return edition.title + " (сборник, " + span + ")";
    }

    String editionTitle(Inpx.Book book, String sourceKey, String language, String fallback) {
        if ("ru".equals(language)) {
            String localized = SeriesOrder.localizedBookTitle(book, bookDetails.isbn(sourceKey, book));
            if (!localized.isEmpty()) return localized;
        }
        return fallback;
    }

    Fb2Metadata readBookMetadata(TorrentLibrary opened, Inpx.Book book, boolean allowNetwork,
                                         TorrentRanges.ReadBudget budget) throws IOException {
        return readPreview(opened, book, allowNetwork, budget, null, (input, direct) -> Fb2Metadata.read(input));
    }

    byte[] readCover(String sourceId, Inpx.Book book, boolean online, BooleanSupplier permitted) throws IOException {
        boolean epub = "epub".equals(BookMedia.extension(book.file));
        if (!epub && !BookMedia.convertible(book)) return null;
        TorrentRanges.ReadBudget budget = online
                ? new TorrentRanges.ReadBudget(64L * 1024 * 1024, 15_000, 6_000)
                : new TorrentRanges.ReadBudget(0, 3_000, 3_000);
        return readPreview(openDownloadSource(sourceId), book, online, budget, permitted, (input, direct) -> {
            if (!epub) return EmbeddedCover.fb2(input);
            if (direct != null) return EmbeddedCover.epub(direct, book.size);
            return EmbeddedCover.streamingEpub(input);
        });
    }

    private interface Preview<T> {
        T read(InputStream input, SparseZip.Range direct) throws IOException;
    }

    private <T> T readPreview(TorrentLibrary opened, Inpx.Book book, boolean allowNetwork,
                              TorrentRanges.ReadBudget budget, BooleanSupplier permitted, Preview<T> preview)
            throws IOException {
        File staging = newOperationDirectory();
        try {
            File scratch = new File(staging, "engine");
            makeDirectory(scratch);
            File pieces = new File(cache, "pieces");
            TorrentLibrary.Ranges opener = part -> {
                budget.check();
                if (allowNetwork && permitted != null && !permitted.getAsBoolean()) {
                    throw new java.io.InterruptedIOException();
                }
                return new TorrentRanges(part.file, part.meta, pieces, scratch, (piece, bytes, total, peers) -> {
                    if (allowNetwork && permitted != null && !permitted.getAsBoolean()) {
                        throw new java.io.InterruptedIOException();
                    }
                }, allowNetwork, null, budget);
            };
            List<TorrentLibrary.Member> direct = opened.direct(book.file, opener);
            if (!direct.isEmpty()) {
                TorrentLibrary.Member first = direct.get(0);
                try (TorrentRanges data = opener.open(first.part); InputStream input = first.stream(data)) {
                    return preview.read(input, first.range(data));
                }
            }
            // A preview only uses known torrent paths and never resolves a magnet for a book.
            List<TorrentLibrary.Member> candidates = opened.archives(book.archive, opener);
            IOException missing = null;
            for (TorrentLibrary.Member archive : candidates) {
                budget.check();
                try (TorrentRanges data = opener.open(archive.part)) {
                    if (!rarArchive(archive)) {
                        try (InputStream input = SparseZip.openEntry(archive.range(data), archive.size, book.file)) {
                            return preview.read(input, null);
                        }
                    }
                    // RAR extraction would spool the entire book. Never do that for artwork.
                    if (permitted != null) return null;
                    File original = new File(staging, "annotation.fb2");
                    try (OutputStream output = new FileOutputStream(original)) {
                        extract(archive, data, book.file, new BoundedOutput(output));
                    }
                    try (InputStream input = new FileInputStream(original)) {
                        return preview.read(input, null);
                    }
                } catch (SparseRar.EntryNotFoundException | SparseZip.EntryNotFoundException unavailable) {
                    missing = unavailable;
                } catch (IOException unavailable) {
                    if (allowNetwork) throw unavailable;
                    budget.check();
                    missing = unavailable;
                }
            }
            throw new IOException(text(R.string.main_no_description_is_available_from_the_connected_torrents_yet), missing);
        } finally {
            deleteTree(staging);
        }
    }

    List<TorrentLibrary.Member> findArchives(Progress task, TorrentLibrary opened, Inpx.Book book, File staging)
            throws IOException {
        TorrentLibrary.Ranges opener = part -> ranges(task, part.file, part.meta, staging, text(R.string.main_contents), true);
        List<TorrentLibrary.Member> entries = opened.archives(book.archive, opener);
        if (entries.isEmpty()) {
            SourceRegistry.Source current = sourceRegistry.find(opened.source.id);
            if (current != null && !current.parts.equals(opened.source.parts)) {
                entries = new TorrentLibrary(current, torrents).archives(book.archive, opener);
            }
            if (entries.isEmpty() && current != null && !current.magnets.isEmpty()) {
                task.update(text(R.string.main_looking_for_an_add_on_to_this_library));
                SourceRegistry.Source resolved = automaticIndex.resolveForArchive(current, book.archive);
                if (!resolved.parts.equals(current.parts)) {
                    entries = new TorrentLibrary(resolved, torrents).archives(book.archive, opener);
                    sourcesChanged.run();
                }
            }
        }
        if (entries.isEmpty()) {
            throw new IOException(text(R.string.main_none_of_the_connected_torrents_for_this_library_contains));
        }
        return entries;
    }

    void extractFromCandidates(Progress task, List<TorrentLibrary.Member> candidates, String filename,
                                       File staging, OutputStream output) throws IOException {
        IOException notFound = null;
        for (TorrentLibrary.Member archive : candidates) {
            try (TorrentRanges data = ranges(task, archive.part.file, archive.part.meta, staging, text(R.string.main_book_179), true)) {
                extract(archive, data, filename, output);
                return;
            } catch (SparseRar.EntryNotFoundException | SparseZip.EntryNotFoundException missing) {
                notFound = missing;
            }
        }
        throw new IOException(text(R.string.main_the_book_was_not_found_in_any_archive_from), notFound);
    }

    private static boolean rarArchive(TorrentLibrary.Member archive) {
        return BookMedia.extension(archive.path).equals("rar");
    }

    private static void extract(TorrentLibrary.Member archive, TorrentRanges data, String filename,
                                OutputStream output) throws IOException {
        if (rarArchive(archive)) {
            SparseRar.extract(archive.range(data), archive.size, filename, output);
        } else {
            SparseZip.extract(archive.range(data), archive.size, filename, output);
        }
    }

    TorrentRanges ranges(Progress task, File file, TorrentMeta meta, File staging, String label,
                                 boolean allowNetwork) throws IOException {
        File engine = new File(staging, "engine");
        makeDirectory(engine);
        return new TorrentRanges(file, meta, new File(cache, "pieces"), engine,
                (piece, received, size, peers) -> {
                    TorrentRanges.checkInterrupted();
                    task.checkDownloadProgress(meta.key, piece, received);
                    if (received > 0 && size > 0) {
                        task.transfer(text(R.string.main_transfer_block, AutomaticIndex.amount(received),
                                AutomaticIndex.amount(size)));
                    } else {
                        task.transfer(label + (peers > 0 ? text(R.string.index_peers, peers) : text(R.string.index_find_peers)));
                    }
                }, allowNetwork);
    }

    File newOperationDirectory() throws IOException {
        return Files.createTempDirectory(cache.toPath(), "operation-").toFile();
    }

    private static void makeDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException(text(R.string.main_could_not_prepare_the_app_folder));
        }
    }

    static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    abstract static class Progress {
        volatile boolean cancelled;
        private boolean tryOtherSource;
        private String transferSource;
        private long transferPiece = -1;
        private int transferReceived;
        private long transferLastData;

        abstract void update(String text);
        abstract void transfer(String text);

        void startDownloadAttempt(boolean hasAlternatives) {
            tryOtherSource = hasAlternatives;
            transferSource = null;
            transferPiece = -1;
            transferReceived = 0;
            transferLastData = android.os.SystemClock.elapsedRealtime();
        }

        void checkDownloadProgress(String sourceKey, long piece, int received) throws IOException {
            if (!tryOtherSource) return;
            long elapsed = android.os.SystemClock.elapsedRealtime();
            if (piece != transferPiece || !sourceKey.equals(transferSource)) {
                if (transferPiece != -1) transferLastData = elapsed;
                transferSource = sourceKey;
                transferPiece = piece;
                transferReceived = 0;
            }
            if (received > transferReceived) {
                transferReceived = received;
                transferLastData = elapsed;
            }
            if (elapsed - transferLastData >= 25_000) throw new IOException(text(R.string.main_the_source_is_not_sending_data_yet));
        }
    }

    static final class BoundedOutput extends OutputStream {
        private final OutputStream output;
        private long count;

        BoundedOutput(OutputStream output) {
            this.output = output;
        }

        private void advance(int size) throws IOException {
            TorrentRanges.checkInterrupted();
            count += size;
            if (count > MAX_FB2_BYTES) throw new IOException(text(R.string.main_the_book_exceeds_the_size_limit));
        }

        @Override public void write(int value) throws IOException {
            advance(1);
            output.write(value);
        }

        @Override public void write(byte[] data, int offset, int length) throws IOException {
            advance(length);
            output.write(data, offset, length);
        }
    }
}
