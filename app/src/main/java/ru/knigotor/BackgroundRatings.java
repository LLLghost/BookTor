package ru.knigotor;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import ru.knigotor.core.Inpx;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class BackgroundRatings {
    static final int PERIODIC_JOB_ID = 0x52415445;
    static final int IMMEDIATE_JOB_ID = 0x52415446;
    static final int CONTINUE_JOB_ID = 0x52415447;
    static final int BATCH_SIZE = 24;
    private static final int PRIORITY_LIMIT = 4;
    private static final long INTERVAL = TimeUnit.MINUTES.toMillis(15);
    private static final long EXHAUSTED_RECHECK = TimeUnit.DAYS.toMillis(1);
    private static final String TAG = "BackgroundRatings";
    private static final String LAST_SOURCE = "last-source";
    private static final CopyOnWriteArraySet<Runnable> listeners = new CopyOnWriteArraySet<>();
    private static volatile Priority priority;

    private BackgroundRatings() {}

    static final class Settings {
        final boolean enabled;
        final boolean wifiOnly;
        final boolean requiresCharging;

        Settings(boolean enabled, boolean wifiOnly, boolean requiresCharging) {
            this.enabled = enabled;
            this.wifiOnly = wifiOnly;
            this.requiresCharging = requiresCharging;
        }

        boolean sameAs(Settings other) {
            return enabled == other.enabled && wifiOnly == other.wifiOnly
                    && requiresCharging == other.requiresCharging;
        }
    }

    static Settings settings(Context context) {
        SharedPreferences values = preferences(context);
        return new Settings(values.getBoolean("enabled", true), values.getBoolean("wifi-only", true),
                values.getBoolean("requires-charging", false));
    }

    static synchronized void configure(Context context, boolean enabled, boolean wifiOnly, boolean requiresCharging) {
        Settings updated = new Settings(enabled, wifiOnly, requiresCharging);
        boolean changed = !updated.sameAs(settings(context));
        preferences(context).edit().putBoolean("enabled", enabled).putBoolean("wifi-only", wifiOnly)
                .putBoolean("requires-charging", requiresCharging).apply();
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        if (changed || !enabled) {
            scheduler.cancel(PERIODIC_JOB_ID);
            scheduler.cancel(IMMEDIATE_JOB_ID);
            scheduler.cancel(CONTINUE_JOB_ID);
        }
        if (!enabled) return;
        ensureScheduled(context, scheduler, updated);
        if (changed) schedule(scheduler, job(context, IMMEDIATE_JOB_ID, updated));
    }

    static synchronized void reconcile(Context context) {
        Settings current = settings(context);
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null || !current.enabled) return;
        ensureScheduled(context, scheduler, current);
        resume(context, 0);
    }

    static synchronized void resume(Context context, int completed) {
        Settings current = settings(context);
        if (!current.enabled) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        int next = completed == IMMEDIATE_JOB_ID ? CONTINUE_JOB_ID : IMMEDIATE_JOB_ID;
        if (scheduler == null || scheduler.getPendingJob(next) != null) return;
        if (completed != CONTINUE_JOB_ID && scheduler.getPendingJob(CONTINUE_JOB_ID) != null) return;
        schedule(scheduler, job(context, next, current));
    }

    static void indexed(Context context, String key) {
        preferences(context).edit().remove("sweep." + key).remove("position." + key).apply();
        reconcile(context);
        RatingsPackJobService.catalogChanged(context);
    }

    private static void ensureScheduled(Context context, JobScheduler scheduler, Settings current) {
        if (scheduler.getPendingJob(PERIODIC_JOB_ID) == null) {
            schedule(scheduler, job(context, PERIODIC_JOB_ID, current));
        }
    }

    private static JobInfo job(Context context, int id, Settings current) {
        JobInfo.Builder builder = new JobInfo.Builder(id, new ComponentName(context, RatingsJobService.class))
                .setPersisted(true)
                .setRequiresCharging(current.requiresCharging);
        if (current.wifiOnly && Build.VERSION.SDK_INT >= 28) {
            builder.setRequiredNetwork(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
        } else {
            // Android 8 cannot constrain a job to Wi-Fi. The service still checks its connection.
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        }
        if (id == PERIODIC_JOB_ID) builder.setPeriodic(INTERVAL);
        else builder.setMinimumLatency(5000);
        return builder.build();
    }

    private static void schedule(JobScheduler scheduler, JobInfo job) {
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            Log.w(TAG, "Android did not schedule rating updates");
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("ratings-background", Context.MODE_PRIVATE);
    }

    static void prioritize(Context context, CatalogSearch.Query query, String scopedSourceKey) {
        priority = query == null ? null : new Priority(query, scopedSourceKey);
    }

    static void addListener(Runnable listener) {
        listeners.add(listener);
    }

    static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    static void scoresChanged() {
        if (listeners.isEmpty()) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            for (Runnable listener : listeners) listener.run();
        });
    }

    // Work in bounded windows. Android may interrupt a job at any point.
    static boolean runBatch(Context context, RatingsProvider.Connection connection, BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) return false;
        List<CatalogSearch.Source> sources = indexedSources(context);
        if (sources.isEmpty()) return false;
        long deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(4);
        SharedPreferences progress = preferences(context);
        // Leave part of each window for titles without a usable author bibliography.
        long until = android.os.SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(110);
        boolean moreAuthors = FantlabBibliographies.run(sources,
                context.getSharedPreferences("ratings-bibliographies", Context.MODE_PRIVATE),
                author -> RatingsProvider.bibliography(author, connection),
                () -> allowed.getAsBoolean() && android.os.SystemClock.elapsedRealtime() < until, 32);
        try (RatingQueue queue = new RatingQueue(BookDetailsStore.get(context), connection)) {
            for (int window = 0; window < 8 && allowed.getAsBoolean(); window++) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) return true;
                boolean more = runWindow(sources, progress, window == 0 ? priority : null, queue,
                        () -> allowed.getAsBoolean() && android.os.SystemClock.elapsedRealtime() < deadline);
                if (!more) return moreAuthors && allowed.getAsBoolean();
            }
            return allowed.getAsBoolean();
        }
    }

    static List<CatalogSearch.Source> indexedSources(Context context) {
        Map<String, CatalogSearch.Source> indexed = new LinkedHashMap<>();
        for (SourceRegistry.Source source : SourceRegistry.get(context).all()) {
            if (source.opds() || Thread.currentThread().isInterrupted()) continue;
            String key = CatalogStores.indexedKey(context, source);
            if (key == null || indexed.containsKey(key)) continue;
            try {
                CatalogDb catalog = CatalogStores.open(context, key);
                if (catalog.count(key) > 0) indexed.put(key, new CatalogSearch.Source(source.id, key, catalog));
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not read rating source", error);
            }
        }
        return new ArrayList<>(indexed.values());
    }

    static final class Priority {
        final CatalogSearch.Query query;
        final String scope;

        Priority(CatalogSearch.Query query, String scope) {
            this.query = query;
            this.scope = scope;
        }
    }

    private static final class Target {
        final CatalogSearch.Source source;
        final Inpx.Book book;
        final long rowId;

        Target(CatalogSearch.Source source, Inpx.Book book, long rowId) {
            this.source = source;
            this.book = book;
            this.rowId = rowId;
        }

        String key() {
            return source.sourceKey + '\0' + CatalogDb.ratingKey(book);
        }
    }

    private static List<Target> targets(List<CatalogSearch.Source> sources, SharedPreferences progress,
                                        Priority focus, BooleanSupplier allowed) {
        Map<String, Target> selected = new LinkedHashMap<>();
        String last = progress.getString(LAST_SOURCE, "");
        int start = 0;
        for (int i = 0; i < sources.size(); i++) {
            if (sources.get(i).sourceKey.equals(last)) start = (i + 1) % sources.size();
        }
        List<List<Target>> pages = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            if (!allowed.getAsBoolean()) return Collections.emptyList();
            CatalogSearch.Source source = sources.get((start + i) % sources.size());
            String key = source.sourceKey;
            CatalogDb db = source.database;
            if (focus != null && (focus.scope == null || focus.scope.equals(key)) && selected.size() < PRIORITY_LIMIT) {
                CatalogSearch.Query q = focus.query;
                for (Inpx.Book book : db.unrated(key, q.text, q.author, q.language, q.genre, q.excluded,
                        q.media, PRIORITY_LIMIT - selected.size())) {
                    Target target = new Target(source, book, 0);
                    selected.put(target.key(), target);
                }
            }
            if (progress.getLong("sweep." + key, 0) > System.currentTimeMillis()) continue;
            long position = progress.getLong("position." + key, 0);
            List<CatalogDb.RankedRow> rows = db.ratingCandidates(key, position, BATCH_SIZE);
            if (rows.isEmpty() && position != 0) {
                progress.edit().remove("position." + key).apply();
                rows = db.ratingCandidates(key, 0, BATCH_SIZE);
            }
            if (rows.isEmpty()) {
                progress.edit().putLong("sweep." + key, System.currentTimeMillis() + EXHAUSTED_RECHECK).apply();
                continue;
            }
            List<Target> page = new ArrayList<>();
            for (CatalogDb.RankedRow row : rows) page.add(new Target(source, row.book, row.rowId));
            pages.add(page);
        }
        // Round-robin across all sources, even when a search or a language filter is active.
        for (int row = 0; row < BATCH_SIZE && selected.size() < BATCH_SIZE; row++) {
            for (List<Target> page : pages) {
                if (row >= page.size() || selected.size() >= BATCH_SIZE) continue;
                Target target = page.get(row);
                selected.putIfAbsent(target.key(), target);
            }
        }
        return new ArrayList<>(selected.values());
    }

    static boolean runWindow(List<CatalogSearch.Source> sources, SharedPreferences progress, Priority focus,
                             CatalogRatingBatch.Lookup lookup, BooleanSupplier allowed) {
        List<Target> books = targets(sources, progress, focus, allowed);
        int failed = 0;
        boolean changed = false;
        try {
            for (int i = 0; i < books.size(); i++) {
                if (!allowed.getAsBoolean()) return true;
                Target current = books.get(i);
                String key = current.source.sourceKey;
                Inpx.Book book = current.book;
                CatalogDb db = current.source.database;
                lookup.prepare(key, book);
                if (i + 1 < books.size()) {
                    Target next = books.get(i + 1);
                    lookup.prepare(next.source.sourceKey, next.book);
                }
                try {
                    CatalogDb.Rating result = lookup.fetch(key, book);
                    if (!allowed.getAsBoolean()) return true;
                    CatalogDb.Rating old = db.rating(key, book);
                    // A concurrent pack import or card request may already have supplied a score.
                    if (old == null || old.score == null || (result.score != null && old.checkedAt < result.checkedAt
                            && System.currentTimeMillis() - old.checkedAt >= TimeUnit.DAYS.toMillis(30))) {
                        if (db.saveRating(key, result) > 0 && result.score != null) changed = true;
                    }
                    failed = 0;
                } catch (IOException unavailable) {
                    // A failed request is still eligible on the next sweep. Back off during outages.
                    if (!allowed.getAsBoolean()) return true;
                    if (++failed >= 3) return false;
                }
                if (current.rowId > 0) {
                    progress.edit().putLong("position." + key, current.rowId).putString(LAST_SOURCE, key).apply();
                }
            }
            return books.size() == BATCH_SIZE;
        } finally {
            if (changed) scoresChanged();
        }
    }
}
