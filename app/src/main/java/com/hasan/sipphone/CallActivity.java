package com.hasan.sipphone;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.format.DateUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;

import org.linphone.core.AudioDevice;
import org.linphone.core.Call;

import java.util.List;

public class CallActivity extends AppCompatActivity implements SipManager.Listener {
    static final String EXTRA_ANSWER = "answer";
    private static final int REQ_MIC = 1;
    private static final int REQ_BLUETOOTH = 2;

    private SipManager sip;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock proximity;
    private TextView number, status, account;
    private MaterialButton answer, hangup, mute, speaker, hold, record, keypad;
    private boolean bluetoothAsked;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_call);
        sip = SipManager.get(this);

        number = findViewById(R.id.callNumber);
        status = findViewById(R.id.callStatus);
        account = findViewById(R.id.callAccount);
        answer = findViewById(R.id.btnAnswer);
        hangup = findViewById(R.id.btnHangup);
        mute = findViewById(R.id.btnMute);
        speaker = findViewById(R.id.btnAudio);
        hold = findViewById(R.id.btnHold);
        record = findViewById(R.id.btnRecord);
        keypad = findViewById(R.id.btnKeypad);

        answer.setOnClickListener(v -> answerCall());
        hangup.setOnClickListener(v -> sip.hangUp());
        mute.setOnClickListener(v -> sip.toggleMute());
        hold.setOnClickListener(v -> sip.toggleHold());
        record.setOnClickListener(v -> sip.toggleRecording());
        speaker.setOnClickListener(v -> chooseAudio());
        keypad.setOnClickListener(v -> showKeypad());

        PowerManager pm = getSystemService(PowerManager.class);
        if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximity = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "sipphone:proximity");
        }
        if (getIntent().getBooleanExtra(EXTRA_ANSWER, false)) answerCall();
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_ANSWER, false)) answerCall();
    }

    @Override
    protected void onStart() {
        super.onStart();
        sip.addListener(this);
        handler.post(tick);
    }

    @Override
    protected void onStop() {
        sip.removeListener(this);
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        releaseProximity();
        super.onDestroy();
    }

    @Override
    public void onSipChanged() {
        render();
    }

    private void answerCall() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        Call call = sip.currentCall();
        if (call != null && isRinging(call.getState())) sip.answer();
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQ_BLUETOOTH) {
            // The headset list is only complete once the permission is granted.
            sip.reloadAudioDevices();
            render();
            chooseAudio();
            return;
        }
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) answerCall();
    }

    private static boolean isRinging(Call.State s) {
        return s == Call.State.IncomingReceived || s == Call.State.IncomingEarlyMedia;
    }

    private void render() {
        Call call = sip.currentCall();
        if (call == null || call.getState() == Call.State.End || call.getState() == Call.State.Error
                || call.getState() == Call.State.Released) {
            status.setText(R.string.call_ended);
            releaseProximity();
            finish();
            return;
        }
        Call.State s = call.getState();
        boolean ringing = isRinging(s);
        boolean live = s == Call.State.StreamsRunning;
        number.setText(SipManager.numberOf(call));

        String via = sip.callAccountLabel();
        if (!via.isEmpty() && Accounts.all(this).size() > 1) {
            account.setText(getString(R.string.via_account, via));
            account.setVisibility(View.VISIBLE);
        } else {
            account.setVisibility(View.GONE);
        }

        if (ringing) status.setText(R.string.incoming_call);
        else if (live) status.setText(DateUtils.formatElapsedTime(call.getDuration()));
        else if (s == Call.State.Paused) status.setText(R.string.on_hold);
        else if (s == Call.State.PausedByRemote) status.setText(R.string.held_by_remote);
        else status.setText(R.string.connecting);

        answer.setVisibility(ringing ? View.VISIBLE : View.GONE);
        findViewById(R.id.controls).setVisibility(ringing ? View.INVISIBLE : View.VISIBLE);
        mute.setText(call.getMicrophoneMuted() ? R.string.unmute : R.string.mute);
        hold.setText(s == Call.State.Paused ? R.string.resume : R.string.hold);
        record.setText(sip.isRecording() ? R.string.stop_record : R.string.record);
        record.setEnabled(live);
        hold.setEnabled(live || s == Call.State.Paused);
        AudioDevice out = call.getOutputAudioDevice();
        speaker.setText(out == null ? getString(R.string.audio) : SipManager.deviceLabel(this, out));

        boolean nearEar = !ringing && (out == null || out.getType() == AudioDevice.Type.Earpiece);
        if (proximity != null) {
            if (nearEar && !proximity.isHeld()) proximity.acquire(60 * 60 * 1000L);
            else if (!nearEar) releaseProximity();
        }
    }

    private void releaseProximity() {
        if (proximity != null && proximity.isHeld()) proximity.release();
    }

    private void chooseAudio() {
        // Android 12+ hides Bluetooth headsets until this permission is granted.
        if (Build.VERSION.SDK_INT >= 31 && !bluetoothAsked
                && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            bluetoothAsked = true;
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BLUETOOTH);
            return;
        }
        List<AudioDevice> devices = sip.outputs();
        if (devices.isEmpty()) {
            Toast.makeText(this, R.string.no_bt_found, Toast.LENGTH_LONG).show();
            return;
        }
        if (!sip.hasBluetoothOutput()) {
            Toast.makeText(this, R.string.no_bt_found, Toast.LENGTH_LONG).show();
        }
        String[] names = new String[devices.size()];
        for (int i = 0; i < names.length; i++) {
            AudioDevice d = devices.get(i);
            String label = SipManager.deviceLabel(this, d);
            names[i] = label.equals(d.getDeviceName()) ? label : label + " (" + d.getDeviceName() + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.audio)
                .setItems(names, (dialog, which) -> sip.useDevice(devices.get(which)))
                .setNeutralButton(R.string.bt_settings, (dialog, which) -> SipManager.openBluetoothSettings(this))
                .show();
    }

    private void showKeypad() {
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#"};
        android.widget.GridView grid = new android.widget.GridView(this);
        grid.setNumColumns(3);
        grid.setAdapter(new android.widget.ArrayAdapter<>(this, R.layout.item_key, keys));
        grid.setOnItemClickListener((parent, view, position, id) -> sip.dtmf(keys[position].charAt(0)));
        new AlertDialog.Builder(this)
                .setView(grid)
                .setPositiveButton(R.string.close, null)
                .show();
    }
}
