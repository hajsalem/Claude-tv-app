package app.wheelremote;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Plays one of "My Lists" in its order.
 *
 * - All-Spotify list with Spotify connected (Premium): the whole list is handed to
 *   Spotify as an exact song list, so Spotify plays it gaplessly in order.
 * - Anything else (YouTube Music, or Spotify without Premium) is best effort: each song
 *   is requested by name ("play from search", as voice assistants do), and just before it
 *   ends the next one is requested. Song changes that we didn't cause and that aren't the
 *   end of a song mean the user picked other music, and the list stops.
 */
final class ListPlayer implements MediaHub.Listener {

    private static final long START_TIMEOUT = 15_000;

    private final MediaHub hub;
    private final SpotifyApi spotify;
    private final ShuffleKeeper keeper;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ShuffleKeeper.Ui ui;

    private MyLists.MyList list;
    private int index = -1;
    private boolean nativeSpotify;
    private long startedAt;

    // best-effort mode
    private boolean waiting;            // asked for a song, waiting for it to start
    private String keyBefore;           // what was playing when we asked
    private String expectedKey;         // the song we started, once it plays
    private long requestedAt;
    private long lastPos, lastDur;

    private final Runnable poll = this::poll;

    ListPlayer(MediaHub hub, SpotifyApi spotify, ShuffleKeeper keeper) {
        this.hub = hub;
        this.spotify = spotify;
        this.keeper = keeper;
        hub.addListener(this);
    }

    void setUi(ShuffleKeeper.Ui ui) {
        this.ui = ui;
    }

    private void message(String s) {
        if (ui != null) ui.message(s);
    }

    private void refresh() {
        if (ui != null) ui.refresh();
    }

    boolean isActive() {
        return list != null;
    }

    MyLists.MyList list() {
        return list;
    }

    int index() {
        return index;
    }

    /** "List 1 · 3 of 12", or null when no list is playing. */
    String label() {
        if (list == null) return null;
        return list.name + " · " + (index + 1) + " of " + list.songs.size();
    }

    static boolean inOrderAvailable(MyLists.MyList l, SpotifyApi spotify) {
        return l.allSpotify() && spotify.hasFullAccess();
    }

    void play(MyLists.MyList l, int start) {
        if (l.songs.isEmpty()) {
            message("This list is empty");
            return;
        }
        stop();
        list = l;
        startedAt = SystemClock.uptimeMillis();
        start = Math.max(0, Math.min(l.songs.size() - 1, start));
        if (inOrderAvailable(l, spotify)) {
            nativeSpotify = true;
            index = start;
            List<String> uris = new ArrayList<>();
            int from = Math.max(0, start - 50), to = Math.min(l.songs.size(), from + 100);
            for (int i = from; i < to; i++) uris.add(l.songs.get(i).uri);
            final int offset = start - from;
            final int first = start;
            spotify.setShuffle(false, (ok0, m0) -> spotify.playUris(uris, offset, (ok, msg) -> {
                if (!ok && list == l) {
                    // e.g. no Premium: fall back to asking song by song
                    nativeSpotify = false;
                    message(msg + " — playing song by song");
                    startSong(first);
                }
                refresh();
            }));
            refresh();
            return;
        }
        nativeSpotify = false;
        startSong(start);
    }

    private void startSong(int i) {
        if (list == null) return;
        if (i < 0 || i >= list.songs.size()) {
            String name = list.name;
            stop();
            message("End of " + name);
            return;
        }
        index = i;
        MyLists.Song s = list.songs.get(i);
        waiting = true;
        expectedKey = null;
        keyBefore = hub.trackKey();
        requestedAt = SystemClock.uptimeMillis();
        lastPos = 0;
        lastDur = 0;
        if (s.isSpotify() && spotify.hasFullAccess()) {
            spotify.playUris(Collections.singletonList(s.uri), 0, (ok, msg) -> {
                if (!ok && list != null && index == i) search(s);
            });
        } else {
            search(s);
        }
        schedulePoll(500);
        refresh();
    }

    private void search(MyLists.Song s) {
        String pkg = s.pkg != null ? s.pkg : MediaHub.YT_MUSIC;
        String query = s.artist.isEmpty() ? s.title : s.title + " " + s.artist;
        if (!hub.playFromSearch(pkg, query)) {
            message("Couldn't ask " + hub.appLabel(pkg) + " to play it");
            stop();
        }
    }

    /** After the list was edited: find the playing song's new position. */
    void resync(MyLists.MyList l) {
        if (list != l) return;
        int i = l.indexOf(hub.title(), hub.artist());
        if (i >= 0) index = i;
        else if (index >= l.songs.size()) index = l.songs.size() - 1;
        if (l.songs.isEmpty()) stop();
        refresh();
    }

    void next() {
        if (list == null) return;
        if (nativeSpotify) hub.next();
        else startSong(index + 1);
    }

    void previous() {
        if (list == null) return;
        if (nativeSpotify) hub.previous();
        else if (hub.position() > 3000) hub.seekTo(0);
        else startSong(Math.max(0, index - 1));
    }

    void stop() {
        main.removeCallbacks(poll);
        list = null;
        index = -1;
        nativeSpotify = false;
        waiting = false;
        expectedKey = null;
        refresh();
    }

    private void schedulePoll(long ms) {
        main.removeCallbacks(poll);
        main.postDelayed(poll, ms);
    }

    @Override
    public void onMediaChanged() {
        if (list == null) return;
        long now = SystemClock.uptimeMillis();
        if (nativeSpotify) {
            if (now - startedAt < 10_000) return;
            int i = list.indexOf(hub.title(), hub.artist());
            if (i >= 0) {
                if (i != index) {
                    index = i;
                    refresh();
                }
            } else if (!hub.title().isEmpty()) {
                stop();         // Spotify moved on past the list (or the user played something else)
            }
            return;
        }
        checkBestEffort(now);
    }

    private void checkBestEffort(long now) {
        if (list == null) return;
        String key = hub.trackKey();
        if (waiting) {
            boolean changed = !key.equals(keyBefore) || (now - requestedAt > 1500 && hub.position() < 2500);
            if (hub.isPlaying() && changed && !hub.title().isEmpty()) {
                waiting = false;
                expectedKey = key;
                refresh();
            } else if (now - requestedAt > START_TIMEOUT) {
                message("Couldn't find \"" + list.songs.get(index).title + "\"");
                startSong(index + 1);
            }
            return;
        }
        if (expectedKey != null && !key.equals(expectedKey)) {
            boolean ended = lastDur > 0 && lastPos > lastDur - 6000;
            if (ended) startSong(index + 1);
            else stop();        // the user started other music
        }
    }

    private void poll() {
        if (list == null || nativeSpotify) return;
        long now = SystemClock.uptimeMillis();
        if (waiting) {
            checkBestEffort(now);
        } else if (expectedKey != null && expectedKey.equals(hub.trackKey())) {
            long pos = hub.position(), dur = hub.duration();
            lastPos = pos;
            lastDur = dur;
            // Ask for the next song just before this one ends, before the app's autoplay kicks in.
            if (hub.isPlaying() && dur > 0 && dur - pos < 900) {
                startSong(index + 1);
                return;
            }
        }
        if (list != null) schedulePoll(400);
    }
}
