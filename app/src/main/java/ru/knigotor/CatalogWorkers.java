package ru.knigotor;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Activity-scoped queues. Keep network waits separate from local catalog reads. */
final class CatalogWorkers implements AutoCloseable {
    final ExecutorService operations = Executors.newSingleThreadExecutor();
    final ExecutorService searches = Executors.newSingleThreadExecutor();
    final ExecutorService details = Executors.newFixedThreadPool(2);
    final ExecutorService annotations = Executors.newFixedThreadPool(2);
    final ExecutorService ratingRequests = Executors.newFixedThreadPool(2);
    final ExecutorService offlineRatingRequests = Executors.newSingleThreadExecutor();
    final ExecutorService onlineDiscoveryRequests = Executors.newSingleThreadExecutor();

    @Override public void close() {
        // Intake operations must run their finally blocks to release the index queue.
        operations.shutdown();
        searches.shutdownNow();
        details.shutdownNow();
        annotations.shutdownNow();
        ratingRequests.shutdownNow();
        offlineRatingRequests.shutdownNow();
        onlineDiscoveryRequests.shutdownNow();
    }
}
