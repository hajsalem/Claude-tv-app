package app.wheelremote;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.function.IntSupplier;

/**
 * Shuffle state and control across sources, plus "keep shuffle on": music apps (YouTube
 * Music in particular) switch shuffle off whenever a new playlist or album starts. If the
 * user switched shuffle on, it is switched back on, until the user turns it off.
 *
 * Shuffle going off together with a song/queue change is the app resetting it; going off
 * with nothing else changing means the user did it in the music app, which is respected.
 */
final class ShuffleKeeper implements MediaHub.Listener {

    interface Ui {
        void message(String text);

        void refresh();
    }

    private final MediaHub hub;
    private final SpotifyApi spotify;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;
    private ListPlayer player;      // while one of My Lists plays, its order wins

    private String lastTrackKey = "";
    private int seenShuffle = -1;
    private long offSeenAt, lastContextSeen, lastReapplyAt;
    private final Runnable check = this::keepOn;

    ShuffleKeeper(MediaHub hub, SpotifyApi spotify, SharedPreferences prefs) {
        this.hub = hub;
        this.spotify = spotify;
        this.prefs = prefs;
        hub.addListener(this);
    }

    void setPlayer(ListPlayer p) {
        player = p;
    }

    /** The visible screen, for messages; null when the app isn't open. */
    void setUi(Ui ui) {
        this.ui = ui;
    }

    private void message(String text) {
        if (ui != null) ui.message(text);
    }

    private void refresh() {
        if (ui != null) ui.refresh();
    }

    boolean spotifyActive() {
        return MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected();
    }

    /** 1 on, 0 off, -1 unknown. */
    int shuffle() {
        int s = hub.shuffle();
        if (s >= 0) return s;
        return spotifyActive() ? spotify.shuffle() : -1;
    }

    /** Switched by the user: remembered and kept across playlists. */
    void setByUser(boolean on) {
        prefs.edit().putBoolean("shuffle_wanted", on).apply();
        offSeenAt = 0;
        apply(on, true);
    }

    /** "Shuffle play": remember that shuffle is wanted, without switching it now. */
    void want() {
        prefs.edit().putBoolean("shuffle_wanted", true).apply();
    }

    void apply(boolean on, boolean loud) {
        if (!hub.hasSession()) {
            if (loud) message("Nothing is playing");
            return;
        }
        int want = on ? 1 : 0;
        if (spotifyActive() && spotify.hasFullAccess() && !hub.supportsShuffle()) {
            spotify.setShuffle(on, (ok, msg) -> {
                if (!ok && !hub.setShuffle(on)) {
                    if (loud) message(msg);
                } else if (!ok && loud) {
                    checkLater(this::shuffle, want, "shuffle");
                }
                refresh();
            });
            return;
        }
        if (hub.setShuffle(on)) {
            if (loud) checkLater(this::shuffle, want, "shuffle");
        } else if (loud) {
            message(hub.appLabel(hub.currentPackage()) + " doesn't allow shuffle from other apps");
        }
        refresh();
    }

    /** If the app reports a state and it didn't change, say so (some apps ignore requests). */
    void checkLater(IntSupplier state, int want, String what) {
        main.postDelayed(() -> {
            refresh();
            int now = state.getAsInt();
            if (now >= 0 && now != want) message(hub.appLabel(hub.currentPackage()) + " didn't change " + what);
        }, 1500);
    }

    private boolean wanted() {
        return prefs.getBoolean("keep_shuffle", true) && prefs.getBoolean("shuffle_wanted", false);
    }

    @Override
    public void onMediaChanged() {
        String key = hub.trackKey();
        if (!key.equals(lastTrackKey)) {
            lastTrackKey = key;
            // Spotify doesn't report shuffle to other apps; read it from the Web API instead.
            if (spotifyActive() && hub.shuffle() < 0) spotify.refreshModes(() -> {
                refresh();
                watch();
            });
        }
        watch();
    }

    private void watch() {
        int now = shuffle();
        long ctx = hub.lastContextChange();
        if (player != null && player.isActive()) {
            seenShuffle = now;
            lastContextSeen = ctx;
            return;
        }
        boolean contextChanged = ctx != lastContextSeen;
        lastContextSeen = ctx;
        long t = SystemClock.uptimeMillis();
        if (now == 1 && seenShuffle == 0 && t - lastReapplyAt > 3000 && t - ctx > 4000) {
            prefs.edit().putBoolean("shuffle_wanted", true).apply();    // switched on in the music app
        }
        if (now == 0 && seenShuffle == 1) offSeenAt = t;
        seenShuffle = now;
        if (wanted() && (now == 0 || contextChanged)) {
            main.removeCallbacks(check);
            main.postDelayed(check, 1200);
        }
    }

    private void keepOn() {
        if (!wanted() || !hub.hasSession() || shuffle() != 0) return;
        if (player != null && player.isActive()) return;
        long t = SystemClock.uptimeMillis();
        long ctx = hub.lastContextChange();
        if (offSeenAt > 0 && Math.abs(offSeenAt - ctx) > 4000 && t - offSeenAt < 15000) {
            // Turned off in the music app itself, not by a playlist change: respect it.
            prefs.edit().putBoolean("shuffle_wanted", false).apply();
            offSeenAt = 0;
            refresh();
            return;
        }
        if (t - lastReapplyAt < 2500) return;      // don't fight an app that keeps resetting
        lastReapplyAt = t;
        offSeenAt = 0;
        apply(true, false);
        message("Shuffle kept on");
    }
}
