package com.hasan.sipphone;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/** Saved SIP accounts and the one currently used for outgoing calls. */
final class Accounts {
    private static final String KEY = "accounts";
    private static final String ACTIVE = "activeId";

    private Accounts() {}

    static List<SipAccount> all(Context c) {
        List<SipAccount> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Prefs.get(c).getString(KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                list.add(SipAccount.fromJson(a.getJSONObject(i)));
            }
        } catch (JSONException ignored) {
            // Damaged data is treated as "no accounts".
        }
        return list;
    }

    private static void save(Context c, List<SipAccount> list) {
        JSONArray a = new JSONArray();
        try {
            for (SipAccount s : list) a.put(s.toJson());
        } catch (JSONException e) {
            return;
        }
        Prefs.get(c).edit().putString(KEY, a.toString()).apply();
    }

    static List<SipAccount> enabled(Context c) {
        List<SipAccount> list = new ArrayList<>();
        for (SipAccount a : all(c)) {
            if (a.enabled) list.add(a);
        }
        return list;
    }

    static boolean hasAny(Context c) {
        return !enabled(c).isEmpty();
    }

    static SipAccount byId(Context c, String id) {
        for (SipAccount a : all(c)) {
            if (a.id.equals(id)) return a;
        }
        return null;
    }

    /** The account used for outgoing calls: the chosen one, else the first enabled one. */
    static SipAccount active(Context c) {
        String id = Prefs.str(c, ACTIVE);
        SipAccount first = null;
        for (SipAccount a : all(c)) {
            if (!a.enabled) continue;
            if (a.id.equals(id)) return a;
            if (first == null) first = a;
        }
        return first;
    }

    static void setActive(Context c, String id) {
        Prefs.get(c).edit().putString(ACTIVE, id).apply();
    }

    static void upsert(Context c, SipAccount account) {
        List<SipAccount> list = all(c);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(account.id)) {
                list.set(i, account);
                found = true;
                break;
            }
        }
        if (!found) list.add(account);
        save(c, list);
    }

    static void remove(Context c, String id) {
        List<SipAccount> list = all(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
                break;
            }
        }
        save(c, list);
    }

    /** True if another saved account has the same user and domain. */
    static boolean duplicate(Context c, SipAccount account) {
        for (SipAccount a : all(c)) {
            if (!a.id.equals(account.id) && a.identityKey().equals(account.identityKey())) return true;
        }
        return false;
    }

    /** Moves the single account saved by the first app version into the new list. */
    static void migrate(Context c) {
        SharedPreferences p = Prefs.get(c);
        if (p.contains(KEY)) return;
        String user = p.getString("user", "");
        String server = p.getString("server", "");
        if (user.isEmpty() || server.isEmpty()) return;
        SipAccount a = new SipAccount();
        a.user = user;
        a.server = server;
        a.password = p.getString("password", "");
        a.authUser = p.getString("authUser", "");
        a.transport = p.getString("transport", "UDP");
        a.balanceUrl = p.getString("balanceUrl", "");
        a.balanceKey = p.getString("balanceKey", "");
        List<SipAccount> list = new ArrayList<>();
        list.add(a);
        save(c, list);
        setActive(c, a.id);
        p.edit().remove("user").remove("password").remove("server").remove("authUser")
                .remove("transport").remove("balanceUrl").remove("balanceKey").apply();
    }
}
