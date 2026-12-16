package com.hasan.sipphone;

import android.content.Context;
import android.content.res.Configuration;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.util.Locale;

/** App language: "" follows the phone, "en" is English, "bn" is Bengali. */
final class Lang {
    private Lang() {}

    static String tag(Context c) {
        return Prefs.str(c, "lang");
    }

    /** Applies the saved choice when the app starts. */
    static void apply(Context c) {
        String tag = tag(c);
        if (tag.isEmpty()) return;
        String current = AppCompatDelegate.getApplicationLocales().toLanguageTags();
        if (!current.equals(tag)) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag));
        }
    }

    /** Saves a new choice and switches the screens; open activities restart by themselves. */
    static void set(Context c, String tag) {
        Prefs.get(c).edit().putString("lang", tag).apply();
        AppCompatDelegate.setApplicationLocales(tag.isEmpty()
                ? LocaleListCompat.getEmptyLocaleList()
                : LocaleListCompat.forLanguageTags(tag));
    }

    /** A context that uses the chosen language, for services and notifications. */
    static Context wrap(Context c) {
        String tag = tag(c);
        if (tag.isEmpty()) return c;
        Configuration conf = new Configuration(c.getResources().getConfiguration());
        conf.setLocale(Locale.forLanguageTag(tag));
        return c.createConfigurationContext(conf);
    }

    static String str(Context c, int id, Object... args) {
        return wrap(c).getString(id, args);
    }
}
