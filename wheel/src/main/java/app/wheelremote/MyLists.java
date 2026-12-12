package app.wheelremote;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The user's own ordered song lists ("My Lists"), stored as JSON in the app's files. */
final class MyLists {

    static final class Song {
        final String title, artist, pkg, uri;

        Song(String title, String artist, String pkg, String uri) {
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.pkg = pkg;
            this.uri = uri;
        }

        static Song of(Track t) {
            return new Song(t.title, t.artist, t.pkg, t.uri);
        }

        boolean isSpotify() {
            return uri != null && uri.startsWith("spotify:");
        }

        boolean matches(String title, String artist) {
            return this.title.equalsIgnoreCase(title == null ? "" : title)
                    && (this.artist.isEmpty() || artist == null || artist.isEmpty()
                    || this.artist.equalsIgnoreCase(artist) || artist.contains(this.artist) || this.artist.contains(artist));
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject().put("title", title).put("artist", artist);
            if (pkg != null) o.put("pkg", pkg);
            if (uri != null) o.put("uri", uri);
            return o;
        }

        static Song fromJson(JSONObject o) {
            return new Song(o.optString("title"), o.optString("artist"),
                    o.has("pkg") ? o.optString("pkg") : null, o.has("uri") ? o.optString("uri") : null);
        }
    }

    static final class MyList {
        final String id;
        String name;
        final List<Song> songs = new ArrayList<>();

        MyList(String id, String name) {
            this.id = id;
            this.name = name;
        }

        /** Every song has a Spotify URI, so Spotify can play the whole list in order. */
        boolean allSpotify() {
            if (songs.isEmpty()) return false;
            for (Song s : songs) if (!s.isSpotify()) return false;
            return true;
        }

        int indexOf(String title, String artist) {
            for (int i = 0; i < songs.size(); i++) if (songs.get(i).matches(title, artist)) return i;
            return -1;
        }
    }

    private final File file;
    private final List<MyList> lists = new ArrayList<>();

    MyLists(Context ctx) {
        file = new File(ctx.getFilesDir(), "my-lists.json");
        load();
    }

    List<MyList> all() {
        return lists;
    }

    MyList create() {
        int n = 1;
        while (true) {
            String name = "List " + n;
            boolean used = false;
            for (MyList l : lists) if (l.name.equals(name)) used = true;
            if (!used) break;
            n++;
        }
        MyList l = new MyList(UUID.randomUUID().toString(), "List " + n);
        lists.add(l);
        save();
        return l;
    }

    void delete(MyList l) {
        lists.remove(l);
        save();
    }

    void save() {
        try {
            JSONArray arr = new JSONArray();
            for (MyList l : lists) {
                JSONArray songs = new JSONArray();
                for (Song s : l.songs) songs.put(s.toJson());
                arr.put(new JSONObject().put("id", l.id).put("name", l.name).put("songs", songs));
            }
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream os = new FileOutputStream(file)) {
                    os.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void load() {
        lists.clear();
        if (!file.exists()) return;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] b = new byte[(int) file.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            JSONArray arr = new JSONArray(new String(b, 0, off, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                MyList l = new MyList(o.optString("id", UUID.randomUUID().toString()), o.optString("name", "List"));
                JSONArray songs = o.optJSONArray("songs");
                if (songs != null) for (int j = 0; j < songs.length(); j++) l.songs.add(Song.fromJson(songs.getJSONObject(j)));
                lists.add(l);
            }
        } catch (Exception ignored) {
        }
    }
}
