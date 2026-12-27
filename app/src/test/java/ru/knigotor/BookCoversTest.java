package ru.knigotor;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import ru.knigotor.core.Inpx;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BookCoversTest {
    @Test public void cardAndPreviewsReuseAnIsbnCoverOfflineWithoutMixingStandaloneAndCollection() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        BookCovers.setEnabled(context, false);
        BookCovers covers = BookCovers.get(context);
        String isbn = "9785041052386";
        StringBuilder key = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(("isbn\n" + isbn).getBytes(StandardCharsets.UTF_8)))
            key.append(String.format("%02x", b & 255));
        File directory = new File(context.getCacheDir(), "book-covers-v1");
        directory.mkdirs();
        try (FileOutputStream stream = new FileOutputStream(new File(directory, key + ".cover"))) {
            assertTrue(Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, stream));
        }

        CompletableFuture<Bitmap> card = new CompletableFuture<>();
        covers.loadBook(book("Отказ всех систем [сборник litres]"), isbn, null, card::complete);
        Bitmap art = await(card);
        assertNotNull(art);
        CompletableFuture<Bitmap> row = new CompletableFuture<>();
        covers.discovery().load(book("Отказ всех систем[сборник][All Systems Red][Artificial Condition]"), row::complete);
        assertSame(art, await(row));
        CompletableFuture<Bitmap> standalone = new CompletableFuture<>();
        covers.discovery().load(book("Отказ всех систем"), standalone::complete);
        assertNull(await(standalone));
    }

    private static Bitmap await(CompletableFuture<Bitmap> result) throws Exception {
        for (int i = 0; i < 150 && !result.isDone(); i++) {
            Thread.sleep(20);
            shadowOf(Looper.getMainLooper()).idle();
        }
        return result.get(1, TimeUnit.SECONDS);
    }

    private static Inpx.Book book(String title) {
        return new Inpx.Book(title, "Уэллс Марта", "", "sf", "ru", "books.zip", "1.fb2", 100);
    }
}
