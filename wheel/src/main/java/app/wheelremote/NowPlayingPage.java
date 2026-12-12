package app.wheelremote;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

/**
 * Now Playing: cover art, title (scrolling if long), artist, album and a progress bar.
 * Turning the wheel changes the volume. Pressing the centre button cycles what the wheel
 * does: scrub through the song, shuffle on/off, repeat off/one/all, then back to volume.
 * After a few idle seconds it goes back to volume by itself.
 */
final class NowPlayingPage extends ScreenView.Page {

    /** Shuffle/repeat state and control, which may come from the app or Spotify's Web API. */
    interface Modes {
        int shuffle();          // 1 on, 0 off, -1 unknown

        int repeat();           // 0 off, 1 one, 2 all, -1 unknown

        void setShuffle(boolean on);

        void setRepeat(int mode);

        /** "List 1 · 3 of 12" while one of My Lists plays, else null. */
        String listLabel();

        /** Centre button held on Now Playing: add the song to a list. */
        void addCurrentToList();
    }

    private static final int VOLUME = 0, SCRUB = 1, SHUFFLE = 2, REPEAT = 3;

    private final MediaHub hub;
    private final ScreenView view;
    private final Modes modes;
    private final Handler main = new Handler(Looper.getMainLooper());

    private int mode = VOLUME;
    private int shownShuffle, shownRepeat;     // what the user picked while in that mode
    private boolean scrubbing;
    private long scrubTarget = -1;
    private boolean scrubDirty;
    private long volumeUntil;

    private final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final RectF box = new RectF();
    private Bitmap shaderBitmap;
    private BitmapShader artShader;

    private final Runnable commitSeek = this::commitSeek;
    private final Runnable endMode = this::backToVolume;

    NowPlayingPage(MediaHub hub, ScreenView view, Modes modes) {
        super("Now Playing");
        this.hub = hub;
        this.view = view;
        this.modes = modes;
    }

    private void bumpTimeout() {
        main.removeCallbacks(endMode);
        main.postDelayed(endMode, 4000);
    }

    @Override
    boolean onWheel(int dir) {
        if (mode == SHUFFLE) {
            bumpTimeout();
            int want = dir > 0 ? 1 : 0;
            if (want == shownShuffle) return false;
            shownShuffle = want;
            modes.setShuffle(want == 1);
            return true;
        }
        if (mode == REPEAT) {
            bumpTimeout();
            int base = Math.max(0, shownRepeat);
            int n = Math.max(0, Math.min(2, base + dir));
            if (n == shownRepeat) return false;
            shownRepeat = n;
            modes.setRepeat(n);
            return true;
        }
        if (scrubbing) {
            long dur = hub.duration();
            if (dur <= 0) return false;
            long base = scrubTarget >= 0 ? scrubTarget : hub.position();
            long step = Math.max(1000, dur / 120);
            long n = Math.max(0, Math.min(dur, base + dir * step));
            if (n == base) return false;
            scrubTarget = n;
            scrubDirty = true;
            main.removeCallbacks(commitSeek);
            main.postDelayed(commitSeek, 450);
            bumpTimeout();
            return true;
        }
        volumeUntil = SystemClock.uptimeMillis() + 1600;
        view.invalidate();
        return hub.adjustVolume(dir);
    }

    @Override
    void onSelect() {
        if (!hub.hasSession()) return;
        int next = mode + 1;
        if (mode == SCRUB) stopScrubbing();
        if (next == SCRUB && hub.duration() <= 0) next = SHUFFLE;
        if (next > REPEAT) next = VOLUME;
        mode = next;
        volumeUntil = 0;
        if (mode == SCRUB) {
            scrubbing = true;
            scrubTarget = hub.position();
            scrubDirty = false;
        } else if (mode == SHUFFLE) {
            shownShuffle = modes.shuffle();
        } else if (mode == REPEAT) {
            shownRepeat = modes.repeat();
        }
        if (mode == VOLUME) main.removeCallbacks(endMode);
        else bumpTimeout();
        view.invalidate();
    }

    @Override
    boolean onSelectLong() {
        if (!hub.hasSession() || hub.title().isEmpty()) return false;
        backToVolume();
        modes.addCurrentToList();
        return true;
    }

    @Override
    void onHide() {
        backToVolume();
    }

    private void backToVolume() {
        main.removeCallbacks(endMode);
        if (mode == SCRUB) stopScrubbing();
        mode = VOLUME;
        view.invalidate();
    }

    private void commitSeek() {
        if (scrubTarget >= 0 && scrubDirty) {
            hub.seekTo(scrubTarget);
            scrubDirty = false;
        }
    }

    private void stopScrubbing() {
        main.removeCallbacks(commitSeek);
        commitSeek();
        scrubbing = false;
        scrubTarget = -1;
        view.invalidate();
    }

    @Override
    void draw(ScreenView v, Canvas c, RectF r) {
        Theme t = v.theme();
        float pad = r.width() * 0.045f;
        float small = r.height() * 0.07f;

        if (!hub.hasSession() || hub.title().isEmpty()) {
            v.bold.setColor(t.text);
            v.bold.setTextSize(r.height() * 0.09f);
            v.bold.setTextAlign(Paint.Align.CENTER);
            c.drawText("Nothing playing", r.centerX(), r.centerY() - small * 0.4f, v.bold);
            v.bold.setTextAlign(Paint.Align.LEFT);
            v.regular.setColor(t.subText);
            v.regular.setTextSize(small);
            v.regular.setTextAlign(Paint.Align.CENTER);
            String hint = hub.hasAccess() ? "Start music in any app, or press Play" : "Allow access from the main menu";
            c.drawText(hint, r.centerX(), r.centerY() + small * 1.4f, v.regular);
            v.regular.setTextAlign(Paint.Align.LEFT);
            return;
        }

        // Top line: "3 of 12" and the source app.
        v.regular.setTextSize(small);
        v.regular.setColor(t.subText);
        float topBase = r.top + pad + small;
        int idx = hub.queueIndex();
        float ix = r.left + pad;
        String listLabel = modes.listLabel();
        if (listLabel != null || idx > 0) {
            String pos = listLabel != null ? listLabel : idx + " of " + hub.queue().size();
            float room = r.width() * 0.6f;
            pos = android.text.TextUtils.ellipsize(pos, v.regular, room, android.text.TextUtils.TruncateAt.END).toString();
            c.drawText(pos, ix, topBase, v.regular);
            ix += v.regular.measureText(pos) + small * 0.7f;
        }
        float iconY = topBase - small * 0.36f;
        v.stroke.setColor(t.subText);
        v.fill.setColor(t.subText);
        if (modes.shuffle() == 1) {
            drawShuffleIcon(v, c, ix, iconY, small * 0.42f);
            ix += small * 1.6f;
        }
        int rep = modes.repeat();
        if (rep > 0) drawRepeatIcon(v, c, ix, iconY, small * 0.42f, rep == 1, t);
        String app = hub.appLabel(hub.currentPackage());
        float aw = v.regular.measureText(app);
        c.drawText(app, r.right - pad - aw, topBase, v.regular);

        // Cover art.
        float barArea = small * 3.4f;
        float artTop = topBase + pad * 0.7f;
        float size = Math.min(r.bottom - barArea - artTop - pad * 0.4f, r.width() * 0.4f);
        box.set(r.left + pad, artTop, r.left + pad + size, artTop + size);
        drawArt(v, c, box, hub.art(), t);

        // Text block.
        float tx = box.right + pad;
        float maxW = r.right - pad - tx;
        float titleSize = r.height() * 0.085f;
        float lineGap = titleSize * 1.35f;
        float y = box.top + titleSize * 1.05f;
        v.bold.setTextSize(titleSize);
        v.bold.setColor(t.text);
        v.drawMarquee(c, hub.title(), tx, y, maxW, v.bold);
        v.regular.setTextSize(titleSize * 0.82f);
        v.regular.setColor(t.text);
        y += lineGap;
        c.drawText(ellipsize(hub.artist(), v, maxW), tx, y, v.regular);
        v.regular.setColor(t.subText);
        y += lineGap * 0.9f;
        c.drawText(ellipsize(hub.album(), v, maxW), tx, y, v.regular);

        // Bottom: volume bar or progress bar.
        float barY = r.bottom - barArea * 0.62f;
        float barH = small * 0.62f;
        float bx0 = r.left + pad, bx1 = r.right - pad;
        long now = SystemClock.uptimeMillis();
        if (mode == SHUFFLE) {
            drawOptions(v, c, bx0, bx1, barY, small, t, "Shuffle", new String[]{"Off", "Songs"}, shownShuffle);
        } else if (mode == REPEAT) {
            drawOptions(v, c, bx0, bx1, barY, small, t, "Repeat", new String[]{"Off", "One", "All"}, shownRepeat);
        } else if (now < volumeUntil && !scrubbing) {
            drawVolume(v, c, bx0, bx1, barY, barH, t);
            v.requestFrame(volumeUntil - now);
        } else {
            drawProgress(v, c, bx0, bx1, barY, barH, small, t);
            if (hub.isPlaying()) v.requestFrame(500);
        }
    }

    private void drawArt(ScreenView v, Canvas c, RectF b, Bitmap art, Theme t) {
        float radius = v.dp(4);
        if (art != null && !art.isRecycled()) {
            if (art != shaderBitmap) {
                shaderBitmap = art;
                artShader = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            // centre-crop into the square
            float scale = Math.max(b.width() / art.getWidth(), b.height() / art.getHeight());
            float dx = b.left + (b.width() - art.getWidth() * scale) / 2;
            float dy = b.top + (b.height() - art.getHeight() * scale) / 2;
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            artShader.setLocalMatrix(matrix);
            artPaint.setShader(artShader);
            c.drawRoundRect(b, radius, radius, artPaint);
        } else {
            v.fill.setShader(new LinearGradient(0, b.top, 0, b.bottom,
                    ClickWheelView.lighten(t.barTrack, 0.3f), t.barTrack, Shader.TileMode.CLAMP));
            c.drawRoundRect(b, radius, radius, v.fill);
            v.fill.setShader(null);
            // a simple note
            v.fill.setColor(t.subText);
            float s = b.width() * 0.14f;
            float cx = b.centerX() - s * 0.4f, cy = b.centerY() + s * 1.1f;
            c.drawOval(cx - s, cy - s * 0.75f, cx + s, cy + s * 0.75f, v.fill);
            float stemX = cx + s * 0.85f;
            c.drawRect(stemX, cy - s * 3.6f, stemX + s * 0.32f, cy, v.fill);
            c.drawRect(stemX, cy - s * 3.6f, stemX + s * 1.6f, cy - s * 3.0f, v.fill);
        }
        v.stroke.setColor(0x22000000);
        v.stroke.setStrokeWidth(Math.max(1f, v.dp(0.75f)));
        c.drawRoundRect(b, radius, radius, v.stroke);
    }

    private void drawProgress(ScreenView v, Canvas c, float x0, float x1, float y, float h, float small, Theme t) {
        long dur = hub.duration();
        long pos = scrubbing && scrubTarget >= 0 ? scrubTarget : hub.position();
        float frac = dur > 0 ? Math.min(1f, (float) pos / dur) : 0f;
        bar(v, c, x0, x1, y, h, frac, t);
        if (scrubbing) {
            // diamond knob
            float kx = x0 + (x1 - x0) * frac;
            float k = h * 0.95f;
            v.path.reset();
            v.path.moveTo(kx, y - k);
            v.path.lineTo(kx + k * 0.8f, y + h / 2);
            v.path.lineTo(kx, y + h + k);
            v.path.lineTo(kx - k * 0.8f, y + h / 2);
            v.path.close();
            v.fill.setColor(t.text);
            c.drawPath(v.path, v.fill);
        }
        v.regular.setTextSize(small * 0.95f);
        v.regular.setColor(t.text);
        float base = y + h + small * 1.35f;
        c.drawText(time(pos), x0, base, v.regular);
        String rem = dur > 0 ? "-" + time(dur - pos) : "";
        c.drawText(rem, x1 - v.regular.measureText(rem), base, v.regular);
        if (scrubbing) {
            v.regular.setTextAlign(Paint.Align.CENTER);
            v.regular.setColor(t.subText);
            c.drawText("Scrubbing", (x0 + x1) / 2, base, v.regular);
            v.regular.setTextAlign(Paint.Align.LEFT);
        }
    }

    /** "Shuffle   [Off] [Songs]" with the current choice highlighted (-1 = unknown). */
    private void drawOptions(ScreenView v, Canvas c, float x0, float x1, float y, float small, Theme t,
                             String label, String[] options, int selected) {
        float h = small * 1.9f;
        float top = y - h * 0.45f;
        v.bold.setTextSize(small * 1.05f);
        v.bold.setColor(t.text);
        c.drawText(label, x0, ScreenView.baseline(top + h / 2, v.bold), v.bold);
        float right = x1;
        v.regular.setTextSize(small * 0.95f);
        for (int i = options.length - 1; i >= 0; i--) {
            float w = v.regular.measureText(options[i]) + small * 1.6f;
            box.set(right - w, top, right, top + h);
            if (i == selected) {
                v.fill.setColor(0xFF000000);
                v.fill.setShader(new LinearGradient(0, box.top, 0, box.bottom, t.hlTop, t.hlBottom, Shader.TileMode.CLAMP));
                c.drawRoundRect(box, h / 2, h / 2, v.fill);
                v.fill.setShader(null);
                v.regular.setColor(t.hlText);
            } else {
                v.stroke.setColor(t.barTrack);
                v.stroke.setStrokeWidth(Math.max(1f, v.dp(1)));
                c.drawRoundRect(box, h / 2, h / 2, v.stroke);
                v.regular.setColor(t.text);
            }
            v.regular.setTextAlign(Paint.Align.CENTER);
            c.drawText(options[i], box.centerX(), ScreenView.baseline(box.centerY(), v.regular), v.regular);
            v.regular.setTextAlign(Paint.Align.LEFT);
            right -= w + small * 0.5f;
        }
        if (selected < 0) {
            v.regular.setColor(t.subText);
            v.regular.setTextSize(small * 0.85f);
            c.drawText("Turn the wheel", x0, top + h + small * 1.2f, v.regular);
        }
    }

    /** Two crossing arrows. */
    private void drawShuffleIcon(ScreenView v, Canvas c, float x, float cy, float s) {
        v.stroke.setStrokeWidth(Math.max(1.2f, s * 0.28f));
        v.stroke.setStrokeCap(Paint.Cap.ROUND);
        float w = s * 2.6f;
        c.drawLine(x, cy - s, x + w, cy + s, v.stroke);
        c.drawLine(x, cy + s, x + w, cy - s, v.stroke);
        arrowHead(v, c, x + w, cy + s, s * 0.7f, 1);
        arrowHead(v, c, x + w, cy - s, s * 0.7f, -1);
    }

    private void arrowHead(ScreenView v, Canvas c, float x, float y, float s, int down) {
        v.path.reset();
        v.path.moveTo(x + s * 0.2f, y);
        v.path.lineTo(x - s, y - s * 0.9f * (down > 0 ? 1.6f : -0.2f));
        v.path.lineTo(x - s, y + s * 0.9f * (down > 0 ? 0.2f : 1.6f));
        v.path.close();
        c.drawPath(v.path, v.fill);
    }

    /** A loop with an arrow; a small "1" for repeat-one. */
    private void drawRepeatIcon(ScreenView v, Canvas c, float x, float cy, float s, boolean one, Theme t) {
        v.stroke.setStrokeWidth(Math.max(1.2f, s * 0.28f));
        box.set(x, cy - s, x + s * 2.6f, cy + s);
        c.drawRoundRect(box, s * 0.6f, s * 0.6f, v.stroke);
        v.path.reset();
        v.path.moveTo(box.centerX() + s * 0.6f, box.top);
        v.path.lineTo(box.centerX() - s * 0.2f, box.top - s * 0.6f);
        v.path.lineTo(box.centerX() - s * 0.2f, box.top + s * 0.6f);
        v.path.close();
        c.drawPath(v.path, v.fill);
        if (one) {
            v.bold.setTextSize(s * 1.4f);
            v.bold.setColor(t.subText);
            v.bold.setTextAlign(Paint.Align.CENTER);
            c.drawText("1", box.centerX(), ScreenView.baseline(cy, v.bold), v.bold);
            v.bold.setTextAlign(Paint.Align.LEFT);
        }
    }

    private void drawVolume(ScreenView v, Canvas c, float x0, float x1, float y, float h, Theme t) {
        float s = h * 0.9f;
        v.fill.setColor(t.text);
        v.drawSpeaker(c, x0, y + h / 2, s * 0.7f);
        v.drawSpeaker(c, x1 - s * 2.2f, y + h / 2, s);
        bar(v, c, x0 + s * 2.2f, x1 - s * 3.0f, y, h, hub.volumeFraction(), t);
    }

    private void bar(ScreenView v, Canvas c, float x0, float x1, float y, float h, float frac, Theme t) {
        box.set(x0, y, x1, y + h);
        v.fill.setColor(0xFF000000);
        v.fill.setShader(new LinearGradient(0, y, 0, y + h,
                ClickWheelView.darken(t.barTrack, 0.08f), ClickWheelView.lighten(t.barTrack, 0.3f), Shader.TileMode.CLAMP));
        c.drawRoundRect(box, h / 2, h / 2, v.fill);
        if (frac > 0) {
            box.set(x0, y, x0 + Math.max(h, (x1 - x0) * frac), y + h);
            v.fill.setShader(new LinearGradient(0, y, 0, y + h,
                    ClickWheelView.lighten(t.barFill, 0.35f), ClickWheelView.darken(t.barFill, 0.1f), Shader.TileMode.CLAMP));
            c.drawRoundRect(box, h / 2, h / 2, v.fill);
        }
        v.fill.setShader(null);
    }

    private static String ellipsize(String s, ScreenView v, float w) {
        return TextUtils.ellipsize(s, v.regular, Math.max(0, w), TextUtils.TruncateAt.END).toString();
    }

    private static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec);
    }
}
