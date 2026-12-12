package app.wheelremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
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

import app.wheelremote.ScreenView.Item;
import app.wheelremote.ScreenView.ListPage;

public class MainActivity extends Activity implements MediaHub.Listener, ClickWheelView.Listener, ScreenView.Status {

    private static final String[] LEVELS = {"Low", "Medium", "High"};
    private static final String[] SPEEDS = {"Slow", "Normal", "Fast"};
    private static final int[] STEPS_PER_REV = {14, 20, 28};

    private SharedPreferences prefs;
    private MediaHub hub;
    private SpotifyQueue spotify;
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
        spotify = new SpotifyQueue(this);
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
        nowPlaying = new NowPlayingPage(hub, screen);

        upNextPage = new ListPage("Up Next", true, this::upNextItems)
                .selectPlayingOnShow()
                .onShow(() -> {
                    if (MediaHub.SPOTIFY.equals(hub.currentPackage()) && spotify.isConnected()) spotifyRefresh.run();
                });

        ListPage history = new ListPage("Recently Played", true, this::historyItems);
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
            l.add(new Item("Up Next").arrow().action(() -> screen.push(upNextPage)));
            l.add(new Item("Recently Played").arrow().action(() -> screen.push(history)));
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
        l.add(new Item("Redirect URI").sub(SpotifyQueue.REDIRECT_URI));
        l.add(new Item("APIs used").sub("Web API — read playback state only"));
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
                        + SpotifyQueue.REDIRECT_URI + "\nand paste the app's Client ID here.")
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
