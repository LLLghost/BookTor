package ru.knigotor;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.widget.ListView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SavedBookAccessTest {
    @Test public void openingASavedAudiobookStillOffersAllChaptersInDownloadOrder() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            Uri first = Uri.parse("content://synthetic.saved/chapter-one");
            Uri second = Uri.parse("content://synthetic.saved/chapter-two");
            ShelfFiles.recordGroup(activity, Arrays.asList(first, second),
                    Arrays.asList("Start.mp3", "End.mp3"), Arrays.asList("audio/mpeg", "audio/mpeg"),
                    "Saved audiobook", "Test Author", "en");

            ShelfFiles.Item item = ShelfFiles.items(activity).stream()
                    .filter(candidate -> second.equals(candidate.uri)).findFirst().orElseThrow();
            Method openSaved = MainActivity.class.getDeclaredMethod("openSavedFile", ShelfFiles.Item.class);
            openSaved.setAccessible(true);
            openSaved.invoke(activity, item);

            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            ListView tracks = dialog.getListView();
            assertEquals("Start.mp3", tracks.getItemAtPosition(0));
            assertEquals("End.mp3", tracks.getItemAtPosition(1));
            assertTrue(tracks.performItemClick(tracks.getChildAt(1), 1, tracks.getItemIdAtPosition(1)));
            Intent viewer = shadowOf(activity).getNextStartedActivity();
            assertNotNull(viewer);
            assertEquals(Intent.ACTION_VIEW, viewer.getAction());
            assertEquals(second, viewer.getData());
            assertEquals("audio/mpeg", viewer.getType());
        }
    }
}
