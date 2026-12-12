package app.wheelremote;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.SubMenu;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * The workout card above the player. Several workouts (Push day, Pull day, Cardio…), picked
 * from the name at the top. Each is free text: one exercise per line, tap a line to tick it
 * off, "# " starts a heading. Edit / Done edits the text in place. Saved on the phone.
 */
final class WorkoutPanel extends LinearLayout {

    interface Listener {
        /** Editing started (true) or finished (false): the player makes room for the keyboard. */
        void onWorkoutEditing(boolean editing);

        /** A line was ticked or unticked (for the click sound). */
        void onWorkoutTick();

        /** More than one workout is a Pro feature. */
        boolean workoutsUnlimited();

        /** Tried to add a workout without Pro. */
        void onWorkoutNeedsPro();
    }

    private static final float[] SIZES = {14f, 17f, 21f};
    private static final String[] PRESETS = {"Push day", "Pull day", "Leg day", "Upper body", "Lower body",
            "Full body", "Cardio", "Core", "Mobility", "Rest day"};
    private static final String HINT = "Tap Edit to write this workout.\n\n"
            + "One exercise per line, for example:\nSquats 4 × 8\nBench press 4 × 6\nPlank 3 × 45 s\n\n"
            + "Then tap a line to tick it off. Start a line with # for a heading.\n\n"
            + "Tap the name above to switch workouts or add one.";

    private final Workouts workouts;
    private final Listener listener;
    private final LinearLayout header, rows;
    private final TextView name, progress, resetButton, editButton;
    private final ScrollView viewScroll, editScroll;
    private final EditText editText;
    private boolean editing;
    private float textSp = SIZES[1];
    private Theme theme = Theme.get(0);

    WorkoutPanel(Context ctx, SharedPreferences prefs, Listener listener) {
        super(ctx);
        this.workouts = new Workouts(prefs);
        this.listener = listener;
        setOrientation(VERTICAL);
        int pad = dp(14);

        header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(pad, dp(5), dp(8), dp(5));
        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(VERTICAL);
        name = new TextView(ctx);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        progress = new TextView(ctx);
        progress.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        progress.setSingleLine();
        titles.addView(name);
        titles.addView(progress);
        titles.setOnClickListener(v -> {
            if (!editing) showWorkoutMenu(v);
        });
        header.addView(titles, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        resetButton = pill(ctx, "Reset");
        resetButton.setOnClickListener(v -> {
            workouts.clearTicks();
            refresh();
        });
        LayoutParams rp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rp.rightMargin = dp(8);
        header.addView(resetButton, rp);
        editButton = pill(ctx, "Edit");
        editButton.setOnClickListener(v -> setEditing(!editing));
        header.addView(editButton);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        rows = new LinearLayout(ctx);
        rows.setOrientation(VERTICAL);
        rows.setPadding(dp(8), dp(6), dp(8), dp(14));
        viewScroll = new ScrollView(ctx);
        viewScroll.setFillViewport(true);
        viewScroll.addView(rows);
        addView(viewScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        editText = new EditText(ctx);
        editText.setBackground(null);
        editText.setGravity(Gravity.TOP | Gravity.START);
        editText.setPadding(pad, dp(10), pad, dp(14));
        editText.setLineSpacing(0, 1.2f);
        editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editText.setHint("One exercise per line. # for a heading.");
        editScroll = new ScrollView(ctx);
        editScroll.setFillViewport(true);
        editScroll.addView(editText);
        editScroll.setVisibility(GONE);
        addView(editScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        workouts.freshenTicks();
        refresh();
    }

    boolean isEditing() {
        return editing;
    }

    void setEditing(boolean on) {
        if (on == editing) return;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (on) {
            editing = true;
            editText.setText(workouts.current().text);
            viewScroll.setVisibility(GONE);
            editScroll.setVisibility(VISIBLE);
            editText.requestFocus();
            editText.setSelection(editText.length());
            if (imm != null) editText.post(() -> imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT));
        } else {
            save();                     // while still editing, so the text is kept
            editing = false;
            if (imm != null) imm.hideSoftInputFromWindow(editText.getWindowToken(), 0);
            editText.clearFocus();
            editScroll.setVisibility(GONE);
            viewScroll.setVisibility(VISIBLE);
        }
        refresh();
        if (listener != null) listener.onWorkoutEditing(on);
    }

    /** Keeps what's typed so far (Done, or the app going to the background mid-edit). */
    void save() {
        if (editing) workouts.setText(editText.getText().toString());
    }

    /** The app came back: a new day starts with nothing ticked. */
    void onResume() {
        workouts.freshenTicks();
        if (!editing) refresh();
    }

    void setTextSizeLevel(int level) {
        textSp = SIZES[Math.max(0, Math.min(SIZES.length - 1, level))];
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        refresh();
    }

    void setTheme(Theme t) {
        theme = t;
        float r = dp(14);
        GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.lcdTop, t.lcdBottom});
        card.setCornerRadius(r);
        card.setStroke(dp(4), t.bezel);
        setBackground(card);
        int inset = dp(4);
        setPadding(inset, inset, inset, inset);
        GradientDrawable head = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{t.statusTop, t.statusBottom});
        float hr = r - inset;
        head.setCornerRadii(new float[]{hr, hr, hr, hr, 0, 0, 0, 0});
        header.setBackground(head);
        name.setTextColor(t.statusText);
        progress.setTextColor(t.subText);
        editText.setTextColor(t.text);
        editText.setHintTextColor(t.subText);
        stylePill(editButton, true);
        stylePill(resetButton, false);
        refresh();
    }

    // --- the view ----------------------------------------------------------------------------

    private void refresh() {
        Workouts.Workout w = workouts.current();
        name.setText(editing ? w.name : w.name + "  ▾");
        List<String> lines = Workouts.lines(w.text);
        int done = workouts.doneCount();
        if (editing) {
            progress.setText("Editing");
        } else if (lines.isEmpty()) {
            progress.setText(workouts.all.size() > 1 ? (workouts.currentIndex() + 1) + " of " + workouts.all.size() + " workouts" : "Tap to switch or add");
        } else {
            progress.setText(done == lines.size() ? "All " + done + " done" : done + " of " + lines.size() + " done");
        }
        editButton.setText(editing ? "Done" : "Edit");
        resetButton.setVisibility(!editing && done > 0 ? VISIBLE : GONE);
        if (!editing) buildRows(w);
    }

    private void buildRows(Workouts.Workout w) {
        rows.removeAllViews();
        Context ctx = getContext();
        if (w.text.trim().isEmpty()) {
            TextView hint = new TextView(ctx);
            hint.setText(HINT);
            hint.setTextColor(theme.subText);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
            hint.setLineSpacing(0, 1.2f);
            hint.setPadding(dp(6), dp(4), dp(6), 0);
            rows.addView(hint);
            return;
        }
        for (String raw : w.text.split("\n", -1)) {
            String s = raw.trim();
            if (s.isEmpty()) {
                rows.addView(new View(ctx), new LayoutParams(LayoutParams.MATCH_PARENT, dp(8)));
            } else if (s.startsWith("#")) {
                TextView h = new TextView(ctx);
                h.setText(s.replaceFirst("^#+\\s*", ""));
                h.setTypeface(Typeface.DEFAULT_BOLD);
                h.setTextColor(theme.text);
                h.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp + 1);
                h.setPadding(dp(6), dp(8), dp(6), dp(2));
                rows.addView(h);
            } else {
                rows.addView(lineRow(ctx, s, w.done.contains(s)));
            }
        }
    }

    private View lineRow(Context ctx, String line, boolean done) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(5), dp(6), dp(5));
        CheckDot dot = new CheckDot(ctx, done);
        int size = dp(textSp + 7);
        LayoutParams lp = new LayoutParams(size, size);
        lp.rightMargin = dp(12);
        row.addView(dot, lp);
        TextView t = new TextView(ctx);
        t.setText(line);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        t.setLineSpacing(0, 1.1f);
        t.setTextColor(done ? theme.subText : theme.text);
        if (done) t.setPaintFlags(t.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        row.addView(t, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(v -> {
            workouts.toggle(line);
            if (listener != null) listener.onWorkoutTick();
            refresh();
        });
        return row;
    }

    /** A round tick box in the theme's highlight colour. */
    private final class CheckDot extends View {
        private final boolean done;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();

        CheckDot(Context ctx, boolean done) {
            super(ctx);
            this.done = done;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f - dp(1.5f);
            float cx = w / 2f, cy = h / 2f;
            if (done) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(theme.hlBottom);
                c.drawCircle(cx, cy, r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(r * 0.22f);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setColor(theme.hlText);
                tick.reset();
                tick.moveTo(cx - r * 0.45f, cy + r * 0.02f);
                tick.lineTo(cx - r * 0.1f, cy + r * 0.36f);
                tick.lineTo(cx + r * 0.48f, cy - r * 0.32f);
                c.drawPath(tick, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.8f));
                p.setColor(theme.subText);
                c.drawCircle(cx, cy, r, p);
            }
        }
    }

    // --- switching, adding, renaming, deleting ------------------------------------------------

    private static final int GROUP_PICK = 1, ID_RENAME = 1000, ID_DELETE = 1001, ID_OTHER = 1002, ID_NEEDS_PRO = 1003, ID_PRESET = 2000;

    private void showWorkoutMenu(View anchor) {
        PopupMenu pm = new PopupMenu(getContext(), anchor);
        Menu m = pm.getMenu();
        for (int i = 0; i < workouts.all.size(); i++) {
            m.add(GROUP_PICK, i, i, workouts.all.get(i).name).setCheckable(true).setChecked(i == workouts.currentIndex());
        }
        m.setGroupCheckable(GROUP_PICK, true, true);
        if (listener == null || listener.workoutsUnlimited()) {
            SubMenu add = m.addSubMenu(0, 0, 500, "New workout…");
            for (int i = 0; i < PRESETS.length; i++) add.add(0, ID_PRESET + i, i, PRESETS[i]);
            add.add(0, ID_OTHER, PRESETS.length, "Other name…");
        } else {
            m.add(0, ID_NEEDS_PRO, 500, "New workout… (Pro)");
        }
        m.add(0, ID_RENAME, 501, "Rename “" + workouts.current().name + "”…");
        m.add(0, ID_DELETE, 502, workouts.all.size() > 1 ? "Delete “" + workouts.current().name + "”…" : "Clear this workout…");
        pm.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (item.getGroupId() == GROUP_PICK) {
                workouts.select(id);
                viewScroll.scrollTo(0, 0);
                refresh();
            } else if (id >= ID_PRESET && id < ID_PRESET + PRESETS.length) {
                addWorkout(PRESETS[id - ID_PRESET]);
            } else if (id == ID_NEEDS_PRO) {
                listener.onWorkoutNeedsPro();
            } else if (id == ID_OTHER) {
                askName("New workout", "", this::addWorkout);
            } else if (id == ID_RENAME) {
                askName("Rename workout", workouts.current().name, n -> {
                    workouts.current().name = n;
                    workouts.save();
                    refresh();
                });
            } else if (id == ID_DELETE) {
                confirmDelete();
            } else {
                return false;
            }
            return true;
        });
        pm.show();
    }

    private void addWorkout(String n) {
        workouts.add(n);
        refresh();
        setEditing(true);
    }

    private interface NameDone {
        void done(String name);
    }

    private void askName(String title, String initial, NameDone done) {
        EditText et = new EditText(getContext());
        et.setSingleLine();
        et.setText(initial);
        et.setSelectAllOnFocus(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        FrameLayout box = new FrameLayout(getContext());
        box.setPadding(dp(22), dp(4), dp(22), 0);
        box.addView(et);
        new AlertDialog.Builder(getContext())
                .setTitle(title)
                .setView(box)
                .setPositiveButton("OK", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (!n.isEmpty()) done.done(n);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmDelete() {
        boolean last = workouts.all.size() <= 1;
        String n = workouts.current().name;
        new AlertDialog.Builder(getContext())
                .setTitle(last ? "Clear “" + n + "”?" : "Delete “" + n + "”?")
                .setMessage(last ? "Its text is removed. It's your only workout, so it stays." : "This can't be undone.")
                .setPositiveButton(last ? "Clear" : "Delete", (d, w) -> {
                    workouts.deleteCurrent();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // --- bits --------------------------------------------------------------------------------------

    private TextView pill(Context ctx, String text) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setPadding(dp(14), dp(5), dp(14), dp(5));
        return b;
    }

    private void stylePill(TextView b, boolean filled) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                filled ? new int[]{theme.hlTop, theme.hlBottom} : new int[]{0x00000000, 0x00000000});
        d.setCornerRadius(dp(20));
        if (!filled) d.setStroke(dp(1.5f), theme.hlBottom);
        b.setBackground(d);
        b.setTextColor(filled ? theme.hlText : theme.hlBottom);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
