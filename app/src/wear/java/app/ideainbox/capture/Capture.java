package app.ideainbox.capture;

import android.Manifest;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.Locale;

public class Capture extends Activity {
    private static final int BG_DARK = 0xFF031914;
    private static final int CARD_BG = 0xFF092E25;
    private static final int INPUT_BG = 0xFF052019;
    private static final int STROKE = 0xFF194F40;
    private static final int MINT = 0xFF98E6CE;
    private static final int ON_MINT = 0xFF04241C;
    private static final int TEXT_MAIN = 0xFFE6F5F0;
    private static final int TEXT_SUB = 0xFF93B8AD;
    private static final int RED_FG = 0xFFFF6B63;
    private static final int RED_BG = 0xFF411212;
    private static final int RED_STROKE = 0xFF9A2E2E;
    private static final int CORAL_BG = 0xFF381616;
    private static final int CORAL_FG = 0xFFF4958C;

    private static final Typeface SANS_MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final DecelerateInterpolator EASE_OUT = new DecelerateInterpolator(1.8f);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout col;
    private TextView statusLabel;
    private TextView timerLabel;
    private FrameLayout countdownTrack;
    private View countdownFill;
    private LinearLayout primaryBtn;
    private ImageView primaryIcon;
    private TextView primaryText;
    private TextView detailLabel;
    private LinearLayout secondaryBtn;
    private TextView secondaryText;

    private boolean configuring = false;
    private boolean countdownActive = false;
    private long countdownDeadlineMs = 0L;
    private long countdownTotalMs = 3000L;
    private int renderedMode = -1; // 0 = idle, 1 = countdown, 2 = recording

    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable box(int fill, float radiusDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) gd.setStroke(Math.max(1, dp(1f)), strokeColor);
        return gd;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachPressScale(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (!ValueAnimator.areAnimatorsEnabled()) return false;
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(100L).setInterpolator(EASE_OUT).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(EASE_OUT).start();
            }
            return false;
        });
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
        col.setPadding(padX, dp(round ? 20 : 16), padX, dp(round ? 26 : 18));
        scroll.addView(col);
        setContentView(scroll);
        scroll.requestFocus();
    }

    void renderMain() {
        configuring = false;
        buildSurface();

        statusLabel = new TextView(this);
        statusLabel.setTextSize(11.5f);
        statusLabel.setLetterSpacing(0.08f);
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setTextColor(TEXT_SUB);
        statusLabel.setTypeface(SANS_MED);
        col.addView(statusLabel);

        timerLabel = new TextView(this);
        timerLabel.setTextSize(22f);
        timerLabel.setGravity(Gravity.CENTER);
        timerLabel.setTextColor(TEXT_MAIN);
        timerLabel.setTypeface(Typeface.MONOSPACE);
        timerLabel.setFontFeatureSettings("tnum");
        timerLabel.setPadding(0, dp(2), 0, dp(6));
        col.addView(timerLabel);

        countdownTrack = new FrameLayout(this);
        countdownTrack.setBackground(box(INPUT_BG, 4f, STROKE));
        countdownFill = new View(this);
        countdownFill.setBackground(box(RED_FG, 4f, 0));
        countdownTrack.addView(countdownFill, new FrameLayout.LayoutParams(-1, dp(5)));
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(-1, dp(5));
        ctlp.bottomMargin = dp(8);
        countdownTrack.setVisibility(View.GONE);
        col.addView(countdownTrack, ctlp);

        primaryBtn = new LinearLayout(this);
        primaryBtn.setOrientation(LinearLayout.HORIZONTAL);
        primaryBtn.setGravity(Gravity.CENTER);
        primaryBtn.setMinimumHeight(dp(48));
        primaryBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        attachPressScale(primaryBtn);
        primaryIcon = new ImageView(this);
        primaryBtn.addView(primaryIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        View pGap = new View(this);
        primaryBtn.addView(pGap, new LinearLayout.LayoutParams(dp(7), 1));
        primaryText = new TextView(this);
        primaryText.setTextSize(15.5f);
        primaryText.setTypeface(SANS_MED);
        primaryBtn.addView(primaryText);
        primaryBtn.setOnClickListener(v -> {
            if (countdownActive) {
                cancelCountdown("Cancelled");
            } else if (Recorder.active && Recorder.endingCountdown) {
                stop("save");
            } else if (Recorder.active) {
                stop("end_timer");
            } else {
                requestRecordWithTimer();
            }
        });
        col.addView(primaryBtn, new LinearLayout.LayoutParams(-1, -2));

        detailLabel = new TextView(this);
        detailLabel.setTextSize(11.5f);
        detailLabel.setGravity(Gravity.CENTER);
        detailLabel.setTextColor(TEXT_SUB);
        detailLabel.setFontFeatureSettings("tnum");
        detailLabel.setPadding(0, dp(7), 0, dp(7));
        col.addView(detailLabel);

        secondaryBtn = new LinearLayout(this);
        secondaryBtn.setOrientation(LinearLayout.HORIZONTAL);
        secondaryBtn.setGravity(Gravity.CENTER);
        secondaryBtn.setMinimumHeight(dp(38));
        secondaryBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        attachPressScale(secondaryBtn);
        secondaryText = new TextView(this);
        secondaryText.setTextSize(13f);
        secondaryText.setTypeface(SANS_MED);
        secondaryBtn.addView(secondaryText);
        secondaryBtn.setOnClickListener(v -> {
            if (countdownActive) {
                // Allow jumping right to Settings (cancelling accidental auto-record) or starting immediately
                cancelCountdown("Ready");
                renderSetup();
            } else if (Recorder.active && Recorder.endingCountdown) {
                stop("discard");
            } else if (Recorder.active) {
                new AlertDialog.Builder(this)
                        .setTitle("Discard draft?")
                        .setPositiveButton("Discard draft", (d, i) -> stop("discard"))
                        .setNegativeButton("Keep", null)
                        .show();
            } else {
                renderSetup();
            }
        });
        col.addView(secondaryBtn, new LinearLayout.LayoutParams(-1, -2));

        renderedMode = -1;
        updateMain();
    }

    private void updateMain() {
        if (configuring || statusLabel == null) return;

        if (countdownActive) {
            long remMs = countdownDeadlineMs - SystemClock.elapsedRealtime();
            if (remMs <= 0L) {
                countdownActive = false;
                startMicImmediate();
                return;
            }
            if (renderedMode != 1) {
                renderedMode = 1;
                statusLabel.setText("STARTING");
                statusLabel.setTextColor(RED_FG);
                timerLabel.setTextSize(23f);
                countdownTrack.setVisibility(View.VISIBLE);

                primaryIcon.setImageResource(R.drawable.ic_close);
                primaryIcon.setColorFilter(RED_FG, PorterDuff.Mode.SRC_IN);
                primaryText.setText("Cancel");
                primaryText.setTextColor(RED_FG);
                primaryBtn.setBackground(box(RED_BG, 999f, RED_STROKE));

                detailLabel.setText("Tap here to start immediately");
                detailLabel.setTextColor(MINT);
                detailLabel.setOnClickListener(v -> {
                    if (countdownActive) {
                        countdownActive = false;
                        startMicImmediate();
                    }
                });

                secondaryText.setText("Settings");
                secondaryText.setTextColor(TEXT_MAIN);
                secondaryBtn.setBackground(box(CARD_BG, 999f, STROKE));
            }
            int secLeft = Math.max(1, (int) Math.ceil(remMs / 1000.0));
            timerLabel.setText(secLeft + "s");
            int trackW = countdownTrack.getWidth();
            if (trackW > 0) {
                float frac = Math.max(0f, Math.min(1f, remMs / (float) countdownTotalMs));
                ViewGroup.LayoutParams lp = countdownFill.getLayoutParams();
                lp.width = Math.max(dp(4), Math.round(trackW * frac));
                countdownFill.setLayoutParams(lp);
            }
            return;
        }

        if (Recorder.active && Recorder.endingCountdown) {
            long endRem = Recorder.endingDeadlineMs - SystemClock.elapsedRealtime();
            if (renderedMode != 3) {
                renderedMode = 3;
                statusLabel.setText("SAVING");
                statusLabel.setTextColor(RED_FG);
                timerLabel.setTextSize(23f);
                countdownTrack.setVisibility(View.VISIBLE);

                primaryIcon.setImageResource(R.drawable.ic_stop);
                primaryIcon.setColorFilter(ON_MINT, PorterDuff.Mode.SRC_IN);
                primaryText.setText("Save now");
                primaryText.setTextColor(ON_MINT);
                primaryBtn.setBackground(box(MINT, 999f, 0));

                detailLabel.setText("Tap here to keep recording");
                detailLabel.setTextColor(MINT);
                detailLabel.setOnClickListener(v -> stop("resume"));

                secondaryText.setText("Discard");
                secondaryText.setTextColor(RED_FG);
                secondaryBtn.setBackground(box(RED_BG, 999f, RED_STROKE));
            }
            timerLabel.setText(Math.max(1, (int) Math.ceil(Math.max(0L, endRem) / 1000.0)) + "s");
            int endTrackW = countdownTrack.getWidth();
            if (endTrackW > 0 && Recorder.endingTotalMs > 0) {
                float frac = Math.max(0f, Math.min(1f, endRem / (float) Recorder.endingTotalMs));
                ViewGroup.LayoutParams lp = countdownFill.getLayoutParams();
                lp.width = Math.max(dp(4), Math.round(endTrackW * frac));
                countdownFill.setLayoutParams(lp);
            }
            return;
        }

        detailLabel.setOnClickListener(null);
        detailLabel.setTextColor(TEXT_SUB);
        countdownTrack.setVisibility(View.GONE);

        boolean live = Recorder.active;
        int targetMode = live ? 2 : 0;
        if (renderedMode != targetMode) {
            renderedMode = targetMode;
            timerLabel.setTextSize(live ? 24f : 17f);
            primaryIcon.setImageResource(live ? R.drawable.ic_stop : R.drawable.ic_mic_tile);
            primaryIcon.setColorFilter(ON_MINT, PorterDuff.Mode.SRC_IN);
            primaryText.setText(live ? "Stop and save" : "Record");
            primaryText.setTextColor(ON_MINT);
            primaryBtn.setBackground(box(MINT, 999f, 0));

            secondaryText.setText(live ? "Discard" : "Settings");
            secondaryText.setTextColor(live ? RED_FG : TEXT_MAIN);
            secondaryBtn.setBackground(box(live ? RED_BG : CARD_BG, 999f, live ? RED_STROKE : STROKE));
        }

        if (live) {
            long sec = Math.max(0L, Recorder.elapsedRecordingMs() / 1000L);
            statusLabel.setText("RECORDING");
            statusLabel.setTextColor(MINT);
            timerLabel.setText(String.format(Locale.US, "%d:%02d", sec / 60, sec % 60));
            detailLabel.setText((Vault.maxDurationSec(this) / 60) + " min limit");
        } else {
            statusLabel.setText("IDEA INBOX");
            statusLabel.setTextColor(TEXT_SUB);
            timerLabel.setText(Recorder.status);
            int count = Delivery.queue(this).length;
            boolean relayOn = Vault.prefs(this).getBoolean("relay", false);
            String stateMsg = relayOn
                    ? (Delivery.message.isEmpty() ? "Phone sync on" : Delivery.message)
                    : "Local only";
            detailLabel.setText(count + " queued · " + stateMsg);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateMain();
            long nextMs = (countdownActive || Recorder.endingCountdown) ? 45L : (Recorder.active ? 450L : 850L);
            handler.postDelayed(this, nextMs);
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
            if (countdownActive) cancelCountdown("Ready");
            if (!Recorder.active) renderSetup();
            return;
        }
        String action = intent.getAction();
        boolean explicitRecord = intent.getBooleanExtra("instant_record", false)
                || Vault.ACTION_RECORD.equals(action)
                || Intent.ACTION_ASSIST.equals(action)
                || "android.intent.action.VOICE_COMMAND".equals(action);
        boolean autoLaunch = Intent.ACTION_MAIN.equals(action) && Vault.autoRecordOnLaunch(this, true);

        if ((explicitRecord || autoLaunch) && !Recorder.active && !countdownActive) {
            if (configuring) renderMain();
            requestRecordWithTimer();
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
        handler.removeCallbacks(tick);
        tick.run();
    }

    @Override
    public void onPause() {
        StateNotifier.setListener(null);
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void cancelCountdown(String nextStatus) {
        countdownActive = false;
        Recorder.status = nextStatus;
        renderedMode = -1;
        updateMain();
    }

    void requestRecordWithTimer() {
        if (Recorder.active) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        int delaySec = Vault.recordDelaySec(this);
        if (delaySec <= 0) {
            startMicImmediate();
            return;
        }
        countdownTotalMs = delaySec * 1000L;
        countdownDeadlineMs = SystemClock.elapsedRealtime() + countdownTotalMs;
        countdownActive = true;
        renderedMode = -1;
        handler.removeCallbacks(tick);
        tick.run();
    }

    void startMicImmediate() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        Recorder.status = "Starting…";
        renderedMode = -1;
        startForegroundService(new Intent(this, Recorder.class).setAction("record"));
    }

    @Override
    public void onRequestPermissionsResult(int n, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(n, permissions, results);
        if (n == 1 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            requestRecordWithTimer();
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
        head.setText("Watch settings");
        head.setTextSize(15f);
        head.setTypeface(SANS_MED);
        head.setTextColor(MINT);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, dp(10));
        col.addView(head);

        // Pre-record cancel delay selector (0s / 3s / 5s)
        TextView dLbl = new TextView(this);
        dLbl.setText("Timer before recording starts");
        dLbl.setTextSize(11.5f);
        dLbl.setTextColor(TEXT_SUB);
        dLbl.setGravity(Gravity.CENTER);
        dLbl.setPadding(0, 0, 0, dp(5));
        col.addView(dLbl);

        int curDelay = Vault.recordDelaySec(this);
        LinearLayout delayRow = new LinearLayout(this);
        delayRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] opts = new int[]{0, 3, 5};
        String[] optLabels = new String[]{"Off", "3s", "5s"};
        for (int i = 0; i < opts.length; i++) {
            final int val = opts[i];
            boolean sel = (curDelay == val);
            TextView chip = new TextView(this);
            chip.setText(optLabels[i]);
            chip.setTextSize(12.5f);
            chip.setTypeface(SANS_MED);
            chip.setGravity(Gravity.CENTER);
            chip.setTextColor(sel ? ON_MINT : TEXT_MAIN);
            chip.setBackground(box(sel ? MINT : CARD_BG, 10f, sel ? 0 : STROKE));
            chip.setPadding(0, dp(7), 0, dp(7));
            chip.setOnClickListener(v -> {
                Vault.setRecordDelaySec(this, val);
                renderSetup();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = dp(5);
            delayRow.addView(chip, lp);
        }
        col.addView(delayRow, new LinearLayout.LayoutParams(-1, -2));

        TextView eLbl = new TextView(this);
        eLbl.setText("Timer before recording is saved");
        eLbl.setTextSize(11.5f);
        eLbl.setTextColor(TEXT_SUB);
        eLbl.setGravity(Gravity.CENTER);
        eLbl.setPadding(0, dp(8), 0, dp(5));
        col.addView(eLbl);

        int curEnd = Vault.endRecordDelaySec(this);
        LinearLayout endRow = new LinearLayout(this);
        endRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < opts.length; i++) {
            final int val = opts[i];
            boolean sel = (curEnd == val);
            TextView chip = new TextView(this);
            chip.setText(optLabels[i]);
            chip.setTextSize(12.5f);
            chip.setTypeface(SANS_MED);
            chip.setGravity(Gravity.CENTER);
            chip.setTextColor(sel ? ON_MINT : TEXT_MAIN);
            chip.setBackground(box(sel ? MINT : CARD_BG, 10f, sel ? 0 : STROKE));
            chip.setPadding(0, dp(7), 0, dp(7));
            chip.setOnClickListener(v -> {
                Vault.setEndRecordDelaySec(this, val);
                renderSetup();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = dp(5);
            endRow.addView(chip, lp);
        }
        col.addView(endRow, new LinearLayout.LayoutParams(-1, -2));

        View sp0 = new View(this);
        col.addView(sp0, new LinearLayout.LayoutParams(1, dp(8)));

        boolean relay = Vault.prefs(this).getBoolean("relay", false);
        col.addView(buildWatchToggle("Phone sync", relay, checked -> {
            Vault.prefs(this).edit().putBoolean("relay", checked).apply();
            if (checked) Delivery.schedule(this);
            WearRefreshReceiver.refreshSurfaces(this);
        }));

        View sp1 = new View(this);
        col.addView(sp1, new LinearLayout.LayoutParams(1, dp(7)));

        col.addView(buildWatchToggle("Auto-record", Vault.autoRecordOnLaunch(this, true), checked -> {
            Vault.setAutoRecordOnLaunch(this, checked);
        }));

        View sp2 = new View(this);
        col.addView(sp2, new LinearLayout.LayoutParams(1, dp(7)));

        col.addView(buildWatchToggle("Vibration", Vault.hapticsEnabled(this), checked -> {
            Vault.setHapticsEnabled(this, checked);
        }));

        View sp3 = new View(this);
        col.addView(sp3, new LinearLayout.LayoutParams(1, dp(10)));

        TextView back = new TextView(this);
        back.setText("Done");
        back.setTextSize(14f);
        back.setGravity(Gravity.CENTER);
        back.setTypeface(SANS_MED);
        back.setTextColor(ON_MINT);
        back.setBackground(box(MINT, 999f, 0));
        back.setPadding(dp(16), dp(10), dp(16), dp(10));
        attachPressScale(back);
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
        row.setBackground(box(CARD_BG, 14f, STROKE));
        row.setPadding(dp(12), dp(7), dp(10), dp(7));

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
