package com.hasan.sipphone;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Call history (newest first), stored as JSON. */
final class HistoryStore {
    private static final int MAX = 300;

    static final class Entry {
        String number = "";
        boolean incoming;
        boolean missed;
        long time;
        int duration;
        String recording = "";
        String accountId = "";
        String account = "";
    }

    private HistoryStore() {}

    static List<Entry> load(Context c) {
        List<Entry> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Prefs.get(c).getString("history", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.number = o.optString("n");
                e.incoming = o.optBoolean("i");
                e.missed = o.optBoolean("m");
                e.time = o.optLong("t");
                e.duration = o.optInt("d");
                e.recording = o.optString("r");
                e.accountId = o.optString("ai");
                e.account = o.optString("an");
                list.add(e);
            }
        } catch (JSONException ignored) {
            // Damaged history is treated as empty.
        }
        return list;
    }

    static void add(Context c, Entry e) {
        List<Entry> list = load(c);
        list.add(0, e);
        JSONArray a = new JSONArray();
        try {
            for (int i = 0; i < list.size() && i < MAX; i++) {
                Entry x = list.get(i);
                a.put(new JSONObject().put("n", x.number).put("i", x.incoming).put("m", x.missed)
                        .put("t", x.time).put("d", x.duration).put("r", x.recording)
                        .put("ai", x.accountId).put("an", x.account));
            }
        } catch (JSONException ignored) {
            return;
        }
        Prefs.get(c).edit().putString("history", a.toString()).apply();
    }

    static void clear(Context c) {
        Prefs.get(c).edit().remove("history").apply();
    }
}
