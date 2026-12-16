package com.hasan.sipphone;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;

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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    // One entry per enabled account, keyed by SipAccount.id.
    private final Map<String, Account> linAccounts = new HashMap<>();
    private final Map<String, RegistrationState> registrations = new HashMap<>();
    private final Map<String, String> keyToId = new HashMap<>();

    private Call call;
    private String callAccountId = "";
    private String callAccountLabel = "";
    private String recordPath = "";
    private boolean recording;
    private boolean everRecorded;
    private boolean connected;
    private boolean declinedByUser;

    private final CoreListenerStub coreListener = new CoreListenerStub() {
        @Override
        public void onAccountRegistrationStateChanged(Core c, Account account,
                                                      RegistrationState state, String message) {
            Address identity = account.getParams().getIdentityAddress();
            if (identity != null) {
                String user = identity.getUsername() == null ? "" : identity.getUsername();
                String key = (user + "@" + identity.getDomain()).toLowerCase(Locale.ROOT);
                String id = keyToId.get(key);
                if (id != null) registrations.put(id, state);
            }
            changed();
        }

        @Override
        public void onCallStateChanged(Core c, Call changedCall, Call.State state, String message) {
            handleCallState(changedCall, state);
        }

        @Override
        public void onAudioDevicesListUpdated(Core c) {
            // A headset was connected or removed.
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
        applyAccounts();
    }

    // ---------- accounts ----------

    /** (Re)registers every enabled account using the saved settings. */
    void applyAccounts() {
        core.clearAccounts();
        core.clearAllAuthInfo();
        linAccounts.clear();
        registrations.clear();
        keyToId.clear();
        for (SipAccount a : Accounts.enabled(context)) {
            Account registered = register(a);
            registrations.put(a.id, registered == null
                    ? RegistrationState.Failed : RegistrationState.None);
        }
        refreshDefaultAccount();
        changed();
    }

    private Account register(SipAccount a) {
        String domain = a.domain();
        Address identity = Factory.instance().createAddress("sip:" + a.user + "@" + domain);
        Address proxy = Factory.instance().createAddress("sip:" + a.server);
        if (identity == null || proxy == null) return null;
        proxy.setTransport("TLS".equals(a.transport) ? TransportType.Tls
                : "TCP".equals(a.transport) ? TransportType.Tcp : TransportType.Udp);

        AuthInfo auth = Factory.instance().createAuthInfo(a.user,
                a.authUser.isEmpty() ? null : a.authUser,
                a.password, null, null, domain);

        AccountParams params = core.createAccountParams();
        params.setIdentityAddress(identity);
        params.setServerAddress(proxy);
        params.setRegisterEnabled(true);

        Account account = core.createAccount(params);
        core.addAuthInfo(auth);
        core.addAccount(account);
        linAccounts.put(a.id, account);
        keyToId.put(a.identityKey(), a.id);
        return account;
    }

    /** Makes the account chosen for outgoing calls the core's default one. */
    void refreshDefaultAccount() {
        SipAccount active = Accounts.active(context);
        Account account = active == null ? null : linAccounts.get(active.id);
        if (account != null) core.setDefaultAccount(account);
    }

    RegistrationState registrationOf(String accountId) {
        RegistrationState s = registrations.get(accountId);
        return s == null ? RegistrationState.None : s;
    }

    String callAccountLabel() {
        return callAccountLabel;
    }

    // ---------- listeners and state ----------

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) l.onSipChanged();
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

    // ---------- calls ----------

    /** Returns false if the call could not be started. */
    boolean dial(String input) {
        if (call != null || !hasMic()) return false;
        SipAccount acc = Accounts.active(context);
        Account account = acc == null ? null : linAccounts.get(acc.id);
        if (account == null) return false;

        String target = input.trim();
        if (target.startsWith("sip:")) target = target.substring(4);
        if (!target.contains("@")) {
            target = target.replaceAll("[^0-9+*#]", "");
            if (target.isEmpty()) return false;
            target = target.replace("#", "%23") + "@" + acc.domain();
        }
        Address address = Factory.instance().createAddress("sip:" + target);
        if (address == null) return false;
        CallParams params = core.createCallParams(null);
        if (params == null) return false;
        String path = newRecordPath(target.split("@")[0]);
        params.setRecordFile(path);
        params.setAccount(account);
        recordPath = path;
        callAccountId = acc.id;
        callAccountLabel = acc.title();
        core.setDefaultAccount(account);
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

    // ---------- audio devices ----------

    private static boolean routable(AudioDevice.Type t) {
        return t == AudioDevice.Type.Earpiece || t == AudioDevice.Type.Speaker
                || t == AudioDevice.Type.Bluetooth || t == AudioDevice.Type.Headset
                || t == AudioDevice.Type.Headphones || t == AudioDevice.Type.HearingAid;
    }

    static boolean isBluetooth(AudioDevice d) {
        AudioDevice.Type t = d.getType();
        return t == AudioDevice.Type.Bluetooth || t == AudioDevice.Type.HearingAid;
    }

    static String deviceLabel(Context c, AudioDevice d) {
        AudioDevice.Type t = d.getType();
        if (t == AudioDevice.Type.Earpiece) return c.getString(R.string.earpiece);
        if (t == AudioDevice.Type.Speaker) return c.getString(R.string.speaker);
        if (t == AudioDevice.Type.Bluetooth || t == AudioDevice.Type.HearingAid) {
            return c.getString(R.string.bluetooth);
        }
        if (t == AudioDevice.Type.Headset || t == AudioDevice.Type.Headphones) {
            return c.getString(R.string.headset);
        }
        return d.getDeviceName();
    }

    static void openBluetoothSettings(Context c) {
        try {
            c.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
            // No settings screen to open.
        }
    }

    /**
     * Audio outputs the user can pick from. core.getAudioDevices() only returns the first
     * device of each type, which can hide a Bluetooth headset, so the full list is used.
     */
    List<AudioDevice> outputs() {
        AudioDevice defaultOutput = core.getDefaultOutputAudioDevice();
        String preferredDriver = defaultOutput != null ? defaultOutput.getDriverName() : "";
        Map<String, AudioDevice> byKey = new LinkedHashMap<>();
        for (AudioDevice d : core.getExtendedAudioDevices()) {
            if (!d.hasCapability(AudioDevice.Capabilities.CapabilityPlay)) continue;
            if (!routable(d.getType())) continue;
            String key = d.getType() + "|" + d.getDeviceName();
            AudioDevice old = byKey.get(key);
            if (old == null || (!old.getDriverName().equals(preferredDriver)
                    && d.getDriverName().equals(preferredDriver))) {
                byKey.put(key, d);
            }
        }
        return new ArrayList<>(byKey.values());
    }

    boolean hasBluetoothOutput() {
        for (AudioDevice d : outputs()) {
            if (isBluetooth(d)) return true;
        }
        return false;
    }

    void useDevice(AudioDevice output) {
        if (call == null) return;
        call.setOutputAudioDevice(output);
        // Use the matching microphone, falling back to the phone's own.
        AudioDevice sameDriver = null;
        AudioDevice sameType = null;
        AudioDevice phoneMic = null;
        for (AudioDevice d : core.getExtendedAudioDevices()) {
            if (!d.hasCapability(AudioDevice.Capabilities.CapabilityRecord)) continue;
            if (d.getType() == output.getType()) {
                if (sameType == null) sameType = d;
                if (sameDriver == null && d.getDriverName().equals(output.getDriverName())) {
                    sameDriver = d;
                }
            } else if (d.getType() == AudioDevice.Type.Microphone && phoneMic == null) {
                phoneMic = d;
            }
        }
        AudioDevice mic = sameDriver != null ? sameDriver : sameType != null ? sameType : phoneMic;
        if (mic != null) call.setInputAudioDevice(mic);
        changed();
    }

    /** Sends the call audio to a Bluetooth or wired headset if one is connected. */
    private void preferHeadset() {
        AudioDevice wired = null;
        for (AudioDevice d : outputs()) {
            AudioDevice.Type t = d.getType();
            if (isBluetooth(d)) {
                useDevice(d);
                return;
            }
            if (wired == null && (t == AudioDevice.Type.Headset || t == AudioDevice.Type.Headphones)) {
                wired = d;
            }
        }
        if (wired != null) useDevice(wired);
    }

    void reloadAudioDevices() {
        core.reloadSoundDevices();
    }

    // ---------- call state ----------

    private void resolveIncomingAccount(Call c) {
        callAccountId = "";
        callAccountLabel = "";
        Address to = c.getToAddress();
        String user = to.getUsername() == null ? "" : to.getUsername();
        String domain = to.getDomain() == null ? "" : to.getDomain();
        SipAccount fallback = null;
        for (SipAccount a : Accounts.enabled(context)) {
            if (!a.user.equalsIgnoreCase(user)) continue;
            if (a.domain().equalsIgnoreCase(domain)) {
                fallback = a;
                break;
            }
            if (fallback == null) fallback = a;
        }
        if (fallback != null) {
            callAccountId = fallback.id;
            callAccountLabel = fallback.title();
        }
    }

    private void handleCallState(Call c, Call.State state) {
        if (state == Call.State.IncomingReceived || state == Call.State.OutgoingInit) {
            call = c;
            recording = false;
            everRecorded = false;
            connected = false;
            declinedByUser = false;
            if (state == Call.State.IncomingReceived) {
                recordPath = "";
                resolveIncomingAccount(c);
            }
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
        e.accountId = callAccountId;
        e.account = callAccountLabel;
        if (everRecorded && new File(recordPath).length() > 44) e.recording = recordPath;
        HistoryStore.add(context, e);
        if (e.missed) SipService.showMissed(context, e.number, e.account);
    }
}
