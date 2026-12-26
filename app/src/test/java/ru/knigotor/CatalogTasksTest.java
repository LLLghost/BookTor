package ru.knigotor;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CatalogTasksTest {
    @Test public void resetDropsPendingResultsAndPreventsDuplicateReads() {
        ArrayDeque<Runnable> reads = new ArrayDeque<>();
        ArrayDeque<Runnable> ui = new ArrayDeque<>();
        CatalogPager pager = new CatalogPager(reads::add, ui::add);
        Supplier<CatalogSearch.Pages> pages = () -> new CatalogSearch.Pages(Collections.emptyList(),
                new CatalogSearch.Query("", "", "", "", null, CatalogDb.ORDER_DEFAULT, 0));
        pager.reset(true);
        AtomicInteger deliveries = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            pager.next(pages, hits -> deliveries.incrementAndGet(), error -> fail(error.toString()));
        }
        assertEquals(1, reads.size());
        reads.remove().run();
        pager.reset(true);
        ui.remove().run();
        assertEquals(0, deliveries.get());
        assertTrue(pager.hasMore());
        pager.next(pages, hits -> deliveries.incrementAndGet(), error -> fail(error.toString()));
        reads.remove().run();
        ui.remove().run();
        assertEquals(1, deliveries.get());
        assertFalse(pager.hasMore());
    }

    @Test public void stopsBeforeWritingBeyondFb2Limit() throws IOException {
        AtomicInteger written = new AtomicInteger();
        OutputStream sink = new OutputStream() {
            @Override public void write(int value) { written.incrementAndGet(); }
            @Override public void write(byte[] bytes, int offset, int length) { written.addAndGet(length); }
        };
        BookTransfers.BoundedOutput output = new BookTransfers.BoundedOutput(sink);
        byte[] chunk = new byte[65536];
        for (long size = 0; size < BookTransfers.MAX_FB2_BYTES; size += chunk.length) output.write(chunk);
        assertThrows(IOException.class, () -> output.write(1));
        assertEquals(BookTransfers.MAX_FB2_BYTES, written.get());
    }
}
