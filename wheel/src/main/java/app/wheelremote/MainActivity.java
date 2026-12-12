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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

import app.wheelremote.ScreenView.Item;
import app.wheelremote.ScreenView.ListPage;

public class MainActivity extends Activity
        implements MediaHub.Listener, ClickWheelView.Listener, ScreenView.Status, NowPlayingPage.Modes {

    private static final String[] LEVELS = {"Low", "Medium", "High"};
    private static final String[] SPEEDS = {"Slow", "Normal", "Fast"};
    private static final int[] STEPS_PER_REV = {14, 20, 28};

    private SharedPreferences prefs;
    private MediaHub hub;
    private SpotifyApi spotify;
    private Clicker clicker;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout root;
    private ScreenView screen;
    private ClickWheelView wheel;

    private NowPlayingPage nowPlaying;
    private ListPage upNextPage, settingsPage, spotifyPage;

    private String lastTrackKey = "";
    private int battery = -1;
    private long batteryAt;

    private final Runnable spotifyRefresh = () -> spotify.refresh(() -> screen.reloadAll());

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        hub = new MediaHub(this, prefs);
        spotify = new SpotifyApi(this);
        clicker = new Clicker(this);
        hub.addListener(this);

        buildUi();
        buildPages();
        applySettings();
        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        hub.start();
        screen.reloadAll();
    }

    @Override
    protected void onStop() {
        hub.stop();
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
        if (!screen.pop()) super.onBackPressed();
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

        screen = new ScreenView(this);
        screen.setStatus(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        root.addView(screen, sp);

        wheel = new ClickWheelView(this);
        wheel.setListener(this);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        wp.topMargin = dp(20);
        root.addView(wheel, wp);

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
                bottom = i.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(side, top + extra, side, bottom + extra);
            return insets;
        });
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void applySettings() {
        Theme theme = Theme.get(prefs.getInt("theme", 0));
        screen.setTheme(theme);
        wheel.setTheme(theme);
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

        clicker.sound = prefs.getBoolean("sound", true);
        clicker.haptics = prefs.getBoolean("haptics", true);
        clicker.setVolumeLevel(prefs.getInt("click_volume", 1));
        wheel.setStepsPerRev(STEPS_PER_REV[clamp(prefs.getInt("speed", 1), 0, 2)]);

        if (prefs.getBoolean("keep_on", false)) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // --- pages ------------------------------------------------------------------------------

    private void buildPages() {
        nowPlaying = new NowPlayingPage(hub, screen, this);

        upNextPage = new ListPage("Up Next", true, this::upNextItems)
                .selectPlayingOnShow()
                .onShow(() -> {
                    if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected()) spotifyRefresh.run();
                });

        ListPage history = new ListPage("Recently Played", true, this::historyItems);
        ListPage library = new ListPage("Library", false, this::libraryItems);
        ListPage sources = new ListPage("Sources", true, this::sourceItems);
        ListPage themes = new ListPage("Theme", false, this::themeItems);
        spotifyPage = new ListPage("Spotify", true, this::spotifyItems);
        settingsPage = new ListPage("Settings", false, () -> settingsItems(themes));

        ListPage rootPage = new ListPage("Wheel", false, () -> {
            List<Item> l = new ArrayList<>();
            if (!hub.hasAccess()) {
                l.add(new Item("Allow access").detail("Needed").action(this::openAccessSettings));
            }
            l.add(new Item("Now Playing").arrow().action(() -> screen.push(nowPlaying)));
            l.add(new Item("Library").arrow().action(() -> screen.push(library)));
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
            return l;
        });
        screen.setRoot(rootPage);
    }

    private List<Item> upNextItems() {
        List<Item> l = new ArrayList<>();
        MediaController c = hub.current();
        if (c == null) {
            l.add(new Item(hub.hasAccess() ? "Nothing playing" : "Allow access first")
                    .sub(hub.hasAccess() ? "Start music in Spotify or YouTube Music" : "Main menu → Allow access"));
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
                l.add(new Item(title == null ? "" : title.toString())
                        .sub(sub == null ? "" : sub.toString())
                        .playing(id == active)
                        .action(() -> {
                            hub.skipToQueueItem(id);
                            screen.push(nowPlaying);
                        }));
            }
            return l;
        }

        // 2) Spotify: read the queue from the Web API if connected.
        if (MediaHub.SPOTIFY.equals(pkg)) {
            if (!spotify.isConnected()) {
                l.add(new Item("Spotify doesn't share its queue").sub("Connect your account to see Up Next"));
                l.add(new Item("Connect Spotify").arrow().action(() -> screen.push(spotifyPage)));
                return l;
            }
            Track now = spotify.nowPlaying();
            if (now != null) l.add(new Item(now.title).sub(now.artist).playing(true));
            List<Track> next = spotify.upNext();
            for (int i = 0; i < next.size(); i++) {
                Track t = next.get(i);
                final int skips = i + 1;
                l.add(new Item(t.title).sub(t.artist).action(() -> {
                    hub.skipForward(skips);
                    screen.showMessage(skips == 1 ? "Skipping to it" : "Skipping " + skips + " songs");
                    screen.push(nowPlaying);
                    main.removeCallbacks(spotifyRefresh);
                    main.postDelayed(spotifyRefresh, 350L * skips + 1500);
                }));
            }
            if (l.isEmpty()) {
                if (spotify.error() != null) l.add(new Item("Couldn't load the queue").sub(spotify.error()));
                else if (spotify.isLoading() || !spotify.hasFetched()) l.add(new Item("Loading…"));
                else l.add(new Item("Queue is empty"));
            }
            return l;
        }

        // 3) Nothing to show.
        l.add(new Item(hub.appLabel(pkg) + " doesn't share its queue").sub("Recently Played still works"));
        if (!hub.title().isEmpty()) l.add(new Item(hub.title()).sub(hub.artist()).playing(true));
        return l;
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
            l.add(new Item(Theme.ALL[i].name).detail(i == cur ? "✓" : null).action(() -> {
                prefs.edit().putInt("theme", idx).apply();
                applySettings();
                screen.reloadAll();
            }));
        }
        return l;
    }

    private List<Item> settingsItems(ListPage themes) {
        List<Item> l = new ArrayList<>();
        l.add(new Item("Theme").detail(Theme.get(prefs.getInt("theme", 0)).name).arrow()
                .action(() -> screen.push(themes)));
        l.add(toggle("Clicker", "sound", true));
        l.add(cycle("Click volume", "click_volume", LEVELS));
        l.add(toggle("Haptics", "haptics", true));
        l.add(cycle("Wheel speed", "speed", SPEEDS));
        l.add(toggle("Keep screen on", "keep_on", false));
        l.add(new Item("Spotify Up Next").detail(spotify.isConnected() ? "On" : "Off").arrow()
                .action(() -> screen.push(spotifyPage)));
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
            screen.showMessage("Turn on Wheel Remote, then come back");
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
            screen.push(spotifyPage);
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
                                .arrow().action(() -> screen.push(spotifyPage)));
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
        if (!b.play(item)) {
            screen.showMessage("Couldn't play that");
            return;
        }
        // The app becomes the playing session a moment later; then switch shuffle on.
        if (shuffle) main.postDelayed(() -> setShuffle(true), 1200);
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
        screen.push(nowPlaying);
        Runnable start = () -> spotify.play(uri, offset, (ok, msg) -> {
            if (!ok) spotifyFallback(uri, msg);
        });
        if (shuffle) spotify.setShuffle(true, (ok, msg) -> start.run());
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

    // --- shuffle & repeat (NowPlayingPage.Modes) ---------------------------------------------

    private boolean spotifyActive() {
        return MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected();
    }

    @Override
    public int shuffle() {
        int s = hub.shuffle();
        if (s >= 0) return s;
        return spotifyActive() ? spotify.shuffle() : -1;
    }

    @Override
    public int repeat() {
        int r = hub.repeat();
        if (r >= 0) return r;
        return spotifyActive() ? spotify.repeat() : -1;
    }

    @Override
    public void setShuffle(boolean on) {
        if (!hub.hasSession()) {
            screen.showMessage("Nothing is playing");
            return;
        }
        int want = on ? 1 : 0;
        if (spotifyActive() && spotify.hasFullAccess() && !hub.supportsShuffle()) {
            spotify.setShuffle(on, (ok, msg) -> {
                if (!ok && !hub.setShuffle(on)) screen.showMessage(msg);
                else if (!ok) checkLater(this::shuffle, want, "shuffle");
                screen.reloadAll();
            });
            return;
        }
        if (hub.setShuffle(on)) checkLater(this::shuffle, want, "shuffle");
        else screen.showMessage(hub.appLabel(hub.currentPackage()) + " doesn't allow shuffle from other apps");
        screen.reloadAll();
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
                else if (!ok) checkLater(this::repeat, mode, "repeat");
                screen.reloadAll();
            });
            return;
        }
        if (hub.setRepeat(mode)) checkLater(this::repeat, mode, "repeat");
        else screen.showMessage(hub.appLabel(hub.currentPackage()) + " doesn't allow repeat from other apps");
        screen.reloadAll();
    }

    /** If the app reports a state and it didn't change, say so (some apps ignore requests). */
    private void checkLater(IntSupplier state, int want, String what) {
        main.postDelayed(() -> {
            screen.reloadAll();
            int now = state.getAsInt();
            if (now >= 0 && now != want) {
                screen.showMessage(hub.appLabel(hub.currentPackage()) + " didn't change " + what);
            }
        }, 1500);
    }

    // --- MediaHub.Listener --------------------------------------------------------------------

    @Override
    public void onMediaChanged() {
        String key = hub.trackKey();
        if (!key.equals(lastTrackKey)) {
            lastTrackKey = key;
            if (spotifyActive() && hub.shuffle() < 0) spotify.refreshModes(screen::reloadAll);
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
        screen.pop();
    }

    @Override
    public void onSelect() {
        clicker.press();
        screen.onSelect();
    }

    @Override
    public void onNext() {
        clicker.press();
        hub.next();
    }

    @Override
    public void onPrevious() {
        clicker.press();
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
