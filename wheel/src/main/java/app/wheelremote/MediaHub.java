package app.wheelremote;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.TextUtils;
import android.view.KeyEvent;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Finds the media session of whatever app is playing (Spotify, YouTube Music, ...) and
 * exposes its track info, queue and controls. Needs "Notification access" for this app.
 */
final class MediaHub implements MediaSessionManager.OnActiveSessionsChangedListener {

    interface Listener {
        void onMediaChanged();
    }

    static final String SPOTIFY = "com.spotify.music";
    static final String YT_MUSIC = "com.google.android.apps.youtube.music";

    private final Context ctx;
    private final SharedPreferences prefs;
    private final MediaSessionManager msm;
    private final AudioManager audio;
    private final ComponentName listenerComponent;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new ArrayList<>();

    private List<MediaController> sessions = new ArrayList<>();
    private final List<MediaController> watched = new ArrayList<>();
    private final List<MediaController.Callback> watchers = new ArrayList<>();
    private MediaController current;
    // androidx view of the same session: the only way to read/set shuffle and repeat,
    // which the framework MediaController doesn't expose.
    private MediaControllerCompat compat;
    private boolean started;

    private final ArrayList<Track> history = new ArrayList<>();
    private long lastContextChange;     // uptime of the last song/queue/app change

    private Bitmap art;
    private String artKey;

    private final MediaController.Callback currentCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            changed();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            onTrackMaybeChanged();
            changed();
        }

        @Override
        public void onQueueChanged(List<MediaSession.QueueItem> queue) {
            lastContextChange = SystemClock.uptimeMillis();
            changed();
        }

        @Override
        public void onQueueTitleChanged(CharSequence title) {
            lastContextChange = SystemClock.uptimeMillis();
            changed();
        }

        @Override
        public void onAudioInfoChanged(MediaController.PlaybackInfo info) {
            changed();
        }

        @Override
        public void onSessionDestroyed() {
            refresh();
        }
    };

    private final MediaControllerCompat.Callback compatCallback = new MediaControllerCompat.Callback() {
        @Override
        public void onShuffleModeChanged(int shuffleMode) {
            changed();
        }

        @Override
        public void onRepeatModeChanged(int repeatMode) {
            changed();
        }

        @Override
        public void onSessionReady() {
            changed();
        }
    };

    MediaHub(Context ctx, SharedPreferences prefs) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.msm = (MediaSessionManager) this.ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        this.audio = (AudioManager) this.ctx.getSystemService(Context.AUDIO_SERVICE);
        this.listenerComponent = new ComponentName(this.ctx, MediaListener.class);
    }

    void addListener(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    // --- access & lifecycle ---------------------------------------------------------

    boolean hasAccess() {
        String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
        if (TextUtils.isEmpty(flat)) return false;
        for (String part : flat.split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(part);
            if (listenerComponent.equals(cn)) return true;
        }
        return false;
    }

    void start() {
        if (started) {
            refresh();
            return;
        }
        if (!hasAccess()) {
            changed();
            return;
        }
        try {
            msm.addOnActiveSessionsChangedListener(this, listenerComponent, main);
            started = true;
            onActiveSessionsChanged(msm.getActiveSessions(listenerComponent));
        } catch (SecurityException e) {
            started = false;
            changed();
        }
    }

    void stop() {
        if (started) {
            try {
                msm.removeOnActiveSessionsChangedListener(this);
            } catch (RuntimeException ignored) {
            }
            started = false;
        }
        unwatchAll();
        setCurrent(null);
    }

    /** Re-read the session list, e.g. after access was granted or a session died. */
    void refresh() {
        if (!started) {
            start();
            return;
        }
        try {
            onActiveSessionsChanged(msm.getActiveSessions(listenerComponent));
        } catch (SecurityException e) {
            stop();
            changed();
        }
    }

    @Override
    public void onActiveSessionsChanged(List<MediaController> controllers) {
        sessions = controllers == null ? new ArrayList<>() : new ArrayList<>(controllers);
        // Ignore our own app if it ever shows up.
        for (int i = sessions.size() - 1; i >= 0; i--) {
            if (ctx.getPackageName().equals(sessions.get(i).getPackageName())) sessions.remove(i);
        }
        watchAll();
        pick();
        changed();
    }

    /** Watch every session so that when another app starts playing we follow it. */
    private void watchAll() {
        unwatchAll();
        for (MediaController c : sessions) {
            MediaController.Callback cb = new MediaController.Callback() {
                @Override
                public void onPlaybackStateChanged(PlaybackState state) {
                    if (state != null && isActive(state.getState()) && !isCurrent(c)) {
                        pick();
                        changed();
                    }
                }
            };
            c.registerCallback(cb, main);
            watched.add(c);
            watchers.add(cb);
        }
    }

    private void unwatchAll() {
        for (int i = 0; i < watched.size(); i++) {
            try {
                watched.get(i).unregisterCallback(watchers.get(i));
            } catch (RuntimeException ignored) {
            }
        }
        watched.clear();
        watchers.clear();
    }

    private void pick() {
        MediaController best = null;
        String pinned = pinnedPackage();
        if (pinned != null) best = find(pinned);
        if (best == null) {
            for (MediaController c : sessions) {
                PlaybackState s = c.getPlaybackState();
                if (s != null && isActive(s.getState())) {
                    best = c;
                    break;
                }
            }
        }
        if (best == null && current != null) {
            for (MediaController c : sessions) {
                if (isCurrent(c)) {
                    best = c;
                    break;
                }
            }
        }
        if (best == null && !sessions.isEmpty()) best = sessions.get(0);
        setCurrent(best);
    }

    MediaController find(String pkg) {
        for (MediaController c : sessions) if (pkg.equals(c.getPackageName())) return c;
        return null;
    }

    private boolean isCurrent(MediaController c) {
        return current != null && c != null && current.getSessionToken().equals(c.getSessionToken());
    }

    private static boolean isActive(int state) {
        return state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                || state == PlaybackState.STATE_CONNECTING;
    }

    private void setCurrent(MediaController c) {
        if (c != null && isCurrent(c)) return;
        if (current != null) {
            try {
                current.unregisterCallback(currentCallback);
            } catch (RuntimeException ignored) {
            }
        }
        if (compat != null) {
            try {
                compat.unregisterCallback(compatCallback);
            } catch (RuntimeException ignored) {
            }
            compat = null;
        }
        current = c;
        lastContextChange = SystemClock.uptimeMillis();
        art = null;
        artKey = null;
        if (current != null) {
            current.registerCallback(currentCallback, main);
            try {
                compat = new MediaControllerCompat(ctx, MediaSessionCompat.Token.fromToken(current.getSessionToken()));
                compat.registerCallback(compatCallback, main);
            } catch (RuntimeException e) {
                compat = null;
            }
            onTrackMaybeChanged();
        }
    }

    private void changed() {
        for (Listener l : new ArrayList<>(listeners)) l.onMediaChanged();
    }

    // --- sources --------------------------------------------------------------------

    List<MediaController> sessions() {
        return Collections.unmodifiableList(sessions);
    }

    String pinnedPackage() {
        return prefs.getString("pinned", null);
    }

    /** Always control this app (null = follow whatever is playing). */
    void pin(String pkg) {
        prefs.edit().putString("pinned", pkg).apply();
        pick();
        changed();
    }

    String appLabel(String pkg) {
        if (pkg == null) return "";
        if (SPOTIFY.equals(pkg)) return "Spotify";
        if (YT_MUSIC.equals(pkg)) return "YouTube Music";
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (PackageManager.NameNotFoundException e) {
            String last = pkg.substring(pkg.lastIndexOf('.') + 1);
            return last.isEmpty() ? pkg : Character.toUpperCase(last.charAt(0)) + last.substring(1);
        }
    }

    // --- current track ----------------------------------------------------------------

    MediaController current() {
        return current;
    }

    String currentPackage() {
        return current == null ? null : current.getPackageName();
    }

    boolean hasSession() {
        return current != null;
    }

    PlaybackState state() {
        return current == null ? null : current.getPlaybackState();
    }

    boolean isPlaying() {
        PlaybackState s = state();
        return s != null && isActive(s.getState());
    }

    private MediaMetadata metadata() {
        return current == null ? null : current.getMetadata();
    }

    private String meta(String key) {
        MediaMetadata m = metadata();
        if (m == null) return "";
        CharSequence v = m.getText(key);
        return v == null ? "" : v.toString();
    }

    String title() {
        String t = meta(MediaMetadata.METADATA_KEY_TITLE);
        if (t.isEmpty()) t = meta(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t;
    }

    String artist() {
        String a = meta(MediaMetadata.METADATA_KEY_ARTIST);
        if (a.isEmpty()) a = meta(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (a.isEmpty()) a = meta(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        return a;
    }

    String album() {
        return meta(MediaMetadata.METADATA_KEY_ALBUM);
    }

    /** Changes whenever the song changes; used to notice track changes. */
    String trackKey() {
        return currentPackage() + "|" + title() + "|" + artist();
    }

    /** The playing song's spotify:track URI, if the app reports one as its media id. */
    String spotifyUri() {
        String id = meta(MediaMetadata.METADATA_KEY_MEDIA_ID);
        return id.startsWith("spotify:track:") || id.startsWith("spotify:episode:") ? id : null;
    }

    long duration() {
        MediaMetadata m = metadata();
        return m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
    }

    long position() {
        PlaybackState s = state();
        if (s == null) return 0;
        long p = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) {
            long dt = SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime();
            p += (long) (dt * s.getPlaybackSpeed());
        }
        long d = duration();
        if (d > 0) p = Math.min(p, d);
        return Math.max(0, p);
    }

    Bitmap art() {
        return art;
    }

    List<MediaSession.QueueItem> queue() {
        if (current == null) return Collections.emptyList();
        List<MediaSession.QueueItem> q = current.getQueue();
        return q == null ? Collections.<MediaSession.QueueItem>emptyList() : q;
    }

    long activeQueueId() {
        PlaybackState s = state();
        return s == null ? MediaSession.QueueItem.UNKNOWN_ID : s.getActiveQueueItemId();
    }

    /** 1-based position in the queue, or 0 if unknown. */
    int queueIndex() {
        long id = activeQueueId();
        if (id == MediaSession.QueueItem.UNKNOWN_ID) return 0;
        List<MediaSession.QueueItem> q = queue();
        for (int i = 0; i < q.size(); i++) if (q.get(i).getQueueId() == id) return i + 1;
        return 0;
    }

    /** When the song, the queue or the playing app last changed (uptime ms). */
    long lastContextChange() {
        return lastContextChange;
    }

    List<Track> history() {
        return Collections.unmodifiableList(history);
    }

    private void onTrackMaybeChanged() {
        String title = title();
        if (!title.isEmpty()) {
            Track t = new Track(title, artist(), currentPackage(), spotifyUri());
            if (history.isEmpty() || !history.get(0).sameSong(t)) {
                for (int i = history.size() - 1; i >= 0; i--) if (history.get(i).sameSong(t)) history.remove(i);
                history.add(0, t);
                lastContextChange = SystemClock.uptimeMillis();
                while (history.size() > 100) history.remove(history.size() - 1);
            }
        }
        loadArt();
    }

    private void loadArt() {
        MediaMetadata m = metadata();
        if (m == null) {
            art = null;
            artKey = null;
            return;
        }
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (b != null) {
            art = b;
            artKey = null;
            return;
        }
        String uri = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (TextUtils.isEmpty(uri)) uri = m.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (TextUtils.isEmpty(uri)) uri = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
        if (TextUtils.isEmpty(uri)) {
            art = null;
            artKey = null;
            return;
        }
        if (uri.equals(artKey)) return;
        art = null;
        artKey = uri;
        final String want = uri;
        io.execute(() -> {
            Bitmap loaded = decode(want);
            main.post(() -> {
                if (want.equals(artKey)) {
                    art = loaded;
                    changed();
                }
            });
        });
    }

    private Bitmap decode(String uri) {
        try {
            Uri u = Uri.parse(uri);
            String scheme = u.getScheme();
            InputStream in;
            HttpURLConnection http = null;
            if ("http".equals(scheme) || "https".equals(scheme)) {
                http = (HttpURLConnection) new URL(uri).openConnection();
                http.setConnectTimeout(8000);
                http.setReadTimeout(8000);
                in = http.getInputStream();
            } else if (ContentResolver.SCHEME_CONTENT.equals(scheme)
                    || ContentResolver.SCHEME_ANDROID_RESOURCE.equals(scheme)
                    || ContentResolver.SCHEME_FILE.equals(scheme)) {
                in = ctx.getContentResolver().openInputStream(u);
            } else {
                return null;
            }
            try (InputStream s = in) {
                return BitmapFactory.decodeStream(s);
            } finally {
                if (http != null) http.disconnect();
            }
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    // --- controls -------------------------------------------------------------------

    void playPause() {
        if (current == null) {
            sendKey(KeyEvent.KEYCODE_MEDIA_PLAY);   // wakes the last music app
            return;
        }
        if (isPlaying()) current.getTransportControls().pause();
        else current.getTransportControls().play();
    }

    void next() {
        if (current == null) sendKey(KeyEvent.KEYCODE_MEDIA_NEXT);
        else current.getTransportControls().skipToNext();
    }

    void previous() {
        if (current == null) sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        else current.getTransportControls().skipToPrevious();
    }

    void seekTo(long ms) {
        if (current != null) current.getTransportControls().seekTo(ms);
    }

    void skipToQueueItem(long id) {
        if (current != null) current.getTransportControls().skipToQueueItem(id);
    }

    /** True if the playing app lets other apps take songs out of its queue. */
    boolean canEditQueue() {
        try {
            return compat != null && (compat.getFlags() & MediaSessionCompat.FLAG_HANDLES_QUEUE_COMMANDS) != 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Ask the app to drop a song from its play queue (only this playback, never the saved
     * playlist). Returns false if the app doesn't take queue edits.
     */
    boolean removeFromQueue(long queueId) {
        if (!canEditQueue()) return false;
        try {
            List<MediaSessionCompat.QueueItem> q = compat.getQueue();
            if (q == null) return false;
            for (MediaSessionCompat.QueueItem qi : q) {
                if (qi.getQueueId() == queueId) {
                    compat.removeQueueItem(qi.getDescription());
                    return true;
                }
            }
        } catch (RuntimeException e) {
            // some apps throw instead of saying no
        }
        return false;
    }

    /** The queue's name (e.g. the playlist), when the app shares one. */
    String queueTitle() {
        try {
            CharSequence t = current == null ? null : current.getQueueTitle();
            return t == null ? "" : t.toString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Skip ahead n songs, spaced out so the player keeps up (for Spotify's queue). */
    void skipForward(int n) {
        MediaController c = current;
        if (c == null) return;
        for (int i = 0; i < n; i++) {
            main.postDelayed(() -> c.getTransportControls().skipToNext(), i * 350L);
        }
    }

    /**
     * Ask an app to find and play a song by name (what voice assistants use). Uses the
     * app's running session, or launches it with a play-from-search intent.
     */
    boolean playFromSearch(String pkg, String query) {
        MediaController c = pkg == null ? current : find(pkg);
        if (c != null) {
            c.getTransportControls().playFromSearch(query, new android.os.Bundle());
            return true;
        }
        if (pkg == null) return false;
        android.content.Intent i = new android.content.Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .setPackage(pkg)
                .putExtra(android.app.SearchManager.QUERY, query)
                .putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Play a URI such as spotify:playlist:... if the app supports it. */
    boolean playFromUri(Uri uri) {
        PlaybackState s = state();
        if (current == null || s == null || (s.getActions() & PlaybackState.ACTION_PLAY_FROM_URI) == 0) return false;
        current.getTransportControls().playFromUri(uri, null);
        return true;
    }

    // --- shuffle & repeat -------------------------------------------------------------

    /** 1 on, 0 off, -1 unknown. */
    int shuffle() {
        if (compat != null && compat.isSessionReady()) {
            int m = compat.getShuffleMode();
            if (m != PlaybackStateCompat.SHUFFLE_MODE_INVALID) return m == PlaybackStateCompat.SHUFFLE_MODE_NONE ? 0 : 1;
        }
        return -1;
    }

    /** 0 off, 1 one song, 2 all, -1 unknown. */
    int repeat() {
        if (compat != null && compat.isSessionReady()) {
            int m = compat.getRepeatMode();
            if (m == PlaybackStateCompat.REPEAT_MODE_NONE) return 0;
            if (m == PlaybackStateCompat.REPEAT_MODE_ONE) return 1;
            if (m == PlaybackStateCompat.REPEAT_MODE_ALL || m == PlaybackStateCompat.REPEAT_MODE_GROUP) return 2;
        }
        return -1;
    }

    private boolean advertises(long action) {
        PlaybackState s = state();
        return s != null && (s.getActions() & action) != 0;
    }

    /** A shuffle/repeat button the app shows in its notification (Spotify, YT Music use these). */
    private PlaybackState.CustomAction customAction(String keyword) {
        PlaybackState s = state();
        if (s == null || s.getCustomActions() == null) return null;
        for (PlaybackState.CustomAction a : s.getCustomActions()) {
            String id = a.getAction() == null ? "" : a.getAction().toLowerCase();
            String name = a.getName() == null ? "" : a.getName().toString().toLowerCase();
            if (id.contains(keyword) || name.contains(keyword)) return a;
        }
        return null;
    }

    /** Whether the app says it supports shuffle (standard command or its own button). */
    boolean supportsShuffle() {
        return current != null && ((compat != null && advertises(PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE))
                || customAction("shuffle") != null);
    }

    boolean supportsRepeat() {
        return current != null && ((compat != null && advertises(PlaybackStateCompat.ACTION_SET_REPEAT_MODE))
                || customAction("repeat") != null);
    }

    /** Returns false if there's no way to ask this app. */
    boolean setShuffle(boolean on) {
        if (current == null) return false;
        if (compat != null && advertises(PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE)) {
            compat.getTransportControls().setShuffleMode(on
                    ? PlaybackStateCompat.SHUFFLE_MODE_ALL : PlaybackStateCompat.SHUFFLE_MODE_NONE);
            return true;
        }
        PlaybackState.CustomAction a = customAction("shuffle");
        if (a != null) {
            int now = shuffle();
            if (now == -1 || (now == 1) != on) current.getTransportControls().sendCustomAction(a, null);
            return true;
        }
        if (compat != null) {   // not advertised, but many apps still honour it
            compat.getTransportControls().setShuffleMode(on
                    ? PlaybackStateCompat.SHUFFLE_MODE_ALL : PlaybackStateCompat.SHUFFLE_MODE_NONE);
            return true;
        }
        return false;
    }

    /** mode: 0 off, 1 one, 2 all. Returns false if there's no way to ask this app. */
    boolean setRepeat(int mode) {
        if (current == null) return false;
        int compatMode = mode == 1 ? PlaybackStateCompat.REPEAT_MODE_ONE
                : mode == 2 ? PlaybackStateCompat.REPEAT_MODE_ALL : PlaybackStateCompat.REPEAT_MODE_NONE;
        if (compat != null && advertises(PlaybackStateCompat.ACTION_SET_REPEAT_MODE)) {
            compat.getTransportControls().setRepeatMode(compatMode);
            return true;
        }
        PlaybackState.CustomAction a = customAction("repeat");
        if (a != null) {
            // A notification button cycles through the app's own modes; press it once.
            current.getTransportControls().sendCustomAction(a, null);
            return true;
        }
        if (compat != null) {
            compat.getTransportControls().setRepeatMode(compatMode);
            return true;
        }
        return false;
    }

    private void sendKey(int code) {
        long now = SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
    }

    // --- volume -----------------------------------------------------------------------

    private boolean remote() {
        if (current == null) return false;
        MediaController.PlaybackInfo pi = current.getPlaybackInfo();
        return pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE;
    }

    /** One wheel step of volume. Uses the cast/Connect device's volume when playing remotely. */
    boolean adjustVolume(int dir) {
        try {
            if (remote()) {
                MediaController.PlaybackInfo pi = current.getPlaybackInfo();
                int cur = pi.getCurrentVolume();
                int n = Math.max(0, Math.min(pi.getMaxVolume(), cur + dir));
                if (n == cur) return false;
                current.setVolumeTo(n, 0);
                return true;
            }
            int cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int n = Math.max(0, Math.min(max, cur + dir));
            if (n == cur) return false;
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0);
            return true;
        } catch (RuntimeException e) {
            return false;   // e.g. Do Not Disturb blocks volume changes on some phones
        }
    }

    float volumeFraction() {
        try {
            if (remote()) {
                MediaController.PlaybackInfo pi = current.getPlaybackInfo();
                return pi.getMaxVolume() == 0 ? 0 : (float) pi.getCurrentVolume() / pi.getMaxVolume();
            }
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            return max == 0 ? 0 : (float) audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
