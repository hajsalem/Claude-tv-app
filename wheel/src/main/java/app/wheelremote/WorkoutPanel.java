package app.wheelremote;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The workout card above the player: your regimen as free text, scrolled with a finger,
 * edited in place with Edit / Done. Saved on the phone.
 */
final class WorkoutPanel extends LinearLayout {

    interface Listener {
        /** Editing started (true) or finished (false): the player makes room for the keyboard. */
        void onWorkoutEditing(boolean editing);
    }

    static final String KEY_TEXT = "workout_text";
    private static final float[] SIZES = {14f, 17f, 21f};
    private static final String HINT = "Tap Edit to write your workout.\n\n"
            + "For example:\nWarm-up: 5 min easy\nSquats 4 × 8\nBench press 4 × 6\nRows 3 × 10\nPlank 3 × 45 s";

    private final SharedPreferences prefs;
    private final Listener listener;
    private final LinearLayout header;
    private final TextView title, button, viewText;
    private final ScrollView viewScroll, editScroll;
    private final EditText editText;
    private boolean editing;
    private Theme theme = Theme.get(0);

    WorkoutPanel(Context ctx, SharedPreferences prefs, Listener listener) {
        super(ctx);
        this.prefs = prefs;
        this.listener = listener;
        setOrientation(VERTICAL);
        int pad = dp(14);

        header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(pad, dp(6), dp(8), dp(6));
        title = new TextView(ctx);
        title.setText("Workout");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        button = new TextView(ctx);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setPadding(dp(14), dp(5), dp(14), dp(5));
        button.setOnClickListener(v -> setEditing(!editing));
        header.addView(button);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        viewText = new TextView(ctx);
        viewText.setPadding(pad, dp(10), pad, dp(14));
        viewText.setLineSpacing(0, 1.2f);
        viewText.setTextIsSelectable(false);
        viewScroll = new ScrollView(ctx);
        viewScroll.setFillViewport(true);
        viewScroll.addView(viewText);
        addView(viewScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        editText = new EditText(ctx);
        editText.setBackground(null);
        editText.setGravity(Gravity.TOP | Gravity.START);
        editText.setPadding(pad, dp(10), pad, dp(14));
        editText.setLineSpacing(0, 1.2f);
        editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editText.setHint("Write your workout here");
        editScroll = new ScrollView(ctx);
        editScroll.setFillViewport(true);
        editScroll.addView(editText);
        editScroll.setVisibility(GONE);
        addView(editScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        refreshText();
        updateButton();
    }

    boolean isEditing() {
        return editing;
    }

    void setEditing(boolean on) {
        if (on == editing) return;
        editing = on;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (on) {
            editText.setText(prefs.getString(KEY_TEXT, ""));
            viewScroll.setVisibility(GONE);
            editScroll.setVisibility(VISIBLE);
            editText.requestFocus();
            editText.setSelection(editText.length());
            if (imm != null) editText.post(() -> imm.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT));
        } else {
            save();
            if (imm != null) imm.hideSoftInputFromWindow(editText.getWindowToken(), 0);
            editText.clearFocus();
            editScroll.setVisibility(GONE);
            viewScroll.setVisibility(VISIBLE);
            refreshText();
        }
        updateButton();
        if (listener != null) listener.onWorkoutEditing(on);
    }

    /** Keeps what's typed so far (e.g. when the app goes to the background mid-edit). */
    void save() {
        if (editing) prefs.edit().putString(KEY_TEXT, editText.getText().toString()).apply();
    }

    void setTextSizeLevel(int level) {
        float sp = SIZES[Math.max(0, Math.min(SIZES.length - 1, level))];
        viewText.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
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
        title.setTextColor(t.statusText);
        viewText.setTextColor(t.text);
        viewText.setHintTextColor(t.subText);
        editText.setTextColor(t.text);
        editText.setHintTextColor(t.subText);
        updateButton();
        refreshText();
    }

    private void refreshText() {
        String s = prefs.getString(KEY_TEXT, "");
        if (s.trim().isEmpty()) {
            viewText.setText(HINT);
            viewText.setTextColor(theme.subText);
        } else {
            viewText.setText(s);
            viewText.setTextColor(theme.text);
        }
    }

    private void updateButton() {
        button.setText(editing ? "Done" : "Edit");
        GradientDrawable pill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{theme.hlTop, theme.hlBottom});
        pill.setCornerRadius(dp(20));
        button.setBackground(pill);
        button.setTextColor(theme.hlText);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
