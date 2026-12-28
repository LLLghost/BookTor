package ru.knigotor;

import ru.knigotor.core.EmbeddedCover;
import ru.knigotor.core.Inpx;
import ru.knigotor.core.OpdsClient;
import ru.knigotor.core.SeriesOrder;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class BookCovers {
    interface Callback {
        void loaded(Bitmap cover);
    }

    interface PieceReader {
        byte[] read(Inpx.Book book, boolean online) throws IOException;
    }

    static final class Request {
        private volatile boolean cancelled;
        private FutureTask<Void> task;
        private ThreadPoolExecutor worker;

        synchronized void cancel() {
            cancelled = true;
            if (task != null) {
                task.cancel(true);
                worker.remove(task);
            }
        }

        private synchronized void runOn(ThreadPoolExecutor executor, Runnable work) {
            if (cancelled) return;
            task = new FutureTask<>(work, null);
            worker = executor;
            executor.execute(task);
        }
    }

    final class Discovery {
        private int lookups;

        private final LookupBudget budget;

        private Discovery(LookupBudget budget) {
            this.budget = budget;
        }

        boolean reserve(String key) {
            if (lookups >= budget.perRender) return false;
            long now = SystemClock.elapsedRealtime();
            budget.recent.entrySet().removeIf(entry -> now - entry.getValue() >= DISCOVERY_WINDOW);
            if (budget.recent.size() >= budget.perWindow || budget.recent.containsKey(key)) return false;
            budget.recent.put(key, now);
            lookups++;
            return true;
        }

        void release(String key) {
            if (budget.recent.remove(key) != null) lookups--;
        }

        Request load(Inpx.Book book, Callback callback) {
            return loadBook(book, null, this, callback);
        }

        Request load(String source, Inpx.Book book, Callback callback) {
            return requestBook(book, null, this, true, source, null, callback);
        }
    }

    // Different catalog spellings of a confirmed omnibus share artwork. Keep the
    // collection qualifier so the first standalone story cannot inherit its cover.
    private static String coverTitle(Inpx.Book book, SeriesOrder.CollectionEdition edition) {
        if (edition != null) return edition.title + " [сборник]";
        WorkIdentity identity = WorkIdentity.of("", book);
        return identity.collection ? book.title : identity.title;
    }

    Request loadBook(Inpx.Book book, String isbn, Discovery previews, Callback callback) {
        return requestBook(book, isbn, previews, true, null, null, callback);
    }

    Request cachedBook(Inpx.Book book, Callback callback) {
        return cachedBook(null, book, callback);
    }

    Request cachedBook(String source, Inpx.Book book, Callback callback) {
        return requestBook(book, null, null, false, source, null, callback);
    }

    Request loadCard(String source, Inpx.Book book, String isbn, PieceReader reader, Callback callback) {
        return requestBook(book, isbn, null, true, source, reader, callback);
    }

    Request seriesBook(String source, Inpx.Book book, String isbn, Discovery previews, Callback callback) {
        return requestBook(book, isbn, previews, true, source, null, callback);
    }

    private Request requestBook(Inpx.Book book, String isbn, Discovery previews, boolean allowNetwork,
                                String source, PieceReader reader, Callback callback) {
        Request request = new Request();
        // Alias expansion, normalization and cache keys can be expensive during a list rebind.
        request.runOn(cacheWorker, () -> {
            SeriesOrder.CollectionEdition edition = SeriesOrder.confirmedCollection(book, isbn);
            String title = coverTitle(book, edition);
            BookMetadataHints hints = allowNetwork && enabled(app) ? BookMetadataHints.forCover(book, isbn) : null;
            Query query = new Query(title, book.author, isbn, book.language,
                    hints == null ? Collections.emptyList() : hints.titles,
                    hints == null ? Collections.emptyList() : hints.authors,
                    hints == null ? "" : hints.fantlabUrl, editionId(edition));
            String original = title.equals(book.title) ? null : book.title;
            String extension = BookMedia.extension(book.file);
            if (source == null || (!extension.equals("fb2") && !extension.equals("epub"))) {
                load(request, query, allowNetwork, previews, callback, original);
                return;
            }
            String key = digest("piece-cover-v1\n" + source + "\n" + CatalogDb.ratingKey(book)
                    + "\n" + book.size + "\n" + query.workKey());
            afterSavedFile(request, query, original, callback, () -> {
                Bitmap artwork = cached(key);
                if (artwork != null) {
                    reply(request, callback, artwork);
                } else if (reader == null || missing(key)) {
                    loadCachedOrOnline(request, query, allowNetwork, previews, callback, original);
                } else {
                    readPieces(request, query, original, key, book, reader, false, callback);
                }
            });
        });
        return request;
    }

    private static final String PREFERENCES = "book-covers";
    private static final String ONLINE = "online";
    private static final int MAX_IMAGE_BYTES = EmbeddedCover.MAX_IMAGE;
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_IMAGE_EDGE = 640;
    private static final long MAX_DISK_BYTES = 24 * 1024 * 1024;
    private static final int MAX_DISK_ENTRIES = 256;
    private static final String MISSING_SUFFIX = ".v5.missing";
    private static final long MISSING_TTL = TimeUnit.HOURS.toMillis(24);
    private static final int DISCOVERY_PER_RENDER = 4;
    private static final int DISCOVERY_PER_WINDOW = 6;
    private static final long DISCOVERY_WINDOW = TimeUnit.MINUTES.toMillis(2);
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}\\p{M}]+");
    private static final Pattern ISBN_SEPARATORS = Pattern.compile("[\\p{Pd}\\s]+");
    private static final Pattern OL_WORK = Pattern.compile("(?:/works/)?OL[0-9]{1,13}W");
    private static final Pattern FL_WORK = Pattern.compile("/work[0-9]{1,13}");
    private static final String OPEN_SEARCH = "https://openlibrary.org/search.json";
    private static final String OPEN_IMAGE = "https://covers.openlibrary.org/b/";
    private static final String FANT_API = "https://api.fantlab.ru";
    private static final RateLimit ARCHIVE = new RateLimit(2000);
    private static final RateLimit GUTENBERG = new RateLimit(2000);
    private static final RateLimit OPEN_LIBRARY = new RateLimit(1200);
    private static final RateLimit OPEN_COVERS = new RateLimit(1200);
    private static final RateLimit FANTLAB = new RateLimit(1200);
    private static final RateLimit FANT_COVERS = new RateLimit(1200);
    private static final RateLimit PUBLISHER_COVERS = new RateLimit(1200);
    private static final String ARTIFICIAL_CONDITION_ISBN = "9781250186928";
    private static BookCovers instance;

    private final Context app;
    private final File directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor cacheWorker = worker("cover-cache");
    private final ThreadPoolExecutor fileWorker = worker("cover-file");
    private final ThreadPoolExecutor pieceWorker = worker("cover-pieces");
    // Updated only on cacheWorker. Avoid reparsing the shelf for each visible row.
    private final Map<String, ShelfFiles.Item> savedBooks = new LinkedHashMap<>();
    private long shelfRevision = -1;
    private final ThreadPoolExecutor networkWorker = worker("cover-lookup");
    private final ThreadPoolExecutor discoveryWorker = worker("cover-discovery");
    // Background shelves must not spend the allowance of an explicitly opened series or search.
    // Catalog rows are bound as the user scrolls. A render lasts until the next search.
    // Use a rolling limit instead of permanently cutting off all but the first rows.
    private final LookupBudget catalog = new LookupBudget(Integer.MAX_VALUE, 24);
    private final LookupBudget shelves = new LookupBudget(DISCOVERY_PER_RENDER, DISCOVERY_PER_WINDOW);
    private final LookupBudget searches = new LookupBudget(DISCOVERY_PER_RENDER, DISCOVERY_PER_WINDOW);
    private final LookupBudget series = new LookupBudget(12, 12);
    private final Map<String, CompletableFuture<Bitmap>> online = new ConcurrentHashMap<>();
    private final LruCache<String, Bitmap> memory = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };

    static synchronized BookCovers get(Context context) {
        Context app = context.getApplicationContext();
        if (instance == null || instance.app != app) instance = new BookCovers(app);
        return instance;
    }

    static boolean enabled(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(ONLINE, true);
    }

    static void setEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(ONLINE, enabled).apply();
    }

    static boolean pieceDownloads(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean("piece-downloads", true);
    }

    static void setPieceDownloads(Context context, boolean enabled) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putBoolean("piece-downloads", enabled).apply();
    }

    boolean canDownloadPieces() {
        if (!enabled(app) || !pieceDownloads(app)) return false;
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        return manager != null && RatingsPackJobService.safeWifi(manager.getNetworkCapabilities(manager.getActiveNetwork()));
    }

    private BookCovers(Context context) {
        app = context;
        directory = new File(context.getCacheDir(), "book-covers-v1");
    }

    Request load(String title, String author, String isbn, String language, boolean allowNetwork, Callback callback) {
        Request request = new Request();
        request.runOn(cacheWorker, () -> load(request, new Query(title, author, isbn, language,
                Collections.emptyList(), Collections.emptyList(), "", 0), allowNetwork, null, callback, null));
        return request;
    }

    Request loadSaved(ShelfFiles.Item item, Callback callback) {
        Request request = new Request();
        request.runOn(cacheWorker, () -> {
            Query query = new Query(item.coverTitle, item.author, "", item.language,
                    Collections.emptyList(), Collections.emptyList(), "", 0);
            Runnable fallback = () -> loadCachedOrOnline(request, query, false, null, callback, null);
            if (item.embeddedFormat().isEmpty()) fallback.run();
            else loadFile(request, item, callback, fallback);
        });
        return request;
    }

    private ShelfFiles.Item savedBook(String workKey) {
        if (workKey == null) return null;
        long current = ShelfFiles.revision();
        if (shelfRevision != current) {
            savedBooks.clear();
            for (ShelfFiles.Item item : ShelfFiles.items(app)) {
                if (item.embeddedFormat().isEmpty() || item.author.isEmpty() || item.coverTitle.isEmpty()) continue;
                String key = new Query(item.coverTitle, item.author, "", item.language,
                        Collections.emptyList(), Collections.emptyList(), "", 0).workKey();
                if (key != null) savedBooks.putIfAbsent(key, item);
            }
            shelfRevision = current;
        }
        return savedBooks.get(workKey);
    }

    private void loadFile(Request request, ShelfFiles.Item item, Callback callback, Runnable fallback) {
        // Keep different saved editions independent even when their titles and authors match.
        String key = digest("file\n" + item.uri + "\n" + item.savedAt);
        Bitmap known = cached(key);
        if (known != null) {
            reply(request, callback, known);
            return;
        }
        if (missing(key)) {
            fallback.run();
            return;
        }
        request.runOn(fileWorker, () -> {
            Bitmap cover = cached(key);
            if (cover == null && !missing(key)) {
                try (InputStream input = app.getContentResolver().openInputStream(item.uri)) {
                    if (input != null) {
                        byte[] bytes = item.embeddedFormat().equals("epub")
                                ? EmbeddedCover.epub(input, app.getCacheDir()) : EmbeddedCover.fb2(input);
                        checkInterrupted();
                        cover = decode(bytes);
                        if (cover != null) remember(key, cover, bytes);
                        else writeCache(key + MISSING_SUFFIX, new byte[0]);
                    }
                } catch (IOException | RuntimeException unreadable) {
                    // Revoked URI grants and broken archives must not block other covers.
                }
            }
            if (cover != null) reply(request, callback, cover);
            else request.runOn(cacheWorker, fallback);
        });
    }

    Discovery catalogPreviews() {
        return new Discovery(catalog);
    }

    Discovery discovery() {
        return new Discovery(shelves);
    }

    Discovery searchPreviews() {
        return new Discovery(searches);
    }

    Discovery seriesPreviews() {
        return new Discovery(series);
    }

    private void load(Request request, Query query, boolean allowNetwork, Discovery discovery,
                      Callback callback, String originalTitle) {
        afterSavedFile(request, query, originalTitle, callback,
                () -> loadCachedOrOnline(request, query, allowNetwork, discovery, callback, originalTitle));
    }

    private void afterSavedFile(Request request, Query query, String originalTitle, Callback callback,
                                Runnable fallback) {
        ShelfFiles.Item saved = savedBook(query.workKey());
        if (saved == null && originalTitle != null) saved = savedBook(query.workKey(normalize(originalTitle)));
        if (saved == null) fallback.run();
        else loadFile(request, saved, callback, fallback);
    }

    // Only the foreground card supplies a reader. Check existing pieces before external
    // providers, and spend a torrent read budget only if no provider has an image.
    private void readPieces(Request request, Query query, String original, String key, Inpx.Book book,
                            PieceReader reader, boolean online, Callback callback) {
        request.runOn(pieceWorker, () -> {
            boolean unavailable = false;
            try {
                checkInterrupted();
                if (online && !canDownloadPieces()) {
                    reply(request, callback, null);
                    return;
                }
                byte[] bytes = reader.read(book, online);
                checkInterrupted();
                Bitmap image = decode(bytes);
                if (image != null) {
                    remember(key, image, bytes);
                    reply(request, callback, image);
                    return;
                }
                // A successfully parsed book with no usable cover differs from a missing piece.
                writeCache(key + MISSING_SUFFIX, new byte[0]);
            } catch (IOException | RuntimeException error) {
                if (request.cancelled || Thread.currentThread().isInterrupted()) return;
                unavailable = true;
            }
            if (online) {
                reply(request, callback, null);
                return;
            }
            boolean retry = unavailable;
            request.runOn(cacheWorker, () -> loadCachedOrOnline(request, query, true, null, image -> {
                if (image != null || !retry || !canDownloadPieces()) callback.loaded(image);
                else readPieces(request, query, original, key, book, reader, true, callback);
            }, original));
        });
    }

    private void loadCachedOrOnline(Request request, Query query, boolean allowNetwork, Discovery discovery,
                                   Callback callback, String originalTitle) {
        String workKey = query.workKey();
        String key = !query.isbn.isEmpty() ? digest("isbn\n" + query.isbn)
                : query.originalIsbn.isEmpty() ? workKey : digest("isbn\n" + query.originalIsbn);
        String alternate = key == null || key.equals(workKey) ? null : workKey;
        if (key == null || request.cancelled) {
            reply(request, callback, null);
            return;
        }
        String lookupKey = query.lookupKey(key);
        String foundKey = key;
        Bitmap cover = cached(key);
        if (cover == null && originalTitle != null) {
            String original = query.workKey(normalize(originalTitle));
            if (original != null && !original.equals(workKey)) {
                foundKey = original;
                cover = cached(original);
            }
        }
        if (cover != null && workKey != null && !foundKey.equals(workKey)) {
            // Older versions could cache the image only by ISBN or by the unedited catalog title.
            memory.put(workKey, cover);
            File from = new File(directory, foundKey + ".cover");
            if (!new File(directory, workKey + ".cover").isFile() && from.isFile()
                    && from.length() <= MAX_IMAGE_BYTES) {
                try {
                    writeCache(workKey + ".cover", Files.readAllBytes(from.toPath()));
                } catch (IOException ignored) {
                    // A concurrent cache eviction leaves the in-memory copy available.
                }
            }
        }
        if (cover == null && (discovery != null || query.fantlabEdition != 0) && alternate != null) cover = cached(alternate);
        if (cover != null || !allowNetwork || !enabled(app) || missing(lookupKey)) {
            reply(request, callback, cover != null || alternate == null ? cover : cached(alternate));
            return;
        }
        runOnline(query, key, alternate, lookupKey, discovery, request, callback);
    }

    private void runOnline(Query query, String key, String alternate, String lookupKey, Discovery discovery,
                           Request request, Callback callback) {
        ThreadPoolExecutor worker = discovery == null ? networkWorker : discoveryWorker;
        request.runOn(worker, () -> {
            Bitmap result = cached(key);
            if (result != null || request.cancelled || !enabled(app) || missing(lookupKey)) {
                reply(request, callback, result != null || alternate == null ? result : cached(alternate));
                return;
            }
            CompletableFuture<Bitmap> pending = new CompletableFuture<>();
            CompletableFuture<Bitmap> existing = online.putIfAbsent(lookupKey, pending);
            if (existing != null) {
                existing.whenComplete((cover, unavailable) -> {
                    if (unavailable != null && discovery == null && !request.cancelled) {
                        runOnline(query, key, alternate, lookupKey, null, request, callback);
                    } else {
                        reply(request, callback, cover != null || alternate == null ? cover : cached(alternate));
                    }
                });
                return;
            }
            boolean retryExplicit = false;
            try {
                if (discovery == null || discovery.reserve(key)) {
                    byte[] bytes = findCover(query);
                    checkInterrupted();
                    result = decode(bytes);
                    if (result != null) {
                        remember(key, result, bytes);
                        if (alternate != null && cached(alternate) == null) remember(alternate, result, bytes);
                    } else if (bytes == null) {
                        writeCache(lookupKey + MISSING_SUFFIX, new byte[0]);
                    }
                } else {
                    retryExplicit = true;
                }
            } catch (IOException unavailable) {
                retryExplicit = request.cancelled;
                if (discovery != null && request.cancelled) discovery.release(key);
            } finally {
                online.remove(lookupKey, pending);
                if (retryExplicit) pending.completeExceptionally(new InterruptedIOException("Cover lookup skipped"));
                else pending.complete(result);
            }
            reply(request, callback, result != null || alternate == null ? result : cached(alternate));
        });
    }

    // Accessed only by the serial discovery worker, after cache and in-flight checks.
    private static final class LookupBudget {
        final int perRender;
        final int perWindow;
        final Map<String, Long> recent = new LinkedHashMap<>();

        LookupBudget(int perRender, int perWindow) {
            this.perRender = perRender;
            this.perWindow = perWindow;
        }
    }

    private void reply(Request request, Callback callback, Bitmap cover) {
        if (!request.cancelled) main.post(() -> {
            if (!request.cancelled) callback.loaded(cover);
        });
    }

    private interface Lookup {
        byte[] find() throws IOException;
    }

    // Verified print editions. Never derive an omnibus cover from a standalone title alone.
    static long editionId(SeriesOrder.CollectionEdition edition) {
        if (edition == null) return 0;
        switch (edition.key) {
            case "murderbot-ru-1-2": return 253933; // 9785041052386
            case "murderbot-ru-3-4": return 292244; // 9785041137878
            case "murderbot-ru-1-6": return 372253; // 9785041758325
            case "murderbot-ru-7-stories": return 414681; // 9785042036224
            default: return 0;
        }
    }

    private byte[] findCover(Query query) throws IOException {
        List<Lookup> lookups = new ArrayList<>(4);
        if (query.fantlabEdition > 0) lookups.add(() -> findFantlabImage("edition", query.fantlabEdition));
        if (!query.isbn.isEmpty()) lookups.add(() -> openImage("isbn", query.isbn));
        if (!query.originalIsbn.isEmpty()) {
            // The standalone 2018 edition is listed by Macmillan and Open Library.
            lookups.add(() -> fetch(URI.create("https://mpd-biblio-covers.imgix.net/"
                            + query.originalIsbn + ".jpg?w=420"), null, PUBLISHER_COVERS, MAX_IMAGE_BYTES, "image/*"));
            if (!query.originalIsbn.equals(query.isbn)) lookups.add(() -> openImage("isbn", query.originalIsbn));
            lookups.add(() -> findFantlabImage("work", 994841));
        } else if (query.fantlabEdition == 0 && !query.titleKey.isEmpty() && !query.authorKeys.isEmpty()) {
            boolean fantasyFirst = query.fantlabWork > 0 || cyrillic(query.preferredTitle(false));
            Lookup open = () -> findOpenLibrary(query);
            Lookup fantlab = query.fantlabWork > 0 ? () -> findFantlabImage("work", query.fantlabWork) : () -> findFantlab(query);
            lookups.add(fantasyFirst ? fantlab : open);
            lookups.add(fantasyFirst ? open : fantlab);
            if (query.preferredTitle(false).length() >= 3) {
                lookups.add(() -> findArchive(query));
                if (!cyrillic(query.preferredTitle(false))) lookups.add(() -> findGutenberg(query));
            }
        }
        IOException failure = null;
        for (Lookup lookup : lookups) {
            if (!enabled(app)) throw new InterruptedIOException("Online covers disabled");
            try {
                byte[] image = lookup.find();
                if (dimensions(image) != null) return image;
            } catch (IOException unavailable) {
                checkInterrupted();
                failure = unavailable;
            }
        }
        if (failure != null) throw failure;
        return null;
    }

    private static byte[] findArchive(Query query) throws IOException {
        String title = normalize(query.preferredTitle(false));
        if (title.isEmpty()) return null;
        String search = "mediatype:texts AND title:\"" + title + "\"";
        Object response = json("https://archive.org/advancedsearch.php?q=" + encode(search)
                + "&fl%5B%5D=identifier%2Ctitle%2Ccreator&rows=12&output=json", ARCHIVE);
        if (!(response instanceof JSONObject)) return null;
        JSONObject page = ((JSONObject) response).optJSONObject("response");
        String id = page == null ? null : matchArchive(page.optJSONArray("docs"), query);
        if (id == null) return null;
        return fetch(URI.create("https://archive.org/services/img/" + id),
                "archive.org", ARCHIVE, MAX_IMAGE_BYTES, "image/*");
    }

    static String matchArchive(JSONArray items, Query query) {
        if (items == null) return null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !query.matchesTitle(item.optString("title"))) continue;
            String id = item.optString("identifier");
            if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")) continue;
            Object creator = item.opt("creator");
            List<String> authors = creator instanceof JSONArray ? strings((JSONArray) creator)
                    : creator instanceof String ? Collections.singletonList((String) creator) : Collections.emptyList();
            List<String> names = new ArrayList<>();
            for (String name : authors) names.add(name.replaceFirst(",\\s*\\d{4}\\s*[-–]\\s*\\d{0,4}\\s*$", ""));
            if (query.matchesAuthors(names)) return id;
        }
        return null;
    }

    private static byte[] findGutenberg(Query query) throws IOException {
        URI catalog = URI.create("https://www.gutenberg.org/ebooks/search.opds/?query="
                + encode(query.preferredTitle(false)));
        byte[] xml = fetch(catalog, "gutenberg.org", GUTENBERG, MAX_JSON_BYTES, "application/atom+xml");
        if (xml == null) return null;
        String id = matchGutenberg(OpdsClient.parse(new ByteArrayInputStream(xml), catalog), query);
        if (id == null) return null;
        return fetch(URI.create("https://www.gutenberg.org/cache/epub/" + id + "/pg" + id + ".cover.medium.jpg"),
                "gutenberg.org", GUTENBERG, MAX_IMAGE_BYTES, "image/*");
    }

    static String matchGutenberg(OpdsClient.Feed feed, Query query) {
        for (OpdsClient.Entry entry : feed.entries) {
            // Gutenberg's search feed uses Atom content for the author byline.
            String byline = entry.author.isEmpty() ? entry.summary : entry.author;
            if (!query.matchesTitle(entry.title) || !query.matchesAuthors(splitAuthors(byline))) continue;
            if (!entry.id.matches("https?://www\\.gutenberg\\.org/ebooks/[1-9][0-9]{0,8}\\.opds")) continue;
            return entry.id.substring(entry.id.lastIndexOf('/') + 1, entry.id.length() - 5);
        }
        return null;
    }

    private static byte[] findFantlab(Query query) throws IOException {
        String title = query.preferredTitle(true);
        long id = matchFantlab(searchFantlab(title + " " + query.preferredAuthor(true)), query);
        if (id == 0) id = matchFantlab(searchFantlab(title), query);
        return id <= 0 ? null : findFantlabImage("work", id);
    }

    private static JSONArray searchFantlab(String query) throws IOException {
        Object records = json(FANT_API + "/search-works?onlymatches=1&page=1&q="
                + encode(query), FANTLAB);
        if (records == null) return null;
        if (!(records instanceof JSONArray)) throw new IOException("Invalid FantLab search response");
        return (JSONArray) records;
    }

    private static byte[] findFantlabImage(String type, long id) throws IOException {
        Object data = json(FANT_API + "/" + type + "/" + id, FANTLAB);
        if (data == null) return null;
        if (!(data instanceof JSONObject)) throw new IOException("Invalid FantLab image response");
        JSONObject work = (JSONObject) data;
        if (work.optLong(type + "_id", 0) != id) throw new IOException("Unexpected FantLab record");
        String location = work.optString("image");
        if (location.isEmpty()) return null;
        if (location.startsWith("//")) location = "https:" + location;
        else if (location.startsWith("/")) location = "https://fantlab.ru" + location;
        else if (location.startsWith("http://")) location = "https://" + location.substring("http://".length());
        URI image = https(location);
        if (image == null) image = https("https://" + location);
        if (image == null || !fantHost(image.getHost())) return null;
        return fetch(image, "fantlab.ru", FANT_COVERS, MAX_IMAGE_BYTES, "image/*");
    }

    private static long matchFantlab(JSONArray works, Query query) {
        if (works == null) return 0;
        long match = 0;
        for (int index = 0; index < works.length(); index++) {
            JSONObject work = works.optJSONObject(index);
            if (work == null || isSeries(work.optString("name_show_im"))
                    || !matchesFantlabTitle(work, query)) continue;
            if (!query.matchesAuthors(splitAuthors(work.optString("all_autor_rusname")))
                    && !query.matchesAuthors(splitAuthors(work.optString("all_autor_name")))) continue;
            long id = work.optLong("work_id", 0);
            if (id <= 0) continue;
            if (match != 0 && match != id) return 0;
            match = id;
        }
        return match;
    }

    private static boolean matchesFantlabTitle(JSONObject work, Query query) {
        if (query.matchesTitle(work.optString("rusname")) || query.matchesTitle(work.optString("name"))) {
            return true;
        }
        for (String alternative : work.optString("altname").split(";")) {
            if (query.matchesTitle(alternative)) return true;
        }
        return false;
    }

    private static boolean isSeries(String value) {
        String type = normalize(value);
        return type.equals("серия") || type.equals("книжная серия") || type.endsWith("цикл");
    }

    private static byte[] findOpenLibrary(Query query) throws IOException {
        // Open Library indexes ampersands and the word "and" differently. Search
        // without the conjunction, then verify the complete title and all authors.
        String title = query.preferredTitle(false).replaceAll("(?i) and ", " & ");
        String url = OPEN_SEARCH + "?limit=15&fields=key,title,alternative_title,author_name,cover_i"
                + "&title=" + encode(title) + "&author=" + encode(query.preferredAuthor(false));
        if (!query.language.isEmpty()) url += "&lang=" + query.language;
        Object data = json(url, OPEN_LIBRARY);
        if (!(data instanceof JSONObject)) throw new IOException("Invalid Open Library search response");
        JSONArray records = ((JSONObject) data).optJSONArray("docs");
        if (records == null) throw new IOException("Invalid Open Library search results");
        long cover = matchOpenLibrary(records, query);
        return cover > 0 ? openImage("id", Long.toString(cover)) : null;
    }

    static long matchOpenLibrary(JSONArray works, Query query) {
        String match = null;
        long cover = 0;
        boolean ambiguous = false;
        for (int index = 0; index < works.length(); index++) {
            JSONObject work = works.optJSONObject(index);
            if (work == null || work.optLong("cover_i", 0) <= 0) continue;
            String key = work.optString("key");
            if (!OL_WORK.matcher(key).matches()) continue;
            List<String> authors = strings(work.optJSONArray("author_name"));
            if (!query.matchesAuthors(authors)) {
                // Some records list the same author twice in opposite name order.
                if (authors.size() < 2 || authorKeys(authors).size() != 1
                        || !query.matchesAuthors(Collections.singletonList(authors.get(0)))) continue;
            }
            // Duplicate work IDs are common. Prefer the first illustrated exact match
            // in provider order, but keep rejecting ambiguous alternative titles.
            if (query.matchesTitle(work.optString("title"))) return work.optLong("cover_i");
            for (String alternative : strings(work.optJSONArray("alternative_title"))) {
                if (!query.matchesTitle(alternative)) continue;
                String workId = key.substring(key.lastIndexOf('/') + 1);
                if (match != null && !match.equals(workId)) ambiguous = true;
                match = workId;
                cover = work.optLong("cover_i");
                break;
            }
        }
        return ambiguous ? 0 : cover;
    }

    private static byte[] openImage(String kind, String value) throws IOException {
        return fetch(URI.create(OPEN_IMAGE + kind + "/" + value + "-M.jpg?default=false"),
                "archive.org", OPEN_COVERS, MAX_IMAGE_BYTES, "image/*");
    }

    private static Object json(String url, RateLimit rate) throws IOException {
        byte[] bytes = fetch(URI.create(url), null, rate, MAX_JSON_BYTES, "application/json");
        try {
            return bytes == null ? null : new JSONTokener(new String(bytes, StandardCharsets.UTF_8)).nextValue();
        } catch (JSONException malformed) {
            throw new IOException("Invalid cover metadata", malformed);
        }
    }

    private static byte[] fetch(URI location, String redirectDomain, RateLimit rate, int limit, String accept)
            throws IOException {
        URI current = location;
        long deadline = SystemClock.elapsedRealtime() + 6500;
        for (int redirect = 0; redirect <= 3; redirect++) {
            checkInterrupted();
            rate.await();
            checkDeadline(deadline);
            HttpURLConnection connection = (HttpURLConnection) current.toURL().openConnection();
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(3000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", "KnigoTorrent (Android)");
            connection.setRequestProperty("Accept", accept);
            try {
                int status = connection.getResponseCode();
                checkInterrupted();
                if (status == 404 || status == 410) return null;
                if (status == 429 || status == 503) rate.postpone(connection.getHeaderField("Retry-After"));
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String target = connection.getHeaderField("Location");
                    URI parsed = uri(target);
                    URI next = parsed == null ? null : https(current.resolve(parsed).toString());
                    if (next == null || !sameOrTrusted(current, next, redirectDomain)) {
                        throw new IOException("Unexpected cover redirect");
                    }
                    current = next;
                    continue;
                }
                if (status != HttpURLConnection.HTTP_OK) throw new IOException("Cover HTTP " + status);
                return readBounded(connection, limit, deadline);
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many cover redirects");
    }

    private static boolean sameOrTrusted(URI current, URI next, String domain) {
        String host = next.getHost().toLowerCase(Locale.ROOT);
        return host.equalsIgnoreCase(current.getHost()) || (domain != null
                && (host.equals(domain) || host.endsWith("." + domain)
                || (domain.equals("archive.org") && host.equals("covers.openlibrary.org"))));
    }

    private static byte[] readBounded(HttpURLConnection connection, int limit, long deadline) throws IOException {
        if (connection.getContentLengthLong() > limit) throw new IOException("Cover response is too large");
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = input.read(buffer)) != -1) {
                checkInterrupted();
                checkDeadline(deadline);
                if (output.size() > limit - length) throw new IOException("Cover response is too large");
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        }
    }

    private Bitmap cached(String key) {
        File file = new File(directory, key + ".cover");
        Bitmap known = memory.get(key);
        if (known != null) {
            file.setLastModified(System.currentTimeMillis());
            return known;
        }
        long size = file.length();
        if (size <= 0 || size > MAX_IMAGE_BYTES) return null;
        try {
            Bitmap result = decode(Files.readAllBytes(file.toPath()));
            if (result != null) {
                file.setLastModified(System.currentTimeMillis());
                memory.put(key, result);
                return result;
            }
        } catch (IOException ignored) {
            return null;
        }
        file.delete();
        return null;
    }

    private boolean missing(String key) {
        long checked = new File(directory, key + MISSING_SUFFIX).lastModified();
        long age = System.currentTimeMillis() - checked;
        return checked > 0 && age >= 0 && age < MISSING_TTL;
    }

    private void remember(String key, Bitmap cover, byte[] bytes) {
        memory.put(key, cover);
        writeCache(key + ".cover", bytes);
        new File(directory, key + MISSING_SUFFIX).delete();
    }

    private synchronized void writeCache(String name, byte[] bytes) {
        File temporary = null;
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) return;
            temporary = File.createTempFile("cover-", ".tmp", directory);
            Files.write(temporary.toPath(), bytes);
            Files.move(temporary.toPath(), new File(directory, name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            trim();
        } catch (IOException ignored) {
            // The image remains available in the memory cache.
        } finally {
            if (temporary != null) temporary.delete();
        }
    }

    private void trim() {
        File[] files = directory.listFiles((parent, name) -> name.endsWith(".cover") || name.endsWith(".missing")
                || (name.startsWith("cover-") && name.endsWith(".tmp")));
        if (files == null) return;
        long bytes = 0;
        for (File file : files) bytes += file.length();
        int entries = files.length;
        if (entries <= MAX_DISK_ENTRIES && bytes <= MAX_DISK_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            long size = file.length();
            if (file.delete()) {
                bytes -= size;
                entries--;
            }
            if (entries <= MAX_DISK_ENTRIES && bytes <= MAX_DISK_BYTES) break;
        }
    }

    private static BitmapFactory.Options dimensions(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) return null;
        BitmapFactory.Options info = new BitmapFactory.Options();
        info.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, info);
        return info.outWidth >= 16 && info.outHeight >= 16 && info.outWidth <= 4096 && info.outHeight <= 4096
                && (long) info.outWidth * info.outHeight <= 12000000
                ? info : null;
    }

    private static Bitmap decode(byte[] bytes) {
        BitmapFactory.Options info = dimensions(bytes);
        if (info == null) return null;
        BitmapFactory.Options sampled = new BitmapFactory.Options();
        sampled.inSampleSize = 1;
        int edge = Math.max(info.outWidth, info.outHeight);
        while (edge / sampled.inSampleSize > MAX_IMAGE_EDGE) sampled.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, sampled);
    }

    private static ThreadPoolExecutor worker(String name) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                work -> new Thread(work, name));
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static final class RateLimit {
        private final long interval;
        private long next;

        RateLimit(long interval) {
            this.interval = interval;
        }

        void await() throws IOException {
            while (true) {
                long delay;
                synchronized (this) {
                    long now = SystemClock.elapsedRealtime();
                    delay = next - now;
                    if (delay <= 0) {
                        next = now + interval;
                        return;
                    }
                }
                if (delay > 3000) throw new IOException("Cover service is rate-limited");
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Cover request cancelled");
                }
            }
        }

        synchronized void postpone(String header) {
            long delay = 60000;
            if (header != null) {
                try {
                    delay = TimeUnit.SECONDS.toMillis(Long.parseLong(header.trim()));
                } catch (NumberFormatException notSeconds) {
                    try {
                        delay = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                                .toInstant().toEpochMilli() - System.currentTimeMillis();
                    } catch (DateTimeParseException ignored) {
                        // Use the default retry delay when the header is invalid.
                    }
                }
            }
            delay = Math.max(interval, Math.min(delay, TimeUnit.DAYS.toMillis(1)));
            next = Math.max(next, SystemClock.elapsedRealtime() + delay);
        }
    }

    static final class Query {
        final String title;
        final String author;
        final String language;
        final String isbn;
        final String originalIsbn;
        final long fantlabWork;
        final long fantlabEdition;
        final String titleKey;
        final List<String> authorKeys;
        final List<String> titles;
        final List<String> authors;
        final Set<String> acceptedTitles = new LinkedHashSet<>();

        Query(String title, String author, String isbn, String language,
              List<String> titleAliases, List<String> authorAliases, String verifiedFantlabWorkUrl, long fantlabEdition) {
            this.fantlabEdition = fantlabEdition;
            this.title = clean(title);
            this.author = clean(author);
            this.language = language(language);
            this.isbn = isbn(isbn);
            titleKey = normalize(this.title);
            authorKeys = authorKeys(splitAuthors(this.author));
            titles = candidates(this.title, titleAliases);
            authors = candidates(this.author, authorAliases);
            for (String candidate : titles) acceptedTitles.add(titleMatchKey(candidate));
            originalIsbn = knownOriginalEdition(titleKey, authorKeys);
            URI work = https(verifiedFantlabWorkUrl);
            fantlabWork = work != null && ("fantlab.ru".equalsIgnoreCase(work.getHost())
                    || "www.fantlab.ru".equalsIgnoreCase(work.getHost())) && FL_WORK.matcher(work.getPath()).matches()
                    ? Long.parseLong(work.getPath().substring("/work".length())) : 0;
        }

        String workKey() {
            return workKey(titleKey);
        }

        String workKey(String titleKey) {
            return titleKey.isEmpty() || authorKeys.isEmpty() ? null
                    : digest("book\n" + language + "\n" + titleKey + "\n" + String.join("\n", authorKeys));
        }

        String lookupKey(String key) {
            if (fantlabEdition > 0) return digest(key + "\nedition/" + fantlabEdition);
            if (!originalIsbn.isEmpty() || (fantlabWork == 0 && titles.size() <= 1 && authors.size() <= 1)) return key;
            return digest(key + "\n" + fantlabWork + "\n" + String.join("\n", titles) + "\n" + String.join("\n", authors));
        }

        private static String titleMatchKey(String title) {
            return normalize(title.replace("&", " and "));
        }

        boolean matchesTitle(String title) {
            return acceptedTitles.contains(titleMatchKey(title));
        }

        boolean matchesAuthors(List<String> names) {
            for (String candidate : authors) {
                if (MetadataNames.sameAuthors(splitAuthors(candidate), names)) return true;
            }
            return false;
        }

        String preferredTitle(boolean localized) {
            return preferred(titles, title, localized);
        }

        String preferredAuthor(boolean localized) {
            return preferred(authors, author, localized);
        }
    }

    private static String knownOriginalEdition(String title, List<String> authorKeys) {
        if (authorKeys.size() != 1) return "";
        String author = authorKeys.get(0);
        if (!(author.equals("martha wells") || author.equals("марта уэллс") || author.equals("веллс марта"))) return "";
        switch (title) {
            case "неестественная среда":
            case "неестественная среда лп":
            case "дневники бота убийцы неестественная среда":
            case "искусственное состояние":
            case "artificial condition":
                return ARTIFICIAL_CONDITION_ISBN;
            default:
                return "";
        }
    }

    private static List<String> candidates(String primary, List<String> aliases) {
        Set<String> keys = new LinkedHashSet<>();
        List<String> result = new ArrayList<>();
        if (!primary.isEmpty()) {
            keys.add(normalize(primary));
            result.add(primary);
        }
        for (String alias : aliases == null ? Collections.<String>emptyList() : aliases) {
            if (result.size() >= 6) break;
            String candidate = clean(alias);
            if (!candidate.isEmpty() && keys.add(normalize(candidate))) result.add(candidate);
        }
        return result;
    }

    private static String preferred(List<String> candidates, String fallback, boolean localized) {
        for (String candidate : candidates) {
            if (localized == cyrillic(candidate)) return candidate;
        }
        return fallback;
    }

    private static boolean cyrillic(String value) {
        return value.codePoints().anyMatch(character -> Character.UnicodeScript.of(character)
                == Character.UnicodeScript.CYRILLIC);
    }

    private static String language(String value) {
        if (value == null) return "";
        String word = value.trim().toLowerCase(Locale.ROOT);
        return word.matches("[a-z]{2}(?:[-_][a-z0-9]{2,8})*") ? word.substring(0, 2) : "";
    }

    private static String clean(String value) {
        return value != null && value.length() <= 350 ? value.trim() : "";
    }

    private static List<String> splitAuthors(String value) {
        return value == null ? Collections.emptyList() : Arrays.asList(value.split("[,;]+"));
    }

    private static List<String> strings(JSONArray values) {
        if (values == null) return Collections.emptyList();
        List<String> result = new ArrayList<>(values.length());
        for (int index = 0; index < values.length(); index++) {
            Object value = values.opt(index);
            if (value instanceof String) result.add((String) value);
        }
        return result;
    }

    private static List<String> authorKeys(List<String> authors) {
        List<String> keys = new ArrayList<>(authors.size());
        for (String author : authors) {
            String name = normalize(clean(author));
            if (name.isEmpty()) continue;
            String[] words = name.split(" ");
            Arrays.sort(words);
            keys.add(String.join(" ", words));
        }
        Collections.sort(keys);
        return new ArrayList<>(new LinkedHashSet<>(keys));
    }

    private static String normalize(String value) {
        return SEPARATORS.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replace('ё', 'е')).replaceAll(" ").trim();
    }

    private static String isbn(String value) {
        if (value == null || value.length() > 48) return "";
        String digits = ISBN_SEPARATORS.matcher(value).replaceAll("").toUpperCase(Locale.ROOT);
        if (digits.matches("[0-9]{9}[0-9X]")) {
            int checksum = 0;
            for (int index = 0; index < 10; index++) {
                char character = digits.charAt(index);
                checksum += (10 - index) * (character == 'X' ? 10 : character - '0');
            }
            if (checksum % 11 != 0) return "";
            String base = "978" + digits.substring(0, 9);
            return base + isbnCheckDigit(base);
        }
        return digits.matches("97[89][0-9]{10}") && isbnCheckDigit(digits) == digits.charAt(12) - '0' ? digits : "";
    }

    private static int isbnCheckDigit(String digits) {
        int sum = 0;
        for (int index = 0; index < 12; index++) sum += (index % 2 == 0 ? 1 : 3) * (digits.charAt(index) - '0');
        return (10 - sum % 10) % 10;
    }

    private static String digest(String value) {
        try {
            StringBuilder hex = new StringBuilder(64);
            for (byte item : MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))) {
                hex.append(Character.forDigit((item & 255) >> 4, 16)).append(Character.forDigit(item & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }

    private static URI uri(String value) {
        if (value == null || value.length() > 2500) return null;
        try {
            return new URI(value);
        } catch (URISyntaxException invalid) {
            return null;
        }
    }

    private static URI https(String value) {
        URI result = uri(value);
        return result != null && "https".equalsIgnoreCase(result.getScheme()) && result.getHost() != null
                && result.getUserInfo() == null && result.getFragment() == null
                && (result.getPort() == -1 || result.getPort() == 443) ? result : null;
    }

    private static boolean fantHost(String host) {
        return host != null && (host.equalsIgnoreCase("fantlab.ru") || host.equalsIgnoreCase("www.fantlab.ru")
                || host.equalsIgnoreCase("data.fantlab.ru") || host.equalsIgnoreCase("api.fantlab.ru"));
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cover request cancelled");
    }

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (SystemClock.elapsedRealtime() >= deadline) throw new SocketTimeoutException("Cover lookup timed out");
    }
}
