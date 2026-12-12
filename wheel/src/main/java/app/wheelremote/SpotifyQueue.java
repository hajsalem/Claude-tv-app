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
 * Spotify doesn't share its "Up Next" queue through Android's media session, so this
 * optionally reads it from the Spotify Web API (GET /v1/me/player/queue).
 *
 * Sign-in is Authorization Code with PKCE using the user's own Client ID from
 * developer.spotify.com; no client secret is stored in the app.
 */
final class SpotifyQueue {

    interface Done {
        void done(boolean ok, String message);
    }

    static final String REDIRECT_URI = "wheelremote://spotify-callback";
    private static final String SCOPES = "user-read-playback-state user-read-currently-playing";

    private final SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<Track> upNext = Collections.emptyList();
    private Track nowPlaying;
    private String error;
    private boolean loading;
    private long fetchedAt;

    SpotifyQueue(Context ctx) {
        prefs = ctx.getSharedPreferences("spotify", Context.MODE_PRIVATE);
    }

    // --- settings ---------------------------------------------------------------------

    String clientId() {
        return prefs.getString("client_id", "");
    }

    void setClientId(String id) {
        if (!id.equals(clientId())) {
            prefs.edit().clear().putString("client_id", id).apply();
            clearQueue();
        }
    }

    boolean isConnected() {
        return !TextUtils.isEmpty(prefs.getString("refresh_token", null));
    }

    void disconnect() {
        prefs.edit().remove("access_token").remove("refresh_token").remove("expires_at").apply();
        clearQueue();
    }

    private void clearQueue() {
        upNext = Collections.emptyList();
        nowPlaying = null;
        error = null;
        fetchedAt = 0;
    }

    // --- queue state ------------------------------------------------------------------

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

    // --- sign in ----------------------------------------------------------------------

    /** Opens Spotify's consent page in the browser; it redirects back to REDIRECT_URI. */
    Intent authorizeIntent() {
        byte[] raw = new byte[48];
        new SecureRandom().nextBytes(raw);
        String verifier = b64(raw);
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
                main.post(() -> done.done(true, "Spotify connected"));
            } catch (Exception e) {
                main.post(() -> done.done(false, "Spotify: " + e.getMessage()));
            }
        });
    }

    // --- fetching ---------------------------------------------------------------------

    /** Fetch the queue in the background; done runs on the main thread. */
    void refresh(Runnable done) {
        if (!isConnected() || loading) return;
        loading = true;
        io.execute(() -> {
            List<Track> list = new ArrayList<>();
            Track now = null;
            String err = null;
            try {
                JSONObject json = get("https://api.spotify.com/v1/me/player/queue");
                if (json != null) {
                    now = parseItem(json.optJSONObject("currently_playing"));
                    JSONArray q = json.optJSONArray("queue");
                    if (q != null) {
                        for (int i = 0; i < q.length(); i++) {
                            Track t = parseItem(q.optJSONObject(i));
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

    private static Track parseItem(JSONObject o) {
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
        return new Track(name, by, MediaHub.SPOTIFY);
    }

    private JSONObject get(String url) throws IOException, org.json.JSONException {
        String token = accessToken();
        HttpURLConnection c = open(url, token);
        int code = c.getResponseCode();
        if (code == 401) {           // token revoked/expired early: refresh once and retry
            c.disconnect();
            prefs.edit().remove("access_token").apply();
            c = open(url, accessToken());
            code = c.getResponseCode();
        }
        try {
            if (code == 204) return null;                 // nothing playing
            if (code == 403) throw new IOException("Spotify refused (is your account added to the app's users?)");
            if (code == 429) throw new IOException("Spotify rate limit, try again in a bit");
            if (code / 100 != 2) throw new IOException("Spotify error " + code);
            return new JSONObject(read(c.getInputStream()));
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Authorization", "Bearer " + token);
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
        } catch (org.json.JSONException e) {
            throw new IOException("Bad token response");
        }
        return prefs.getString("access_token", "");
    }

    private void saveTokens(JSONObject t) throws org.json.JSONException {
        SharedPreferences.Editor e = prefs.edit()
                .putString("access_token", t.getString("access_token"))
                .putLong("expires_at", System.currentTimeMillis() + t.optLong("expires_in", 3600) * 1000);
        String refresh = t.optString("refresh_token", "");
        if (!refresh.isEmpty()) e.putString("refresh_token", refresh);   // rotated refresh tokens
        e.apply();
    }

    private JSONObject tokenRequest(Map<String, String> form) throws IOException, org.json.JSONException {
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
