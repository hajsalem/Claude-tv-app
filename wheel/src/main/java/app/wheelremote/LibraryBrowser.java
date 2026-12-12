package app.wheelremote;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.media.MediaDescription;
import android.service.media.MediaBrowserService;
import android.support.v4.media.MediaBrowserCompat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Browses a music app's library (folders, playlists, albums) through Android's
 * MediaBrowserService, the same interface Android Auto uses. Apps decide who may connect:
 * Spotify and YouTube Music only allow approved apps, many other players allow anyone.
 */
final class LibraryBrowser {

    interface Loaded {
        /** items is null on error. */
        void loaded(List<MediaBrowser.MediaItem> items, String error);
    }

    /** Music apps on the phone that offer a browsable library, by package. */
    static Map<String, ComponentName> findApps(Context ctx) {
        Map<String, ComponentName> out = new LinkedHashMap<>();
        PackageManager pm = ctx.getPackageManager();
        List<ResolveInfo> list = pm.queryIntentServices(new Intent(MediaBrowserService.SERVICE_INTERFACE), 0);
        for (ResolveInfo ri : list) {
            if (ri.serviceInfo == null) continue;
            String pkg = ri.serviceInfo.packageName;
            if (pkg.equals(ctx.getPackageName()) || out.containsKey(pkg)) continue;
            out.put(pkg, new ComponentName(pkg, ri.serviceInfo.name));
        }
        return out;
    }

    private final Context ctx;
    private final ComponentName component;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaBrowser browser;
    private MediaBrowserCompat searcher;     // search needs the androidx protocol
    private boolean searcherReady, searcherFailed;
    private final List<Runnable> searchWaiting = new ArrayList<>();
    private boolean connected, failed;
    private final List<Runnable> waiting = new ArrayList<>();

    private final Runnable timeout = () -> {
        if (!connected && !failed) fail();
    };

    LibraryBrowser(Context ctx, ComponentName component) {
        this.ctx = ctx.getApplicationContext();
        this.component = component;
    }

    private void connect(Runnable then) {
        if (connected || failed) {
            then.run();
            return;
        }
        waiting.add(then);
        if (browser != null) return;
        browser = new MediaBrowser(ctx, component, new MediaBrowser.ConnectionCallback() {
            @Override
            public void onConnected() {
                main.removeCallbacks(timeout);
                connected = true;
                flush();
            }

            @Override
            public void onConnectionFailed() {
                main.removeCallbacks(timeout);
                fail();
            }

            @Override
            public void onConnectionSuspended() {
                connected = false;
            }
        }, new Bundle());
        try {
            browser.connect();
            main.postDelayed(timeout, 10_000);
        } catch (RuntimeException e) {
            fail();
        }
    }

    private void fail() {
        failed = true;
        flush();
    }

    private void flush() {
        List<Runnable> run = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable r : run) r.run();
    }

    /** Load the children of parentId (null = the library's top level). */
    void load(String parentId, Loaded cb) {
        connect(() -> {
            if (!connected) {
                cb.loaded(null, "refused");
                return;
            }
            String id = parentId != null ? parentId : browser.getRoot();
            try {
                browser.subscribe(id, new MediaBrowser.SubscriptionCallback() {
                    @Override
                    public void onChildrenLoaded(String pid, List<MediaBrowser.MediaItem> children) {
                        browser.unsubscribe(pid, this);
                        cb.loaded(children == null ? new ArrayList<>() : children, null);
                    }

                    @Override
                    public void onError(String pid) {
                        cb.loaded(null, "couldn't open this folder");
                    }
                });
            } catch (RuntimeException e) {
                cb.loaded(null, "couldn't open this folder");
            }
        });
    }

    /** The app's own search, if it offers one. items is null on error. */
    void search(String query, Loaded cb) {
        connectSearcher(() -> {
            if (!searcherReady) {
                cb.loaded(null, "refused");
                return;
            }
            try {
                searcher.search(query, null, new MediaBrowserCompat.SearchCallback() {
                    @Override
                    public void onSearchResult(String q, Bundle extras, List<MediaBrowserCompat.MediaItem> items) {
                        List<MediaBrowser.MediaItem> out = new ArrayList<>();
                        if (items != null) {
                            for (MediaBrowserCompat.MediaItem it : items) {
                                Object d = it.getDescription().getMediaDescription();
                                if (d instanceof MediaDescription) {
                                    out.add(new MediaBrowser.MediaItem((MediaDescription) d, it.getFlags()));
                                }
                            }
                        }
                        cb.loaded(out, null);
                    }

                    @Override
                    public void onError(String q, Bundle extras) {
                        cb.loaded(null, "no search");
                    }
                });
            } catch (RuntimeException e) {
                cb.loaded(null, "no search");
            }
        });
    }

    private void connectSearcher(Runnable then) {
        if (searcherReady || searcherFailed) {
            then.run();
            return;
        }
        searchWaiting.add(then);
        if (searcher != null) return;
        try {
            searcher = new MediaBrowserCompat(ctx, component, new MediaBrowserCompat.ConnectionCallback() {
                @Override
                public void onConnected() {
                    searcherReady = true;
                    flushSearch();
                }

                @Override
                public void onConnectionFailed() {
                    searcherFailed = true;
                    flushSearch();
                }
            }, null);
            searcher.connect();
            main.postDelayed(() -> {
                if (!searcherReady && !searcherFailed) {
                    searcherFailed = true;
                    flushSearch();
                }
            }, 10_000);
        } catch (RuntimeException e) {
            searcherFailed = true;
            flushSearch();
        }
    }

    private void flushSearch() {
        List<Runnable> run = new ArrayList<>(searchWaiting);
        searchWaiting.clear();
        for (Runnable r : run) r.run();
    }

    /** Ask the app to play an item from its library; onFail runs if it couldn't. */
    void play(MediaBrowser.MediaItem item, Runnable onFail) {
        connect(() -> {
            if (!connected || browser == null || item.getMediaId() == null) {
                onFail.run();
                return;
            }
            try {
                new MediaController(ctx, browser.getSessionToken()).getTransportControls()
                        .playFromMediaId(item.getMediaId(), null);
            } catch (RuntimeException e) {
                onFail.run();
            }
        });
    }

    void disconnect() {
        main.removeCallbacks(timeout);
        waiting.clear();
        if (browser != null) {
            try {
                browser.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
        browser = null;
        connected = false;
        failed = false;
        searchWaiting.clear();
        if (searcher != null) {
            try {
                searcher.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
        searcher = null;
        searcherReady = false;
        searcherFailed = false;
    }
}
