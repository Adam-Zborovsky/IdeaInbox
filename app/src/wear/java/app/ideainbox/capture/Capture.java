package app.ideainbox.capture;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.Locale;

public class Capture extends Activity {
    private static final int BG_DARK = 0xFF031914;
    private static final int CARD_BG = 0xFF0A2E25;
    private static final int MINT = 0xFF98E6CE;
    private static final int ON_MINT = 0xFF04241C;
    private static final int TEXT_MAIN = 0xFFE6F5F0;
    private static final int TEXT_SUB = 0xFF93B8AD;
    private static final int CORAL_BG = 0xFF3A1818;
    private static final int CORAL_FG = 0xFFF4958C;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout col;
    private TextView statusLabel;
    private TextView timerLabel;
    private TextView mainBtn;
    private TextView detailLabel;
    private TextView extraBtn;
    private boolean configuring = false;
    private boolean lastLiveState = false;

    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable pill(int fill, float radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) gd.setStroke(Math.max(1, dp(1f)), strokeColor);
        return gd;
    }

    private void buildSurface() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG_DARK);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        boolean round = getResources().getConfiguration().isScreenRound();
        int padX = dp(round ? 22 : 18);
        col.setPadding(padX, dp(round ? 22 : 18), padX, dp(round ? 28 : 20));
        scroll.addView(col);
        setContentView(scroll);
        scroll.requestFocus();
    }

    void renderMain() {
        configuring = false;
        buildSurface();

        statusLabel = new TextView(this);
        statusLabel.setTextSize(13f);
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setTextColor(TEXT_SUB);
        statusLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        col.addView(statusLabel);

        timerLabel = new TextView(this);
        timerLabel.setTextSize(22f);
        timerLabel.setGravity(Gravity.CENTER);
        timerLabel.setTextColor(TEXT_MAIN);
        timerLabel.setTypeface(Typeface.MONOSPACE);
        timerLabel.setPadding(0, dp(2), 0, dp(8));
        col.addView(timerLabel);

        mainBtn = new TextView(this);
        mainBtn.setTextSize(16.5f);
        mainBtn.setGravity(Gravity.CENTER);
        mainBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mainBtn.setMinHeight(dp(50));
        mainBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        mainBtn.setOnClickListener(v -> {
            if (Recorder.active) stop("save");
            else record();
        });
        col.addView(mainBtn, new LinearLayout.LayoutParams(-1, -2));

        detailLabel = new TextView(this);
        detailLabel.setTextSize(11.5f);
        detailLabel.setGravity(Gravity.CENTER);
        detailLabel.setTextColor(TEXT_SUB);
        detailLabel.setPadding(0, dp(8), 0, dp(8));
        col.addView(detailLabel);

        extraBtn = new TextView(this);
        extraBtn.setTextSize(13.5f);
        extraBtn.setGravity(Gravity.CENTER);
        extraBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        extraBtn.setMinHeight(dp(40));
        extraBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        extraBtn.setOnClickListener(v -> {
            if (Recorder.active) {
                new AlertDialog.Builder(this)
                        .setMessage("Discard recording?")
                        .setPositiveButton("Discard", (d, i) -> stop("discard"))
                        .setNegativeButton("Keep", null)
                        .show();
            } else {
                renderSetup();
            }
        });
        col.addView(extraBtn, new LinearLayout.LayoutParams(-1, -2));

        lastLiveState = !Recorder.active; // Force visual style bind
        updateMain();
    }

    private void updateMain() {
        if (configuring || statusLabel == null) return;
        boolean live = Recorder.active;
        if (live) {
            long sec = Math.max(0L, (SystemClock.elapsedRealtime() - Recorder.started) / 1000L);
            statusLabel.setText("● RECORDING");
            statusLabel.setTextColor(MINT);
            timerLabel.setVisibility(View.VISIBLE);
            timerLabel.setText(String.format(Locale.US, "%d:%02d", sec / 60, sec % 60));
        } else {
            statusLabel.setText("IDEA INBOX");
            statusLabel.setTextColor(TEXT_SUB);
            timerLabel.setVisibility(View.VISIBLE);
            timerLabel.setTextSize(17f);
            timerLabel.setText(Recorder.status);
        }

        if (live != lastLiveState) {
            lastLiveState = live;
            timerLabel.setTextSize(live ? 24f : 17f);
            mainBtn.setText(live ? "■  Stop & save" : "●  Record");
            mainBtn.setTextColor(ON_MINT);
            mainBtn.setBackground(pill(MINT, 999f, 0));

            extraBtn.setText(live ? "Discard" : "Setup");
            extraBtn.setTextColor(live ? CORAL_FG : TEXT_MAIN);
            extraBtn.setBackground(pill(live ? CORAL_BG : CARD_BG, 999f, live ? 0 : 0xFF194F40));
        }

        int count = Delivery.queue(this).length;
        boolean relayOn = Vault.prefs(this).getBoolean("relay", false);
        if (live) {
            detailLabel.setText((Vault.maxDurationSec(this) / 60) + " min limit");
        } else {
            String stateMsg = relayOn
                    ? (Delivery.message.isEmpty() ? "Phone relay on" : Delivery.message)
                    : "Local only";
            detailLabel.setText(count + " queued · " + stateMsg);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateMain();
            handler.postDelayed(this, Recorder.active ? 500L : 900L);
        }
    };

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        renderMain();
        Delivery.schedule(this);
        if (saved == null) {
            handleWatchIntent(getIntent(), true);
        }
    }

    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleWatchIntent(intent, false);
    }

    private void handleWatchIntent(Intent intent, boolean coldStart) {
        if (intent == null) return;
        if (intent.getBooleanExtra("open_setup", false)) {
            if (!Recorder.active) renderSetup();
            return;
        }
        String action = intent.getAction();
        boolean explicitRecord = intent.getBooleanExtra("instant_record", false)
                || Vault.ACTION_RECORD.equals(action)
                || Intent.ACTION_ASSIST.equals(action)
                || "android.intent.action.VOICE_COMMAND".equals(action);
        boolean autoLaunch = Intent.ACTION_MAIN.equals(action) && Vault.autoRecordOnLaunch(this, true);

        if ((explicitRecord || autoLaunch) && !Recorder.active) {
            if (configuring) renderMain();
            record();
        } else if (!coldStart && configuring) {
            renderMain();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        StateNotifier.setListener(() -> handler.post(() -> {
            WearRefreshReceiver.refreshSurfaces(this);
            updateMain();
        }));
        tick.run();
    }

    @Override
    public void onPause() {
        StateNotifier.setListener(null);
        handler.removeCallbacks(tick);
        super.onPause();
    }

    void record() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        Recorder.status = "Starting…";
        startForegroundService(new Intent(this, Recorder.class).setAction("record"));
    }

    @Override
    public void onRequestPermissionsResult(int n, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(n, permissions, results);
        if (n == 1 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            record();
        } else {
            Recorder.status = "Allow microphone";
            updateMain();
        }
    }

    void stop(String action) {
        startService(new Intent(this, Recorder.class).setAction(action));
    }

    void renderSetup() {
        configuring = true;
        buildSurface();

        TextView head = new TextView(this);
        head.setText("Watch Settings");
        head.setTextSize(15.5f);
        head.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.setTextColor(MINT);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, dp(10));
        col.addView(head);

        boolean relay = Vault.prefs(this).getBoolean("relay", false);
        col.addView(buildWatchToggle("Phone sync", relay, checked -> {
            Vault.prefs(this).edit().putBoolean("relay", checked).apply();
            if (checked) Delivery.schedule(this);
            WearRefreshReceiver.refreshSurfaces(this);
        }));

        View sp1 = new View(this);
        col.addView(sp1, new LinearLayout.LayoutParams(1, dp(8)));

        col.addView(buildWatchToggle("Auto-record", Vault.autoRecordOnLaunch(this, true), checked -> {
            Vault.setAutoRecordOnLaunch(this, checked);
        }));

        View sp2 = new View(this);
        col.addView(sp2, new LinearLayout.LayoutParams(1, dp(8)));

        col.addView(buildWatchToggle("Vibration", Vault.hapticsEnabled(this), checked -> {
            Vault.setHapticsEnabled(this, checked);
        }));

        TextView note = new TextView(this);
        note.setText("Relay uses Wear sync to paired phone. Add the Idea Inbox Tile widget for 1-tap capture.");
        note.setTextSize(11f);
        note.setTextColor(TEXT_SUB);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, dp(10), 0, dp(10));
        col.addView(note);

        TextView back = new TextView(this);
        back.setText("Done");
        back.setTextSize(14f);
        back.setGravity(Gravity.CENTER);
        back.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        back.setTextColor(ON_MINT);
        back.setBackground(pill(MINT, 999f, 0));
        back.setPadding(dp(16), dp(10), dp(16), dp(10));
        back.setOnClickListener(v -> renderMain());
        col.addView(back, new LinearLayout.LayoutParams(-1, -2));
    }

    interface ToggleCallback {
        void onToggle(boolean checked);
    }

    private View buildWatchToggle(String title, boolean checked, ToggleCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(pill(CARD_BG, 14f, 0xFF194F40));
        row.setPadding(dp(12), dp(8), dp(10), dp(8));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13f);
        tv.setTextColor(TEXT_MAIN);
        row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, isChecked) -> cb.onToggle(isChecked));
        row.addView(sw);
        return row;
    }
}
