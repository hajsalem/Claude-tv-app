package app.wheelremote;

/** A song as shown in a list: Up Next, Recently Played. */
final class Track {
    final String title;
    final String artist;
    final String pkg;

    Track(String title, String artist, String pkg) {
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.pkg = pkg;
    }

    boolean sameSong(Track o) {
        return o != null && title.equals(o.title) && artist.equals(o.artist);
    }
}
