package app.wheelremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * The touch wheel. Sliding a finger around the ring is turned into steps: the angle
 * travelled (atan2 around the centre) is accumulated and every 360/stepsPerRev degrees
 * fires one step, clockwise = +1. A short tap on the ring presses the button under the
 * finger (Menu at the top, Next right, Play/Pause bottom, Previous left); the middle
 * button is Select.
 */
public class ClickWheelView extends View {

    public interface Listener {
        void onWheel(int dir);

        void onMenu();

        void onNext();

        void onPrevious();

        void onPlayPause();

        void onSelect();

        /** Centre button held down. */
        void onSelectLong();
    }

    private static final int NONE = 0, MENU = 1, NEXT = 2, PLAY = 3, PREV = 4, CENTER = 5;

    private Listener listener;
    private Theme theme = Theme.get(0);
    private int stepsPerRev = 20;

    private float cx, cy, rOuter, rInner;

    // touch state
    private int downZone = NONE;
    private int pressedZone = NONE;
    private double lastAngle;
    private double accum;
    private double travel;
    private boolean scrolling;
    private boolean longFired;

    private final Runnable longPress = () -> {
        if (downZone == CENTER) {
            longFired = true;
            pressedZone = NONE;
            invalidate();
            if (listener != null) listener.onSelectLong();
        }
    };

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();

    public ClickWheelView(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        label.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        label.setTextAlign(Paint.Align.CENTER);
        setHapticFeedbackEnabled(false);   // Clicker does the haptics
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setTheme(Theme t) {
        theme = t;
        invalidate();
    }

    public void setStepsPerRev(int n) {
        stepsPerRev = Math.max(8, n);
    }

    /** Fills the height it's given; when free to choose, it's about as tall as it is wide. */
    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h;
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) {
            h = MeasureSpec.getSize(heightSpec);
        } else {
            h = (int) (w * 0.94f);
            if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) h = Math.min(h, MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        cx = w / 2f;
        cy = h / 2f;
        rOuter = Math.min(w * 0.46f, h * 0.47f);
        rInner = rOuter * 0.37f;
    }

    // --- touch ------------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float d = (float) Math.hypot(x - cx, y - cy);
                if (d <= rInner) {
                    downZone = CENTER;
                } else if (d <= rOuter * 1.1f) {
                    downZone = ringZone(x, y);
                } else {
                    downZone = NONE;
                    return false;
                }
                pressedZone = downZone;
                longFired = false;
                if (downZone == CENTER) postDelayed(longPress, 550);
                lastAngle = Math.atan2(y - cy, x - cx);
                accum = 0;
                travel = 0;
                scrolling = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (downZone == NONE || downZone == CENTER) return true;
                float d = (float) Math.hypot(x - cx, y - cy);
                if (d < rInner * 0.5f) return true;      // angle is meaningless near the middle
                double a = Math.atan2(y - cy, x - cx);
                double delta = a - lastAngle;
                if (delta > Math.PI) delta -= 2 * Math.PI;
                if (delta < -Math.PI) delta += 2 * Math.PI;
                lastAngle = a;
                accum += delta;
                travel += Math.abs(delta);
                double step = 2 * Math.PI / stepsPerRev;
                if (!scrolling && travel > step * 0.5) {
                    scrolling = true;
                    pressedZone = NONE;
                    invalidate();
                }
                while (accum >= step) {
                    accum -= step;
                    if (listener != null) listener.onWheel(+1);
                }
                while (accum <= -step) {
                    accum += step;
                    if (listener != null) listener.onWheel(-1);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                int zone = scrolling || longFired ? NONE : downZone;
                reset();
                if (zone != NONE) fire(zone);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                reset();
                return true;
        }
        return true;
    }

    private void reset() {
        downZone = NONE;
        pressedZone = NONE;
        scrolling = false;
        invalidate();
    }

    private int ringZone(float x, float y) {
        double deg = Math.toDegrees(Math.atan2(y - cy, x - cx));   // 0 = right, 90 = down
        if (deg >= -45 && deg < 45) return NEXT;
        if (deg >= 45 && deg < 135) return PLAY;
        if (deg >= -135 && deg < -45) return MENU;
        return PREV;
    }

    private void fire(int zone) {
        if (listener == null) return;
        switch (zone) {
            case MENU: listener.onMenu(); break;
            case NEXT: listener.onNext(); break;
            case PLAY: listener.onPlayPause(); break;
            case PREV: listener.onPrevious(); break;
            case CENTER: listener.onSelect(); break;
        }
    }

    // --- drawing ----------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        if (rOuter <= 0) return;
        float edge = Math.max(1f, rOuter * 0.012f);

        // Ring with a soft top-lit gradient.
        fill.setShader(new LinearGradient(0, cy - rOuter, 0, cy + rOuter,
                lighten(theme.wheel, 0.06f), darken(theme.wheel, 0.05f), Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rOuter, fill);
        fill.setShader(null);
        stroke.setStrokeWidth(edge);
        stroke.setColor(theme.wheelEdge);
        c.drawCircle(cx, cy, rOuter - edge / 2, stroke);

        // Pressed quadrant.
        if (pressedZone >= MENU && pressedZone <= PREV) {
            float start = new float[]{0, 225, 315, 45, 135}[pressedZone];
            oval.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter);
            path.reset();
            path.arcTo(oval, start, 90, true);
            oval.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner);
            path.arcTo(oval, start + 90, -90);
            path.close();
            fill.setColor(theme.wheelPressed);
            c.drawPath(path, fill);
        }

        // Labels.
        float mid = (rOuter + rInner) / 2f + rOuter * 0.03f;
        float icon = rOuter * 0.085f;
        label.setColor(theme.wheelLabel);
        label.setTextSize(rOuter * 0.11f);
        label.setLetterSpacing(0.08f);
        Paint.FontMetrics fm = label.getFontMetrics();
        c.drawText("MENU", cx, cy - mid - (fm.ascent + fm.descent) / 2f, label);
        fill.setColor(theme.wheelLabel);
        drawSkip(c, cx + mid, cy, icon, true);
        drawSkip(c, cx - mid, cy, icon, false);
        drawPlayPause(c, cx, cy + mid, icon);

        // Centre button.
        boolean down = pressedZone == CENTER;
        int base = down ? darken(theme.center, 0.08f) : theme.center;
        fill.setShader(new RadialGradient(cx, cy - rInner * 0.4f, rInner * 1.4f,
                lighten(base, 0.05f), darken(base, 0.04f), Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, rInner, fill);
        fill.setShader(null);
        stroke.setColor(theme.centerEdge);
        c.drawCircle(cx, cy, rInner - edge / 2, stroke);
        // Inner shadow where the button meets the ring.
        stroke.setColor(0x14000000);
        stroke.setStrokeWidth(edge * 2.5f);
        c.drawCircle(cx, cy, rInner + edge * 1.3f, stroke);
    }

    /** Two triangles and a bar: >>| when forward, |<< otherwise. */
    private void drawSkip(Canvas c, float x, float y, float s, boolean forward) {
        float dir = forward ? 1 : -1;
        float w = s * 0.95f;
        path.reset();
        float x0 = x - dir * (w + s * 0.15f);
        tri(x0, y, w, s, dir);
        tri(x0 + dir * w, y, w, s, dir);
        c.drawPath(path, fill);
        float barX = x0 + dir * 2 * w;
        float bw = s * 0.22f;
        c.drawRect(Math.min(barX, barX + dir * bw), y - s, Math.max(barX, barX + dir * bw), y + s, fill);
    }

    private void tri(float x, float y, float w, float h, float dir) {
        path.moveTo(x, y - h);
        path.lineTo(x + dir * w, y);
        path.lineTo(x, y + h);
        path.close();
    }

    private void drawPlayPause(Canvas c, float x, float y, float s) {
        path.reset();
        float left = x - s * 1.35f;
        tri(left, y, s * 1.2f, s, 1);
        c.drawPath(path, fill);
        float bw = s * 0.32f;
        float bx = x + s * 0.2f;
        c.drawRect(bx, y - s, bx + bw, y + s, fill);
        c.drawRect(bx + bw * 2f, y - s, bx + bw * 3f, y + s, fill);
    }

    static int lighten(int color, float f) {
        return blend(color, Color.WHITE, f);
    }

    static int darken(int color, float f) {
        return blend(color, Color.BLACK, f);
    }

    static int blend(int a, int b, float f) {
        int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * f);
        int g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * f);
        int bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f);
        return Color.argb(Color.alpha(a), r, g, bl);
    }
}
