package ru.knigotor;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** UI-thread paging state. A reset invalidates both queued reads and pending UI deliveries. */
final class CatalogPager {
    private static final int PAGE_SIZE = 60;
    private final Executor reads;
    private final Executor ui;
    private CatalogSearch.Pages pages;
    private volatile int generation;
    private boolean loading;
    private boolean more;

    CatalogPager(Executor reads, Executor ui) {
        this.reads = reads;
        this.ui = ui;
    }

    int generation() { return generation; }
    boolean hasMore() { return more; }

    void reset(boolean available) {
        generation++;
        if (pages != null) pages.cancel();
        pages = null;
        loading = false;
        more = available;
    }

    void next(Supplier<CatalogSearch.Pages> create, Consumer<List<CatalogSearch.Hit>> success,
              Consumer<RuntimeException> failure) {
        if (loading || !more) return;
        if (pages == null) pages = create.get();
        CatalogSearch.Pages current = pages;
        int request = generation;
        loading = true;
        reads.execute(() -> {
            if (request != generation) return;
            List<CatalogSearch.Hit> hits;
            boolean remaining;
            try {
                hits = current.next(PAGE_SIZE);
                remaining = current.hasMore();
            } catch (RuntimeException error) {
                deliver(request, false, () -> failure.accept(error));
                return;
            }
            deliver(request, remaining, () -> success.accept(hits));
        });
    }

    private void deliver(int request, boolean remaining, Runnable result) {
        ui.execute(() -> {
            if (request != generation) return;
            loading = false;
            more = remaining;
            result.run();
        });
    }
}
