package ru.knigotor.core;

import com.frostwire.jlibtorrent.SessionManager;
import com.frostwire.jlibtorrent.SessionParams;
import com.frostwire.jlibtorrent.SettingsPack;
import com.frostwire.jlibtorrent.swig.settings_pack;

import java.io.InterruptedIOException;

/** Serialize native lifecycle calls across downloads, previews and magnet resolution.
 * No monitor is held during peer discovery or piece transfers. */
final class TorrentSessions {
    private TorrentSessions() {}

    static synchronized void start(SessionManager manager, SettingsPack settings) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        settings.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false);
        settings.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false);
        settings.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true);
        settings.setInteger(settings_pack.int_types.stop_tracker_timeout.swigValue(), 2);
        SessionParams params = new SessionParams(settings);
        try {
            params.setPosixDiskIO();
            manager.start(params);
        } finally {
            params.swig().delete();
        }
    }

    static synchronized void stop(SessionManager manager) {
        boolean interrupted = Thread.interrupted();
        try {
            manager.stop();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
