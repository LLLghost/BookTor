package ru.knigotor;

import android.app.job.JobScheduler;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.NetworkCapabilities;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ru.knigotor.core.Inpx;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class BackgroundRatingsTest {
    private static Inpx.Book book(int i) {
        return new Inpx.Book("Путь " + i, "Мира Лунная", "", "sf", "ru", "lib.zip", i + ".fb2", 900);
    }

    private static CatalogDb.Rating rating(Inpx.Book book) {
        return new CatalogDb.Rating(book.archive, book.file, 8.0, 3, "Fixture", "", System.currentTimeMillis());
    }

    @Test public void defaultsToWifiAndRespectsExplicitOptOutAfterIndexing() {
        Context app = RuntimeEnvironment.getApplication();
        JobScheduler jobs = app.getSystemService(JobScheduler.class);
        BackgroundRatings.reconcile(app);
        assertTrue(BackgroundRatings.settings(app).enabled);
        assertTrue(jobs.getPendingJob(BackgroundRatings.IMMEDIATE_JOB_ID).getRequiredNetwork()
                .hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
        assertTrue(jobs.getPendingJob(BackgroundRatings.PERIODIC_JOB_ID).isPeriodic());
        BackgroundRatings.resume(app, BackgroundRatings.IMMEDIATE_JOB_ID);
        assertNotNull(jobs.getPendingJob(BackgroundRatings.CONTINUE_JOB_ID));
        BackgroundRatings.configure(app, false, false, false);
        BackgroundRatings.indexed(app, "catalog");
        assertNull(jobs.getPendingJob(BackgroundRatings.IMMEDIATE_JOB_ID));
        assertNull(jobs.getPendingJob(BackgroundRatings.CONTINUE_JOB_ID));
        assertNull(jobs.getPendingJob(BackgroundRatings.PERIODIC_JOB_ID));
        assertNotNull(jobs.getPendingJob(RatingsPackJobService.LOCAL));
    }

    @Test public void checksBothSourcesAcrossWindowsAndDoesNotRepeatCompletedBooks() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        SharedPreferences progress = app.getSharedPreferences("window", Context.MODE_PRIVATE);
        try (CatalogDb left = new CatalogDb(app, null); CatalogDb right = new CatalogDb(app, null)) {
            List<Inpx.Book> books = new ArrayList<>();
            for (int i = 0; i < 50; i++) books.add(book(i));
            left.replaceDirect("left", books.subList(0, 25));
            right.replaceDirect("right", books.subList(25, 50));
            List<CatalogSearch.Source> sources = Arrays.asList(new CatalogSearch.Source("left", left),
                    new CatalogSearch.Source("right", right));
            AtomicInteger calls = new AtomicInteger();
            CatalogRatingBatch.Lookup lookup = (key, book) -> {
                calls.incrementAndGet();
                return rating(book);
            };
            BackgroundRatings.Priority focus = new BackgroundRatings.Priority(
                    new CatalogSearch.Query("", "", "en", "", null, CatalogDb.ORDER_DEFAULT, 0), "left");
            assertTrue(BackgroundRatings.runWindow(sources, progress, focus, lookup, () -> true));
            assertEquals(12, left.ratedCount("left"));
            assertEquals(12, right.ratedCount("right"));
            assertTrue(BackgroundRatings.runWindow(sources, progress, null, lookup, () -> true));
            assertFalse(BackgroundRatings.runWindow(sources, progress, null, lookup, () -> true));
            assertFalse(BackgroundRatings.runWindow(sources, progress, null, lookup, () -> true));
            assertEquals(50, calls.get());
            assertEquals(25, right.ratedCount("right"));
            assertEquals(25, left.ratedCount("left"));
        }
    }

    @Test public void fallbackRunsAlongsideNextPrimaryAndSkipsSuccessfulWorks() throws Exception {
        Inpx.Book first = book(1), next = book(2);
        CountDownLatch secondPrimary = new CountDownLatch(1);
        CountDownLatch firstFallback = new CountDownLatch(1);
        AtomicInteger fallbackCalls = new AtomicInteger();
        try (RatingQueue queue = new RatingQueue((key, book, stage) -> {
            try {
                if (stage == RatingsProvider.Stage.FANTLAB) {
                    if (book == first) return null;
                    secondPrimary.countDown();
                    if (!firstFallback.await(3, TimeUnit.SECONDS)) throw new IOException("Fallback blocked");
                } else {
                    fallbackCalls.incrementAndGet();
                    firstFallback.countDown();
                    if (!secondPrimary.await(3, TimeUnit.SECONDS)) throw new IOException("Primary blocked");
                }
            } catch (InterruptedException stopped) {
                throw new IOException(stopped);
            }
            return rating(book);
        }, (key, book) -> null)) {
            queue.prepare("a", first);
            queue.prepare("b", next);
            assertEquals(first.file, queue.fetch("a", first).file);
            assertEquals(next.file, queue.fetch("b", next).file);
            Inpx.Book duplicate = new Inpx.Book(first.title, first.author, "", "sf", "ru", "other.zip", "9.fb2", 900);
            queue.prepare("c", duplicate);
            assertEquals("9.fb2", queue.fetch("c", duplicate).file);
            assertEquals(1, fallbackCalls.get());
        }
    }
}
