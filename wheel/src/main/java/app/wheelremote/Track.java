package app.wheelremote;

/** A song as shown in a list: Up Next, Recently Played, playlists. */
final class Track {
    final String title;
    final String artist;
    final String pkg;
    /** spotify:track:... when known, else null. */
    final String uri;

    Track(String title, String artist, String pkg) {
        this(title, artist, pkg, null);
    }

    Track(String title, String artist, String pkg, String uri) {
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.pkg = pkg;
        this.uri = uri;
    }

    boolean sameSong(Track o) {
        return o != null && title.equals(o.title) && artist.equals(o.artist);
    }
}
