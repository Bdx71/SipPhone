package com.hasan.sipphone;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;
import androidx.core.app.Person;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import org.linphone.core.Call;

/** Foreground service that keeps the app registered so incoming calls arrive. */
public class SipService extends Service {
    private static final String CH_SERVICE = "service";
    private static final String CH_INCOMING = "incoming";
    private static final String CH_MISSED = "missed";
    private static final int ID_SERVICE = 1;
    private static final int ID_INCOMING = 2;
    private static final int ID_MISSED = 3;

    private static SipService running;

    static void start(Context c) {
        try {
            ContextCompat.startForegroundService(c, new Intent(c, SipService.class));
        } catch (RuntimeException ignored) {
            // Android refused a background start; opening the app starts it again.
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, SipService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels(this);
        running = this;
        goForeground(false);
        SipManager.get(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground(SipManager.get(this).currentCall() != null);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void goForeground(boolean inCall) {
        Notification n = new NotificationCompat.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_call)
                .setContentTitle(Lang.str(this, R.string.app_name))
                .setContentText(Lang.str(this, inCall ? R.string.in_call : R.string.waiting_calls))
                .setContentIntent(activity(this, inCall ? CallActivity.class : MainActivity.class, 10, false))
                .setOngoing(true)
                .build();
        int type = 0;
        if (inCall && Build.VERSION.SDK_INT >= 29) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL;
            if (Build.VERSION.SDK_INT >= 30 && ContextCompat.checkSelfPermission(this,
                    Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
        } else if (Build.VERSION.SDK_INT >= 34) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        }
        try {
            ServiceCompat.startForeground(this, ID_SERVICE, n, type);
        } catch (RuntimeException e) {
            // Microphone type is not allowed from the background; retry without it.
            if (inCall && Build.VERSION.SDK_INT >= 29) {
                try {
                    ServiceCompat.startForeground(this, ID_SERVICE, n,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL);
                } catch (RuntimeException ignored) {
                    // Keep the previous foreground state.
                }
            }
        }
    }

    private static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_SERVICE,
                Lang.str(c, R.string.channel_service), NotificationManager.IMPORTANCE_LOW));
        NotificationChannel incoming = new NotificationChannel(CH_INCOMING,
                Lang.str(c, R.string.channel_incoming), NotificationManager.IMPORTANCE_HIGH);
        incoming.setSound(null, null); // The SIP core plays the ringtone.
        incoming.enableVibration(true);
        incoming.setVibrationPattern(new long[]{0, 800, 800, 800, 800, 800});
        nm.createNotificationChannel(incoming);
        nm.createNotificationChannel(new NotificationChannel(CH_MISSED,
                Lang.str(c, R.string.channel_missed), NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static PendingIntent activity(Context c, Class<?> target, int request, boolean answer) {
        Intent i = new Intent(c, target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(CallActivity.EXTRA_ANSWER, answer);
        return PendingIntent.getActivity(c, request, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void onCallState(Context c, Call call, Call.State state) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        createChannels(c);
        if (state == Call.State.IncomingReceived) {
            showIncoming(c, SipManager.numberOf(call), SipManager.get(c).callAccountLabel());
        } else if (state == Call.State.OutgoingInit) {
            if (running != null) running.goForeground(true);
        } else if (state == Call.State.Connected) {
            nm.cancel(ID_INCOMING);
            if (running != null) running.goForeground(true);
        } else if (state == Call.State.End || state == Call.State.Error
                || state == Call.State.Released) {
            nm.cancel(ID_INCOMING);
            if (running != null) running.goForeground(false);
        }
    }

    private static void showIncoming(Context c, String number, String account) {
        PendingIntent open = activity(c, CallActivity.class, 11, false);
        PendingIntent answer = activity(c, CallActivity.class, 12, true);
        PendingIntent decline = PendingIntent.getBroadcast(c, 13, new Intent(c, CallReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Person caller = new Person.Builder().setName(number).setImportant(true).build();
        NotificationCompat.Builder builder = new NotificationCompat.Builder(c, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_call)
                .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setContentIntent(open)
                .setFullScreenIntent(open, true)
                .setOngoing(true);
        if (!account.isEmpty()) builder.setContentText(Lang.str(c, R.string.via_account, account));
        Notification n = builder.build();
        try {
            c.getSystemService(NotificationManager.class).notify(ID_INCOMING, n);
        } catch (RuntimeException ignored) {
            // Full-screen permission missing; the activity start below is the fallback.
        }
        try {
            c.startActivity(new Intent(c, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
            // Background activity starts are blocked; the notification is shown.
        }
    }

    static void showMissed(Context c, String number, String account) {
        createChannels(c);
        Notification n = new NotificationCompat.Builder(c, CH_MISSED)
                .setSmallIcon(R.drawable.ic_call)
                .setContentTitle(Lang.str(c, R.string.missed_call))
                .setContentText(account.isEmpty() ? number : number + "  •  " + account)
                .setContentIntent(activity(c, MainActivity.class, 14, false))
                .setAutoCancel(true)
                .build();
        c.getSystemService(NotificationManager.class).notify(ID_MISSED, n);
    }
}
