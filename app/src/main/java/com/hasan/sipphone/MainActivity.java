package com.hasan.sipphone;

import android.Manifest;
import android.annotation.SuppressLint;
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
    private TextView statusText, balanceText;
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
        setupTabs();
        askPermissions();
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
        RegistrationState s = sip.registration();
        if (!Prefs.hasAccount(this)) statusText.setText(R.string.not_configured);
        else if (s == RegistrationState.Ok) statusText.setText(R.string.connected);
        else if (s == RegistrationState.Failed) statusText.setText(R.string.failed);
        else statusText.setText(R.string.connecting);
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
    }

    // ---------- tabs ----------

    private void setupTabs() {
        BottomNavigationView nav = findViewById(R.id.nav);
        nav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            show(R.id.pageDialer, id == R.id.tabDialer);
            show(R.id.pageHistory, id == R.id.tabHistory);
            show(R.id.pageContacts, id == R.id.tabContacts);
            show(R.id.pageSettings, id == R.id.tabSettings);
            if (id == R.id.tabHistory) loadHistory();
            return true;
        });
        if (!Prefs.hasAccount(this)) nav.setSelectedItemId(R.id.tabSettings);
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
                    + (e.recording.isEmpty() ? "" : "  •  🎙");
            historyAdapter.add(new Row(e.number, sub, e.number, e));
        }
    }

    private void historyOptions(Row row) {
        File file = new File(row.entry.recording);
        if (row.entry.recording.isEmpty() || !file.exists()) {
            call(row.number);
            return;
        }
        String[] options = {getString(R.string.call_back), getString(R.string.play),
                getString(R.string.share), getString(R.string.delete_recording)};
        new AlertDialog.Builder(this)
                .setTitle(row.number)
                .setItems(options, (d, which) -> {
                    if (which == 0) call(row.number);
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

    private String field(int id) {
        return ((EditText) findViewById(id)).getText().toString().trim();
    }

    private void fill(int id, String key) {
        ((EditText) findViewById(id)).setText(Prefs.str(this, key));
    }

    @SuppressLint("BatteryLife")
    private void setupSettings() {
        fill(R.id.setUser, "user");
        fill(R.id.setPassword, "password");
        fill(R.id.setServer, "server");
        fill(R.id.setAuthUser, "authUser");
        fill(R.id.setBalanceUrl, "balanceUrl");
        fill(R.id.setBalanceKey, "balanceKey");

        SharedPreferences prefs = Prefs.get(this);
        RadioGroup transport = findViewById(R.id.setTransport);
        String saved = prefs.getString("transport", "UDP");
        transport.check("TLS".equals(saved) ? R.id.tls : "TCP".equals(saved) ? R.id.tcp : R.id.udp);
        MaterialSwitch auto = findViewById(R.id.setAutoRecord);
        auto.setChecked(prefs.getBoolean("autoRecord", false));

        MaterialButton save = findViewById(R.id.btnSave);
        save.setOnClickListener(v -> {
            if (sip.currentCall() != null) return;
            String server = field(R.id.setServer).replaceFirst("^sips?:", "");
            if (field(R.id.setUser).isEmpty() || server.isEmpty()) {
                toast(R.string.fill_required);
                return;
            }
            int t = transport.getCheckedRadioButtonId();
            prefs.edit()
                    .putString("user", field(R.id.setUser))
                    .putString("password", ((EditText) findViewById(R.id.setPassword)).getText().toString())
                    .putString("server", server)
                    .putString("authUser", field(R.id.setAuthUser))
                    .putString("balanceUrl", field(R.id.setBalanceUrl))
                    .putString("balanceKey", field(R.id.setBalanceKey))
                    .putString("transport", t == R.id.tls ? "TLS" : t == R.id.tcp ? "TCP" : "UDP")
                    .putBoolean("autoRecord", auto.isChecked())
                    .apply();
            sip.applyAccount();
            SipService.start(this);
            refreshBalance();
            toast(R.string.saved);
        });

        findViewById(R.id.btnLogout).setOnClickListener(v -> {
            if (sip.currentCall() != null) return;
            prefs.edit().remove("user").remove("password").remove("server").remove("authUser").apply();
            fill(R.id.setUser, "user");
            fill(R.id.setPassword, "password");
            fill(R.id.setServer, "server");
            fill(R.id.setAuthUser, "authUser");
            sip.applyAccount();
            SipService.stop(this);
        });

        findViewById(R.id.btnBattery).setOnClickListener(v -> {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
                toast(R.string.battery_ok);
            } else {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        });
    }

    // ---------- balance ----------

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    /** Reads the balance from the provider's web API, if one is configured. */
    private void refreshBalance() {
        String template = Prefs.str(this, "balanceUrl");
        if (template.isEmpty()) {
            balanceText.setText(R.string.balance_not_set);
            return;
        }
        String url = template.replace("{user}", encode(Prefs.str(this, "user")))
                .replace("{pass}", encode(Prefs.str(this, "password")));
        String key = Prefs.str(this, "balanceKey");
        balanceText.setText(R.string.balance_loading);
        new Thread(() -> {
            String result;
            try {
                result = parseBalance(download(url), key);
            } catch (Exception e) {
                result = null;
            }
            String value = result;
            runOnUiThread(() -> balanceText.setText(value == null
                    ? getString(R.string.balance_error)
                    : getString(R.string.balance_value, value)));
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
