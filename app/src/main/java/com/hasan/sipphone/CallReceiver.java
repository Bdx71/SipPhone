package com.hasan.sipphone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Handles the "decline" button on the incoming call notification. */
public class CallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SipManager.get(context).hangUp();
    }
}
