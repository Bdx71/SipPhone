package com.hasan.sipphone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONObject;
import org.linphone.core.AudioDevice;
import org.linphone.core.RegistrationState;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements SipManager.Listener {

    private static final class Row {
        final String title, subtitle, number;
        final HistoryStore.Entry entry;

        Row(String title, String subtitle, String number, HistoryStore.Entry entry) {
            this.title = title;
            this.subtitle = subtitle;
            this.number = number;
            this.entry = entry;
        }
    }

    private SipManager sip;
    private EditText dialInput;
    private TextView statusText, balanceText, audioInfo;
    private MaterialButton fromButton;
    private LinearLayout accountList;
    private BottomNavigationView nav;
    private int balanceSeq;
    private boolean btRequestedByUser;
    private final List<Row> contacts = new ArrayList<>();
    private ArrayAdapter<Row> historyAdapter, contactAdapter;
    private String contactFilter = "";
    private MediaPlayer player;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        sip = SipManager.get(this);

        statusText = findViewById(R.id.statusText);
        balanceText = findViewById(R.id.balanceText);
        dialInput = findViewById(R.id.dialInput);
        balanceText.setOnClickListener(v -> refreshBalance());

        setupDialer();
        setupLists();
        setupSettings();
        setupTabs(state == null);
        askPermissions();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", nav.getSelectedItemId());
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle saved) {
        super.onRestoreInstanceState(saved);
        int tab = saved.getInt("tab", 0);
        if (tab != 0) {
            nav.setSelectedItemId(tab);
            applyTab(tab);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        sip.addListener(this);
        if (Prefs.hasAccount(this)) SipService.start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        onSipChanged();
        updateFromButton();
        loadHistory();
        loadContacts();
        refreshBalance();
        // Return to an ongoing call.
        if (sip.currentCall() != null) startActivity(new Intent(this, CallActivity.class));
    }

    @Override
    protected void onStop() {
        sip.removeListener(this);
        stopPlayback();
        super.onStop();
    }

    @Override
    public void onSipChanged() {
        updateStatus();
        updateAccountRows();
        updateAudioInfo();
    }

    private void updateStatus() {
        List<SipAccount> all = Accounts.all(this);
        List<SipAccount> on = Accounts.enabled(this);
        if (all.isEmpty()) {
            statusText.setText(R.string.not_configured);
        } else if (on.isEmpty()) {
            statusText.setText(R.string.all_off);
        } else {
            int ok = 0;
            int bad = 0;
            for (SipAccount a : on) {
                RegistrationState st = sip.registrationOf(a.id);
                if (st == RegistrationState.Ok) ok++;
                else if (st == RegistrationState.Failed) bad++;
            }
            if (ok > 0) {
                statusText.setText(on.size() == 1 ? getString(R.string.connected)
                        : getString(R.string.connected_n, ok, on.size()));
            } else if (bad == on.size()) {
                statusText.setText(R.string.failed);
            } else {
                statusText.setText(R.string.connecting);
            }
        }
    }

    // ---------- permissions ----------

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermissions() {
        List<String> wanted = new ArrayList<>();
        wanted.add(Manifest.permission.RECORD_AUDIO);
        wanted.add(Manifest.permission.READ_CONTACTS);
        if (Build.VERSION.SDK_INT >= 31) wanted.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS);
        wanted.removeIf(this::granted);
        if (!wanted.isEmpty()) ActivityCompat.requestPermissions(this, wanted.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        sip.reloadAudioDevices();
        loadContacts();
        updateAudioInfo();
        if (btRequestedByUser) {
            btRequestedByUser = false;
            if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)
                    && !ActivityCompat.shouldShowRequestPermissionRationale(this,
                    Manifest.permission.BLUETOOTH_CONNECT)) {
                // Denied for good: only the app settings screen can change it now.
                toast(R.string.bt_permission_needed);
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } else if (granted(Manifest.permission.BLUETOOTH_CONNECT)) {
                SipManager.openBluetoothSettings(this);
            }
        }
    }

    // ---------- tabs ----------

    private void setupTabs(boolean fresh) {
        nav = findViewById(R.id.nav);
        nav.setOnItemSelectedListener(item -> {
            applyTab(item.getItemId());
            return true;
        });
        if (fresh && !Prefs.hasAccount(this)) nav.setSelectedItemId(R.id.tabSettings);
        else applyTab(nav.getSelectedItemId());
    }

    private void applyTab(int id) {
        show(R.id.pageDialer, id == R.id.tabDialer);
        show(R.id.pageHistory, id == R.id.tabHistory);
        show(R.id.pageContacts, id == R.id.tabContacts);
        show(R.id.pageSettings, id == R.id.tabSettings);
        if (id == R.id.tabHistory) loadHistory();
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    // ---------- dialer ----------

    private void setupDialer() {
        String[][] keys = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"*", "0", "#"}};
        LinearLayout pad = findViewById(R.id.dialPad);
        for (String[] line : keys) {
            LinearLayout row = new LinearLayout(this);
            for (String key : line) {
                TextView b = (TextView) getLayoutInflater().inflate(R.layout.item_key, row, false);
                b.setText(key);
                b.setOnClickListener(v -> dialInput.append(key));
                if ("0".equals(key)) {
                    b.setOnLongClickListener(v -> {
                        dialInput.append("+");
                        return true;
                    });
                }
                row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
            pad.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        findViewById(R.id.btnDelete).setOnClickListener(v -> {
            Editable text = dialInput.getText();
            if (text.length() > 0) text.delete(text.length() - 1, text.length());
        });
        findViewById(R.id.btnDelete).setOnLongClickListener(v -> {
            dialInput.setText("");
            return true;
        });
        findViewById(R.id.btnCall).setOnClickListener(v -> call(dialInput.getText().toString()));
        fromButton = findViewById(R.id.btnFromAccount);
        fromButton.setOnClickListener(v -> chooseAccount());
    }

    private void updateFromButton() {
        SipAccount active = Accounts.active(this);
        if (Accounts.enabled(this).size() < 2 || active == null) {
            fromButton.setVisibility(View.GONE);
            return;
        }
        fromButton.setVisibility(View.VISIBLE);
        fromButton.setText(getString(R.string.call_from, active.title()));
    }

    private void chooseAccount() {
        List<SipAccount> on = Accounts.enabled(this);
        SipAccount active = Accounts.active(this);
        String[] names = new String[on.size()];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = on.get(i).title();
            if (active != null && on.get(i).id.equals(active.id)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.choose_account)
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    setActiveAccount(on.get(which).id);
                    d.dismiss();
                })
                .show();
    }

    private void setActiveAccount(String id) {
        Accounts.setActive(this, id);
        sip.refreshDefaultAccount();
        updateFromButton();
        refreshBalance();
    }

    private void call(String number) {
        if (!Prefs.hasAccount(this)) {
            toast(R.string.not_configured);
        } else if (!granted(Manifest.permission.RECORD_AUDIO)) {
            askPermissions();
            toast(R.string.need_mic);
        } else if (sip.dial(number)) {
            SipService.start(this);
            startActivity(new Intent(this, CallActivity.class));
        } else {
            toast(R.string.call_failed);
        }
    }

    /** Calls from a specific account (used by history), then falls back to the chosen one. */
    private void call(String number, String accountId) {
        if (accountId != null && !accountId.isEmpty()) {
            SipAccount a = Accounts.byId(this, accountId);
            if (a != null && a.enabled) setActiveAccount(a.id);
        }
        call(number);
    }

    private void toast(int text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    // ---------- history and contacts ----------

    private ArrayAdapter<Row> adapter() {
        return new ArrayAdapter<Row>(this, R.layout.item_row, R.id.rowTitle, new ArrayList<>()) {
            @NonNull
            @Override
            public View getView(int position, View convert, @NonNull ViewGroup parent) {
                View view = convert != null ? convert
                        : getLayoutInflater().inflate(R.layout.item_row, parent, false);
                Row row = getItem(position);
                if (row != null) {
                    ((TextView) view.findViewById(R.id.rowTitle)).setText(row.title);
                    ((TextView) view.findViewById(R.id.rowSubtitle)).setText(row.subtitle);
                }
                return view;
            }
        };
    }

    private void setupLists() {
        historyAdapter = adapter();
        ListView history = findViewById(R.id.historyList);
        history.setAdapter(historyAdapter);
        history.setEmptyView(findViewById(R.id.historyEmpty));
        history.setOnItemClickListener((parent, view, position, id) -> {
            Row row = historyAdapter.getItem(position);
            if (row != null) historyOptions(row);
        });
        findViewById(R.id.btnClearHistory).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(R.string.clear_history_confirm)
                .setPositiveButton(R.string.yes, (d, w) -> {
                    HistoryStore.clear(this);
                    loadHistory();
                })
                .setNegativeButton(R.string.no, null)
                .show());

        contactAdapter = adapter();
        ListView list = findViewById(R.id.contactList);
        list.setAdapter(contactAdapter);
        list.setEmptyView(findViewById(R.id.contactEmpty));
        list.setOnItemClickListener((parent, view, position, id) -> {
            Row row = contactAdapter.getItem(position);
            if (row != null) call(row.number);
        });
        ((EditText) findViewById(R.id.contactSearch)).addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                contactFilter = s.toString().toLowerCase(Locale.ROOT).trim();
                filterContacts();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void loadHistory() {
        historyAdapter.clear();
        for (HistoryStore.Entry e : HistoryStore.load(this)) {
            String kind = getString(e.missed ? R.string.missed_call
                    : e.incoming ? R.string.incoming : R.string.outgoing);
            String sub = kind + "  •  " + DateFormat.format("dd MMM, hh:mm a", e.time)
                    + "  •  " + DateUtils.formatElapsedTime(e.duration)
                    + (e.recording.isEmpty() ? "" : "  •  🎙")
                    + (e.account.isEmpty() ? "" : "  •  " + e.account);
            historyAdapter.add(new Row(e.number, sub, e.number, e));
        }
    }

    private void historyOptions(Row row) {
        File file = new File(row.entry.recording);
        if (row.entry.recording.isEmpty() || !file.exists()) {
            call(row.number, row.entry.accountId);
            return;
        }
        String[] options = {getString(R.string.call_back), getString(R.string.play),
                getString(R.string.share), getString(R.string.delete_recording)};
        new AlertDialog.Builder(this)
                .setTitle(row.number)
                .setItems(options, (d, which) -> {
                    if (which == 0) call(row.number, row.entry.accountId);
                    else if (which == 1) play(file);
                    else if (which == 2) share(file);
                    else if (file.delete()) loadHistory();
                })
                .show();
    }

    private void play(File file) {
        stopPlayback();
        player = new MediaPlayer();
        try {
            player.setDataSource(file.getAbsolutePath());
            player.prepare();
            player.start();
        } catch (IOException e) {
            stopPlayback();
            toast(R.string.play_failed);
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage(R.string.playing)
                .setPositiveButton(R.string.stop, null)
                .setOnDismissListener(d -> stopPlayback())
                .show();
    }

    private void stopPlayback() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private void share(File file) {
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("audio/wav")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share)));
    }

    private void loadContacts() {
        if (!granted(Manifest.permission.READ_CONTACTS)) return;
        new Thread(() -> {
            List<Row> found = new ArrayList<>();
            String[] columns = {ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER};
            try (Cursor c = getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI, columns, null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
                while (c != null && c.moveToNext()) {
                    String name = c.getString(0);
                    String number = c.getString(1);
                    if (number == null) continue;
                    found.add(new Row(name == null ? number : name, number, number, null));
                }
            } catch (SecurityException ignored) {
                // Permission was removed while loading.
            }
            runOnUiThread(() -> {
                contacts.clear();
                contacts.addAll(found);
                filterContacts();
            });
        }).start();
    }

    private void filterContacts() {
        contactAdapter.clear();
        for (Row r : contacts) {
            if (contactFilter.isEmpty()
                    || r.title.toLowerCase(Locale.ROOT).contains(contactFilter)
                    || r.number.replace(" ", "").contains(contactFilter)) {
                contactAdapter.add(r);
            }
        }
    }

    // ---------- settings ----------

    private static String text(EditText field) {
        return field.getText().toString().trim();
    }

    @SuppressLint("BatteryLife")
    private void setupSettings() {
        accountList = findViewById(R.id.accountList);
        findViewById(R.id.btnAddAccount).setOnClickListener(v -> editAccount(null));

        SharedPreferences prefs = Prefs.get(this);
        MaterialSwitch auto = findViewById(R.id.setAutoRecord);
        auto.setChecked(prefs.getBoolean("autoRecord", false));
        auto.setOnCheckedChangeListener((CompoundButton button, boolean on) ->
                prefs.edit().putBoolean("autoRecord", on).apply());

        RadioGroup lang = findViewById(R.id.setLang);
        String saved = Prefs.str(this, "lang");
        lang.check("en".equals(saved) ? R.id.langEn : "bn".equals(saved) ? R.id.langBn : R.id.langAuto);
        lang.setOnCheckedChangeListener((RadioGroup group, int checkedId) -> {
            String tag = checkedId == R.id.langEn ? "en" : checkedId == R.id.langBn ? "bn" : "";
            if (!tag.equals(Prefs.str(this, "lang"))) Lang.set(this, tag);
        });

        audioInfo = findViewById(R.id.audioInfo);
        audioInfo.setOnClickListener(v -> {
            sip.reloadAudioDevices();
            updateAudioInfo();
        });
        findViewById(R.id.btnBluetooth).setOnClickListener(v -> bluetoothButton());

        findViewById(R.id.btnBattery).setOnClickListener(v -> {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
                toast(R.string.battery_ok);
            } else {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        });

        updateAccountRows();
        updateAudioInfo();
    }

    // ---------- accounts ----------

    private String statusLabel(SipAccount a) {
        if (!a.enabled) return getString(R.string.reg_off);
        RegistrationState st = sip.registrationOf(a.id);
        if (st == RegistrationState.Ok) return getString(R.string.reg_ok);
        if (st == RegistrationState.Failed) return getString(R.string.reg_failed);
        return getString(R.string.reg_connecting);
    }

    private void updateAccountRows() {
        if (accountList == null) return;
        accountList.removeAllViews();
        List<SipAccount> all = Accounts.all(this);
        findViewById(R.id.accountsEmpty).setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        for (SipAccount a : all) {
            View row = getLayoutInflater().inflate(R.layout.item_account, accountList, false);
            ((TextView) row.findViewById(R.id.accTitle)).setText(a.title());
            ((TextView) row.findViewById(R.id.accSub)).setText(a.user + "@" + a.domain());
            TextView status = row.findViewById(R.id.accStatus);
            status.setText(statusLabel(a));
            RegistrationState st = sip.registrationOf(a.id);
            int color = !a.enabled ? R.color.gray
                    : st == RegistrationState.Ok ? R.color.green
                    : st == RegistrationState.Failed ? R.color.red : R.color.gray;
            status.setTextColor(ContextCompat.getColor(this, color));
            row.setOnClickListener(v -> editAccount(a));
            accountList.addView(row);
        }
    }

    /** Shows the add/edit form. Pass null to add a new account. */
    private void editAccount(SipAccount existing) {
        if (sip.currentCall() != null) {
            toast(R.string.busy_in_call);
            return;
        }
        SipAccount acc = existing != null ? existing : new SipAccount();
        View form = getLayoutInflater().inflate(R.layout.dialog_account, null);
        EditText label = form.findViewById(R.id.accLabel);
        EditText user = form.findViewById(R.id.accUser);
        EditText password = form.findViewById(R.id.accPassword);
        EditText server = form.findViewById(R.id.accServer);
        EditText authUser = form.findViewById(R.id.accAuthUser);
        EditText balanceUrl = form.findViewById(R.id.accBalanceUrl);
        EditText balanceKey = form.findViewById(R.id.accBalanceKey);
        RadioGroup transport = form.findViewById(R.id.accTransport);
        MaterialSwitch enabled = form.findViewById(R.id.accEnabled);

        label.setText(acc.label);
        user.setText(acc.user);
        password.setText(acc.password);
        server.setText(acc.server);
        authUser.setText(acc.authUser);
        balanceUrl.setText(acc.balanceUrl);
        balanceKey.setText(acc.balanceKey);
        transport.check("TLS".equals(acc.transport) ? R.id.accTls
                : "TCP".equals(acc.transport) ? R.id.accTcp : R.id.accUdp);
        enabled.setChecked(acc.enabled);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(existing == null ? R.string.add_account : R.string.edit_account)
                .setView(form)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.cancel, null);
        if (existing != null) builder.setNeutralButton(R.string.delete_account, null);
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                String host = text(server).replaceFirst("^sips?:", "");
                if (text(user).isEmpty() || host.isEmpty()) {
                    toast(R.string.fill_required);
                    return;
                }
                SipAccount n = new SipAccount();
                n.id = acc.id;
                n.label = text(label);
                n.user = text(user);
                n.password = password.getText().toString();
                n.server = host;
                n.authUser = text(authUser);
                int t = transport.getCheckedRadioButtonId();
                n.transport = t == R.id.accTls ? "TLS" : t == R.id.accTcp ? "TCP" : "UDP";
                n.balanceUrl = text(balanceUrl);
                n.balanceKey = text(balanceKey);
                n.enabled = enabled.isChecked();
                if (Accounts.duplicate(this, n)) {
                    toast(R.string.duplicate_account);
                    return;
                }
                boolean first = Accounts.all(this).isEmpty();
                Accounts.upsert(this, n);
                if (first) Accounts.setActive(this, n.id);
                accountsChanged();
                toast(R.string.saved);
                dialog.dismiss();
            });
            if (existing != null) {
                dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
                        .setOnClickListener(v -> confirmDelete(existing, dialog));
            }
        });
        dialog.show();
    }

    private void confirmDelete(SipAccount account, AlertDialog parent) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.delete_account_confirm)
                .setPositiveButton(R.string.yes, (d, w) -> {
                    Accounts.remove(this, account.id);
                    accountsChanged();
                    parent.dismiss();
                })
                .setNegativeButton(R.string.no, null)
                .show();
    }

    /** Re-registers after any change to the account list. */
    private void accountsChanged() {
        sip.applyAccounts();
        if (Accounts.hasAny(this)) SipService.start(this);
        else SipService.stop(this);
        updateStatus();
        updateAccountRows();
        updateFromButton();
        refreshBalance();
    }

    // ---------- audio and Bluetooth ----------

    private void updateAudioInfo() {
        if (audioInfo == null) return;
        StringBuilder names = new StringBuilder();
        for (AudioDevice d : sip.outputs()) {
            if (names.length() > 0) names.append(", ");
            String label = SipManager.deviceLabel(this, d);
            names.append(label);
            if (SipManager.isBluetooth(d) && !label.equals(d.getDeviceName())) {
                names.append(" (").append(d.getDeviceName()).append(")");
            }
        }
        String list = names.length() == 0 ? getString(R.string.audio_none) : names.toString();
        String message = getString(R.string.audio_detected, list);
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            message = message + "\n" + getString(R.string.bt_permission_needed);
        }
        audioInfo.setText(message);
    }

    private void bluetoothButton() {
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            btRequestedByUser = true;
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 3);
            return;
        }
        SipManager.openBluetoothSettings(this);
    }

    // ---------- balance ----------

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    /** Reads the balance of the account used for calls from the provider's web API. */
    private void refreshBalance() {
        int token = ++balanceSeq;
        SipAccount acc = Accounts.active(this);
        if (acc == null || acc.balanceUrl.isEmpty()) {
            balanceText.setText(R.string.balance_not_set);
            return;
        }
        String url = acc.balanceUrl.replace("{user}", encode(acc.user))
                .replace("{pass}", encode(acc.password));
        String key = acc.balanceKey;
        String title = acc.title();
        boolean several = Accounts.enabled(this).size() > 1;
        balanceText.setText(R.string.balance_loading);
        new Thread(() -> {
            String result;
            try {
                result = parseBalance(download(url), key);
            } catch (Exception e) {
                result = null;
            }
            String value = result;
            runOnUiThread(() -> {
                if (token != balanceSeq) return; // a newer request replaced this one
                if (value == null) balanceText.setText(R.string.balance_error);
                else if (several) balanceText.setText(getString(R.string.balance_value_acc, title, value));
                else balanceText.setText(getString(R.string.balance_value, value));
            });
        }).start();
    }

    private static String download(String url) throws IOException {
        HttpURLConnection http = (HttpURLConnection) new URL(url).openConnection();
        http.setConnectTimeout(10000);
        http.setReadTimeout(10000);
        try {
            if (http.getResponseCode() != 200) throw new IOException("HTTP error");
            try (InputStream in = http.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                int n;
                while ((n = in.read(buffer)) != -1 && out.size() < 65536) out.write(buffer, 0, n);
                return out.toString("UTF-8").trim();
            }
        } finally {
            http.disconnect();
        }
    }

    /** key is a JSON path such as "balance" or "data.balance"; empty means plain text. */
    private static String parseBalance(String body, String key) throws Exception {
        if (key.isEmpty()) {
            if (body.isEmpty() || body.length() > 30 || body.startsWith("<")) return null;
            return body;
        }
        String[] path = key.split("\\.");
        JSONObject node = new JSONObject(body);
        for (int i = 0; i < path.length - 1; i++) node = node.getJSONObject(path[i]);
        return node.getString(path[path.length - 1]);
    }
}
