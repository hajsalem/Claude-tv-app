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
@Config(sdk = 35, qualifiers = "w400dp-h860dp-xhdpi")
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
                .setActions(PlaybackState.ACTION_PLAY_PAUSE).build());
        MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        shadowOf(msm).addController(controller);

        MyLists lists = Core.get(ctx).lists;
        MyLists.MyList road = lists.create();
        road.name = "Road Trip";
        String[][] songs = {{"Sunrise Drive", "Coastal Radio"}, {"Paper Planes", "Lowtide"},
                {"Gold Rush", "Amber Fields"}, {"Echoes", "Satellite Hearts"}, {"Northern Line", "Commuter"}};
        for (String[] x : songs) road.songs.add(new MyLists.Song(x[0], x[1], MediaHub.YT_MUSIC, null));
        lists.save();

        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        shot(a, "1-menu");
        // Main menu: Now Playing, Search, Library, My Lists, Up Next, Recently Played, Shuffle, Repeat, Sources, Settings
        wheel(a, 4); a.onSelect(); idle();
        shot(a, "2-upnext");
        a.onMenu(); idle();
        wheel(a, 1); a.onSelect(); idle();
        shot(a, "2b-recent");
        a.onMenu(); idle();
        wheel(a, -5); a.onSelect(); idle();
        shot(a, "3-nowplaying");
        a.onSelect(); wheel(a, 2); idle(100);
        shot(a, "4-scrub");
        a.onSelect(); wheel(a, 1); idle(100);
        shot(a, "4b-shuffle");
        a.onSelect(); wheel(a, 2); idle(100);
        shot(a, "4c-repeat");
        a.onMenu(); idle();
        wheel(a, 3); a.onSelect(); idle();      // My Lists
        a.onSelect(); idle();                   // Road Trip
        shot(a, "7-mylist");
        wheel(a, 2); a.onSelectLong(); idle();  // hold on song 2 -> options
        a.onSelect(); idle();                   // Move
        wheel(a, 2); idle(100);
        shot(a, "8-moving");
        a.onSelect(); idle();                   // drop
        a.onMenu(); idle();
        a.onMenu(); idle();
        wheel(a, 6); a.onSelect(); idle();      // Settings
        a.onSelect(); idle();                   // Theme
        wheel(a, 1); a.onSelect(); idle();      // Black
        shot(a, "5-theme-black");
        a.onMenu(); idle();
        shot(a, "6-settings-black");
        a.onMenu(); idle();
        wheel(a, -8); a.onSelect(); idle();     // Search
        wheel(a, 4); a.onSelect();              // E
        wheel(a, -2); a.onSelect(); idle(100);  // C
        shot(a, "9-search");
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
