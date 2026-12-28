package ru.knigotor;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.TorrentRanges;

/** Read-only rating snapshots from the official Open Library bulk data, imported into app-owned SQLite. */
final class OpenLibraryRatings extends SQLiteOpenHelper {
    static final String PROVIDER = "Open Library (offline)";
    private static final String URL = "https://openlibrary.org/works/";
    private static final Pattern WORK = Pattern.compile("OL[0-9]{1,13}W");
    private static final Pattern SNAPSHOT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final int MAX_ROWS = 2_000_000;
    private static final int MAX_LINE = 24_576;
    private static final int MAX_PAIRS = 12_000_000;
    private static final long MAX_CHARS = 512L * 1024 * 1024;
    private static final int MAX_TITLES = 12, MAX_AUTHORS = 16, MAX_NAME = 256;
    private static final int QUERY_PAIRS = 220; // 3 bound values per pair; below Android's old 999 limit.
    private static final int PAGE_SIZE = 200;
    private static OpenLibraryRatings instance;

    static synchronized OpenLibraryRatings get(Context context) {
        Context app = context.getApplicationContext();
        if (instance == null || instance.context != app) instance = new OpenLibraryRatings((android.app.Application) app);
        return instance;
    }

    private final android.app.Application context;

    private OpenLibraryRatings(android.app.Application context) {
        super(context, "open-library-ratings-v1.db", null, 1);
        this.context = context;
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE info (id INTEGER PRIMARY KEY CHECK (id = 1), snapshot TEXT NOT NULL,"
                + " token TEXT NOT NULL, works INTEGER NOT NULL)");
        createDataTables(db, "");
    }

    private static void createDataTables(SQLiteDatabase db, String prefix) {
        db.execSQL("CREATE TABLE " + prefix + "rating (work TEXT PRIMARY KEY, total INTEGER NOT NULL,"
                + " votes INTEGER NOT NULL) WITHOUT ROWID");
        db.execSQL("CREATE TABLE " + prefix + "match (title TEXT NOT NULL, author TEXT NOT NULL, work TEXT NOT NULL,"
                + " PRIMARY KEY(title, author, work)) WITHOUT ROWID");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unknown Open Library cache version");
    }

    static final class Snapshot {
        final String date, token;
        final long works;

        Snapshot(String date, String token, long works) {
            this.date = date;
            this.token = token;
            this.works = works;
        }
    }

    Snapshot current() {
        // No empty DB file is needed until someone imports a pack.
        if (!context.getDatabasePath("open-library-ratings-v1.db").isFile()) return null;
        return current(getReadableDatabase());
    }

    private static Snapshot current(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT snapshot, token, works FROM info WHERE id = 1", null)) {
            return cursor.moveToFirst() ? new Snapshot(cursor.getString(0), cursor.getString(1),
                    cursor.getLong(2)) : null;
        }
    }

    // A corrupt file, interrupted transfer or SQLite failure must not replace the previous snapshot.
    Snapshot install(InputStream input, LongConsumer progress) throws IOException {
        return install(input, progress, null, null, () -> true);
    }

    Snapshot installDownloaded(InputStream input, LongConsumer progress, String date, String digest,
                               BooleanSupplier allowed) throws IOException {
        return install(input, progress, date, digest, allowed);
    }

    private synchronized Snapshot install(InputStream input, LongConsumer progress, String expectedDate,
                                          String digest, BooleanSupplier allowed) throws IOException {
        if (input == null) throw invalid();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(input, 64 * 1024), StandardCharsets.UTF_8.newDecoder()), 64 * 1024)) {
            Lines lines = new Lines(reader);
            String first = lines.next();
            if (first == null) throw invalid();
            JSONObject header = new JSONObject(first);
            String date = header.optString("snapshot");
            if (header.optInt("booktorOpenLibraryRatings") != 1 || !SNAPSHOT.matcher(date).matches()) {
                throw invalid();
            }
            LocalDate.parse(date);
            if (expectedDate != null) {
                if (!expectedDate.equals(date)) throw invalid();
                Snapshot previous = current();
                if (previous != null && previous.date.compareTo(date) >= 0) return previous;
            }
            if (!allowed.getAsBoolean()) throw new InterruptedIOException();
            SQLiteDatabase db = getWritableDatabase();
            // Keep the live tables readable until the entire verified snapshot is ready.
            db.execSQL("CREATE TABLE IF NOT EXISTS import_progress (id INTEGER PRIMARY KEY, digest TEXT,"
                    + " processed INTEGER, chars INTEGER, pairs INTEGER, position INTEGER)");
            long rows = 0, characters = 0, pairs = 0;
            if (digest != null) {
                try (Cursor saved = db.rawQuery("SELECT processed, chars, pairs, position FROM import_progress"
                        + " WHERE id=1 AND digest=?", new String[]{digest})) {
                    if (saved.moveToFirst()) {
                        rows = saved.getLong(0);
                        characters = saved.getLong(1);
                        pairs = saved.getLong(2);
                        lines.skipTo(saved.getLong(3));
                        progress.accept(rows);
                    }
                }
            }
            db.beginTransactionNonExclusive();
            try {
                if (rows == 0) {
                    db.execSQL("DELETE FROM import_progress");
                    db.execSQL("DROP TABLE IF EXISTS incoming_rating");
                    db.execSQL("DROP TABLE IF EXISTS incoming_match");
                    createDataTables(db, "incoming_");
                }
                try (SQLiteStatement load = db.compileStatement("INSERT INTO incoming_rating VALUES (?, ?, ?)");
                     SQLiteStatement pair = db.compileStatement("INSERT OR IGNORE INTO incoming_match VALUES (?, ?, ?)")) {
                    String line;
                    while ((line = lines.next()) != null) {
                        TorrentRanges.checkInterrupted();
                        if ((rows & 4095) == 0 && !allowed.getAsBoolean()) throw new InterruptedIOException();
                        characters += line.length();
                        if (++rows > MAX_ROWS || characters > MAX_CHARS) throw invalid();
                        JSONArray row = new JSONArray(line);
                        if (row.length() != 5) throw invalid();
                        String id = row.getString(0);
                        long sum = row.getLong(1), votes = row.getLong(2);
                        if (!WORK.matcher(id).matches() || votes <= 0 || votes > 100_000_000L
                                || sum < votes || sum > votes * 5) throw invalid();
                        Set<String> titles = names(row.getJSONArray(3), MAX_TITLES, false);
                        Set<String> authors = names(row.getJSONArray(4), MAX_AUTHORS, true);
                        pairs += (long) titles.size() * authors.size();
                        if (pairs > MAX_PAIRS) throw invalid();
                        load.bindString(1, id);
                        load.bindLong(2, sum);
                        load.bindLong(3, votes);
                        load.executeInsert();
                        pair.bindString(3, id);
                        for (String title : titles) {
                            pair.bindString(1, title);
                            for (String author : authors) {
                                pair.bindString(2, author);
                                pair.executeInsert();
                            }
                        }
                        if (digest != null && rows % 8192 == 0) {
                            db.execSQL("INSERT OR REPLACE INTO import_progress VALUES (1, ?, ?, ?, ?, ?)",
                                    new Object[]{digest, rows, characters, pairs, lines.position});
                            db.setTransactionSuccessful();
                            db.endTransaction();
                            db.beginTransactionNonExclusive();
                        }
                        if ((rows & 4095) == 0) progress.accept(rows);
                    }
                }
                if (rows == 0) throw invalid();
                TorrentRanges.checkInterrupted();
                if (!allowed.getAsBoolean()) throw new InterruptedIOException();
                db.execSQL("DROP TABLE match");
                db.execSQL("DROP TABLE rating");
                db.execSQL("ALTER TABLE incoming_match RENAME TO match");
                db.execSQL("ALTER TABLE incoming_rating RENAME TO rating");
                db.execSQL("DELETE FROM import_progress");
                Snapshot snapshot = new Snapshot(date, UUID.randomUUID().toString(), rows);
                db.execSQL("INSERT OR REPLACE INTO info VALUES (1, ?, ?, ?)",
                        new Object[]{snapshot.date, snapshot.token, snapshot.works});
                db.setTransactionSuccessful();
                return snapshot;
            } finally {
                if (db.inTransaction()) db.endTransaction();
            }
        } catch (JSONException | IllegalStateException | android.database.SQLException
                 | DateTimeParseException | EOFException | ZipException | CharacterCodingException e) {
            throw invalid();
        }
    }

    // Bounded lines, with an exact decoded character offset including CR/LF for resumption.
    private static final class Lines {
        final BufferedReader reader;
        final char[] buffer = new char[16384];
        int start, end;
        long position;

        Lines(BufferedReader reader) { this.reader = reader; }

        void skipTo(long target) throws IOException {
            while (position < target) {
                TorrentRanges.checkInterrupted();
                if (start < end) {
                    int n = (int) Math.min(end - start, target - position);
                    start += n;
                    position += n;
                } else {
                    long n = reader.skip(Math.min(target - position, 65536));
                    if (n == 0) throw invalid();
                    position += n;
                }
            }
        }

        String next() throws IOException {
            if (end < 0) return null;
            StringBuilder value = new StringBuilder(160);
            while (true) {
                if (start == end) {
                    start = 0;
                    end = reader.read(buffer);
                    if (end < 0) return value.length() == 0 ? null : value.toString();
                }
                int from = start;
                while (start < end && buffer[start] != '\n') start++;
                value.append(buffer, from, start - from);
                position += start - from;
                if (value.length() > MAX_LINE) throw invalid();
                if (start < end) {
                    start++;
                    position++;
                    return value.toString();
                }
            }
        }
    }

    private static IOException invalid() {
        return new IOException(UiLanguage.text(R.string.ol_pack_invalid));
    }

    private static Set<String> names(JSONArray raw, int limit, boolean author) throws JSONException, IOException {
        if (raw.length() < 1 || raw.length() > limit) throw invalid();
        Set<String> result = new LinkedHashSet<>();
        for (int i = 0; i < raw.length(); i++) {
            String name = raw.getString(i);
            if (name.codePointCount(0, name.length()) > MAX_NAME) throw invalid();
            String normalized = author ? authorKey(name) : CatalogDb.normalize(name);
            if (!normalized.isEmpty()) result.add(normalized);
        }
        return result;
    }

    private static String authorKey(String name) {
        String key = CatalogDb.normalize(name);
        // INPX may use "surname first"; only reorder complete name tokens, never match just a surname.
        String[] tokens = key.split(" ");
        Arrays.sort(tokens);
        return String.join(" ", tokens);
    }

    private static final class Match {
        final String work;
        final long score, votes;

        Match(String work, long score, long votes) {
            this.work = work;
            this.score = score;
            this.votes = votes;
        }
    }

    // Look up a small public selection by indexed title, without scanning the entire catalog
    // or passing the selection off as a full downloadable snapshot.
    synchronized long applyStarter(CatalogDb catalog, String sourceKey) throws IOException {
        CatalogDb.OfflineRatingState state = catalog.offlineRatingState(sourceKey);
        if (state == null || current() != null || !state.snapshot.isEmpty()) return 0;
        try (InputStream input = context.getAssets().open("starter-ratings.jsonl")) {
            return applyStarter(catalog, sourceKey, state, input);
        }
    }

    long applyStarter(CatalogDb catalog, String sourceKey, CatalogDb.OfflineRatingState state,
                      InputStream input) throws IOException {
        Map<String, Map<String, Match>> titles = new LinkedHashMap<>();
        String token;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            token = "starter-" + new JSONArray(reader.readLine()).getString(0);
            String line;
            while ((line = reader.readLine()) != null) {
                JSONArray row = new JSONArray(line);
                String title = CatalogDb.normalize(row.getString(3));
                String author = authorKey(row.getString(4));
                titles.computeIfAbsent(title, ignored -> new LinkedHashMap<>()).put(author,
                        new Match(row.getString(0), row.getLong(1), row.getLong(2)));
            }
        } catch (JSONException invalid) {
            throw new IOException(invalid);
        }
        List<String> keys = new ArrayList<>(titles.keySet());
        List<CatalogDb.Rating> ratings = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (int i = 0; i < keys.size(); i += 100) {
            List<String> group = keys.subList(i, Math.min(i + 100, keys.size()));
            for (int offset = 0; ; offset += 200) {
                TorrentRanges.checkInterrupted();
                List<CatalogDb.RankedRow> rows = catalog.collectionTitleRows(sourceKey, group, 0, null, offset);
                for (CatalogDb.RankedRow row : rows) {
                    Inpx.Book book = row.book;
                    if (row.ratingScore != null || book.authors.size() != 1) continue;
                    Match match = titles.get(row.titleKey).get(authorKey(book.authors.get(0)));
                    if (match == null || BookRatings.blockedReason(book, null) != null) continue;
                    ratings.add(new CatalogDb.Rating(book.archive, book.file, 2.0 * match.score / match.votes,
                            match.votes, PROVIDER, URL + match.work, now));
                }
                if (rows.size() < 200) break;
            }
        }
        int count = catalog.saveOfflineRatings(sourceKey, state.revision, ratings);
        if (count < 0) return 0;
        catalog.finishOfflineRatings(sourceKey, state.revision, token);
        return count;
    }

    static final class Projection {
        final long matched;
        final boolean completed;
        Projection(long matched, boolean completed) {
            this.matched = matched;
            this.completed = completed;
        }
    }

    // Per-app singleton lock serializes the offline projection and pack installation. This work never calls a provider.
    synchronized Projection applyTo(CatalogDb catalog, String sourceKey, BooleanSupplier allowed,
                                      LongConsumer progress) throws IOException {
        Snapshot snapshot = current();
        CatalogDb.OfflineRatingState state = catalog.offlineRatingState(sourceKey);
        if (snapshot == null || state == null || snapshot.token.equals(state.snapshot)) {
            return new Projection(0, true);
        }
        SQLiteDatabase db = getReadableDatabase();
        // A catalog rebuild resets ol_snapshot. A different pack has a different token.
        String prefix = "scan:" + snapshot.token + ":";
        String after = null;
        long seen = 0, written = 0;
        if (state.snapshot.startsWith(prefix)) {
            int split = state.snapshot.indexOf(':', prefix.length());
            seen = Long.parseLong(state.snapshot.substring(prefix.length(), split));
            after = state.snapshot.substring(split + 1);
        }
        long now = Math.max(1, System.currentTimeMillis());
        BookDetailsStore details = BookDetailsStore.get(context);
        int chunks = 0;
        while (allowed.getAsBoolean()) {
            TorrentRanges.checkInterrupted();
            Map<String, Long> titles = catalog.ratingTitles(sourceKey, after);
            if (titles.isEmpty()) {
                return new Projection(written, catalog.finishOfflineRatings(sourceKey, state.revision, snapshot.token));
            }
            String[] keys = titles.keySet().toArray(new String[0]);
            String placeholders = String.join(",", java.util.Collections.nCopies(keys.length, "?"));
            List<String> possible = new ArrayList<>();
            try (Cursor hits = db.rawQuery("SELECT DISTINCT title FROM match WHERE title IN (" + placeholders + ")", keys)) {
                while (hits.moveToNext()) possible.add(hits.getString(0));
            }
            for (int i = 0; i < possible.size(); i += 100) {
                List<String> group = possible.subList(i, Math.min(i + 100, possible.size()));
                for (int offset = 0; ; offset += PAGE_SIZE) {
                    TorrentRanges.checkInterrupted();
                    if (!allowed.getAsBoolean()) return new Projection(written, false);
                    List<CatalogDb.RankedRow> page = catalog.collectionTitleRows(sourceKey, group, 0, null, offset);
                    List<Match> matches = match(db, page);
                    List<CatalogDb.Rating> scores = new ArrayList<>();
                    for (int n = 0; n < page.size(); n++) {
                        Inpx.Book book = page.get(n).book;
                        Match result = matches.get(n);
                        if (result == null || BookRatings.blockedReason(book, details.isbn(sourceKey, book)) != null) continue;
                        scores.add(new CatalogDb.Rating(book.archive, book.file, 2.0 * result.score / result.votes,
                                result.votes, PROVIDER, URL + result.work, now));
                    }
                    int applied = catalog.saveOfflineRatings(sourceKey, state.revision, scores);
                    if (applied < 0) return new Projection(written, false);
                    written += applied;
                    if (page.size() < PAGE_SIZE) break;
                }
            }
            after = keys[keys.length - 1];
            for (long count : titles.values()) seen += count;
            // Keep the checkpoint behind committed scores. Interrupted pages are safe to replay.
            if (chunks++ % 10 == 0 && !catalog.finishOfflineRatings(sourceKey, state.revision, prefix + seen + ":" + after)) {
                return new Projection(written, false);
            }
            progress.accept(seen);
        }
        return new Projection(written, false);
    }

    private static List<Match> match(SQLiteDatabase db, List<CatalogDb.RankedRow> page) {
        ArrayList<Match> found = new ArrayList<>(java.util.Collections.nCopies(page.size(), null));
        Set<Integer> ambiguous = new HashSet<>();
        ArrayList<String> args = new ArrayList<>(QUERY_PAIRS * 3);
        for (int index = 0; index < page.size(); index++) {
            Inpx.Book book = page.get(index).book;
            if (book.title.length() > MAX_NAME * 2) continue;
            String title = page.get(index).titleKey;
            if (title.isEmpty()) continue;
            Set<String> keys = new LinkedHashSet<>();
            for (String name : book.authors) {
                if (name.length() > MAX_NAME * 2) continue;
                String key = authorKey(name);
                if (!key.isEmpty()) keys.add(key);
                if (keys.size() >= MAX_AUTHORS) break;
            }
            for (String author : keys) {
                args.add(Integer.toString(index));
                args.add(title);
                args.add(author);
                if (args.size() == QUERY_PAIRS * 3) matches(db, args, found, ambiguous);
            }
        }
        matches(db, args, found, ambiguous);
        return found;
    }

    private static void matches(SQLiteDatabase db, List<String> args, List<Match> found, Set<Integer> ambiguous) {
        if (args.isEmpty()) return;
        StringBuilder sql = new StringBuilder("WITH q(i,t,a) AS (VALUES ");
        for (int i = 0; i < args.size(); i += 3) sql.append(i == 0 ? "(?,?,?)" : ",(?,?,?)");
        sql.append(") SELECT q.i,m.work,r.total,r.votes FROM q CROSS JOIN match m"
                + " CROSS JOIN rating r WHERE m.title=q.t AND m.author=q.a AND r.work=m.work");
        try (Cursor cursor = db.rawQuery(sql.toString(), args.toArray(new String[0]))) {
            while (cursor.moveToNext()) {
                int index = cursor.getInt(0);
                if (ambiguous.contains(index)) continue;
                String id = cursor.getString(1);
                Match old = found.get(index);
                if (old == null) {
                    found.set(index, new Match(id, cursor.getLong(2), cursor.getLong(3)));
                } else if (!id.equals(old.work)) {
                    found.set(index, null);
                    ambiguous.add(index);
                }
            }
        } finally {
            args.clear();
        }
    }
}
