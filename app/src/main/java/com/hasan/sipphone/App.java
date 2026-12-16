package com.hasan.sipphone;

import android.app.Application;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Accounts.migrate(this);
        Lang.apply(this);
    }
}
