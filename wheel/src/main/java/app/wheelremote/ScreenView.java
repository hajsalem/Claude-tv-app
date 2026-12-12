package app.wheelremote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.List;

/**
 * The little screen: a bezel, a status bar (play state, title, battery) and a stack of
 * pages that slide left/right as you go in and out of menus.
 */
public class ScreenView extends View {

    public interface Status {
        boolean hasSession();

        boolean isPlaying();

        int battery();
    }

    // --- pages ------------------------------------------------------------------------

    public abstract static class Page {
        final String title;

        Page(String title) {
            this.title = title;
        }

        String title() {
            return title;
        }

        abstract void draw(ScreenView v, Canvas c, RectF r);

        /** Returns true if something changed (that's when the wheel clicks). */
        boolean onWheel(int dir) {
            return false;
        }

        void onSelect() {
        }

        /** Centre button held. Returns true if it did something. */
        boolean onSelectLong() {
            return false;
        }

        /** Menu/back pressed. Return true to handle it here instead of leaving the page. */
        boolean onBack() {
            return false;
        }

        void onShow() {
        }

        void onHide() {
        }

        void reload() {
        }
    }

    public static final class Item {
        final String label;
        String sub;
        String detail;
        boolean arrow;
        boolean playing;
        Runnable action;
        Runnable holdAction;

        Item(String label) {
            this.label = label == null ? "" : label;
        }

        Item sub(String s) {
            sub = s;
            return this;
        }

        Item detail(String d) {
            detail = d;
            return this;
        }

        Item arrow() {
            arrow = true;
            return this;
        }

        Item playing(boolean p) {
            playing = p;
            return this;
        }

        Item action(Runnable r) {
            action = r;
            return this;
        }

        /** What holding the centre button on this row does. */
        Item onHold(Runnable r) {
            holdAction = r;
            return this;
        }
    }

    public interface ItemSource {
        List<Item> items();
    }

    public static class ListPage extends Page {
        final ItemSource source;
        final boolean twoLine;
        List<Item> items = new ArrayList<>();
        int sel, top;
        boolean selectPlayingOnShow;
        Runnable onShowHook, onHideHook;
        int rowsOverride;           // rows that fit, when drawn in a smaller area
        boolean focused = true;     // draw the highlight bar

        ListPage(String title, boolean twoLine, ItemSource source) {
            super(title);
            this.twoLine = twoLine;
            this.source = source;
        }

        ListPage selectPlayingOnShow() {
            selectPlayingOnShow = true;
            return this;
        }

        ListPage onShow(Runnable r) {
            onShowHook = r;
            return this;
        }

        ListPage onHide(Runnable r) {
            onHideHook = r;
            return this;
        }

        @Override
        void onHide() {
            if (onHideHook != null) onHideHook.run();
        }

        @Override
        void reload() {
            List<Item> l = source.items();
            items = l == null ? new ArrayList<>() : l;
            sel = Math.max(0, Math.min(sel, items.size() - 1));
        }

        @Override
        void onShow() {
            sel = 0;
            top = 0;
            reload();
            if (selectPlayingOnShow) {
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).playing) {
                        sel = i;
                        top = Math.max(0, i - 1);
                        break;
                    }
                }
            }
            if (onShowHook != null) onShowHook.run();
        }

        @Override
        boolean onWheel(int dir) {
            int n = Math.max(0, Math.min(items.size() - 1, sel + dir));
            if (n == sel) return false;
            sel = n;
            return true;
        }

        @Override
        void onSelect() {
            if (sel >= 0 && sel < items.size()) {
                Runnable a = items.get(sel).action;
                if (a != null) a.run();
            }
        }

        @Override
        boolean onSelectLong() {
            if (sel >= 0 && sel < items.size()) {
                Runnable a = items.get(sel).holdAction;
                if (a != null) {
                    a.run();
                    return true;
                }
            }
            return false;
        }

        @Override
        void draw(ScreenView v, Canvas c, RectF r) {
            v.drawList(this, c, r);
        }
    }

    // --- view state ---------------------------------------------------------------------

    private final ArrayList<Page> stack = new ArrayList<>();
    private Theme theme = Theme.get(0);
    private Status status;

    private Page leaving;
    private int animDir;
    private float animT = 1f;
    private ValueAnimator anim;

    private long marqueeStart = SystemClock.uptimeMillis();
    private long frameDelay = Long.MAX_VALUE;

    private String message;
    private long messageUntil;

    private final float density;
    private final RectF bezel = new RectF(), lcd = new RectF(), content = new RectF(), tmp = new RectF();
    private final Path clip = new Path();
    final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    final TextPaint bold = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    final TextPaint regular = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();

    public ScreenView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        bold.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        regular.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        stroke.setStyle(Paint.Style.STROKE);
    }

    float dp(float v) {
        return v * density;
    }

    Theme theme() {
        return theme;
    }

    public void setTheme(Theme t) {
        theme = t;
        invalidate();
    }

    public void setStatus(Status s) {
        status = s;
    }

    // --- navigation ---------------------------------------------------------------------

    public void setRoot(Page p) {
        for (Page old : stack) old.onHide();
        stack.clear();
        stack.add(p);
        p.onShow();
        resetMarquee();
        invalidate();
    }

    public Page top() {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    public void push(Page p) {
        Page old = top();
        stack.add(p);
        p.onShow();
        startSlide(old, +1);
    }

    /** Back one level. Returns false at the root. */
    public boolean pop() {
        if (stack.size() <= 1) return false;
        Page old = stack.remove(stack.size() - 1);
        old.onHide();
        top().reload();
        startSlide(old, -1);
        return true;
    }

    /** Re-read every page's data, e.g. after the track changed. */
    public void reloadAll() {
        for (Page p : stack) p.reload();
        invalidate();
    }

    public boolean onWheel(int dir) {
        Page p = top();
        if (p == null) return false;
        boolean changed = p.onWheel(dir);
        if (changed) {
            resetMarquee();
            invalidate();
        }
        return changed;
    }

    public void onSelect() {
        Page p = top();
        if (p != null) p.onSelect();
        invalidate();
    }

    public boolean onSelectLong() {
        Page p = top();
        boolean done = p != null && p.onSelectLong();
        invalidate();
        return done;
    }

    /** Menu/back: the page may handle it (e.g. cancel a move), else go up a level. */
    public boolean back() {
        Page p = top();
        if (p != null && p.onBack()) {
            invalidate();
            return true;
        }
        return pop();
    }

    public void showMessage(String text) {
        message = text;
        messageUntil = SystemClock.uptimeMillis() + 2200;
        invalidate();
    }

    private void startSlide(Page old, int dir) {
        if (anim != null) anim.cancel();
        leaving = old;
        animDir = dir;
        animT = 0f;
        resetMarquee();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> {
            animT = (float) a.getAnimatedValue();
            if (animT >= 1f) leaving = null;
            invalidate();
        });
        anim.start();
    }

    void resetMarquee() {
        marqueeStart = SystemClock.uptimeMillis();
    }

    /** Ask for another frame within delayMs (marquee, progress bar). */
    void requestFrame(long delayMs) {
        frameDelay = Math.min(frameDelay, delayMs);
    }

    // --- layout & frame -------------------------------------------------------------------

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = (int) (w * 0.76f);
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
            h = Math.min(h, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        bezel.set(0, 0, w, h);
        float inset = dp(7);
        lcd.set(inset, inset, w - inset, h - inset);
        clip.reset();
        clip.addRoundRect(lcd, dp(6), dp(6), Path.Direction.CW);
    }

    float statusHeight() {
        return lcd.height() * 0.125f;
    }

    @Override
    protected void onDraw(Canvas c) {
        frameDelay = Long.MAX_VALUE;

        // Bezel.
        fill.setShader(null);
        fill.setColor(theme.bezel);
        c.drawRoundRect(bezel, dp(14), dp(14), fill);

        c.save();
        c.clipPath(clip);
        fill.setShader(new LinearGradient(0, lcd.top, 0, lcd.bottom, theme.lcdTop, theme.lcdBottom, Shader.TileMode.CLAMP));
        c.drawRect(lcd, fill);
        fill.setShader(null);

        float sh = statusHeight();
        content.set(lcd.left, lcd.top + sh, lcd.right, lcd.bottom);

        // Pages.
        c.save();
        c.clipRect(content);
        Page p = top();
        float w = content.width();
        if (leaving != null && animT < 1f) {
            float oldX = animDir > 0 ? -animT * w : animT * w;
            float newX = animDir > 0 ? (1 - animT) * w : -(1 - animT) * w;
            drawPage(c, leaving, oldX);
            if (p != null) drawPage(c, p, newX);
        } else if (p != null) {
            drawPage(c, p, 0);
        }
        c.restore();

        drawStatusBar(c, sh, p);
        drawMessage(c);
        c.restore();

        // Glass sheen.
        fill.setShader(new LinearGradient(0, lcd.top, 0, lcd.top + lcd.height() * 0.5f,
                0x0EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(lcd, dp(6), dp(6), fill);
        fill.setShader(null);

        if (frameDelay != Long.MAX_VALUE) postInvalidateDelayed(frameDelay);
    }

    private void drawPage(Canvas c, Page page, float dx) {
        c.save();
        c.translate(dx, 0);
        page.draw(this, c, content);
        c.restore();
    }

    private void drawStatusBar(Canvas c, float sh, Page p) {
        tmp.set(lcd.left, lcd.top, lcd.right, lcd.top + sh);
        fill.setShader(new LinearGradient(0, tmp.top, 0, tmp.bottom, theme.statusTop, theme.statusBottom, Shader.TileMode.CLAMP));
        c.drawRect(tmp, fill);
        fill.setShader(null);
        fill.setColor(ClickWheelView.darken(theme.statusBottom, 0.25f));
        c.drawRect(tmp.left, tmp.bottom - Math.max(1, dp(0.75f)), tmp.right, tmp.bottom, fill);

        float pad = sh * 0.35f;
        float cy = tmp.centerY();
        float side = sh * 1.6f;

        // Title.
        if (p != null) {
            bold.setColor(theme.statusText);
            bold.setTextSize(sh * 0.52f);
            bold.setTextAlign(Paint.Align.CENTER);
            String t = TextUtils.ellipsize(p.title(), bold, tmp.width() - 2 * (side + pad), TextUtils.TruncateAt.END).toString();
            c.drawText(t, tmp.centerX(), baseline(cy, bold), bold);
            bold.setTextAlign(Paint.Align.LEFT);
        }

        // Play state.
        fill.setColor(theme.statusText);
        float s = sh * 0.22f;
        float x = tmp.left + pad;
        if (status != null && status.hasSession()) {
            if (status.isPlaying()) {
                path.reset();
                path.moveTo(x, cy - s);
                path.lineTo(x + s * 1.6f, cy);
                path.lineTo(x, cy + s);
                path.close();
                c.drawPath(path, fill);
            } else {
                c.drawRect(x, cy - s, x + s * 0.55f, cy + s, fill);
                c.drawRect(x + s * 1.05f, cy - s, x + s * 1.6f, cy + s, fill);
            }
        }

        // Battery.
        int level = status == null ? -1 : status.battery();
        if (level >= 0) {
            float bh = sh * 0.42f, bw = bh * 2.1f;
            float right = tmp.right - pad - bh * 0.18f;
            tmp.set(right - bw, cy - bh / 2, right, cy + bh / 2);
            stroke.setColor(theme.statusText);
            stroke.setStrokeWidth(Math.max(1f, dp(1)));
            c.drawRoundRect(tmp, bh * 0.15f, bh * 0.15f, stroke);
            c.drawRect(right, cy - bh * 0.2f, right + bh * 0.18f, cy + bh * 0.2f, fill);
            float in = dp(2);
            float fw = (bw - 2 * in) * Math.max(0, Math.min(100, level)) / 100f;
            int top = level <= 20 ? 0xFFF26B5B : 0xFF8BE06A;
            int bot = level <= 20 ? 0xFFD0392B : 0xFF3FAE2A;
            fill.setShader(new LinearGradient(0, tmp.top, 0, tmp.bottom, top, bot, Shader.TileMode.CLAMP));
            c.drawRect(tmp.left + in, tmp.top + in, tmp.left + in + fw, tmp.bottom - in, fill);
            fill.setShader(null);
        }
    }

    private void drawMessage(Canvas c) {
        if (message == null) return;
        long now = SystemClock.uptimeMillis();
        if (now > messageUntil) {
            message = null;
            return;
        }
        regular.setColor(0xFFFFFFFF);
        regular.setTextSize(content.height() * 0.085f);
        int maxW = (int) (content.width() * 0.72f);
        StaticLayout layout = StaticLayout.Builder.obtain(message, 0, message.length(), regular, maxW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build();
        float pad = dp(12);
        float bw = maxW + 2 * pad, bh = layout.getHeight() + 2 * pad;
        tmp.set(content.centerX() - bw / 2, content.centerY() - bh / 2, content.centerX() + bw / 2, content.centerY() + bh / 2);
        fill.setColor(0xD8202326);
        c.drawRoundRect(tmp, dp(10), dp(10), fill);
        c.save();
        c.translate(tmp.left + pad, tmp.top + pad);
        layout.draw(c);
        c.restore();
        requestFrame(messageUntil - now);
    }

    // --- list drawing -----------------------------------------------------------------------

    void drawList(ListPage page, Canvas c, RectF r) {
        List<Item> items = page.items;
        int rows = page.rowsOverride > 0 ? page.rowsOverride : page.twoLine ? 4 : 6;
        float rowH = r.height() / rows;
        int n = items.size();
        if (n == 0) {
            regular.setColor(theme.subText);
            regular.setTextSize(rowH * 0.42f);
            regular.setTextAlign(Paint.Align.CENTER);
            c.drawText("Nothing here", r.centerX(), baseline(r.centerY(), regular), regular);
            regular.setTextAlign(Paint.Align.LEFT);
            return;
        }
        if (page.sel < page.top) page.top = page.sel;
        if (page.sel >= page.top + rows) page.top = page.sel - rows + 1;
        page.top = Math.max(0, Math.min(page.top, n - rows));

        boolean scroll = n > rows;
        float sbW = scroll ? dp(7) : 0;
        float right = r.right - sbW;
        float pad = rowH * (page.twoLine ? 0.16f : 0.26f);

        for (int i = page.top; i < Math.min(n, page.top + rows); i++) {
            Item it = items.get(i);
            float y0 = r.top + (i - page.top) * rowH;
            boolean selected = i == page.sel && page.focused;
            if (selected) {
                fill.setColor(0xFF000000);     // opaque: the paint's alpha also applies to the gradient
                fill.setShader(new LinearGradient(0, y0, 0, y0 + rowH, theme.hlTop, theme.hlBottom, Shader.TileMode.CLAMP));
                c.drawRect(r.left, y0, right, y0 + rowH, fill);
                fill.setShader(null);
            }
            int color = selected ? theme.hlText : theme.text;
            float mainSize = rowH * (page.twoLine ? 0.30f : 0.44f);
            float mainBase = page.twoLine ? y0 + rowH * 0.43f : baselineFor(y0 + rowH / 2, mainSize);
            float rx = right - pad;

            if (it.arrow) {
                float s = mainSize * 0.32f;
                float ay = page.twoLine ? y0 + rowH / 2 : y0 + rowH / 2;
                stroke.setColor(color);
                stroke.setStrokeWidth(Math.max(1.5f, mainSize * 0.11f));
                stroke.setStrokeCap(Paint.Cap.ROUND);
                stroke.setStrokeJoin(Paint.Join.ROUND);
                path.reset();
                path.moveTo(rx - s, ay - s * 1.4f);
                path.lineTo(rx, ay);
                path.lineTo(rx - s, ay + s * 1.4f);
                c.drawPath(path, stroke);
                rx -= s + pad * 0.8f;
            }
            if (it.detail != null && !it.detail.isEmpty()) {
                regular.setTextSize(mainSize * 0.92f);
                regular.setColor(selected ? theme.hlText : theme.subText);
                String d = TextUtils.ellipsize(it.detail, regular, r.width() * 0.4f, TextUtils.TruncateAt.END).toString();
                float dw = regular.measureText(d);
                c.drawText(d, rx - dw, page.twoLine ? y0 + rowH / 2 + mainSize * 0.35f : mainBase, regular);
                rx -= dw + pad * 0.7f;
            }
            if (it.playing) {
                fill.setColor(color);
                float s = mainSize * 0.36f;
                float iy = page.twoLine ? y0 + rowH / 2 : y0 + rowH / 2;
                drawSpeaker(c, rx - s * 2.4f, iy, s);
                rx -= s * 2.6f + pad * 0.5f;
            }

            float lx = r.left + pad;
            float maxW = rx - lx;
            bold.setTextSize(mainSize);
            bold.setColor(color);
            if (selected) drawMarquee(c, it.label, lx, mainBase, maxW, bold);
            else c.drawText(TextUtils.ellipsize(it.label, bold, maxW, TextUtils.TruncateAt.END).toString(), lx, mainBase, bold);

            if (page.twoLine && it.sub != null && !it.sub.isEmpty()) {
                regular.setTextSize(mainSize * 0.82f);
                regular.setColor(selected ? theme.hlText : theme.subText);
                c.drawText(TextUtils.ellipsize(it.sub, regular, maxW, TextUtils.TruncateAt.END).toString(),
                        lx, y0 + rowH * 0.78f, regular);
            }
            if (!selected && page.twoLine && i < n - 1) {
                fill.setColor(0x14000000);
                c.drawRect(r.left + pad, y0 + rowH - 1, right, y0 + rowH, fill);
            }
        }

        if (scroll) {
            float x0 = r.right - sbW;
            fill.setColor(ClickWheelView.darken(theme.lcdBottom, 0.08f));
            c.drawRect(x0, r.top, r.right, r.bottom, fill);
            float thumbH = Math.max(dp(14), r.height() * rows / n);
            float ty = r.top + (r.height() - thumbH) * page.top / Math.max(1, n - rows);
            tmp.set(x0 + dp(1.5f), ty + dp(1.5f), r.right - dp(1.5f), ty + thumbH - dp(1.5f));
            fill.setShader(new LinearGradient(tmp.left, 0, tmp.right, 0, theme.hlTop, theme.hlBottom, Shader.TileMode.CLAMP));
            c.drawRoundRect(tmp, dp(3), dp(3), fill);
            fill.setShader(null);
        }
    }

    void drawSpeaker(Canvas c, float x, float cy, float s) {
        c.drawRect(x, cy - s * 0.45f, x + s * 0.6f, cy + s * 0.45f, fill);
        path.reset();
        path.moveTo(x + s * 0.5f, cy - s * 0.45f);
        path.lineTo(x + s * 1.2f, cy - s);
        path.lineTo(x + s * 1.2f, cy + s);
        path.lineTo(x + s * 0.5f, cy + s * 0.45f);
        path.close();
        c.drawPath(path, fill);
        stroke.setColor(fill.getColor());
        stroke.setStrokeWidth(Math.max(1f, s * 0.2f));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        tmp.set(x + s * 0.9f, cy - s * 0.8f, x + s * 2.1f, cy + s * 0.8f);
        c.drawArc(tmp, -45, 90, false, stroke);
    }

    /** Text that scrolls sideways when it doesn't fit (only for the highlighted line). */
    void drawMarquee(Canvas c, String s, float x, float base, float maxW, TextPaint p) {
        float w = p.measureText(s);
        if (w <= maxW || maxW <= 0) {
            c.drawText(s, x, base, p);
            return;
        }
        long t = SystemClock.uptimeMillis() - marqueeStart;
        long pause = 1400;
        float gap = Math.max(dp(28), maxW * 0.3f);
        float cycle = w + gap;
        float speed = dp(34);                              // px per second
        long travelMs = (long) (cycle / speed * 1000);
        float off = 0;
        if (t > pause) {
            long phase = (t - pause) % (travelMs + pause);
            off = phase < travelMs ? phase / 1000f * speed : 0;
        }
        c.save();
        c.clipRect(x, base - p.getTextSize() * 1.3f, x + maxW, base + p.getTextSize() * 0.5f);
        c.drawText(s, x - off, base, p);
        c.drawText(s, x - off + cycle, base, p);
        c.restore();
        requestFrame(16);
    }

    static float baseline(float centerY, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return centerY - (fm.ascent + fm.descent) / 2f;
    }

    private float baselineFor(float centerY, float size) {
        bold.setTextSize(size);
        return baseline(centerY, bold);
    }
}
