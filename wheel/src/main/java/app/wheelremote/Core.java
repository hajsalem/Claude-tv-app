package app.wheelremote;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Process-wide objects, shared by the screen (MainActivity) and the background listener
 * (MediaListener), so things like "keep shuffle on" and skipping removed songs also work while the app is closed.
 */
final class Core {
    private static Core instance;

    final SharedPreferences prefs;
    final MediaHub hub;
    final SpotifyApi spotify;
    final ShuffleKeeper shuffle;
    final QueueTrimmer trimmer;
    final Pro pro;

    private Core(Context ctx) {
        Context app = ctx.getApplicationContext();
        prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE);
        hub = new MediaHub(app, prefs);
        spotify = new SpotifyApi(app);
        shuffle = new ShuffleKeeper(hub, spotify, prefs);
        trimmer = new QueueTrimmer(hub, spotify);
        pro = new Pro(app, prefs);
    }

    /** Call on the main thread. */
    static Core get(Context ctx) {
        if (instance == null) instance = new Core(ctx);
        return instance;
    }
}
