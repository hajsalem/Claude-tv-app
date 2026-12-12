package app.wheelremote;

import android.media.session.MediaSession;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;

/**
 * Songs taken out of what's playing now, from Up Next. Only this playback is changed: the
 * playlist saved in the music app is never touched.
 *
 * Apps that accept queue edits have the songs removed for real. For all others (Spotify
 * included) the songs are remembered and skipped: just before the song ahead of one ends we
 * jump past it when the app shares its queue, and if a removed song starts anyway it is
 * skipped at once. The list is forgotten when another app plays, when the app's queue moves
 * on to something else, or when something new is started from Wheel Remote.
 */
final class QueueTrimmer implements MediaHub.Listener {

    static final class Song {
        final String title, artist;
        final long queueId;

        Song(String title, String artist, long queueId) {
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.queueId = queueId;
        }

        boolean matches(String t, String a, long id) {
            if (queueId != MediaSession.QueueItem.UNKNOWN_ID && id != MediaSession.QueueItem.UNKNOWN_ID
                    && queueId == id) return true;
            return title.equals(t == null ? "" : t) && artist.equals(a == null ? "" : a);
        }
    }

    private final MediaHub hub;
    private final SpotifyApi spotify;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Song> removed = new ArrayList<>();
    private String pkg, queueTitle = "";
    private String lastTrackKey = "";
    private ShuffleKeeper.Ui ui;

    private long quietUntil;            // our own multi-skip is under way
    private long backUntil;             // the user pressed previous: skip backwards past removed songs
    private int skipsInRow;
    private long skipWindowStart;

    private final Runnable endCheck = this::jumpPastAtEnd;

    QueueTrimmer(MediaHub hub, SpotifyApi spotify) {
        this.hub = hub;
        this.spotify = spotify;
        hub.addListener(this);
    }

    void setUi(ShuffleKeeper.Ui ui) {
        this.ui = ui;
    }

    int count() {
        return removed.size();
    }

    boolean isRemoved(String title, String artist, long queueId) {
        if (!samePkg()) return false;
        for (Song s : removed) if (s.matches(title, artist, queueId)) return true;
        return false;
    }

    /** Take these songs out of the current playback. Returns how many the app removed itself. */
    int remove(List<Song> songs) {
        if (songs.isEmpty()) return 0;
        if (!samePkg()) {
            removed.clear();
            pkg = hub.currentPackage();
            queueTitle = hub.queueTitle();
        }
        int byApp = 0;
        boolean currentGone = false;
        long active = hub.activeQueueId();
        for (Song s : songs) {
            if (isRemoved(s.title, s.artist, s.queueId)) continue;
            removed.add(s);
            boolean isCurrent = s.matches(hub.title(), hub.artist(),
                    active == MediaSession.QueueItem.UNKNOWN_ID ? MediaSession.QueueItem.UNKNOWN_ID : active);
            if (isCurrent) currentGone = true;
            else if (s.queueId != MediaSession.QueueItem.UNKNOWN_ID && hub.removeFromQueue(s.queueId)) byApp++;
        }
        if (currentGone) skip(false);
        schedule();
        refresh();
        return byApp;
    }

    /** Bring every removed song back (those the app dropped itself stay gone). */
    void restore() {
        removed.clear();
        main.removeCallbacks(endCheck);
        refresh();
    }

    /** Something new was started from Wheel Remote: a fresh playback. */
    void clear() {
        if (removed.isEmpty()) return;
        restore();
    }

    /** We're about to step through several songs on purpose: don't skip on top of that. */
    void passThrough(long ms) {
        quietUntil = SystemClock.uptimeMillis() + ms;
    }

    /** The user pressed previous; a removed song reached that way is skipped backwards. */
    void notePrevious() {
        backUntil = SystemClock.uptimeMillis() + 3000;
    }

    @Override
    public void onMediaChanged() {
        if (removed.isEmpty()) return;
        String p = hub.currentPackage();
        if (p != null && !p.equals(pkg)) {
            restore();                  // another app is playing now
            return;
        }
        String qt = hub.queueTitle();
        if (!qt.isEmpty() && !queueTitle.isEmpty() && !qt.equals(queueTitle)) {
            restore();                  // the app moved on to another playlist
            return;
        }
        if (!qt.isEmpty()) queueTitle = qt;
        prune();

        String key = hub.trackKey();
        if (!key.equals(lastTrackKey)) {
            lastTrackKey = key;
            if (SystemClock.uptimeMillis() < quietUntil) {
                // passing through songs on purpose
            } else if (isRemoved(hub.title(), hub.artist(), hub.activeQueueId())) {
                skip(SystemClock.uptimeMillis() < backUntil);
            } else {
                skipsInRow = 0;
                if (MediaHub.SPOTIFY.equals(p) && spotify.isConnected()) spotify.refresh(this::schedule);
            }
        }
        schedule();
    }

    private boolean samePkg() {
        return pkg != null && pkg.equals(hub.currentPackage());
    }

    /** Forget songs that are no longer in the app's queue (it removed them, or the queue changed). */
    private void prune() {
        List<MediaSession.QueueItem> q = hub.queue();
        if (q.isEmpty()) return;
        boolean changed = false;
        for (int i = removed.size() - 1; i >= 0; i--) {
            Song s = removed.get(i);
            boolean present = false;
            for (MediaSession.QueueItem qi : q) {
                CharSequence t = qi.getDescription().getTitle(), a = qi.getDescription().getSubtitle();
                if (s.matches(t == null ? "" : t.toString(), a == null ? "" : a.toString(), qi.getQueueId())) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                removed.remove(i);
                changed = true;
            }
        }
        if (changed) refresh();
    }

    private void skip(boolean backwards) {
        long now = SystemClock.uptimeMillis();
        if (now - skipWindowStart > 15000) {
            skipWindowStart = now;
            skipsInRow = 0;
        }
        if (++skipsInRow > 12) return;      // everything left is removed: stop, don't spin
        if (backwards) {
            backUntil = now + 3000;
            hub.previous();
        } else {
            hub.next();
        }
    }

    // --- jump past removed songs just before the current one ends -----------------------------

    private void schedule() {
        main.removeCallbacks(endCheck);
        if (removed.isEmpty() || !hub.isPlaying()) return;
        long left = hub.duration() - hub.position();
        if (hub.duration() <= 0 || left <= 0) return;
        if (nextPlan() == null) return;
        main.postDelayed(endCheck, Math.max(200, left - 2500));
    }

    private void jumpPastAtEnd() {
        if (removed.isEmpty() || !hub.isPlaying()) return;
        long left = hub.duration() - hub.position();
        if (left > 900) {
            main.postDelayed(endCheck, Math.max(100, left - 700));
            return;
        }
        Runnable plan = nextPlan();
        if (plan != null) plan.run();
    }

    /** What to do as the song ends when the next one is removed; null if the next one stays. */
    private Runnable nextPlan() {
        List<MediaSession.QueueItem> q = hub.queue();
        long active = hub.activeQueueId();
        if (!q.isEmpty() && active != MediaSession.QueueItem.UNKNOWN_ID) {
            int at = -1;
            for (int i = 0; i < q.size(); i++) if (q.get(i).getQueueId() == active) at = i;
            if (at < 0 || at + 1 >= q.size() || !removedItem(q.get(at + 1))) return null;
            for (int i = at + 2; i < q.size(); i++) {
                if (!removedItem(q.get(i))) {
                    long id = q.get(i).getQueueId();
                    return () -> hub.skipToQueueItem(id);
                }
            }
            return null;        // the rest is removed; the skip on start handles what follows
        }
        if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected()) {
            List<Track> next = spotify.upNext();
            int n = 0;
            while (n < next.size() && isRemoved(next.get(n).title, next.get(n).artist, MediaSession.QueueItem.UNKNOWN_ID)) n++;
            if (n == 0 || n == next.size()) return null;
            int skips = n + 1;
            return () -> {
                quietUntil = SystemClock.uptimeMillis() + 350L * skips + 1500;
                hub.skipForward(skips);
            };
        }
        return null;
    }

    private boolean removedItem(MediaSession.QueueItem qi) {
        CharSequence t = qi.getDescription().getTitle(), a = qi.getDescription().getSubtitle();
        return isRemoved(t == null ? "" : t.toString(), a == null ? "" : a.toString(), qi.getQueueId());
    }

    private void refresh() {
        if (ui != null) ui.refresh();
    }
}
