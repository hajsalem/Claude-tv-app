package app.wheelremote;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The user's workouts (Push day, Pull day, Cardio…), each a text with ticked-off lines. Saved in prefs. */
final class Workouts {

    static final class Workout {
        String name;
        String text = "";
        /** Lines ticked off today, by their text. */
        final Set<String> done = new LinkedHashSet<>();
        String doneDay = "";

        Workout(String name) {
            this.name = name;
        }
    }

    static final String KEY = "workouts";
    private static final String KEY_CURRENT = "workout_current";
    private static final String KEY_OLD_TEXT = "workout_text";      // single workout of the first version

    private final SharedPreferences prefs;
    final List<Workout> all = new ArrayList<>();
    private int current;

    Workouts(SharedPreferences prefs) {
        this.prefs = prefs;
        load();
    }

    Workout current() {
        return all.get(current);
    }

    int currentIndex() {
        return current;
    }

    void select(int i) {
        current = Math.max(0, Math.min(all.size() - 1, i));
        save();
    }

    /** Adds a workout (name made unique) and selects it. */
    Workout add(String name) {
        String base = name == null || name.trim().isEmpty() ? "Workout" : name.trim();
        String n = base;
        for (int k = 2; exists(n); k++) n = base + " " + k;
        Workout w = new Workout(n);
        all.add(w);
        current = all.size() - 1;
        save();
        return w;
    }

    void deleteCurrent() {
        if (all.size() <= 1) {
            Workout w = current();
            w.text = "";
            w.done.clear();
        } else {
            all.remove(current);
            current = Math.min(current, all.size() - 1);
        }
        save();
    }

    private boolean exists(String name) {
        for (Workout w : all) if (w.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** Ticks are for one day: a new day starts every workout fresh. */
    void freshenTicks() {
        String today = LocalDate.now().toString();
        boolean changed = false;
        for (Workout w : all) {
            if (!w.done.isEmpty() && !today.equals(w.doneDay)) {
                w.done.clear();
                changed = true;
            }
        }
        if (changed) save();
    }

    void toggle(String line) {
        Workout w = current();
        String today = LocalDate.now().toString();
        if (!today.equals(w.doneDay)) {
            w.done.clear();
            w.doneDay = today;
        }
        if (!w.done.remove(line)) w.done.add(line);
        save();
    }

    void clearTicks() {
        current().done.clear();
        save();
    }

    void setText(String text) {
        Workout w = current();
        w.text = text == null ? "" : text;
        // keep ticks only for lines that are still there
        w.done.retainAll(lines(w.text));
        save();
    }

    /** The lines that can be ticked: non-empty, not headings (# …). */
    static List<String> lines(String text) {
        List<String> l = new ArrayList<>();
        for (String raw : text.split("\n", -1)) {
            String s = raw.trim();
            if (!s.isEmpty() && !s.startsWith("#")) l.add(s);
        }
        return l;
    }

    int doneCount() {
        Workout w = current();
        int n = 0;
        for (String s : lines(w.text)) if (w.done.contains(s)) n++;
        return n;
    }

    // --- storage ---------------------------------------------------------------------------------

    private void load() {
        all.clear();
        String json = prefs.getString(KEY, null);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    Workout w = new Workout(o.optString("name", "Workout"));
                    w.text = o.optString("text", "");
                    w.doneDay = o.optString("doneDay", "");
                    JSONArray d = o.optJSONArray("done");
                    if (d != null) for (int k = 0; k < d.length(); k++) w.done.add(d.optString(k));
                    all.add(w);
                }
            } catch (JSONException e) {
                all.clear();
            }
        }
        if (all.isEmpty()) {
            Workout w = new Workout("Workout");
            w.text = prefs.getString(KEY_OLD_TEXT, "");
            all.add(w);
        }
        current = Math.max(0, Math.min(all.size() - 1, prefs.getInt(KEY_CURRENT, 0)));
    }

    void save() {
        JSONArray arr = new JSONArray();
        try {
            for (Workout w : all) {
                JSONObject o = new JSONObject();
                o.put("name", w.name);
                o.put("text", w.text);
                o.put("doneDay", w.doneDay);
                JSONArray d = new JSONArray();
                for (String s : w.done) d.put(s);
                o.put("done", d);
                arr.put(o);
            }
        } catch (JSONException e) {
            return;
        }
        // commit(): small, and it must survive the app being swiped away right after Done
        prefs.edit().putString(KEY, arr.toString()).putInt(KEY_CURRENT, current).commit();
    }
}
