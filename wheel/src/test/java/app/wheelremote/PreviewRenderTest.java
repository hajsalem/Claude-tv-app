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
import org.robolectric.android.controller.ActivityController;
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
        s.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Midnight City Lights (Extended Version)")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "The Night Drivers")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Neon Avenue")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 243000)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art).build());
        List<MediaSession.QueueItem> q = new ArrayList<>();
        String[][] songs = {{"Sunrise Drive", "Coastal Radio"}, {"Midnight City Lights (Extended Version)", "The Night Drivers"},
                {"Paper Planes", "Lowtide"}, {"Gold Rush", "Amber Fields"}, {"Echoes", "Satellite Hearts"},
                {"Northern Line", "Commuter"}, {"Slow Burn", "Velvet Tide"}};
        for (int i = 0; i < songs.length; i++)
            q.add(new MediaSession.QueueItem(new MediaDescription.Builder().setTitle(songs[i][0]).setSubtitle(songs[i][1]).build(), i + 1));
        s.setQueue(q);
        s.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 81000, 1f)
                .setActiveQueueItemId(2).setActions(PlaybackState.ACTION_PLAY_PAUSE).build());
        s.setActive(true);
        MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        shadowOf(msm).addController(s.getController());

        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity a = controller.get();
        idle();
        shot(a, "1-menu");
        a.onWheel(1); idle();
        a.onSelect(); idle();
        shot(a, "2-upnext");
        a.onMenu(); idle();
        a.onWheel(-1); idle();
        a.onSelect(); idle();
        shot(a, "3-nowplaying");
        a.onSelect(); a.onWheel(1); a.onWheel(1); idle(100);
        shot(a, "4-scrub");
        a.onMenu(); idle();
        for (int i = 0; i < 4; i++) a.onWheel(1);
        a.onSelect(); idle();
        // into Settings -> Theme -> Black
        a.onSelect(); idle();
        a.onWheel(1); a.onSelect(); idle();
        shot(a, "5-theme-black");
        a.onMenu(); idle();
        shot(a, "6-settings-black");
    }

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
