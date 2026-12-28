package ru.knigotor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.provider.MediaStore;

import java.util.HashSet;
import java.util.Set;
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

    static String normalized(String name) {
        Matcher suffix = SUFFIX.matcher(name);
        if (!suffix.find()) return name;
        String base = name.substring(0, suffix.start());
        return BookMedia.extension(base).isEmpty() ? name : withExtensionLast(base, name);
    }

    static String unique(String name, Set<String> existing) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0) dot = name.length();
        String base = name.substring(0, dot);
        String extension = name.substring(dot);
        // Scoped storage may expose only our copies, not the original from another app.
        Pattern copy = Pattern.compile(Pattern.quote(base) + " \\(([0-9]{1,9})\\)" + Pattern.quote(extension));
        int last = existing.contains(name) ? 0 : -1;
        for (String file : existing) {
            Matcher match = copy.matcher(file);
            if (match.matches()) last = Math.max(last, Integer.parseInt(match.group(1)));
        }
        return last < 0 ? name : base + " (" + (last + 1) + ")" + extension;
    }

    // Some providers choose a collision suffix only when IS_PENDING is cleared.
    // Pick a readable name first. MediaStore remains responsible for concurrent writes.
    @android.annotation.TargetApi(29)
    static String prepare(ContentResolver resolver, Uri collection, ContentValues values, String name) {
        String directory = values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) + "/";
        String requested = available(resolver, collection, directory, name);
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, requested);
        return requested;
    }

    @android.annotation.TargetApi(29)
    private static String available(ContentResolver resolver, Uri collection, String directory, String name) {
        int dot = name.lastIndexOf('.');
        String prefix = dot > 0 ? name.substring(0, dot) : name;
        Set<String> existing = new HashSet<>();
        try (Cursor rows = resolver.query(collection, new String[]{OpenableColumns.DISPLAY_NAME},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + OpenableColumns.DISPLAY_NAME + " LIKE ?",
                new String[]{directory, prefix + "%"}, null)) {
            while (rows != null && rows.moveToNext()) {
                String actual = rows.getString(0);
                if (actual != null) existing.add(normalized(actual));
            }
        } catch (RuntimeException unavailable) {
            return name;
        }
        return unique(name, existing);
    }

    static String withExtensionLast(String requested, String actual) {
        int dot = requested.lastIndexOf('.');
        if (dot <= 0 || !actual.startsWith(requested)) return actual;
        Matcher suffix = SUFFIX.matcher(actual.substring(requested.length()));
        if (!suffix.matches()) return actual;
        return requested.substring(0, dot) + suffix.group() + requested.substring(dot);
    }

    // Some Android providers treat FB2 as a generic file and append " (1)" after the extension.
    static void adjustSuffix(ContentResolver resolver, Uri uri, String requested) {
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
