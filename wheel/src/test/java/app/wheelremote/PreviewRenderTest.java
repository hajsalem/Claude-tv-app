package app.wheelremote;

import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.*;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.*;
import android.provider.Settings;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowMediaController;
import android.os.SystemClock;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Not a real test: renders screenshots of the UI with fake music (a playing session with
 * a queue) into wheel/build/previews/, so the look can be checked without a phone.
 * CI uploads them as the "wheel-previews" artifact.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w400dp-h860dp-xhdpi", shadows = ShadowQueueController.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PreviewRenderTest {
    static final String OUT = System.getProperty("user.dir") + "/build/previews/";

    @Test
    public void render() throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        Settings.Secure.putString(ctx.getContentResolver(), "enabled_notification_listeners",
                new ComponentName(ctx, MediaListener.class).flattenToString());
        MediaSession s = new MediaSession(ctx, "test");
        Bitmap art = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888);
        Canvas ac = new Canvas(art);
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, 300, 300, 0xFFE94057, 0xFF8A2387, Shader.TileMode.CLAMP));
        ac.drawRect(0, 0, 300, 300, p);
        p.setShader(null); p.setColor(0x66FFFFFF); ac.drawCircle(150, 150, 90, p);
        MediaMetadata meta = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Midnight City Lights (Extended Version)")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Night Drivers")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Neon Avenue")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 243000)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art).build();
        // Robolectric's controller doesn't relay session data, so set it on the shadow.
        MediaController controller = s.getController();
        ShadowMediaController sc = Shadow.extract(controller);
        sc.setPackageName(MediaHub.SPOTIFY);
        sc.setMetadata(meta);
        sc.setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 81000, 1f, SystemClock.elapsedRealtime())
                .setActiveQueueItemId(101)
                .setActions(PlaybackState.ACTION_PLAY_PAUSE).build());
        MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        shadowOf(msm).addController(controller);

        // A queue for Up Next, served by ShadowQueueController.
        String[][] songs = {{"Sunrise Drive", "Coastal Radio"}, {"Midnight City Lights (Extended Version)", "The Night Drivers"},
                {"Paper Planes", "Lowtide"}, {"Gold Rush", "Amber Fields"}, {"Echoes", "Satellite Hearts"},
                {"Northern Line", "Commuter"}, {"Glass Houses", "Velvet Static"}};
        java.util.List<MediaSession.QueueItem> queue = new java.util.ArrayList<>();
        for (int i = 0; i < songs.length; i++) {
            queue.add(new MediaSession.QueueItem(new android.media.MediaDescription.Builder()
                    .setMediaId("q" + i).setTitle(songs[i][0]).setSubtitle(songs[i][1]).build(), 100 + i));
        }
        ShadowQueueController.queue = queue;

        Workouts wk = new Workouts(ctx.getSharedPreferences("settings", Context.MODE_PRIVATE));
        wk.current().name = "Push day";
        wk.setText("# Warm-up\n5 min row\nBand pull-aparts 2 × 15\n\n# Main\n"
                + "Bench press 4 × 6 @ 80 kg\nIncline DB press 3 × 10 @ 26 kg\nOverhead press 3 × 8 @ 45 kg\n"
                + "Cable flyes 3 × 12\nLateral raises 4 × 15\nTriceps pushdown 3 × 12\n\n# Finisher\n10 min incline walk");
        wk.toggle("5 min row");
        wk.toggle("Band pull-aparts 2 × 15");
        wk.add("Pull day");
        wk.add("Cardio");
        wk.select(0);
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        shot(a, "1-menu");
        // Main menu: Now Playing, Search, Library, Up Next, Recently Played, Shuffle, Repeat, Sources, Settings
        wheel(a, 3); a.onSelect(); idle();
        shot(a, "2-upnext");
        wheel(a, 1); a.onSelectLong(); idle(100);   // hold on "Paper Planes": select mode
        wheel(a, 2); a.onSelect(); idle(100);       // tick "Echoes" too
        shot(a, "7-select");
        wheel(a, -10); a.onSelect(); idle(100);     // Remove 2 songs
        shot(a, "8-removed");
        a.onMenu(); idle();
        wheel(a, 1); a.onSelect(); idle();
        shot(a, "2b-recent");
        a.onMenu(); idle();
        wheel(a, -4); a.onSelect(); idle();
        shot(a, "3-nowplaying");
        a.onSelect(); wheel(a, 2); idle(100);
        shot(a, "4-scrub");
        a.onSelect(); wheel(a, 1); idle(100);
        shot(a, "4b-shuffle");
        a.onSelect(); wheel(a, 2); idle(100);
        shot(a, "4c-repeat");
        a.onMenu(); idle();
        wheel(a, 8); a.onSelect(); idle();      // Settings
        a.onSelect(); idle();                   // Theme
        wheel(a, 1); a.onSelect(); idle();      // Black
        shot(a, "5-theme-black");
        a.onMenu(); idle();
        shot(a, "6-settings-black");
        a.onMenu(); idle();
        wheel(a, -7); a.onSelect(); idle();     // Search
        wheel(a, 4); a.onSelect();              // E
        wheel(a, -2); a.onSelect(); idle(100);  // C
        shot(a, "9-search");
        java.lang.reflect.Field wf = MainActivity.class.getDeclaredField("workout");
        wf.setAccessible(true);
        ((WorkoutPanel) wf.get(a)).setEditing(true); idle(100);
        shot(a, "10-workout-edit");
        // The text typed must survive Done and a fresh load (it once didn't).
        WorkoutPanel panel = (WorkoutPanel) wf.get(a);
        java.lang.reflect.Field ef = WorkoutPanel.class.getDeclaredField("editText");
        ef.setAccessible(true);
        ((android.widget.EditText) ef.get(panel)).append("\nFace pulls 3 × 15");
        panel.setEditing(false); idle(100);
        String saved = new Workouts(ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)).current().text;
        org.junit.Assert.assertTrue("workout text not saved: " + saved, saved.endsWith("Face pulls 3 × 15"));
        shot(a, "11-workout-ticks");

        // The free version: Pro features marked, and the Pro page.
        Pro.testOverride = false;
        a.proChanged(); idle(100);
        for (int i = 0; i < 4; i++) { a.onMenu(); idle(100); }
        shot(a, "12-free-menu");
        wheel(a, 20); a.onSelect(); idle();     // Get ClickWheel Pro (last row)
        shot(a, "13-pro");
        Pro.testOverride = null;
    }

    static void wheel(MainActivity a, int steps) { for (int i = 0; i < Math.abs(steps); i++) a.onWheel(steps > 0 ? 1 : -1); }

    static void idle() { idle(600); }
    static void idle(long ms) { ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS); }

    static void shot(MainActivity a, String name) throws Exception {
        View v = a.getWindow().getDecorView();
        int w = 800, h = 1720;
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, w, h);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        new java.io.File(OUT).mkdirs();
        try (FileOutputStream os = new FileOutputStream(OUT + name + ".png")) { b.compress(Bitmap.CompressFormat.PNG, 100, os); }
    }
}
