package com.smarthome.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Smart Home: 4 cards (Fan, Lamp, Room Light, AC). Tap = ON, tap again = OFF.
 * Sends the same letters as the Arduino code expects:
 *   Fan B/A, Lamp D/C, Room Light F/E, AC H/G.
 *
 * Connection is made on a background thread (the app never freezes) and tries
 * three methods, like terminal apps do:
 *   1) secure SPP socket, 2) insecure SPP socket, 3) direct RFCOMM channel 1.
 */
public class MainActivity extends Activity {

    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final int REQ_BT = 41;
    private static final int REQ_VOICE = 42;
    private static final String[][] VOICE_LANGS = {{"en-IN", "English"}, {"hi-IN", "Hindi"}, {"ur-PK", "Urdu"}};

    private static final int BG = Color.parseColor("#0F1218");
    private static final int GREY = Color.parseColor("#9AA4B8");
    private static final int GREEN = Color.parseColor("#34D399");
    private static final int RED = Color.parseColor("#F87171");
    private static final int BLUE = Color.parseColor("#2563EB");

    private static final String[] KINDS = {"fan", "lamp", "room", "ac"};
    private static final String[] NAMES = {"Fan", "Lamp", "Room Light", "AC"};
    private static final char[] ON_CH = {'B', 'D', 'F', 'H'};
    private static final char[] OFF_CH = {'A', 'C', 'E', 'G'};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ImageView[] cards = new ImageView[4];
    private final boolean[] on = new boolean[4];

    private BluetoothAdapter adapter;
    private BluetoothSocket socket;
    private volatile OutputStream out;
    private volatile boolean connected = false;
    private volatile boolean connecting = false;

    private TextView status;
    private TextView detail;
    private Button connectBtn;
    private TextView voiceLangView;
    private int voiceLang = 0;
    private SharedPreferences prefs;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("smarthome", MODE_PRIVATE);
        adapter = BluetoothAdapter.getDefaultAdapter();
        voiceLang = prefs.getInt("vlang", 0);
        if (voiceLang < 0 || voiceLang >= VOICE_LANGS.length) {
            voiceLang = 0;
        }
        getWindow().setStatusBarColor(BG);
        buildUi();
    }

    @Override
    protected void onDestroy() {
        closeQuietly();
        io.shutdown();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    private LinearLayout.LayoutParams wrapTop(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(12), dp(24), dp(12), dp(24));
        sv.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(label("Smart Home", 30, Color.WHITE, true), wrapTop(0));

        status = label("Not connected", 15, GREY, false);
        root.addView(status, wrapTop(6));

        detail = label("", 11, GREY, false);
        root.addView(detail, wrapTop(2));

        connectBtn = new Button(this);
        connectBtn.setText("Connect to HC-06");
        connectBtn.setAllCaps(false);
        connectBtn.setTextColor(Color.WHITE);
        connectBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(BLUE);
        btnBg.setCornerRadius(dp(14));
        connectBtn.setBackground(btnBg);
        connectBtn.setOnClickListener(v -> onConnectTapped(false));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(300), dp(50));
        blp.topMargin = dp(14);
        root.addView(connectBtn, blp);

        TextView change = label("Device badlo", 13, GREY, false);
        change.setPadding(dp(12), dp(8), dp(12), dp(8));
        change.setOnClickListener(v -> onConnectTapped(true));
        root.addView(change, wrapTop(4));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int size = Math.min((screenW - dp(24)) / 2, dp(190));
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 2; c++) {
                final int idx = r * 2 + c;
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setOnClickListener(v -> toggle(idx));
                cards[idx] = iv;
                refreshCard(idx);
                row.addView(iv, new LinearLayout.LayoutParams(size, size));
            }
            root.addView(row, wrapTop(r == 0 ? 10 : 0));
        }

        root.addView(label("Card par tap karo: ON / OFF", 13, Color.parseColor("#6E788E"), false),
                wrapTop(12));

        Button mic = new Button(this);
        mic.setText("\uD83C\uDFA4  Voice command");
        mic.setAllCaps(false);
        mic.setTextColor(Color.WHITE);
        mic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        mic.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable micBg = new GradientDrawable();
        micBg.setColor(Color.parseColor("#7C3AED"));
        micBg.setCornerRadius(dp(14));
        mic.setBackground(micBg);
        mic.setOnClickListener(v -> startVoice());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(300), dp(50));
        mlp.topMargin = dp(16);
        root.addView(mic, mlp);

        voiceLangView = label("", 13, GREY, false);
        voiceLangView.setPadding(dp(12), dp(8), dp(12), dp(8));
        voiceLangView.setOnClickListener(v -> {
            voiceLang = (voiceLang + 1) % VOICE_LANGS.length;
            prefs.edit().putInt("vlang", voiceLang).apply();
            updateVoiceLangLabel();
        });
        root.addView(voiceLangView, wrapTop(2));
        updateVoiceLangLabel();

        root.addView(label("Bolo: fan on / lamp band / AC off / sab band", 12,
                Color.parseColor("#6E788E"), false), wrapTop(2));

        setContentView(sv);
    }

    private void refreshCard(int i) {
        String name = KINDS[i] + (on[i] ? "_on" : "_off");
        int id = getResources().getIdentifier(name, "drawable", getPackageName());
        cards[i].setImageResource(id);
    }

    private void setStatus(String text, int color, String det) {
        status.setText(text);
        status.setTextColor(color);
        detail.setText(det);
    }

    private void postStatus(final String text, final int color, final String det) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                setStatus(text, color, det);
            }
        });
    }

    // ------------------------------------------------------------------ cards

    private void toggle(int i) {
        if (!connected) {
            setStatus("Pehle Connect karo", RED, "");
            return;
        }
        boolean next = !on[i];
        on[i] = next;
        refreshCard(i);
        writeAsync(new byte[]{(byte) (next ? ON_CH[i] : OFF_CH[i])});
    }

    private void writeAsync(final byte[] data) {
        final OutputStream o = out;
        if (o == null) {
            return;
        }
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    o.write(data);
                    o.flush();
                } catch (IOException e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onLost();
                        }
                    });
                }
            }
        });
    }

    private void onLost() {
        if (!connected) {
            return;
        }
        closeQuietly();
        for (int i = 0; i < 4; i++) {
            on[i] = false;
            refreshCard(i);
        }
        setStatus("Connection toot gaya. Dobara Connect dabao", RED, "");
    }

    // ------------------------------------------------------------------ voice

    private void updateVoiceLangLabel() {
        voiceLangView.setText("Voice language: " + VOICE_LANGS[voiceLang][1] + "  (badalne ke liye tap karo)");
    }

    private void startVoice() {
        if (!connected) {
            setStatus("Pehle Connect karo", RED, "");
            return;
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, VOICE_LANGS[voiceLang][0]);
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Bolo: fan on / lamp band / sab band");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            setStatus("Is phone mein voice input nahi mila", RED, "Google app install ya update karo");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK || data == null) {
            return;
        }
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty()) {
            return;
        }
        for (String r : results) {
            if (handleVoice(r)) {
                return;
            }
        }
        setStatus("Samajh nahi aaya", RED, "Suna: " + results.get(0));
    }

    private static List<String> tokens(String s) {
        String t = s.toLowerCase(Locale.ROOT).replace(".", "");
        List<String> out = new ArrayList<String>();
        for (String p : t.split("[^\\p{L}\\p{M}\\p{N}]+")) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return out;
    }

    private static boolean hasAny(List<String> tok, String... words) {
        for (String w : words) {
            if (tok.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPair(List<String> tok, String a, String b) {
        for (int i = 0; i + 1 < tok.size(); i++) {
            if (tok.get(i).equals(a) && tok.get(i + 1).equals(b)) {
                return true;
            }
        }
        return false;
    }

    /** 1 = ON, 0 = OFF, -1 = not understood. */
    private static int actionOf(List<String> tok) {
        if (hasAny(tok, "off", "band", "bandh", "bund", "stop", "bujha", "bujhao", "bujhado", "disable",
                "\u0911\u092B", "\u0913\u092B", "\u0906\u092B", "\u092C\u0902\u0926", "\u092C\u0928\u094D\u0926",
                "\u092C\u0941\u091D\u093E", "\u092C\u0941\u091D\u093E\u0913",
                "\u0622\u0641", "\u0628\u0646\u062F", "\u0628\u062C\u06BE\u0627", "\u0628\u062C\u06BE\u0627\u0624", "\u0628\u062C\u06BE\u0627\u0648")) {
            return 0;
        }
        if (hasAny(tok, "on", "chalu", "chalao", "chala", "chalado", "start", "jala", "jalao", "jalado", "enable",
                "\u0911\u0928", "\u0913\u0928", "\u091A\u093E\u0932\u0942", "\u091A\u0932\u093E\u0913", "\u091A\u0932\u093E",
                "\u091C\u0932\u093E", "\u091C\u0932\u093E\u0913",
                "\u0622\u0646", "\u0686\u0627\u0644\u0648", "\u0686\u0644\u0627\u0624", "\u0686\u0644\u0627\u0648", "\u0686\u0644\u0627",
                "\u062C\u0644\u0627\u0624", "\u062C\u0644\u0627")) {
            return 1;
        }
        return -1;
    }

    private static boolean isAll(List<String> tok) {
        return hasAny(tok, "all", "sab", "sabhi", "everything",
                "\u0938\u092C", "\u0938\u092D\u0940", "\u0633\u0628", "\u0633\u0628\u06BE\u06CC");
    }

    /** 0 fan, 1 lamp, 2 room light, 3 AC, -1 not understood. */
    private static int deviceOf(List<String> tok) {
        if (hasAny(tok, "lamp", "lamb", "lemp",
                "\u0932\u0948\u0902\u092A", "\u0932\u0948\u092E\u094D\u092A", "\u0932\u0947\u0902\u092A",
                "\u0644\u06CC\u0645\u067E", "\u0644\u06CC\u0645\u0628")) {
            return 1;
        }
        if (hasAny(tok, "fan", "pankha", "pankhe", "pankhay",
                "\u092B\u0948\u0928", "\u092A\u0902\u0916\u093E", "\u092A\u0902\u0916\u0947",
                "\u0641\u06CC\u0646", "\u067E\u0646\u06A9\u06BE\u0627", "\u067E\u0646\u06A9\u06BE\u06D2")) {
            return 0;
        }
        if (hasAny(tok, "ac", "aac", "aircon", "airconditioner", "\u090F\u0938\u0940")
                || hasPair(tok, "a", "c") || hasPair(tok, "air", "conditioner") || hasPair(tok, "air", "condition")
                || hasPair(tok, "\u090F", "\u0938\u0940") || hasPair(tok, "\u0627\u06D2", "\u0633\u06CC")) {
            return 3;
        }
        if (hasAny(tok, "room", "light", "lights", "lite", "bulb", "bati", "batti", "roshni", "kamra", "kamre",
                "\u0932\u093E\u0907\u091F", "\u0932\u093E\u0908\u091F", "\u092C\u0924\u094D\u0924\u0940",
                "\u0930\u094B\u0936\u0928\u0940", "\u0915\u092E\u0930\u093E", "\u0915\u092E\u0930\u0947",
                "\u0644\u0627\u0626\u0679", "\u0628\u062A\u06CC", "\u0631\u0648\u0634\u0646\u06CC",
                "\u06A9\u0645\u0631\u06C1", "\u06A9\u0645\u0631\u06D2")) {
            return 2;
        }
        return -1;
    }

    private boolean handleVoice(String heard) {
        List<String> tok = tokens(heard);
        int act = actionOf(tok);
        if (act < 0) {
            return false;
        }
        boolean state = act == 1;
        if (isAll(tok)) {
            setAll(state);
            setStatus("Sab " + (state ? "ON" : "OFF"), GREEN, "Suna: " + heard);
            return true;
        }
        int dev = deviceOf(tok);
        if (dev < 0) {
            return false;
        }
        setCard(dev, state);
        setStatus(NAMES[dev] + (state ? " ON" : " OFF"), GREEN, "Suna: " + heard);
        return true;
    }

    private void setCard(int i, boolean state) {
        on[i] = state;
        refreshCard(i);
        writeAsync(new byte[]{(byte) (state ? ON_CH[i] : OFF_CH[i])});
    }

    private void setAll(boolean state) {
        byte[] b = new byte[4];
        for (int i = 0; i < 4; i++) {
            on[i] = state;
            refreshCard(i);
            b[i] = (byte) (state ? ON_CH[i] : OFF_CH[i]);
        }
        writeAsync(b);
    }

    // ------------------------------------------------------------------ connect

    private boolean hasBtPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void onConnectTapped(boolean forcePicker) {
        if (connecting) {
            return;
        }
        if (adapter == null) {
            setStatus("Is phone mein Bluetooth nahi hai", RED, "");
            return;
        }
        if (!hasBtPermission()) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
            return;
        }
        if (!adapter.isEnabled()) {
            setStatus("Bluetooth band hai. Pehle phone ka Bluetooth on karo", RED, "");
            return;
        }
        List<BluetoothDevice> list = bondedList();
        if (list == null) {
            return;
        }
        if (list.isEmpty()) {
            setStatus("Koi paired device nahi", RED,
                    "Phone ki Bluetooth settings mein HC-06 pair karo (pin 1234)");
            return;
        }
        String last = prefs.getString("last", null);
        if (!forcePicker && last != null) {
            for (BluetoothDevice d : list) {
                if (last.equals(d.getAddress())) {
                    connectTo(d);
                    return;
                }
            }
        }
        showPicker(list);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                onConnectTapped(false);
            } else {
                setStatus("Nearby devices ki ijazat chahiye", RED,
                        "Settings > Apps > Smart Home > Permissions > Nearby devices > Allow");
            }
        }
    }

    private List<BluetoothDevice> bondedList() {
        try {
            Set<BluetoothDevice> s = adapter.getBondedDevices();
            List<BluetoothDevice> list = new ArrayList<BluetoothDevice>();
            if (s != null) {
                list.addAll(s);
            }
            return list;
        } catch (SecurityException e) {
            setStatus("Bluetooth ki ijazat nahi mili", RED,
                    "Settings > Apps > Smart Home > Permissions > Nearby devices > Allow");
            return null;
        }
    }

    private String nameOf(BluetoothDevice d) {
        String n = null;
        try {
            n = d.getName();
        } catch (SecurityException ignored) {
            // permission missing
        }
        return n == null ? "Unknown" : n;
    }

    private void showPicker(final List<BluetoothDevice> list) {
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            BluetoothDevice d = list.get(i);
            names[i] = nameOf(d) + "\n" + d.getAddress();
        }
        new AlertDialog.Builder(this)
                .setTitle("Paired devices")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        connectTo(list.get(which));
                    }
                })
                .show();
    }

    private void connectTo(final BluetoothDevice dev) {
        closeQuietly();
        connecting = true;
        connectBtn.setEnabled(false);
        final String name = nameOf(dev);
        setStatus("Connecting to " + name + " ...", GREY, "Kam se kam 15 second intezaar karo");
        prefs.edit().putString("last", dev.getAddress()).apply();

        new Thread(new Runnable() {
            @Override
            public void run() {
                BluetoothSocket s = null;
                StringBuilder errs = new StringBuilder();
                try {
                    adapter.cancelDiscovery();
                } catch (Throwable ignored) {
                    // not needed, we never start discovery
                }
                for (int attempt = 0; attempt < 3 && s == null; attempt++) {
                    BluetoothSocket tmp = null;
                    int n = attempt + 1;
                    try {
                        postStatus("Connecting to " + name + " ... try " + n + " / 3", GREY, "");
                        if (attempt == 0) {
                            tmp = dev.createRfcommSocketToServiceRecord(SPP);
                        } else if (attempt == 1) {
                            tmp = dev.createInsecureRfcommSocketToServiceRecord(SPP);
                        } else {
                            Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
                            tmp = (BluetoothSocket) m.invoke(dev, 1);
                        }
                        tmp.connect();
                        s = tmp;
                    } catch (Throwable t) {
                        Throwable c = t.getCause() != null ? t.getCause() : t;
                        errs.append("#").append(n).append(": ").append(String.valueOf(c.getMessage())).append("\n");
                        try {
                            if (tmp != null) {
                                tmp.close();
                            }
                        } catch (IOException ignored) {
                            // ignore
                        }
                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException ignored) {
                            // ignore
                        }
                    }
                }
                final BluetoothSocket fs = s;
                final String err = errs.toString();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        onConnectResult(fs, name, err);
                    }
                });
            }
        }).start();
    }

    private void onConnectResult(BluetoothSocket s, String name, String err) {
        connecting = false;
        connectBtn.setEnabled(true);
        if (s == null) {
            setStatus("Connect nahi hua", RED, err);
            return;
        }
        OutputStream o;
        try {
            o = s.getOutputStream();
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // ignore
            }
            setStatus("Connect nahi hua", RED, String.valueOf(e.getMessage()));
            return;
        }
        socket = s;
        out = o;
        connected = true;
        for (int i = 0; i < 4; i++) {
            on[i] = false;
            refreshCard(i);
        }
        setStatus("Connected: " + name, GREEN, "");
        connectBtn.setText("Reconnect");
        // everything OFF so cards and relays start in sync
        writeAsync(new byte[]{'A', 'C', 'E', 'G'});
    }

    private void closeQuietly() {
        connected = false;
        OutputStream o = out;
        BluetoothSocket s = socket;
        out = null;
        socket = null;
        try {
            if (o != null) {
                o.close();
            }
        } catch (IOException ignored) {
            // ignore
        }
        try {
            if (s != null) {
                s.close();
            }
        } catch (IOException ignored) {
            // ignore
        }
    }
}
