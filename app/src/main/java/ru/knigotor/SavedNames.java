package ru.knigotor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SavedNames {
    private static final Pattern SUFFIX = Pattern.compile(" \\([0-9]+\\)$");

    private SavedNames() {}

    static String read(ContentResolver resolver, Uri uri, String fallback) {
        try (Cursor row = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (row != null && row.moveToFirst()) {
                String actual = row.getString(0);
                if (actual != null && !actual.trim().isEmpty()) return actual;
            }
        } catch (RuntimeException unavailable) {
            // A write-only document provider may not grant access to metadata.
        }
        return fallback;
    }

    static String withExtensionLast(String requested, String actual) {
        int dot = requested.lastIndexOf('.');
        if (dot <= 0 || !actual.startsWith(requested)) return actual;
        Matcher suffix = SUFFIX.matcher(actual.substring(requested.length()));
        if (!suffix.matches()) return actual;
        return requested.substring(0, dot) + suffix.group() + requested.substring(dot);
    }

    // Some Android providers treat FB2 as a generic file and append " (1)" after the extension.
    static void adjustPending(ContentResolver resolver, Uri uri, String requested) {
        String actual = read(resolver, uri, requested);
        String adjusted = withExtensionLast(requested, actual);
        if (actual.equals(adjusted)) return;
        ContentValues values = new ContentValues();
        values.put(OpenableColumns.DISPLAY_NAME, adjusted);
        try {
            resolver.update(uri, values, null, null);
        } catch (RuntimeException unavailable) {
            // The provider owns collision handling. Always read the final name after publication.
        }
    }
}
