package com.hasan.sipphone;

import android.content.Context;
import android.content.SharedPreferences;

/** App settings, kept in app-private storage. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences("sip", Context.MODE_PRIVATE);
    }

    static String str(Context c, String key) {
        return get(c).getString(key, "");
    }

    static boolean hasAccount(Context c) {
        return !str(c, "user").isEmpty() && !str(c, "server").isEmpty();
    }
}
