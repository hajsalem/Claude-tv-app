package app.wheelremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.wheelremote.ScreenView.Item;
import app.wheelremote.ScreenView.ListPage;

public class MainActivity extends Activity
        implements MediaHub.Listener, ClickWheelView.Listener, ScreenView.Status, NowPlayingPage.Modes, WorkoutPanel.Listener, Pro.Ui {

    private static final String[] LEVELS = {"Low", "Medium", "High"};
    private static final String[] SPEEDS = {"Slow", "Normal", "Fast"};
    private static final String[] LAYOUTS = {"Low", "Centered"};
    /** Classic White and Black are free; the rest come with Pro. */
    private static final int FREE_THEMES = 2;
    private static final String[] TEXT_SIZES = {"Small", "Medium", "Large"};
    private static final int[] STEPS_PER_REV = {14, 20, 28};

    private SharedPreferences prefs;
    private MediaHub hub;
    private SpotifyApi spotify;
    private ShuffleKeeper keeper;
    private QueueTrimmer trimmer;
    private Pro pro;
    private ListPage proPage;
    private Clicker clicker;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout root;
    private ScreenView screen;
    private ClickWheelView wheel;
    private WorkoutPanel workout;
    private boolean lowLayout = true;

    private NowPlayingPage nowPlaying;
    private ListPage upNextPage, settingsPage, spotifyPage;

    private String lastTrackKey = "";

    private int battery = -1;
    private long batteryAt;

    private final ShuffleKeeper.Ui uiHook = new ShuffleKeeper.Ui() {
        @Override
        public void message(String text) {
            screen.showMessage(text);
        }

        @Override
        public void refresh() {
            screen.reloadAll();
        }
    };

    private final Runnable spotifyRefresh = () -> spotify.refresh(() -> screen.reloadAll());

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Core core = Core.get(this);
        prefs = core.prefs;
        hub = core.hub;
        spotify = core.spotify;
        keeper = core.shuffle;
        trimmer = core.trimmer;
        pro = core.pro;
        clicker = new Clicker(this);

        buildUi();
        buildPages();
        applySettings();
        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        hub.addListener(this);
        keeper.setUi(uiHook);
        trimmer.setUi(uiHook);
        pro.setUi(this);
        pro.refresh();
        hub.start();
        screen.reloadAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        workout.onResume();
    }

    @Override
    protected void onStop() {
        // The session watch keeps running in the background (see MediaListener).
        hub.removeListener(this);
        keeper.setUi(null);
        trimmer.setUi(null);
        pro.setUi(null);
        workout.save();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        clicker.release();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    public void onBackPressed() {
        if (workout.isEditing()) workout.setEditing(false);
        else if (!screen.back()) super.onBackPressed();
    }

    private void handleIntent(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data == null || !"wheelremote".equals(data.getScheme())) return;
        setIntent(new Intent(this, MainActivity.class));   // don't re-handle on rotation
        spotify.handleRedirect(data, (ok, msg) -> {
            screen.showMessage(msg);
            if (ok) spotify.refresh(() -> screen.reloadAll());
            screen.reloadAll();
        });
    }

    // --- UI -----------------------------------------------------------------------------

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        // The workout card fills the room above the player when it's switched on.
        workout = new WorkoutPanel(this, prefs, this);
        LinearLayout.LayoutParams wkp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        wkp.bottomMargin = dp(14);
        root.addView(workout, wkp);

        screen = new ScreenView(this);
        screen.setStatus(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        root.addView(screen, sp);

        wheel = new ClickWheelView(this);
        wheel.setListener(this);
        root.addView(wheel, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout frame = new FrameLayout(this);
        frame.addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(frame);

        // Edge-to-edge (forced on Android 15): keep clear of the status and nav bars.
        final int side = dp(22), extra = dp(18);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = i.top;
                // While the workout is being edited, stay above the keyboard.
                bottom = Math.max(i.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom);
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            // Low layout: screen and wheel sit at the bottom, within easy reach of a thumb.
            v.setPadding(side, top + extra, side, bottom + (lowLayout ? dp(6) : extra));
            return insets;
        });
    }

    // --- Pro ------------------------------------------------------------------------------------

    private int themeIndex() {
        int t = prefs.getInt("theme", 0);
        return t >= FREE_THEMES && !pro.has() ? 0 : t;
    }

    /** A menu row that opens its page with Pro, or the Pro page without. */
    private Item proItem(String label, Runnable open) {
        if (pro.has()) return new Item(label).arrow().action(open);
        return new Item(label).detail("Pro").action(() -> screen.push(proPage));
    }

    private void openSpotify() {
        if (pro.has()) screen.push(spotifyPage);
        else screen.push(proPage);
    }

    private List<Item> proItems() {
        List<Item> l = new ArrayList<>();
        if (pro.has()) {
            l.add(new Item("Pro is unlocked").sub(Pro.personalBuild() ? "Personal build: everything is on" : "Thank you!"));
        } else {
            String price = pro.price();
            l.add(new Item("Unlock Pro").detail(price)
                    .sub(pro.isPending() ? "Payment pending" : "One-time purchase. No ads, no subscription")
                    .action(() -> pro.buy(this)));
        }
        l.add(new Item("All 6 themes").sub("Silver, Red, Blue and Midnight too"));
        l.add(new Item("Unlimited workouts").sub("Push, Pull, Legs, Cardio, Rest day…"));
        l.add(new Item("Remove songs from Up Next").sub("Just for this playback"));
        l.add(new Item("Search").sub("Find and play songs"));
        l.add(new Item("Library").sub("Browse your music apps' playlists"));
        l.add(new Item("Spotify Up Next & playlists").sub("With your Spotify account"));
        l.add(new Item("Keep shuffle on").sub("Across playlist changes"));
        if (!pro.has()) l.add(new Item("Restore purchase").sub("Bought it before? Check again").action(pro::restore));
        return l;
    }

    @Override
    public void proChanged() {
        applySettings();
        screen.reloadAll();
    }

    @Override
    public void proMessage(String text) {
        screen.showMessage(text);
    }

    @Override
    public boolean workoutsUnlimited() {
        return pro.has();
    }

    @Override
    public void onWorkoutNeedsPro() {
        if (workout.isEditing()) workout.setEditing(false);
        screen.push(proPage);
    }

    // --- WorkoutPanel.Listener ----------------------------------------------------------------

    @Override
    public void onWorkoutEditing(boolean editing) {
        // Typing needs the room: the player steps aside until Done.
        screen.setVisibility(editing ? View.GONE : View.VISIBLE);
        wheel.setVisibility(editing ? View.GONE : View.VISIBLE);
        root.requestApplyInsets();
    }

    @Override
    public void onWorkoutTick() {
        clicker.press();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void applySettings() {
        Theme theme = Theme.get(themeIndex());
        screen.setTheme(theme);
        wheel.setTheme(theme);
        workout.setTheme(theme);
        workout.setTextSizeLevel(prefs.getInt("workout_size", 1));
        boolean workoutOn = prefs.getBoolean("workout_on", true);
        if (!workoutOn) workout.setEditing(false);
        workout.setVisibility(workoutOn ? View.VISIBLE : View.GONE);
        root.setBackgroundColor(theme.body);
        Window w = getWindow();
        w.getDecorView().setBackgroundColor(theme.body);
        w.setStatusBarColor(theme.body);
        w.setNavigationBarColor(theme.body);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(theme.lightBody ? mask : 0, mask);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            View d = w.getDecorView();
            int vis = d.getSystemUiVisibility();
            d.setSystemUiVisibility(theme.lightBody ? (vis | flags) : (vis & ~flags));
        }

        // With the workout card above, the player always sits at the bottom.
        applyLayout(workoutOn || prefs.getInt("layout", 0) == 0);

        clicker.sound = prefs.getBoolean("sound", true);
        clicker.haptics = prefs.getBoolean("haptics", true);
        clicker.setVolumeLevel(prefs.getInt("click_volume", 1));
        wheel.setStepsPerRev(STEPS_PER_REV[clamp(prefs.getInt("speed", 1), 0, 2)]);

        if (prefs.getBoolean("keep_on", false)) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Low: everything at the bottom, free space on top. Centered: the wheel fills the middle. */
    private void applyLayout(boolean low) {
        lowLayout = low;
        root.setGravity(low ? Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL : Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams wp = low
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        wp.topMargin = dp(low ? 14 : 20);
        wheel.setLayoutParams(wp);
        root.requestApplyInsets();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // --- pages ------------------------------------------------------------------------------

    private void buildPages() {
        nowPlaying = new NowPlayingPage(hub, screen, this);

        upNextPage = new UpNextPage();
        upNextPage.selectPlayingOnShow()
                .onShow(() -> {
                    if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected()) spotifyRefresh.run();
                });

        ListPage history = new ListPage("Recently Played", true, this::historyItems);
        ListPage library = new ListPage("Library", false, this::libraryItems);
        ListPage sources = new ListPage("Sources", true, this::sourceItems);
        ListPage themes = new ListPage("Theme", false, this::themeItems);
        spotifyPage = new ListPage("Spotify", true, this::spotifyItems);
        settingsPage = new ListPage("Settings", false, () -> settingsItems(themes));
        proPage = new ListPage("ClickWheel Pro", true, this::proItems);

        ListPage rootPage = new ListPage("ClickWheel", false, () -> {
            List<Item> l = new ArrayList<>();
            if (!hub.hasAccess()) {
                l.add(new Item("Allow access").detail("Needed").action(this::openAccessSettings));
            }
            l.add(new Item("Now Playing").arrow().action(() -> screen.push(nowPlaying)));
            l.add(proItem("Search", () -> screen.push(new SearchPage())));
            l.add(proItem("Library", () -> screen.push(library)));
            l.add(new Item("Up Next").arrow().action(() -> screen.push(upNextPage)));
            l.add(new Item("Recently Played").arrow().action(() -> screen.push(history)));
            int sh = shuffle();
            l.add(new Item("Shuffle").detail(sh == 1 ? "On" : sh == 0 ? "Off" : "–")
                    .action(() -> setShuffle(shuffle() != 1)));
            int rep = repeat();
            l.add(new Item("Repeat").detail(rep == 1 ? "One" : rep == 2 ? "All" : rep == 0 ? "Off" : "–")
                    .action(() -> setRepeat((Math.max(0, repeat()) + 1) % 3)));
            l.add(new Item("Sources").arrow().action(() -> screen.push(sources)));
            l.add(new Item("Settings").arrow().action(() -> screen.push(settingsPage)));
            if (!pro.has()) l.add(new Item("Get ClickWheel Pro").arrow().action(() -> screen.push(proPage)));
            return l;
        });
        screen.setRoot(rootPage);
    }

    /** A row of Up Next, with the song it stands for (null for notes and buttons). */
    private static final class Row {
        final Item item;
        final QueueTrimmer.Song song;

        Row(Item item, QueueTrimmer.Song song) {
            this.item = item;
            this.song = song;
        }

        String key() {
            return song.queueId != MediaSession.QueueItem.UNKNOWN_ID
                    ? "#" + song.queueId : song.title + "\n" + song.artist;
        }
    }

    private List<Row> upNextRows() {
        List<Row> l = new ArrayList<>();
        MediaController c = hub.current();
        if (c == null) {
            l.add(new Row(new Item(hub.hasAccess() ? "Nothing playing" : "Allow access first")
                    .sub(hub.hasAccess() ? "Start music in Spotify or YouTube Music" : "Main menu → Allow access"), null));
            return l;
        }
        String pkg = c.getPackageName();

        // 1) The app shares its queue through the media session (YouTube Music and most players).
        List<MediaSession.QueueItem> q = hub.queue();
        if (!q.isEmpty()) {
            long active = hub.activeQueueId();
            for (MediaSession.QueueItem qi : q) {
                CharSequence title = qi.getDescription().getTitle();
                CharSequence sub = qi.getDescription().getSubtitle();
                long id = qi.getQueueId();
                QueueTrimmer.Song song = new QueueTrimmer.Song(title == null ? "" : title.toString(),
                        sub == null ? "" : sub.toString(), id);
                if (trimmer.isRemoved(song.title, song.artist, id)) continue;
                l.add(new Row(new Item(song.title)
                        .sub(song.artist)
                        .playing(id == active)
                        .action(() -> {
                            hub.skipToQueueItem(id);
                            screen.push(nowPlaying);
                        }), song));
            }
            return l;
        }

        // 2) Spotify: read the queue from the Web API if connected.
        if (MediaHub.SPOTIFY.equals(pkg)) {
            if (!spotify.isConnected() || !pro.has()) {
                l.add(new Row(new Item("Spotify doesn't share its queue").sub(pro.has()
                        ? "Connect your account to see Up Next" : "Spotify Up Next is part of Pro"), null));
                l.add(new Row(new Item("Connect Spotify").arrow().action(() -> openSpotify()), null));
                return l;
            }
            Track now = spotify.nowPlaying();
            if (now != null && !trimmer.isRemoved(now.title, now.artist, MediaSession.QueueItem.UNKNOWN_ID)) {
                l.add(new Row(new Item(now.title).sub(now.artist).playing(true),
                        new QueueTrimmer.Song(now.title, now.artist, MediaSession.QueueItem.UNKNOWN_ID)));
            }
            List<Track> next = spotify.upNext();
            for (int i = 0; i < next.size(); i++) {
                Track t = next.get(i);
                final int skips = i + 1;
                if (trimmer.isRemoved(t.title, t.artist, MediaSession.QueueItem.UNKNOWN_ID)) continue;
                l.add(new Row(new Item(t.title).sub(t.artist).action(() -> {
                    trimmer.passThrough(350L * skips + 1500);
                    hub.skipForward(skips);
                    screen.showMessage(skips == 1 ? "Skipping to it" : "Skipping " + skips + " songs");
                    screen.push(nowPlaying);
                    main.removeCallbacks(spotifyRefresh);
                    main.postDelayed(spotifyRefresh, 350L * skips + 1500);
                }), new QueueTrimmer.Song(t.title, t.artist, MediaSession.QueueItem.UNKNOWN_ID)));
            }
            if (l.isEmpty()) {
                Item it;
                if (spotify.error() != null) it = new Item("Couldn't load the queue").sub(spotify.error());
                else if (spotify.isLoading() || !spotify.hasFetched()) it = new Item("Loading…");
                else it = new Item("Queue is empty");
                l.add(new Row(it, null));
            }
            return l;
        }

        // 3) Nothing to show.
        l.add(new Row(new Item(hub.appLabel(pkg) + " doesn't share its queue").sub("Recently Played still works"), null));
        if (!hub.title().isEmpty()) l.add(new Row(new Item(hub.title()).sub(hub.artist()).playing(true), null));
        return l;
    }

    /**
     * Up Next. Hold the centre button on a song (or pick "Remove songs…") to select songs, tick
     * more with the centre button, then "Remove". Only this playback changes, never the playlist.
     */
    private final class UpNextPage extends ListPage {
        boolean selecting;
        final Map<String, QueueTrimmer.Song> picked = new LinkedHashMap<>();

        UpNextPage() {
            super("Up Next", true, () -> null);
        }

        @Override
        String title() {
            return selecting ? "Select Songs" : "Up Next";
        }

        @Override
        void reload() {
            items = build();
            sel = Math.max(0, Math.min(sel, items.size() - 1));
        }

        private List<Item> build() {
            List<Row> rows = upNextRows();
            List<Item> l = new ArrayList<>();
            int songs = 0;
            for (Row r : rows) if (r.song != null) songs++;
            if (selecting) {
                int n = picked.size();
                l.add(new Item(n == 0 ? "Remove" : "Remove " + n + (n == 1 ? " song" : " songs"))
                        .sub(n == 0 ? "Press the centre button to tick songs" : "Just from this playback")
                        .action(this::removePicked));
            }
            for (Row r : rows) {
                Item it = r.item;
                if (r.song != null) {
                    String key = r.key();
                    QueueTrimmer.Song song = r.song;
                    if (selecting) {
                        it.detail(picked.containsKey(key) ? "✓" : "");
                        it.action(() -> toggle(key, song));
                        it.onHold(() -> toggle(key, song));
                    } else {
                        it.onHold(() -> {
                            if (pro.has()) startSelect(key, song);
                            else screen.push(proPage);
                        });
                    }
                }
                l.add(it);
            }
            if (selecting) {
                l.add(new Item("Cancel").action(this::stopSelect));
            } else {
                if (songs > 0) l.add(new Item("Remove songs…").sub("Skip songs in this playback only")
                        .detail(pro.has() ? null : "Pro")
                        .action(() -> {
                            if (pro.has()) startSelect(null, null);
                            else screen.push(proPage);
                        }));
                int gone = trimmer.count();
                if (gone > 0) {
                    l.add(new Item("Restore removed songs")
                            .sub(gone + (gone == 1 ? " song" : " songs") + " left out of this playback")
                            .action(() -> {
                                trimmer.restore();
                                screen.showMessage("Restored");
                            }));
                }
            }
            return l;
        }

        private void toggle(String key, QueueTrimmer.Song song) {
            if (picked.remove(key) == null) picked.put(key, song);
            reload();
        }

        private void startSelect(String key, QueueTrimmer.Song song) {
            selecting = true;
            picked.clear();
            if (key != null) picked.put(key, song);
            if (key != null) sel += 1;          // the "Remove" row goes on top
            else sel = 1;                       // from the footer: start at the first song
            top = Math.max(0, Math.min(top, sel - 1));
            reload();
            screen.showMessage(key != null ? "Tick more songs, then Remove" : "Tick songs, then Remove");
        }

        private void stopSelect() {
            selecting = false;
            picked.clear();
            sel = Math.max(0, sel - 1);
            reload();
        }

        private void removePicked() {
            int n = picked.size();
            if (n == 0) {
                screen.showMessage("Tick songs first");
                return;
            }
            int byApp = trimmer.remove(new ArrayList<>(picked.values()));
            selecting = false;
            picked.clear();
            sel = 0;
            top = 0;
            reload();
            String what = n == 1 ? "1 song" : n + " songs";
            screen.showMessage(byApp >= n ? "Removed " + what + " from this playback"
                    : "Removed " + what + ". They'll be skipped this time round");
        }

        @Override
        boolean onBack() {
            if (!selecting) return false;
            stopSelect();
            return true;
        }

        @Override
        void onHide() {
            if (selecting) {
                selecting = false;
                picked.clear();
            }
        }
    }

    private List<Item> historyItems() {
        List<Item> l = new ArrayList<>();
        Track now = hub.hasSession() ? new Track(hub.title(), hub.artist(), hub.currentPackage()) : null;
        for (Track t : hub.history()) {
            String sub = t.artist.isEmpty() ? hub.appLabel(t.pkg) : t.artist + " · " + hub.appLabel(t.pkg);
            l.add(new Item(t.title).sub(sub).playing(t.sameSong(now)).action(() -> jumpTo(t)));
        }
        if (l.isEmpty()) l.add(new Item("Nothing yet").sub("Songs show up here as they play"));
        return l;
    }

    /** Recently Played → play it again, if the current app's queue still has it. */
    private void jumpTo(Track t) {
        for (MediaSession.QueueItem qi : hub.queue()) {
            CharSequence title = qi.getDescription().getTitle();
            if (title != null && title.toString().equals(t.title)) {
                hub.skipToQueueItem(qi.getQueueId());
                screen.push(nowPlaying);
                return;
            }
        }
        screen.showMessage("Can't jump back to that song from here");
    }

    private List<Item> sourceItems() {
        List<Item> l = new ArrayList<>();
        String pinned = hub.pinnedPackage();
        l.add(new Item("Automatic").sub("Follow whatever is playing")
                .detail(pinned == null ? "✓" : null)
                .action(() -> {
                    hub.pin(null);
                    screen.reloadAll();
                }));
        for (MediaController c : hub.sessions()) {
            String pkg = c.getPackageName();
            PlaybackState s = c.getPlaybackState();
            String state = s == null ? "Idle"
                    : s.getState() == PlaybackState.STATE_PLAYING ? "Playing"
                    : s.getState() == PlaybackState.STATE_PAUSED ? "Paused" : "Idle";
            boolean isCurrent = pkg.equals(hub.currentPackage());
            l.add(new Item(hub.appLabel(pkg)).sub(state + (isCurrent ? " · controlling" : ""))
                    .detail(pkg.equals(pinned) ? "✓" : null)
                    .action(() -> {
                        hub.pin(pkg);
                        screen.reloadAll();
                    }));
        }
        if (hub.sessions().isEmpty()) {
            l.add(new Item(hub.hasAccess() ? "No music apps running" : "Allow access first")
                    .sub(hub.hasAccess() ? "Open Spotify or YouTube Music and play something" : "Main menu → Allow access"));
        }
        return l;
    }

    private List<Item> themeItems() {
        List<Item> l = new ArrayList<>();
        int cur = prefs.getInt("theme", 0);
        for (int i = 0; i < Theme.ALL.length; i++) {
            final int idx = i;
            boolean locked = i >= FREE_THEMES && !pro.has();
            l.add(new Item(Theme.ALL[i].name).detail(locked ? "Pro" : i == cur ? "✓" : null).action(() -> {
                if (idx >= FREE_THEMES && !pro.has()) {
                    screen.push(proPage);
                    return;
                }
                prefs.edit().putInt("theme", idx).apply();
                applySettings();
                screen.reloadAll();
            }));
        }
        return l;
    }

    private List<Item> settingsItems(ListPage themes) {
        List<Item> l = new ArrayList<>();
        l.add(new Item("ClickWheel Pro").detail(pro.has() ? "On" : "Get").arrow()
                .action(() -> screen.push(proPage)));
        l.add(new Item("Theme").detail(Theme.get(themeIndex()).name).arrow()
                .action(() -> screen.push(themes)));
        l.add(toggle("Clicker", "sound", true));
        l.add(cycle("Click volume", "click_volume", LEVELS));
        l.add(toggle("Haptics", "haptics", true));
        l.add(cycle("Wheel speed", "speed", SPEEDS));
        l.add(prefs.getBoolean("workout_on", true)
                ? new Item("Layout").detail("Low").sub("Workout card is on")
                : cycleFrom0("Layout", "layout", LAYOUTS));
        l.add(toggle("Workout card", "workout_on", true));
        l.add(cycle("Workout text", "workout_size", TEXT_SIZES));
        l.add(toggle("Keep screen on", "keep_on", false));
        l.add(pro.has() ? toggle("Keep shuffle on", "keep_shuffle", true)
                : new Item("Keep shuffle on").detail("Pro").action(() -> screen.push(proPage)));
        l.add(new Item("Spotify Up Next").detail(spotify.isConnected() ? "On" : "Off").arrow()
                .action(() -> openSpotify()));
        l.add(new Item("Notification access").detail(hub.hasAccess() ? "On" : "Off")
                .action(this::openAccessSettings));
        return l;
    }

    private Item toggle(String label, String key, boolean def) {
        boolean on = prefs.getBoolean(key, def);
        return new Item(label).detail(on ? "On" : "Off").action(() -> {
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            applySettings();
            screen.reloadAll();
        });
    }

    /** Like cycle(), for settings whose default is the first value. */
    private Item cycleFrom0(String label, String key, String[] values) {
        int v = clamp(prefs.getInt(key, 0), 0, values.length - 1);
        return new Item(label).detail(values[v]).action(() -> {
            prefs.edit().putInt(key, (clamp(prefs.getInt(key, 0), 0, values.length - 1) + 1) % values.length).apply();
            applySettings();
            screen.reloadAll();
        });
    }

    private Item cycle(String label, String key, String[] values) {
        int v = clamp(prefs.getInt(key, 1), 0, values.length - 1);
        return new Item(label).detail(values[v]).action(() -> {
            int n = (clamp(prefs.getInt(key, 1), 0, values.length - 1) + 1) % values.length;
            prefs.edit().putInt(key, n).apply();
            applySettings();
            screen.reloadAll();
        });
    }

    private List<Item> spotifyItems() {
        List<Item> l = new ArrayList<>();
        String id = spotify.clientId();
        l.add(new Item("Client ID").sub(id.isEmpty() ? "Not set — press to enter" : id)
                .action(this::askClientId));
        if (!id.isEmpty()) {
            if (spotify.isConnected() && !spotify.hasFullAccess()) {
                l.add(new Item("Reconnect").sub("Needed for playlists and shuffle").action(this::connectSpotify));
            }
            if (spotify.isConnected()) {
                l.add(new Item("Disconnect").sub("Connected").action(() -> {
                    spotify.disconnect();
                    screen.reloadAll();
                }));
            } else {
                l.add(new Item("Connect").sub("Sign in to Spotify in the browser").action(this::connectSpotify));
            }
        }
        l.add(new Item("How to set up").sub("developer.spotify.com → Create app"));
        l.add(new Item("Redirect URI").sub(SpotifyApi.REDIRECT_URI));
        l.add(new Item("Used for").sub("Up Next, Playlists, shuffle and repeat"));
        l.add(new Item("Playing from here").sub("Needs Spotify Premium"));
        return l;
    }

    private void askClientId() {
        EditText et = new EditText(this);
        et.setSingleLine();
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setHint("Client ID");
        et.setText(spotify.clientId());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(4), dp(22), 0);
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Spotify Client ID")
                .setMessage("At developer.spotify.com create an app (Web API), add the redirect URI\n"
                        + SpotifyApi.REDIRECT_URI + "\nand paste the app's Client ID here.")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    spotify.setClientId(et.getText().toString().trim());
                    screen.reloadAll();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void connectSpotify() {
        try {
            startActivity(spotify.authorizeIntent());
        } catch (ActivityNotFoundException e) {
            screen.showMessage("No browser found");
        }
    }

    private void openAccessSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            screen.showMessage("Turn on ClickWheel, then come back");
        } catch (ActivityNotFoundException e) {
            screen.showMessage("Open Settings → Notification access");
        }
    }

    // --- Library ----------------------------------------------------------------------------

    private List<Item> libraryItems() {
        List<Item> l = new ArrayList<>();
        Map<String, ComponentName> apps = LibraryBrowser.findApps(this);
        List<String> pkgs = new ArrayList<>(apps.keySet());
        if (spotify.hasFullAccess() && !pkgs.contains(MediaHub.SPOTIFY)) pkgs.add(MediaHub.SPOTIFY);
        String cur = hub.currentPackage();
        pkgs.sort((a, b) -> {
            int ra = rank(a, cur), rb = rank(b, cur);
            if (ra != rb) return ra - rb;
            return hub.appLabel(a).compareToIgnoreCase(hub.appLabel(b));
        });
        for (String pkg : pkgs) {
            String label = hub.appLabel(pkg);
            l.add(new Item(label).arrow().action(() -> openLibrary(pkg, apps.get(pkg))));
        }
        if (l.isEmpty()) l.add(new Item("No music apps with a library"));
        return l;
    }

    private static int rank(String pkg, String current) {
        if (pkg.equals(current)) return 0;
        if (MediaHub.SPOTIFY.equals(pkg)) return 1;
        if (MediaHub.YT_MUSIC.equals(pkg)) return 2;
        return 3;
    }

    private void openLibrary(String pkg, ComponentName component) {
        if (MediaHub.SPOTIFY.equals(pkg) && spotify.hasFullAccess()) {
            screen.push(spotifyPlaylistsPage());
            return;
        }
        if (component == null) {
            openSpotify();
            return;
        }
        LibraryBrowser b = new LibraryBrowser(this, component);
        screen.push(browsePage(b, null, hub.appLabel(pkg), pkg, null, true));
    }

    private static final class BrowseState {
        List<MediaBrowser.MediaItem> items;
        String error;
        boolean started;
    }

    /** One folder of an app's library (through Android's MediaBrowser). */
    private ListPage browsePage(LibraryBrowser b, String parentId, String title, String pkg,
                                MediaBrowser.MediaItem parent, boolean root) {
        BrowseState st = new BrowseState();
        ListPage page = new ListPage(title, true, () -> {
            List<Item> l = new ArrayList<>();
            if (st.error != null) {
                if ("refused".equals(st.error)) {
                    l.add(new Item(hub.appLabel(pkg) + " won't share its library")
                            .sub("It only lets approved apps (like Android Auto) browse"));
                    if (MediaHub.SPOTIFY.equals(pkg)) {
                        l.add(new Item(spotify.isConnected() ? "Reconnect Spotify for playlists" : "Use your Spotify account")
                                .arrow().action(() -> openSpotify()));
                    }
                } else {
                    l.add(new Item("Couldn't open this").sub(st.error));
                }
                return l;
            }
            if (st.items == null) {
                l.add(new Item("Loading…"));
                return l;
            }
            if (parent != null && parent.isPlayable()) {
                l.add(new Item("Play").action(() -> playItem(b, parent, false)));
                l.add(new Item("Shuffle play").action(() -> playItem(b, parent, true)));
            }
            for (MediaBrowser.MediaItem mi : st.items) {
                CharSequence t = mi.getDescription().getTitle();
                CharSequence sub = mi.getDescription().getSubtitle();
                Item it = new Item(t == null ? "" : t.toString()).sub(sub == null ? null : sub.toString());
                if (mi.isBrowsable()) {
                    it.arrow().action(() -> screen.push(browsePage(b, mi.getMediaId(), it.label, pkg, mi, false)));
                } else if (mi.isPlayable()) {
                    it.action(() -> playItem(b, mi, false));
                }
                l.add(it);
            }
            if (l.isEmpty()) l.add(new Item("Empty"));
            return l;
        });
        page.onShow(() -> {
            if (st.started) return;
            st.started = true;
            b.load(parentId, (items, error) -> {
                st.items = items;
                st.error = error;
                screen.reloadAll();
            });
        });
        if (root) page.onHide(b::disconnect);
        return page;
    }

    private void playItem(LibraryBrowser b, MediaBrowser.MediaItem item, boolean shuffle) {
        trimmer.clear();
        b.play(item, () -> screen.showMessage("Couldn't play that"));
        // The app becomes the playing session a moment later; then switch shuffle on.
        if (shuffle) {
            keeper.want();
            main.postDelayed(() -> keeper.apply(true, false), 1200);
        }
        screen.push(nowPlaying);
    }

    // --- Spotify playlists (Web API) ---------------------------------------------------------

    private ListPage spotifyPlaylistsPage() {
        ListPage page = new ListPage("Playlists", true, () -> {
            List<Item> l = new ArrayList<>();
            if (spotify.playlistsError() != null && spotify.playlists().isEmpty()) {
                l.add(new Item("Couldn't load playlists").sub(spotify.playlistsError()));
                return l;
            }
            if (!spotify.playlistsLoaded()) {
                l.add(new Item("Loading…"));
                return l;
            }
            for (SpotifyApi.Playlist p : spotify.playlists()) {
                String sub = p.tracks >= 0 ? p.tracks + " songs" : "";
                if (!p.owner.isEmpty()) sub += (sub.isEmpty() ? "" : " · ") + p.owner;
                l.add(new Item(p.name).sub(sub).arrow().action(() -> screen.push(spotifyPlaylistPage(p))));
            }
            if (l.isEmpty()) l.add(new Item("No playlists"));
            return l;
        });
        page.onShow(() -> spotify.loadPlaylists(screen::reloadAll));
        return page;
    }

    private static final class TracksState {
        List<Track> tracks;
        String error;
    }

    private ListPage spotifyPlaylistPage(SpotifyApi.Playlist p) {
        TracksState st = new TracksState();
        ListPage page = new ListPage(p.name, true, () -> {
            List<Item> l = new ArrayList<>();
            l.add(new Item("Play").action(() -> spotifyPlay(p.uri, -1, false)));
            l.add(new Item("Shuffle play").action(() -> spotifyPlay(p.uri, -1, true)));
            if (st.error != null) l.add(new Item("Couldn't load songs").sub(st.error));
            else if (st.tracks == null) l.add(new Item("Loading songs…"));
            else {
                for (int i = 0; i < st.tracks.size(); i++) {
                    Track t = st.tracks.get(i);
                    final int index = i;
                    l.add(new Item(t.title).sub(t.artist).action(() -> spotifyPlay(p.uri, index, false)));
                }
            }
            return l;
        });
        page.onShow(() -> spotify.loadPlaylistTracks(p.id, (tracks, error) -> {
            st.tracks = tracks;
            st.error = error;
            screen.reloadAll();
        }));
        return page;
    }

    private void spotifyPlay(String uri, int offset, boolean shuffle) {
        trimmer.clear();
        screen.push(nowPlaying);
        Runnable start = () -> spotify.play(uri, offset, (ok, msg) -> {
            if (!ok) spotifyFallback(uri, msg);
        });
        if (shuffle) {
            keeper.want();
            spotify.setShuffle(true, (ok, msg) -> start.run());
        }
        else start.run();
    }

    /** Web API playback failed (usually: not Premium). Try the app itself instead. */
    private void spotifyFallback(String uri, String why) {
        if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && hub.playFromUri(Uri.parse(uri))) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(MediaHub.SPOTIFY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            screen.showMessage((why != null ? why + ". " : "") + "Opened it in Spotify");
        } catch (ActivityNotFoundException e) {
            screen.showMessage(why != null ? why : "Couldn't start Spotify");
        }
    }

    // --- Search ---------------------------------------------------------------------------------

    private static final String[] KEYS;

    static {
        List<String> k = new ArrayList<>();
        k.add("Results");
        for (char c = 'A'; c <= 'Z'; c++) k.add(String.valueOf(c));
        for (char c = '0'; c <= '9'; c++) k.add(String.valueOf(c));
        k.add("Space");
        k.add("Del");
        k.add("Keyboard");
        KEYS = k.toArray(new String[0]);
    }

    /**
     * Click-wheel search: scroll along a strip of letters at the bottom, press the centre to
     * add one; results fill in above. Scroll back past A (to "Results") to go into them,
     * Menu to come back to typing. Hold the centre to delete a letter.
     */
    private final class SearchPage extends ScreenView.Page {
        final StringBuilder query = new StringBuilder();
        int key = 1;                       // "A"
        boolean inResults;
        final ListPage results = new ListPage("", true, this::resultItems);

        boolean searching;
        int generation;
        List<Track> spTracks = Collections.emptyList();
        List<SpotifyApi.Playlist> spLists = Collections.emptyList();
        List<MediaBrowser.MediaItem> libItems;
        LibraryBrowser browser;
        String browserPkg;
        final Runnable runSearch = this::runSearch;
        final RectF box = new RectF();

        SearchPage() {
            super("Search");
            results.rowsOverride = 3;
            results.focused = false;
        }

        @Override
        void onShow() {
            // The playing app's own search, when it lets other apps browse (Spotify and
            // YouTube Music don't, so don't bother asking them).
            String pkg = hub.currentPackage();
            if (pkg != null && !MediaHub.SPOTIFY.equals(pkg) && !MediaHub.YT_MUSIC.equals(pkg)) {
                ComponentName cn = LibraryBrowser.findApps(MainActivity.this).get(pkg);
                if (cn != null) {
                    browser = new LibraryBrowser(MainActivity.this, cn);
                    browserPkg = pkg;
                }
            }
            results.reload();
        }

        @Override
        void onHide() {
            main.removeCallbacks(runSearch);
            generation++;
            if (browser != null) browser.disconnect();
            browser = null;
        }

        @Override
        void reload() {
            results.reload();
        }

        @Override
        boolean onWheel(int dir) {
            if (inResults) return results.onWheel(dir);
            key = (key + dir + KEYS.length) % KEYS.length;
            return true;
        }

        @Override
        void onSelect() {
            if (inResults) {
                results.onSelect();
                return;
            }
            String k = KEYS[key];
            switch (k) {
                case "Results":
                    if (query.length() == 0 || results.items.isEmpty()) {
                        screen.showMessage("Type something first");
                    } else {
                        inResults = true;
                        results.focused = true;
                        results.sel = 0;
                        results.top = 0;
                    }
                    return;
                case "Space":
                    if (query.length() > 0 && query.charAt(query.length() - 1) != ' ') query.append(' ');
                    break;
                case "Del":
                    if (query.length() > 0) query.setLength(query.length() - 1);
                    break;
                case "Keyboard":
                    openKeyboard();
                    return;
                default:
                    query.append(k.toLowerCase());
            }
            queryChanged();
        }

        @Override
        boolean onSelectLong() {
            if (inResults) return results.onSelectLong();
            if (query.length() == 0) return false;
            query.setLength(query.length() - 1);
            queryChanged();
            return true;
        }

        @Override
        boolean onBack() {
            if (!inResults) return false;
            inResults = false;
            results.focused = false;
            return true;
        }

        private void openKeyboard() {
            EditText et = new EditText(MainActivity.this);
            et.setSingleLine();
            et.setText(query);
            et.setSelection(et.length());
            FrameLayout frame = new FrameLayout(MainActivity.this);
            frame.setPadding(dp(22), dp(4), dp(22), 0);
            frame.addView(et);
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Search")
                    .setView(frame)
                    .setPositiveButton("Search", (d, w) -> {
                        query.setLength(0);
                        query.append(et.getText().toString().trim());
                        queryChanged();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            et.requestFocus();
        }

        private void queryChanged() {
            main.removeCallbacks(runSearch);
            generation++;
            spTracks = Collections.emptyList();
            spLists = Collections.emptyList();
            libItems = null;
            searching = !query.toString().trim().isEmpty() && (spotify.isConnected() || browser != null);
            if (searching) main.postDelayed(runSearch, 700);
            results.sel = 0;
            results.top = 0;
            results.reload();
            screen.invalidate();
        }

        private void runSearch() {
            String q = query.toString().trim();
            if (q.isEmpty()) return;
            final int gen = ++generation;
            final int[] outstanding = {0};
            Runnable oneDone = () -> {
                if (gen != generation) return;
                if (--outstanding[0] <= 0) searching = false;
                results.reload();
                screen.invalidate();
            };
            if (spotify.isConnected()) {
                outstanding[0]++;
                spotify.search(q, (tracks, playlists, error) -> {
                    if (gen != generation) return;
                    spTracks = tracks;
                    spLists = playlists;
                    oneDone.run();
                });
            }
            if (browser != null) {
                outstanding[0]++;
                browser.search(q, (items, error) -> {
                    if (gen != generation) return;
                    libItems = items;
                    oneDone.run();
                });
            }
            if (outstanding[0] == 0) searching = false;
        }

        /** The app "Play “…”" asks: what's playing now, else the last app that played. */
        private String playPkg() {
            String pkg = hub.currentPackage();
            if (pkg == null && !hub.history().isEmpty()) pkg = hub.history().get(0).pkg;
            return pkg;
        }

        private List<Item> resultItems() {
            List<Item> l = new ArrayList<>();
            String q = query.toString().trim();
            if (q.isEmpty()) return l;
            String lq = q.toLowerCase();

            String pkg = playPkg();
            if (pkg != null) {
                String label = hub.appLabel(pkg);
                l.add(new Item("Play “" + q + "”").sub("Ask " + label + " to find it").action(() -> {
                    trimmer.clear();
                    if (hub.playFromSearch(pkg, q)) screen.push(nowPlaying);
                    else screen.showMessage("Couldn't ask " + label);
                }));
            }
            if (libItems != null && browser != null) {
                String label = hub.appLabel(browserPkg);
                for (MediaBrowser.MediaItem mi : libItems) {
                    CharSequence t = mi.getDescription().getTitle();
                    CharSequence sub = mi.getDescription().getSubtitle();
                    String title = t == null ? "" : t.toString();
                    String by = sub == null ? "" : sub.toString();
                    Item it = new Item(title).sub(by.isEmpty() ? label : by + " · " + label);
                    if (mi.isBrowsable()) {
                        it.arrow().action(() -> screen.push(browsePage(browser, mi.getMediaId(), title, browserPkg, mi, false)));
                    } else {
                        it.action(() -> {
                            trimmer.clear();
                            if (browser == null) return;
                            browser.play(mi, () -> screen.showMessage("Couldn't play that"));
                            screen.push(nowPlaying);
                        });
                    }
                    l.add(it);
                }
            }
            for (Track t : spTracks) {
                l.add(new Item(t.title).sub(t.artist + " · Spotify").action(() -> playSpotifyTrack(t)));
            }
            for (SpotifyApi.Playlist p : spLists) {
                l.add(new Item(p.name).sub("Spotify playlist" + (p.owner.isEmpty() ? "" : " · " + p.owner)).arrow()
                        .action(() -> screen.push(spotifyPlaylistPage(p))));
            }
            for (Track t : hub.history()) {
                if (t.title.toLowerCase().contains(lq) || t.artist.toLowerCase().contains(lq)) {
                    l.add(new Item(t.title).sub(t.artist + " · Recently Played").action(() -> {
                        trimmer.clear();
                        if (hub.playFromSearch(t.pkg, t.artist.isEmpty() ? t.title : t.title + " " + t.artist)) {
                            screen.push(nowPlaying);
                        }
                    }));
                }
            }
            if (searching) l.add(new Item("Searching…"));
            return l;
        }

        private void playSpotifyTrack(Track t) {
            trimmer.clear();
            screen.push(nowPlaying);
            String q = t.artist.isEmpty() ? t.title : t.title + " " + t.artist;
            if (spotify.hasFullAccess() && t.uri != null) {
                spotify.playUris(Collections.singletonList(t.uri), 0, (ok, msg) -> {
                    if (!ok && !hub.playFromSearch(MediaHub.SPOTIFY, q)) screen.showMessage(msg);
                });
            } else if (!hub.playFromSearch(MediaHub.SPOTIFY, q)) {
                screen.showMessage("Couldn't ask Spotify");
            }
        }

        @Override
        void draw(ScreenView v, Canvas c, RectF r) {
            Theme t = v.theme();
            float pad = r.width() * 0.04f;
            float qh = r.height() * 0.17f;
            float sh = r.height() * 0.19f;

            // Query box.
            box.set(r.left + pad, r.top + pad * 0.6f, r.right - pad, r.top + pad * 0.6f + qh);
            v.stroke.setColor(inResults ? t.barTrack : t.hlBottom);
            v.stroke.setStrokeWidth(Math.max(1f, v.dp(1.2f)));
            c.drawRoundRect(box, qh / 2, qh / 2, v.stroke);
            float tx = box.left + qh * 0.45f;
            float maxW = box.width() - qh * 0.9f;
            if (query.length() == 0) {
                v.regular.setTextSize(qh * 0.42f);
                v.regular.setColor(t.subText);
                c.drawText("Search", tx, ScreenView.baseline(box.centerY(), v.regular), v.regular);
            } else {
                v.bold.setTextSize(qh * 0.48f);
                v.bold.setColor(t.text);
                String shown = TextUtils.ellipsize(query.toString(), v.bold, maxW - v.dp(6), TextUtils.TruncateAt.START).toString();
                float base = ScreenView.baseline(box.centerY(), v.bold);
                c.drawText(shown, tx, base, v.bold);
                tx += v.bold.measureText(shown);
            }
            if (!inResults && (SystemClock.uptimeMillis() / 530) % 2 == 0) {
                v.fill.setColor(t.hlBottom);
                c.drawRect(tx + v.dp(1.5f), box.centerY() - qh * 0.28f, tx + v.dp(3.5f), box.centerY() + qh * 0.28f, v.fill);
            }
            if (!inResults) v.requestFrame(530);

            // Results.
            RectF rr = new RectF(r.left, box.bottom + pad * 0.5f, r.right, r.bottom - sh);
            if (query.length() == 0) {
                v.regular.setTextSize(rr.height() * 0.085f);
                v.regular.setColor(t.subText);
                v.regular.setTextAlign(Paint.Align.CENTER);
                float cy = rr.centerY();
                c.drawText("Scroll to a letter, press the centre to add it", rr.centerX(), cy - rr.height() * 0.08f, v.regular);
                c.drawText("Hold the centre to delete · \"Results\" is left of A", rr.centerX(), cy + rr.height() * 0.08f, v.regular);
                v.regular.setTextAlign(Paint.Align.LEFT);
            } else {
                c.save();
                c.clipRect(rr);
                v.drawList(results, c, rr);
                c.restore();
            }

            // Letter strip.
            RectF sr = new RectF(r.left, r.bottom - sh, r.right, r.bottom);
            v.fill.setColor(0xFF000000);
            v.fill.setShader(new LinearGradient(0, sr.top, 0, sr.bottom, t.statusTop, t.statusBottom, Shader.TileMode.CLAMP));
            c.drawRect(sr, v.fill);
            v.fill.setShader(null);
            v.regular.setTextSize(sh * 0.4f);
            v.bold.setTextSize(sh * 0.46f);
            float cellPad = sh * 0.32f;
            // Lay out keys outward from the selected one, which stays in the middle.
            float selW = keyWidth(v, KEYS[key], cellPad);
            drawKey(v, c, KEYS[key], sr.centerX() - selW / 2, sr, selW, true, t);
            float x = sr.centerX() + selW / 2;
            for (int i = 1; x < sr.right; i++) {
                String k = KEYS[(key + i) % KEYS.length];
                float w = keyWidth(v, k, cellPad);
                drawKey(v, c, k, x, sr, w, false, t);
                x += w;
            }
            x = sr.centerX() - selW / 2;
            for (int i = 1; x > sr.left; i++) {
                String k = KEYS[((key - i) % KEYS.length + KEYS.length) % KEYS.length];
                float w = keyWidth(v, k, cellPad);
                x -= w;
                drawKey(v, c, k, x, sr, w, false, t);
            }
        }

        private float keyWidth(ScreenView v, String k, float pad) {
            return (k.length() == 1 ? v.bold.measureText("W") : v.regular.measureText(k)) + pad * 2;
        }

        private void drawKey(ScreenView v, Canvas c, String k, float x, RectF sr, float w, boolean selected, Theme t) {
            Paint p = k.length() == 1 ? v.bold : v.regular;
            if (selected) {
                box.set(x + v.dp(1), sr.top + sr.height() * 0.14f, x + w - v.dp(1), sr.bottom - sr.height() * 0.14f);
                if (inResults) {
                    v.stroke.setColor(t.hlBottom);
                    v.stroke.setStrokeWidth(Math.max(1f, v.dp(1)));
                    c.drawRoundRect(box, v.dp(6), v.dp(6), v.stroke);
                } else {
                    v.fill.setColor(0xFF000000);
                    v.fill.setShader(new LinearGradient(0, box.top, 0, box.bottom, t.hlTop, t.hlBottom, Shader.TileMode.CLAMP));
                    c.drawRoundRect(box, v.dp(6), v.dp(6), v.fill);
                    v.fill.setShader(null);
                }
            }
            p.setColor(selected && !inResults ? t.hlText : k.length() == 1 ? t.statusText : t.subText);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(k, x + w / 2, ScreenView.baseline(sr.centerY(), p), p);
            p.setTextAlign(Paint.Align.LEFT);
        }
    }

    // --- shuffle & repeat (NowPlayingPage.Modes) ---------------------------------------------

    private boolean spotifyActive() {
        return MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected();
    }

    @Override
    public int shuffle() {
        return keeper.shuffle();
    }

    @Override
    public int repeat() {
        int r = hub.repeat();
        if (r >= 0) return r;
        return spotifyActive() ? spotify.repeat() : -1;
    }

    @Override
    public void setShuffle(boolean on) {
        keeper.setByUser(on);
    }

    @Override
    public void setRepeat(int mode) {
        if (!hub.hasSession()) {
            screen.showMessage("Nothing is playing");
            return;
        }
        if (spotifyActive() && spotify.hasFullAccess() && !hub.supportsRepeat()) {
            spotify.setRepeat(mode, (ok, msg) -> {
                if (!ok && !hub.setRepeat(mode)) screen.showMessage(msg);
                else if (!ok) keeper.checkLater(this::repeat, mode, "repeat");
                screen.reloadAll();
            });
            return;
        }
        if (hub.setRepeat(mode)) keeper.checkLater(this::repeat, mode, "repeat");
        else screen.showMessage(hub.appLabel(hub.currentPackage()) + " doesn't allow repeat from other apps");
        screen.reloadAll();
    }


    // --- MediaHub.Listener --------------------------------------------------------------------

    @Override
    public void onMediaChanged() {
        String key = hub.trackKey();
        if (!key.equals(lastTrackKey)) {
            lastTrackKey = key;
            // Spotify's Web API lags the app a little after a track change.
            if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected() && screen.top() == upNextPage) {
                main.removeCallbacks(spotifyRefresh);
                main.postDelayed(spotifyRefresh, 1200);
            }
        }
        screen.reloadAll();
    }

    // --- ClickWheelView.Listener -----------------------------------------------------------------

    @Override
    public void onWheel(int dir) {
        if (screen.onWheel(dir)) clicker.tick();
    }

    @Override
    public void onMenu() {
        clicker.press();
        screen.back();
    }

    @Override
    public void onSelect() {
        clicker.press();
        screen.onSelect();
    }

    @Override
    public void onSelectLong() {
        if (screen.onSelectLong()) clicker.press();
    }

    @Override
    public void onNext() {
        clicker.press();
        hub.next();
    }

    @Override
    public void onPrevious() {
        clicker.press();
        trimmer.notePrevious();
        hub.previous();
    }

    @Override
    public void onPlayPause() {
        clicker.press();
        hub.playPause();
        if (hub.hasSession() && screen.top() != nowPlaying && !hub.isPlaying()) {
            // starting playback from a menu: show what's playing, like the classic players do
            screen.push(nowPlaying);
        }
    }

    // --- ScreenView.Status ---------------------------------------------------------------------------

    @Override
    public boolean hasSession() {
        return hub.hasSession();
    }

    @Override
    public boolean isPlaying() {
        return hub.isPlaying();
    }

    @Override
    public int battery() {
        long now = SystemClock.uptimeMillis();
        if (battery < 0 || now - batteryAt > 30_000) {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            battery = bm == null ? -1 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            batteryAt = now;
        }
        return battery;
    }
}
