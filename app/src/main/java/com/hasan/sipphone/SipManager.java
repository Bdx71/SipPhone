package com.hasan.sipphone;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import androidx.core.content.ContextCompat;

import org.linphone.core.Account;
import org.linphone.core.AccountParams;
import org.linphone.core.Address;
import org.linphone.core.AudioDevice;
import org.linphone.core.AuthInfo;
import org.linphone.core.Call;
import org.linphone.core.CallParams;
import org.linphone.core.Core;
import org.linphone.core.CoreListenerStub;
import org.linphone.core.Factory;
import org.linphone.core.Reason;
import org.linphone.core.RegistrationState;
import org.linphone.core.TransportType;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** The single owner of the Linphone core. Use from the main thread only. */
final class SipManager {

    interface Listener {
        void onSipChanged();
    }

    private static SipManager instance;

    static SipManager get(Context c) {
        if (instance == null) instance = new SipManager(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Core core;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private Call call;
    private String recordPath = "";
    private boolean recording;
    private boolean everRecorded;
    private boolean connected;
    private boolean declinedByUser;
    private RegistrationState registration = RegistrationState.None;

    private final CoreListenerStub coreListener = new CoreListenerStub() {
        @Override
        public void onAccountRegistrationStateChanged(Core c, Account account,
                                                      RegistrationState state, String message) {
            registration = state;
            changed();
        }

        @Override
        public void onCallStateChanged(Core c, Call changedCall, Call.State state, String message) {
            handleCallState(changedCall, state);
        }

        @Override
        public void onAudioDevicesListUpdated(Core c) {
            // A headset was connected or removed during a call.
            if (call != null) preferHeadset();
            changed();
        }

        @Override
        public void onAudioDeviceChanged(Core c, AudioDevice device) {
            changed();
        }
    };

    private SipManager(Context context) {
        this.context = context;
        core = Factory.instance().createCore(null, null, context);
        core.setMaxCalls(1);
        core.setNativeRingingEnabled(true);
        core.addListener(coreListener);
        core.start();
        applyAccount();
    }

    /** (Re)registers using the saved settings. */
    void applyAccount() {
        core.clearAccounts();
        core.clearAllAuthInfo();
        registration = RegistrationState.None;
        if (!Prefs.hasAccount(context)) {
            changed();
            return;
        }
        String user = Prefs.str(context, "user");
        String server = Prefs.str(context, "server");
        String authUser = Prefs.str(context, "authUser");
        String domain = domainOf(server);

        Address identity = Factory.instance().createAddress("sip:" + user + "@" + domain);
        Address proxy = Factory.instance().createAddress("sip:" + server);
        if (identity == null || proxy == null) {
            registration = RegistrationState.Failed;
            changed();
            return;
        }
        String transport = Prefs.get(context).getString("transport", "UDP");
        proxy.setTransport("TLS".equals(transport) ? TransportType.Tls
                : "TCP".equals(transport) ? TransportType.Tcp : TransportType.Udp);

        AuthInfo auth = Factory.instance().createAuthInfo(user,
                authUser.isEmpty() ? null : authUser,
                Prefs.str(context, "password"), null, null, domain);

        AccountParams params = core.createAccountParams();
        params.setIdentityAddress(identity);
        params.setServerAddress(proxy);
        params.setRegisterEnabled(true);

        Account account = core.createAccount(params);
        core.addAuthInfo(auth);
        core.addAccount(account);
        core.setDefaultAccount(account);
        changed();
    }

    private static String domainOf(String server) {
        int colon = server.lastIndexOf(':');
        return colon > 0 ? server.substring(0, colon) : server;
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) l.onSipChanged();
    }

    RegistrationState registration() {
        return registration;
    }

    Call currentCall() {
        return call;
    }

    boolean isRecording() {
        return recording;
    }

    static String numberOf(Call c) {
        Address a = c.getRemoteAddress();
        String user = a.getUsername();
        return user != null ? user : a.asStringUriOnly();
    }

    private boolean hasMic() {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private String newRecordPath(String number) {
        File dir = context.getExternalFilesDir("recordings");
        if (dir == null) dir = new File(context.getFilesDir(), "recordings");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String safe = number.replaceAll("[^0-9A-Za-z+]", "");
        return new File(dir, stamp + "_" + safe + ".wav").getAbsolutePath();
    }

    /** Returns false if the call could not be started. */
    boolean dial(String input) {
        if (call != null || !hasMic() || !Prefs.hasAccount(context)) return false;
        String target = input.trim();
        if (target.startsWith("sip:")) target = target.substring(4);
        if (!target.contains("@")) {
            target = target.replaceAll("[^0-9+*#]", "");
            if (target.isEmpty()) return false;
            target = target.replace("#", "%23") + "@" + domainOf(Prefs.str(context, "server"));
        }
        Address address = Factory.instance().createAddress("sip:" + target);
        if (address == null) return false;
        CallParams params = core.createCallParams(null);
        if (params == null) return false;
        String path = newRecordPath(target.split("@")[0]);
        params.setRecordFile(path);
        recordPath = path;
        return core.inviteAddressWithParams(address, params) != null;
    }

    void answer() {
        if (call == null || !hasMic()) return;
        CallParams params = core.createCallParams(call);
        if (params == null) {
            call.accept();
            return;
        }
        recordPath = newRecordPath(numberOf(call));
        params.setRecordFile(recordPath);
        call.acceptWithParams(params);
    }

    void hangUp() {
        if (call == null) return;
        Call.State s = call.getState();
        if (s == Call.State.IncomingReceived || s == Call.State.IncomingEarlyMedia) {
            declinedByUser = true;
            call.decline(Reason.Declined);
        } else {
            if (recording) call.stopRecording();
            recording = false;
            call.terminate();
        }
    }

    void toggleMute() {
        if (call == null) return;
        call.setMicrophoneMuted(!call.getMicrophoneMuted());
        changed();
    }

    void toggleHold() {
        if (call == null) return;
        if (call.getState() == Call.State.Paused) call.resume();
        else call.pause();
    }

    void toggleRecording() {
        if (call == null || call.getState() != Call.State.StreamsRunning || recordPath.isEmpty()) return;
        if (recording) {
            call.stopRecording();
        } else {
            call.startRecording();
            everRecorded = true;
        }
        recording = !recording;
        changed();
    }

    void dtmf(char key) {
        if (call != null) call.sendDtmf(key);
    }

    /** Audio outputs the user can pick from. */
    List<AudioDevice> outputs() {
        List<AudioDevice> list = new ArrayList<>();
        for (AudioDevice d : core.getAudioDevices()) {
            if (d.hasCapability(AudioDevice.Capabilities.CapabilityPlay)
                    && d.getType() != AudioDevice.Type.BluetoothA2DP) {
                list.add(d);
            }
        }
        return list;
    }

    void useDevice(AudioDevice output) {
        if (call == null) return;
        call.setOutputAudioDevice(output);
        // Use the matching microphone, falling back to the phone's own.
        AudioDevice mic = null;
        for (AudioDevice d : core.getAudioDevices()) {
            if (!d.hasCapability(AudioDevice.Capabilities.CapabilityRecord)) continue;
            if (d.getType() == output.getType()) {
                mic = d;
                break;
            }
            if (d.getType() == AudioDevice.Type.Microphone) mic = d;
        }
        if (mic != null) call.setInputAudioDevice(mic);
        changed();
    }

    private void preferHeadset() {
        for (AudioDevice d : outputs()) {
            AudioDevice.Type t = d.getType();
            if (t == AudioDevice.Type.Bluetooth || t == AudioDevice.Type.Headset
                    || t == AudioDevice.Type.Headphones || t == AudioDevice.Type.HearingAid) {
                useDevice(d);
                return;
            }
        }
    }

    void reloadAudioDevices() {
        core.reloadSoundDevices();
    }

    private void handleCallState(Call c, Call.State state) {
        if (state == Call.State.IncomingReceived || state == Call.State.OutgoingInit) {
            call = c;
            recording = false;
            everRecorded = false;
            connected = false;
            declinedByUser = false;
            if (state == Call.State.IncomingReceived) recordPath = "";
        }
        if (c != call) return;

        if (state == Call.State.StreamsRunning && !connected) {
            connected = true;
            preferHeadset();
            if (Prefs.get(context).getBoolean("autoRecord", false) && !recordPath.isEmpty()) {
                call.startRecording();
                recording = true;
                everRecorded = true;
            }
        }

        if (state == Call.State.Released) {
            saveHistory(c);
            call = null;
            recording = false;
            recordPath = "";
        }
        SipService.onCallState(context, c, state);
        changed();
    }

    private void saveHistory(Call c) {
        HistoryStore.Entry e = new HistoryStore.Entry();
        e.number = numberOf(c);
        e.incoming = c.getDir() == Call.Dir.Incoming;
        e.missed = e.incoming && !connected && !declinedByUser;
        e.time = System.currentTimeMillis();
        e.duration = connected ? c.getDuration() : 0;
        if (everRecorded && new File(recordPath).length() > 44) e.recording = recordPath;
        HistoryStore.add(context, e);
        if (e.missed) SipService.showMissed(context, e.number);
    }
}
