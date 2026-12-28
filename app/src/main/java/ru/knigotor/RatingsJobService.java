package ru.knigotor;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

public final class RatingsJobService extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<JobParameters, Future<?>> active = new HashMap<>();

    @Override
    public boolean onStartJob(JobParameters parameters) {
        BackgroundRatings.Settings settings = BackgroundRatings.settings(this);
        if (!settings.enabled || !active.isEmpty()) return false;
        Future<?> task = worker.submit(() -> {
            boolean more = false;
            try {
                more = checkRatings(parameters, settings);
            } catch (RuntimeException error) {
                Log.w("RatingsJobService", "Could not run rating check", error);
            } finally {
                boolean resume = more;
                main.post(() -> {
                    if (active.remove(parameters) == null) return;
                    jobFinished(parameters, false);
                    if (resume) BackgroundRatings.resume(this, parameters.getJobId());
                });
            }
        });
        active.put(parameters, task);
        return true;
    }

    private boolean checkRatings(JobParameters parameters, BackgroundRatings.Settings settings) {
        ConnectivityManager connections = getSystemService(ConnectivityManager.class);
        if (connections == null) return false;
        Network activeNetwork = connections.getActiveNetwork();
        if (activeNetwork == null) return false;
        NetworkCapabilities activeCapabilities = connections.getNetworkCapabilities(activeNetwork);
        Network matched = Build.VERSION.SDK_INT >= 28 ? parameters.getNetwork() : null;
        Network network = settings.wifiOnly && matched != null && activeCapabilities != null
                && !activeCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? matched : activeNetwork;
        BooleanSupplier allowed = () -> {
            if (Thread.currentThread().isInterrupted() || !settings.sameAs(BackgroundRatings.settings(this))) {
                return false;
            }
            NetworkCapabilities capabilities = connections.getNetworkCapabilities(network);
            if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    || (settings.wifiOnly && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))) {
                return false;
            }
            Network current = connections.getActiveNetwork();
            if (current == null) return false;
            if (!network.equals(current)) {
                NetworkCapabilities route = connections.getNetworkCapabilities(current);
                if (!settings.wifiOnly || route == null || route.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return false;
                }
            }
            if (!settings.requiresCharging) return true;
            BatteryManager battery = getSystemService(BatteryManager.class);
            return battery != null && battery.isCharging();
        };
        return BackgroundRatings.runBatch(this, url -> {
            if (!allowed.getAsBoolean()) throw new InterruptedIOException("Rating job constraints changed");
            return network.openConnection(url);
        }, allowed);
    }

    @Override
    public boolean onStopJob(JobParameters parameters) {
        Future<?> task = active.remove(parameters);
        if (task != null) task.cancel(true);
        // Android repeats periodic work. Retry interrupted one-off windows from their checkpoints.
        return task != null && parameters.getJobId() != BackgroundRatings.PERIODIC_JOB_ID
                && BackgroundRatings.settings(this).enabled;
    }

    @Override
    public void onDestroy() {
        for (Future<?> task : active.values()) task.cancel(true);
        active.clear();
        worker.shutdownNow();
        super.onDestroy();
    }
}
