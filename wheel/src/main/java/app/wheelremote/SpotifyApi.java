package app.wheelremote;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional Spotify Web API connection, for what Spotify doesn't share through Android's
 * media session: the "Up Next" queue, your playlists, and shuffle/repeat state.
 *
 * Sign-in is Authorization Code with PKCE using the user's own Client ID from
 * developer.spotify.com; no client secret is stored in the app. Starting playback and
 * changing shuffle/repeat through the Web API needs Spotify Premium.
 */
final class SpotifyApi {

    interface Done {
        void done(boolean ok, String message);
    }

    interface TracksLoaded {
        void loaded(List<Track> tracks, String error);
    }

    static final class Playlist {
        final String id, name, uri, owner;
        final int tracks;

        Playlist(String id, String name, String uri, String owner, int tracks) {
            this.id = id;
            this.name = name;
            this.uri = uri;
            this.owner = owner;
            this.tracks = tracks;
        }
    }

    /** Error from the Web API with Spotify's machine-readable reason, if any. */
    static final class ApiException extends IOException {
        final int code;
        final String reason;

        ApiException(int code, String reason, String message) {
            super(message);
            this.code = code;
            this.reason = reason;
        }
    }

    static final String REDIRECT_URI = "wheelremote://spotify-callback";
    private static final String SCOPES = "user-read-playback-state user-read-currently-playing "
            + "user-modify-playback-state playlist-read-private playlist-read-collaborative";
    private static final String API = "https://api.spotify.com/v1";

    private final SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    // queue
    private List<Track> upNext = Collections.emptyList();
    private Track nowPlaying;
    private String error;
    private boolean loading;
    private long fetchedAt;

    // playlists
    private List<Playlist> playlists = Collections.emptyList();
    private boolean playlistsLoading;
    private boolean playlistsLoaded;
    private String playlistsError;

    // shuffle / repeat as last read from GET /me/player (-1 = unknown)
    private int shuffle = -1;
    private int repeat = -1;   // 0 off, 1 one, 2 all

    SpotifyApi(Context ctx) {
        prefs = ctx.getSharedPreferences("spotify", Context.MODE_PRIVATE);
    }

    // --- settings ---------------------------------------------------------------------

    String clientId() {
        return prefs.getString("client_id", "");
    }

    void setClientId(String id) {
        if (!id.equals(clientId())) {
            prefs.edit().clear().putString("client_id", id).apply();
            clearCache();
        }
    }

    boolean isConnected() {
        return !TextUtils.isEmpty(prefs.getString("refresh_token", null));
    }

    /** Connected with the scopes that playlists and playback control need (added later). */
    boolean hasFullAccess() {
        String scope = prefs.getString("scope", "");
        return isConnected() && scope.contains("playlist-read-private") && scope.contains("user-modify-playback-state");
    }

    void disconnect() {
        prefs.edit().remove("access_token").remove("refresh_token").remove("expires_at").remove("scope").apply();
        clearCache();
    }

    private void clearCache() {
        upNext = Collections.emptyList();
        nowPlaying = null;
        error = null;
        fetchedAt = 0;
        playlists = Collections.emptyList();
        playlistsLoaded = false;
        playlistsError = null;
        shuffle = -1;
        repeat = -1;
    }

    // --- state getters ------------------------------------------------------------------

    List<Track> upNext() {
        return upNext;
    }

    Track nowPlaying() {
        return nowPlaying;
    }

    String error() {
        return error;
    }

    boolean isLoading() {
        return loading;
    }

    boolean hasFetched() {
        return fetchedAt > 0;
    }

    List<Playlist> playlists() {
        return playlists;
    }

    boolean playlistsLoading() {
        return playlistsLoading;
    }

    boolean playlistsLoaded() {
        return playlistsLoaded;
    }

    String playlistsError() {
        return playlistsError;
    }

    int shuffle() {
        return shuffle;
    }

    int repeat() {
        return repeat;
    }

    // --- sign in ----------------------------------------------------------------------

    /** Opens Spotify's consent page in the browser; it redirects back to REDIRECT_URI. */
    Intent authorizeIntent() {
        String verifier = b64(randomBytes(48));
        String state = b64(randomBytes(12));
        prefs.edit().putString("verifier", verifier).putString("state", state).apply();
        Uri uri = Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
                .appendQueryParameter("client_id", clientId())
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", REDIRECT_URI)
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("code_challenge", b64(sha256(verifier)))
                .appendQueryParameter("scope", SCOPES)
                .appendQueryParameter("state", state)
                .build();
        return new Intent(Intent.ACTION_VIEW, uri);
    }

    /** Called with the wheelremote://spotify-callback?code=... redirect. */
    void handleRedirect(Uri uri, Done done) {
        String err = uri.getQueryParameter("error");
        String code = uri.getQueryParameter("code");
        String state = uri.getQueryParameter("state");
        if (err != null || code == null) {
            done.done(false, "Spotify: " + (err != null ? err : "no code"));
            return;
        }
        if (state == null || !state.equals(prefs.getString("state", null))) {
            done.done(false, "Spotify sign-in didn't match, try again");
            return;
        }
        String verifier = prefs.getString("verifier", "");
        io.execute(() -> {
            try {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("grant_type", "authorization_code");
                form.put("code", code);
                form.put("redirect_uri", REDIRECT_URI);
                form.put("client_id", clientId());
                form.put("code_verifier", verifier);
                saveTokens(tokenRequest(form));
                main.post(() -> {
                    clearCache();
                    done.done(true, "Spotify connected");
                });
            } catch (Exception e) {
                main.post(() -> done.done(false, "Spotify: " + e.getMessage()));
            }
        });
    }

    // --- queue ----------------------------------------------------------------------------

    /** Fetch the queue in the background; done runs on the main thread. */
    void refresh(Runnable done) {
        if (!isConnected() || loading) return;
        loading = true;
        io.execute(() -> {
            List<Track> list = new ArrayList<>();
            Track now = null;
            String err = null;
            try {
                JSONObject json = call("GET", API + "/me/player/queue", null);
                if (json != null) {
                    now = parseTrack(json.optJSONObject("currently_playing"));
                    JSONArray q = json.optJSONArray("queue");
                    if (q != null) {
                        for (int i = 0; i < q.length(); i++) {
                            Track t = parseTrack(q.optJSONObject(i));
                            if (t != null) list.add(t);
                        }
                    }
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            final List<Track> fList = list;
            final Track fNow = now;
            final String fErr = err;
            main.post(() -> {
                loading = false;
                fetchedAt = System.currentTimeMillis();
                error = fErr;
                if (fErr == null) {
                    upNext = fList;
                    nowPlaying = fNow;
                }
                if (done != null) done.run();
            });
        });
    }

    // --- playlists ------------------------------------------------------------------------

    void loadPlaylists(Runnable done) {
        if (!isConnected() || playlistsLoading) return;
        playlistsLoading = true;
        io.execute(() -> {
            List<Playlist> list = new ArrayList<>();
            String err = null;
            try {
                String url = API + "/me/playlists?limit=50";
                while (url != null && list.size() < 300) {
                    JSONObject page = call("GET", url, null);
                    if (page == null) break;
                    JSONArray items = page.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject p = items.optJSONObject(i);
                            if (p == null) continue;
                            JSONObject owner = p.optJSONObject("owner");
                            JSONObject count = p.optJSONObject("items");          // newer API name
                            if (count == null) count = p.optJSONObject("tracks");
                            list.add(new Playlist(p.optString("id"), p.optString("name"), p.optString("uri"),
                                    owner == null ? "" : owner.optString("display_name", ""),
                                    count == null ? -1 : count.optInt("total", -1)));
                        }
                    }
                    url = page.isNull("next") ? null : page.optString("next", null);
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fErr = err;
            main.post(() -> {
                playlistsLoading = false;
                playlistsLoaded = true;
                playlistsError = fErr;
                if (fErr == null) playlists = list;
                if (done != null) done.run();
            });
        });
    }

    interface SearchDone {
        void done(List<Track> tracks, List<Playlist> playlists, String error);
    }

    /** Search Spotify for songs and playlists. */
    void search(String query, SearchDone cb) {
        io.execute(() -> {
            List<Track> tracks = new ArrayList<>();
            List<Playlist> lists = new ArrayList<>();
            String err = null;
            try {
                JSONObject json = call("GET", API + "/search?type=track,playlist&limit=10&q="
                        + URLEncoder.encode(query, "UTF-8"), null);
                JSONObject t = json == null ? null : json.optJSONObject("tracks");
                JSONArray ti = t == null ? null : t.optJSONArray("items");
                if (ti != null) for (int i = 0; i < ti.length(); i++) {
                    Track tr = parseTrack(ti.optJSONObject(i));
                    if (tr != null) tracks.add(tr);
                }
                JSONObject p = json == null ? null : json.optJSONObject("playlists");
                JSONArray pi = p == null ? null : p.optJSONArray("items");
                if (pi != null) for (int i = 0; i < pi.length(); i++) {
                    JSONObject o = pi.optJSONObject(i);      // Spotify returns nulls here sometimes
                    if (o == null) continue;
                    JSONObject owner = o.optJSONObject("owner");
                    JSONObject count = o.optJSONObject("items");
                    if (count == null) count = o.optJSONObject("tracks");
                    lists.add(new Playlist(o.optString("id"), o.optString("name"), o.optString("uri"),
                            owner == null ? "" : owner.optString("display_name", ""),
                            count == null ? -1 : count.optInt("total", -1)));
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fErr = err;
            main.post(() -> cb.done(tracks, lists, fErr));
        });
    }

    void loadPlaylistTracks(String playlistId, TracksLoaded cb) {
        io.execute(() -> {
            List<Track> list = new ArrayList<>();
            String err = null;
            try {
                String url = API + "/playlists/" + playlistId + "/items?limit=100";
                try {
                    loadTrackPages(url, list);
                } catch (ApiException e) {
                    if (e.code != 404) throw e;
                    list.clear();         // older API name
                    loadTrackPages(API + "/playlists/" + playlistId + "/tracks?limit=100", list);
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fErr = err;
            main.post(() -> cb.loaded(list, fErr));
        });
    }

    private void loadTrackPages(String url, List<Track> out) throws IOException, JSONException {
        while (url != null && out.size() < 500) {
            JSONObject page = call("GET", url, null);
            if (page == null) break;
            JSONArray items = page.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject wrap = items.optJSONObject(i);
                    if (wrap == null) continue;
                    JSONObject t = wrap.optJSONObject("item");
                    if (t == null) t = wrap.optJSONObject("track");
                    Track track = parseTrack(t);
                    // keep a placeholder so list positions still match the playlist offsets
                    out.add(track != null ? track : new Track("(unavailable)", "", MediaHub.SPOTIFY));
                }
            }
            url = page.isNull("next") ? null : page.optString("next", null);
        }
    }

    // --- playback control (Premium) ---------------------------------------------------------

    /** Play a playlist/album URI, from song `offset` (or the start if offset < 0). */
    void play(String contextUri, int offset, Done done) {
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("context_uri", contextUri);
                if (offset >= 0) body.put("offset", new JSONObject().put("position", offset));
                withDevice("PUT", API + "/me/player/play", body);
                main.post(() -> done.done(true, null));
            } catch (Exception e) {
                main.post(() -> done.done(false, friendly(e)));
            }
        });
    }

    /** Play exactly these songs, in this order, starting at `offset`. */
    void playUris(List<String> uris, int offset, Done done) {
        io.execute(() -> {
            try {
                JSONArray arr = new JSONArray();
                for (String u : uris) arr.put(u);
                JSONObject body = new JSONObject().put("uris", arr);
                if (offset > 0) body.put("offset", new JSONObject().put("position", offset));
                withDevice("PUT", API + "/me/player/play", body);
                main.post(() -> done.done(true, null));
            } catch (Exception e) {
                main.post(() -> done.done(false, friendly(e)));
            }
        });
    }

    void setShuffle(boolean on, Done done) {
        io.execute(() -> {
            try {
                withDevice("PUT", API + "/me/player/shuffle?state=" + on, null);
                main.post(() -> {
                    shuffle = on ? 1 : 0;
                    done.done(true, null);
                });
            } catch (Exception e) {
                main.post(() -> done.done(false, friendly(e)));
            }
        });
    }

    /** mode: 0 off, 1 one song, 2 all. */
    void setRepeat(int mode, Done done) {
        String state = mode == 1 ? "track" : mode == 2 ? "context" : "off";
        io.execute(() -> {
            try {
                withDevice("PUT", API + "/me/player/repeat?state=" + state, null);
                main.post(() -> {
                    repeat = mode;
                    done.done(true, null);
                });
            } catch (Exception e) {
                main.post(() -> done.done(false, friendly(e)));
            }
        });
    }

    /** Read shuffle/repeat from GET /me/player. */
    void refreshModes(Runnable done) {
        if (!isConnected()) return;
        io.execute(() -> {
            int s = -1, r = -1;
            try {
                JSONObject p = call("GET", API + "/me/player", null);
                if (p != null) {
                    s = p.optBoolean("shuffle_state", false) ? 1 : 0;
                    String rs = p.optString("repeat_state", "off");
                    r = "track".equals(rs) ? 1 : "context".equals(rs) ? 2 : 0;
                }
            } catch (Exception ignored) {
            }
            final int fs = s, fr = r;
            main.post(() -> {
                shuffle = fs;
                repeat = fr;
                if (done != null) done.run();
            });
        });
    }

    /** Runs a player command; if no device is active, retries on this phone's Spotify. */
    private void withDevice(String method, String url, JSONObject body) throws IOException, JSONException {
        try {
            call(method, url, body);
        } catch (ApiException e) {
            if (e.code != 404) throw e;
            String device = pickDevice();
            if (device == null) throw new ApiException(404, "NO_ACTIVE_DEVICE", "Open Spotify on the phone first");
            String sep = url.contains("?") ? "&" : "?";
            call(method, url + sep + "device_id=" + URLEncoder.encode(device, "UTF-8"), body);
        }
    }

    private String pickDevice() throws IOException, JSONException {
        JSONObject json = call("GET", API + "/me/player/devices", null);
        JSONArray devices = json == null ? null : json.optJSONArray("devices");
        if (devices == null || devices.length() == 0) return null;
        String phone = null, any = null;
        for (int i = 0; i < devices.length(); i++) {
            JSONObject d = devices.optJSONObject(i);
            if (d == null || d.optBoolean("is_restricted", false)) continue;
            String id = d.optString("id", null);
            if (id == null) continue;
            if (d.optBoolean("is_active", false)) return id;
            if (phone == null && "Smartphone".equalsIgnoreCase(d.optString("type"))) phone = id;
            if (any == null) any = id;
        }
        return phone != null ? phone : any;
    }

    private static String friendly(Exception e) {
        if (e instanceof ApiException) {
            ApiException a = (ApiException) e;
            if ("PREMIUM_REQUIRED".equals(a.reason)) return "Needs Spotify Premium";
            if (a.code == 403 && a.getMessage() != null && a.getMessage().toLowerCase().contains("premium")) {
                return "Needs Spotify Premium";
            }
        }
        return e.getMessage();
    }

    // --- HTTP ---------------------------------------------------------------------------------

    private static Track parseTrack(JSONObject o) {
        if (o == null) return null;
        String name = o.optString("name", "");
        String by = "";
        JSONArray artists = o.optJSONArray("artists");
        if (artists != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < artists.length(); i++) {
                JSONObject a = artists.optJSONObject(i);
                if (a == null) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(a.optString("name"));
            }
            by = sb.toString();
        } else if (o.optJSONObject("show") != null) {     // podcast episode
            by = o.optJSONObject("show").optString("name", "");
        }
        String uri = o.optString("uri", "");
        return new Track(name, by, MediaHub.SPOTIFY, uri.isEmpty() ? null : uri);
    }

    /** Authenticated Web API call. Returns null for empty responses (204). */
    private JSONObject call(String method, String url, JSONObject body) throws IOException, JSONException {
        HttpURLConnection c = open(method, url, accessToken(), body);
        int code = c.getResponseCode();
        if (code == 401) {           // token revoked/expired early: refresh once and retry
            c.disconnect();
            prefs.edit().remove("access_token").apply();
            c = open(method, url, accessToken(), body);
            code = c.getResponseCode();
        }
        try {
            if (code == 204) return null;
            if (code / 100 != 2) {
                String reason = null, msg = null;
                try {
                    JSONObject err = new JSONObject(read(c.getErrorStream())).optJSONObject("error");
                    if (err != null) {
                        reason = err.optString("reason", null);
                        msg = err.optString("message", null);
                    }
                } catch (Exception ignored) {
                }
                if (code == 403 && msg == null) msg = "Spotify refused (is your account added to the app's users?)";
                if (code == 429) msg = "Spotify rate limit, try again in a bit";
                throw new ApiException(code, reason, msg != null ? msg : "Spotify error " + code);
            }
            String text = read(c.getInputStream());
            return text.trim().isEmpty() ? null : new JSONObject(text);
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String method, String url, String token, JSONObject body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        if ("PUT".equals(method) || "POST".equals(method)) {
            byte[] bytes = (body == null ? "" : body.toString()).getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(bytes);
            }
        }
        return c;
    }

    private String accessToken() throws IOException {
        String token = prefs.getString("access_token", null);
        long expires = prefs.getLong("expires_at", 0);
        if (token != null && System.currentTimeMillis() < expires - 60_000) return token;
        String refresh = prefs.getString("refresh_token", null);
        if (refresh == null) throw new IOException("Not connected");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refresh);
        form.put("client_id", clientId());
        try {
            saveTokens(tokenRequest(form));
        } catch (JSONException e) {
            throw new IOException("Bad token response");
        }
        return prefs.getString("access_token", "");
    }

    private void saveTokens(JSONObject t) throws JSONException {
        SharedPreferences.Editor e = prefs.edit()
                .putString("access_token", t.getString("access_token"))
                .putLong("expires_at", System.currentTimeMillis() + t.optLong("expires_in", 3600) * 1000);
        String refresh = t.optString("refresh_token", "");
        if (!refresh.isEmpty()) e.putString("refresh_token", refresh);   // rotated refresh tokens
        String scope = t.optString("scope", "");
        if (!scope.isEmpty()) e.putString("scope", scope);
        e.apply();
    }

    private JSONObject tokenRequest(Map<String, String> form) throws IOException, JSONException {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        HttpURLConnection c = (HttpURLConnection) new URL("https://accounts.spotify.com/api/token").openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) {
                String msg = "sign-in failed (" + code + ")";
                try {
                    JSONObject err = new JSONObject(read(c.getErrorStream()));
                    msg = err.optString("error_description", err.optString("error", msg));
                } catch (Exception ignored) {
                }
                if (code == 400 && form.containsKey("refresh_token")) {
                    // Refresh token no longer valid: drop it so the UI offers Connect again.
                    prefs.edit().remove("refresh_token").remove("access_token").apply();
                }
                throw new IOException(msg);
            }
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    // --- helpers ----------------------------------------------------------------------

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private static String b64(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
