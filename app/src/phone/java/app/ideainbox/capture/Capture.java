package app.ideainbox.capture;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.PorterDuff;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Capture extends Activity {
    private static final int TAB_RECORDINGS = 0;
    private static final int TAB_CARDS = 1;
    private static final int TAB_SETTINGS = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private int activeTab = TAB_RECORDINGS;
    private String recordingFilter = "all";
    private String cardFilter = "open";
    private String searchQuery = "";
    private String detailRecordingId = null;

    private volatile boolean syncing = false;
    private boolean wasRecorderActive = false;
    private Object backCallbackObj = null;
    private boolean backCallbackRegistered = false;

    // Root containers kept stable so search input never loses focus
    private LinearLayout rootShell;
    private TextView headerSubtitle;
    private TextView syncPillView;
    private LinearLayout tabsRow;
    private LinearLayout searchAndFilterBox;
    private EditText searchInput;
    private TextView clearSearchBtn;
    private LinearLayout filterChipsRow;
    private ScrollView contentScroll;
    private LinearLayout contentContainer;
    private LinearLayout bottomDock;

    // Live recorder dock references for 120ms updates without rebuilding layout
    private TextView liveTimerView;
    private final View[] waveBars = new View[16];
    private final float[] waveLevels = new float[16];

    // Audio playback state
    private MediaPlayer player;
    private String playingRecordingId = null;
    private boolean playerPrepared = false;
    private boolean userSeeking = false;
    private TextView detailPlayBtn;
    private TextView detailTimeLabel;
    private SeekBar detailSeekBar;

    private final Runnable liveTicker = new Runnable() {
        @Override
        public void run() {
            boolean nowActive = Recorder.active;
            if (nowActive != wasRecorderActive) {
                wasRecorderActive = nowActive;
                rebuildBottomDock();
                if (!nowActive) {
                    refreshCurrentContent();
                    triggerBackgroundSync(false);
                }
            }
            if (nowActive && liveTimerView != null) {
                long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - Recorder.started);
                int maxSec = Vault.maxDurationSec(Capture.this);
                liveTimerView.setText("Recording  " + UiTheme.formatDuration(elapsedMs)
                        + " / " + (maxSec / 60) + ":00");
                int amp = Recorder.currentAmplitude();
                float norm = Math.min(1f, (float) Math.sqrt(amp / 18000.0));
                System.arraycopy(waveLevels, 1, waveLevels, 0, waveLevels.length - 1);
                waveLevels[waveLevels.length - 1] = Math.max(0.14f, norm);
                for (int i = 0; i < waveBars.length; i++) {
                    if (waveBars[i] != null) {
                        int h = UiTheme.dp(Capture.this, 6 + Math.round(waveLevels[i] * 22f));
                        ViewGroup.LayoutParams lp = waveBars[i].getLayoutParams();
                        lp.height = h;
                        waveBars[i].setLayoutParams(lp);
                    }
                }
            }
            updatePlaybackUi();
            ui.postDelayed(this, Recorder.active ? 130L : 350L);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Window w = getWindow();
        w.setStatusBarColor(UiTheme.BG_CANVAS);
        w.setNavigationBarColor(UiTheme.BG_ELEVATED);

        buildShell();
        Delivery.schedule(this);
        wasRecorderActive = Recorder.active;

        if (saved == null) {
            handleLaunchIntent(getIntent(), true);
        }
        triggerBackgroundSync(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent(intent, false);
    }

    private void handleLaunchIntent(Intent intent, boolean coldStart) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Vault.ACTION_RECORD.equals(action)) {
            detailRecordingId = null;
            activeTab = TAB_RECORDINGS;
            refreshChromeAndContent();
            if (!Recorder.active) startRecording();
        } else if (coldStart && Intent.ACTION_MAIN.equals(action)
                && Vault.autoRecordOnLaunch(this, false) && !Recorder.active) {
            startRecording();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        StateNotifier.setListener(() -> ui.post(() -> {
            updateHeaderStatus();
            if (activeTab != TAB_SETTINGS) {
                refreshCurrentContent();
            }
        }));
        wasRecorderActive = Recorder.active;
        rebuildBottomDock();
        refreshChromeAndContent();
        ui.removeCallbacks(liveTicker);
        ui.post(liveTicker);
    }

    @Override
    protected void onPause() {
        StateNotifier.setListener(null);
        ui.removeCallbacks(liveTicker);
        super.onPause();
    }

    @Override
    protected void onStop() {
        releasePlayer();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        syncBackCallback(false);
        releasePlayer();
        bg.shutdownNow();
        super.onDestroy();
    }

    private boolean hasInternalBackState() {
        return detailRecordingId != null || !searchQuery.isEmpty() || activeTab != TAB_RECORDINGS;
    }

    private boolean handleInternalBack() {
        if (detailRecordingId != null) {
            releasePlayer();
            detailRecordingId = null;
            refreshChromeAndContent();
            return true;
        }
        if (!searchQuery.isEmpty() && searchInput != null) {
            searchInput.setText("");
            return true;
        }
        if (activeTab != TAB_RECORDINGS) {
            activeTab = TAB_RECORDINGS;
            refreshChromeAndContent();
            return true;
        }
        return false;
    }

    private void syncBackCallback(boolean shouldIntercept) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (backCallbackObj == null) {
                backCallbackObj = (OnBackInvokedCallback) this::handleInternalBack;
            }
            OnBackInvokedCallback cb = (OnBackInvokedCallback) backCallbackObj;
            if (shouldIntercept && !backCallbackRegistered) {
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
                backCallbackRegistered = true;
            } else if (!shouldIntercept && backCallbackRegistered) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(cb);
                backCallbackRegistered = false;
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (Build.VERSION.SDK_INT < 33 && keyCode == KeyEvent.KEYCODE_BACK && handleInternalBack()) {
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildShell() {
        rootShell = UiTheme.col(this);
        rootShell.setBackgroundColor(UiTheme.BG_CANVAS);
        rootShell.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout()
                            | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        // 1. Top Header
        LinearLayout header = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        header.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 14), UiTheme.dp(this, 18), UiTheme.dp(this, 10));

        FrameLayout iconBadge = new FrameLayout(this);
        iconBadge.setBackground(UiTheme.box(this, UiTheme.MINT_DIM_BG, 12f, UiTheme.STROKE_STRONG, 1f));
        ImageView iconImg = new ImageView(this);
        iconImg.setImageResource(R.drawable.ic_mic_tile);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                UiTheme.dp(this, 22), UiTheme.dp(this, 22), Gravity.CENTER);
        iconBadge.addView(iconImg, ilp);
        header.addView(iconBadge, new LinearLayout.LayoutParams(UiTheme.dp(this, 38), UiTheme.dp(this, 38)));
        header.addView(UiTheme.spacer(this, 12, 1));

        LinearLayout titleCol = UiTheme.col(this);
        TextView titleView = new TextView(this);
        titleView.setText("Idea Inbox");
        titleView.setTextSize(20f);
        titleView.setTypeface(UiTheme.SANS_MEDIUM);
        titleView.setTextColor(UiTheme.TEXT_PRIMARY);
        titleCol.addView(titleView);

        headerSubtitle = new TextView(this);
        headerSubtitle.setTextSize(12.5f);
        headerSubtitle.setTextColor(UiTheme.TEXT_SECONDARY);
        headerSubtitle.setSingleLine(true);
        headerSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headerSubtitle);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(UiTheme.spacer(this, 8, 1));

        syncPillView = new TextView(this);
        syncPillView.setTextSize(12f);
        syncPillView.setTypeface(UiTheme.SANS_MEDIUM);
        syncPillView.setGravity(Gravity.CENTER);
        syncPillView.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 7), UiTheme.dp(this, 12), UiTheme.dp(this, 7));
        syncPillView.setOnClickListener(v -> {
            if (!Vault.hasConfig(this)) {
                detailRecordingId = null;
                activeTab = TAB_SETTINGS;
                refreshChromeAndContent();
            } else {
                triggerBackgroundSync(true);
            }
        });
        header.addView(syncPillView, new LinearLayout.LayoutParams(-2, -2));
        rootShell.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // 2. Segmented Tabs Row
        tabsRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        tabsRow.setBackground(UiTheme.box(this, UiTheme.BG_ELEVATED, 14f, UiTheme.STROKE_SUBTLE, 1f));
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.setMargins(UiTheme.dp(this, 18), UiTheme.dp(this, 2), UiTheme.dp(this, 18), UiTheme.dp(this, 10));
        tabsRow.setPadding(UiTheme.dp(this, 4), UiTheme.dp(this, 4), UiTheme.dp(this, 4), UiTheme.dp(this, 4));
        rootShell.addView(tabsRow, tabsLp);

        // 3. Persistent Search + Filter Bar (shown on Recordings & Idea Cards list views)
        searchAndFilterBox = UiTheme.col(this);
        searchAndFilterBox.setPadding(UiTheme.dp(this, 18), 0, UiTheme.dp(this, 18), UiTheme.dp(this, 8));

        LinearLayout searchBar = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        searchBar.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 12f, UiTheme.STROKE_SUBTLE, 1f));
        searchBar.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 2), UiTheme.dp(this, 8), UiTheme.dp(this, 2));

        TextView lens = new TextView(this);
        lens.setText("⌕");
        lens.setTextSize(16f);
        lens.setTextColor(UiTheme.TEXT_MUTED);
        searchBar.addView(lens);
        searchBar.addView(UiTheme.spacer(this, 8, 1));

        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setHint("Search transcripts, titles, plans…");
        searchInput.setHintTextColor(UiTheme.TEXT_MUTED);
        searchInput.setTextColor(UiTheme.TEXT_PRIMARY);
        searchInput.setTextSize(14f);
        searchInput.setSingleLine(true);
        searchInput.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        searchInput.setPadding(0, UiTheme.dp(this, 8), 0, UiTheme.dp(this, 8));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String next = s.toString();
                if (!next.equals(searchQuery)) {
                    searchQuery = next;
                    clearSearchBtn.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                    syncBackCallback(hasInternalBackState());
                    refreshCurrentContent();
                }
            }
        });
        searchBar.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1f));

        clearSearchBtn = new TextView(this);
        clearSearchBtn.setText("✕");
        clearSearchBtn.setTextSize(13f);
        clearSearchBtn.setTextColor(UiTheme.TEXT_SECONDARY);
        clearSearchBtn.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 6), UiTheme.dp(this, 8), UiTheme.dp(this, 6));
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(v -> searchInput.setText(""));
        searchBar.addView(clearSearchBtn);
        searchAndFilterBox.addView(searchBar, new LinearLayout.LayoutParams(-1, -2));

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(-1, -2);
        cslp.topMargin = UiTheme.dp(this, 8);
        filterChipsRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        chipScroll.addView(filterChipsRow);
        searchAndFilterBox.addView(chipScroll, cslp);

        rootShell.addView(searchAndFilterBox, new LinearLayout.LayoutParams(-1, -2));

        // 4. Main Scrollable Content
        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentContainer = UiTheme.col(this);
        contentContainer.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 4), UiTheme.dp(this, 18), UiTheme.dp(this, 20));
        contentScroll.addView(contentContainer, new FrameLayout.LayoutParams(-1, -2));
        rootShell.addView(contentScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // 5. Docked Recorder Bar
        bottomDock = UiTheme.col(this);
        bottomDock.setBackgroundColor(UiTheme.BG_ELEVATED);
        rootShell.addView(bottomDock, new LinearLayout.LayoutParams(-1, -2));

        setContentView(rootShell);
    }

    private void refreshChromeAndContent() {
        syncBackCallback(hasInternalBackState());
        updateHeaderStatus();
        rebuildTabs();
        if (detailRecordingId != null) {
            tabsRow.setVisibility(View.GONE);
            searchAndFilterBox.setVisibility(View.GONE);
        } else {
            tabsRow.setVisibility(View.VISIBLE);
            boolean showSearch = (activeTab == TAB_RECORDINGS || activeTab == TAB_CARDS);
            searchAndFilterBox.setVisibility(showSearch ? View.VISIBLE : View.GONE);
            if (showSearch) {
                rebuildFilterChips();
            }
        }
        rebuildBottomDock();
        refreshCurrentContent();
    }

    private void updateHeaderStatus() {
        InboxDb.Stats stats = InboxDb.get(this).getStats(this);
        String sub = stats.totalRecordings + (stats.totalRecordings == 1 ? " recording" : " recordings");
        if (stats.clarificationsNeeded > 0) {
            sub += " · " + stats.clarificationsNeeded + " need" + (stats.clarificationsNeeded == 1 ? "s" : "") + " answer";
        } else if (stats.openCards > 0) {
            sub += " · " + stats.openCards + " open card" + (stats.openCards == 1 ? "" : "s");
        }
        headerSubtitle.setText(sub);

        if (syncing) {
            syncPillView.setText("Syncing…");
            syncPillView.setTextColor(UiTheme.MINT);
            syncPillView.setBackground(UiTheme.box(this, UiTheme.MINT_DIM_BG, 999f, UiTheme.STROKE_STRONG, 1f));
        } else if (!Vault.hasConfig(this)) {
            syncPillView.setText("Setup sync");
            syncPillView.setTextColor(UiTheme.AMBER_FG);
            syncPillView.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else if (!Vault.syncEnabled(this)) {
            syncPillView.setText("Sync paused");
            syncPillView.setTextColor(UiTheme.AMBER_FG);
            syncPillView.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else if (stats.pendingUploads > 0) {
            syncPillView.setText("↻ " + stats.pendingUploads + " queued");
            syncPillView.setTextColor(UiTheme.AMBER_FG);
            syncPillView.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else {
            long last = Vault.prefs(this).getLong("last_sync_ms", 0L);
            String label = last > 0 ? "↻ " + UiTheme.formatRelativeAgo(last) : "↻ Sync";
            syncPillView.setText(label);
            syncPillView.setTextColor(UiTheme.MINT_BRIGHT);
            syncPillView.setBackground(UiTheme.rippleBox(this, UiTheme.BG_CARD, 999f, UiTheme.STROKE_SUBTLE, 1f, 0x3398E6CE));
        }
    }

    private void rebuildTabs() {
        tabsRow.removeAllViews();
        InboxDb.Stats stats = InboxDb.get(this).getStats(this);
        String cardsLabel = stats.openCards > 0 ? "Idea Cards (" + stats.openCards + ")" : "Idea Cards";
        String[] labels = new String[]{"Recordings", cardsLabel, "Settings"};
        for (int i = 0; i < labels.length; i++) {
            final int tabIdx = i;
            boolean sel = (activeTab == i);
            TextView tab = new TextView(this);
            tab.setText(labels[i]);
            tab.setTextSize(13f);
            tab.setTypeface(UiTheme.SANS_MEDIUM);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setTextColor(sel ? UiTheme.ON_MINT : UiTheme.TEXT_SECONDARY);
            tab.setBackground(sel
                    ? UiTheme.box(this, UiTheme.MINT, 10f, 0, 0)
                    : UiTheme.rippleBox(this, 0x00000000, 10f, 0, 0, 0x2298E6CE));
            tab.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 9), UiTheme.dp(this, 8), UiTheme.dp(this, 9));
            tab.setOnClickListener(v -> {
                if (activeTab != tabIdx) {
                    activeTab = tabIdx;
                    refreshChromeAndContent();
                }
            });
            tabsRow.addView(tab, new LinearLayout.LayoutParams(0, -2, 1f));
        }
    }

    private void rebuildFilterChips() {
        filterChipsRow.removeAllViews();
        String[][] defs = activeTab == TAB_RECORDINGS
                ? new String[][]{
                        {"all", "All"},
                        {"watch", "⌚ Watch"},
                        {"phone", "📱 Phone"},
                        {"pending", "Queued / Local"},
                        {"ready", "Transcribed"},
                        {"attention", "Needs Attention"}
                }
                : new String[][]{
                        {"open", "Open"},
                        {"clarify", "Needs Answer"},
                        {"research", "Research Plans"},
                        {"shared", "Shared"},
                        {"archived", "Archived"}
                };
        String current = activeTab == TAB_RECORDINGS ? recordingFilter : cardFilter;
        for (int i = 0; i < defs.length; i++) {
            final String key = defs[i][0];
            boolean sel = key.equals(current);
            TextView chip = new TextView(this);
            chip.setText(defs[i][1]);
            chip.setTextSize(12.5f);
            chip.setTypeface(UiTheme.SANS_MEDIUM);
            chip.setTextColor(sel ? UiTheme.ON_MINT : UiTheme.TEXT_SECONDARY);
            chip.setBackground(UiTheme.rippleBox(
                    this,
                    sel ? UiTheme.MINT : UiTheme.BG_CARD,
                    999f,
                    sel ? 0 : UiTheme.STROKE_SUBTLE,
                    sel ? 0f : 1f,
                    0x3398E6CE));
            chip.setPadding(UiTheme.dp(this, 13), UiTheme.dp(this, 6), UiTheme.dp(this, 13), UiTheme.dp(this, 6));
            chip.setOnClickListener(v -> {
                if (activeTab == TAB_RECORDINGS) recordingFilter = key;
                else cardFilter = key;
                rebuildFilterChips();
                refreshCurrentContent();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = UiTheme.dp(this, 7);
            filterChipsRow.addView(chip, lp);
        }
    }

    private void rebuildBottomDock() {
        bottomDock.removeAllViews();
        liveTimerView = null;
        for (int i = 0; i < waveBars.length; i++) waveBars[i] = null;

        View topHairline = new View(this);
        topHairline.setBackgroundColor(UiTheme.STROKE_SUBTLE);
        bottomDock.addView(topHairline, new LinearLayout.LayoutParams(-1, 1));

        boolean live = Recorder.active;
        if (!live && activeTab == TAB_SETTINGS && detailRecordingId == null) {
            bottomDock.setVisibility(View.GONE);
            return;
        }
        bottomDock.setVisibility(View.VISIBLE);

        LinearLayout pad = UiTheme.col(this);
        pad.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 12), UiTheme.dp(this, 18), UiTheme.dp(this, 14));

        if (!live) {
            TextView recBtn = new TextView(this);
            recBtn.setText("●   Record new idea");
            recBtn.setTextSize(15.5f);
            recBtn.setTypeface(UiTheme.SANS_MEDIUM);
            recBtn.setGravity(Gravity.CENTER);
            recBtn.setTextColor(UiTheme.ON_MINT);
            recBtn.setBackground(UiTheme.rippleBox(this, UiTheme.MINT, 14f, 0, 0, 0x3304241C));
            recBtn.setPadding(UiTheme.dp(this, 16), UiTheme.dp(this, 14), UiTheme.dp(this, 16), UiTheme.dp(this, 14));
            recBtn.setOnClickListener(v -> {
                releasePlayer();
                startRecording();
            });
            pad.addView(recBtn, new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout topRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            View redDot = new View(this);
            redDot.setBackground(UiTheme.box(this, UiTheme.MINT, 99f, 0, 0));
            topRow.addView(redDot, new LinearLayout.LayoutParams(UiTheme.dp(this, 10), UiTheme.dp(this, 10)));
            topRow.addView(UiTheme.spacer(this, 8, 1));

            liveTimerView = new TextView(this);
            liveTimerView.setText("Recording  0:00");
            liveTimerView.setTextSize(14f);
            liveTimerView.setTypeface(UiTheme.MONO);
            liveTimerView.setTextColor(UiTheme.TEXT_PRIMARY);
            topRow.addView(liveTimerView, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout meter = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            for (int i = 0; i < waveBars.length; i++) {
                waveLevels[i] = 0.16f;
                View bar = new View(this);
                bar.setBackground(UiTheme.box(this, UiTheme.MINT, 3f, 0, 0));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(UiTheme.dp(this, 3.5f), UiTheme.dp(this, 7));
                if (i > 0) blp.leftMargin = UiTheme.dp(this, 2.5f);
                meter.addView(bar, blp);
                waveBars[i] = bar;
            }
            topRow.addView(meter, new LinearLayout.LayoutParams(-2, UiTheme.dp(this, 30)));
            pad.addView(topRow);
            pad.addView(UiTheme.spacer(this, 1, 10));

            LinearLayout actions = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            TextView discardBtn = new TextView(this);
            discardBtn.setText("Discard");
            discardBtn.setTextSize(14f);
            discardBtn.setTypeface(UiTheme.SANS_MEDIUM);
            discardBtn.setGravity(Gravity.CENTER);
            discardBtn.setTextColor(UiTheme.CORAL_FG);
            discardBtn.setBackground(UiTheme.rippleBox(this, UiTheme.CORAL_BG, 12f, UiTheme.CORAL_STROKE, 1f, 0x33FFFFFF));
            discardBtn.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 12), UiTheme.dp(this, 18), UiTheme.dp(this, 12));
            discardBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("Discard recording?")
                    .setMessage("This voice draft will be permanently deleted.")
                    .setPositiveButton("Discard", (d, w) -> stopRecording("discard"))
                    .setNegativeButton("Keep recording", null)
                    .show());
            actions.addView(discardBtn, new LinearLayout.LayoutParams(-2, -2));
            actions.addView(UiTheme.spacer(this, 10, 1));

            TextView saveBtn = new TextView(this);
            saveBtn.setText("■   Stop & save");
            saveBtn.setTextSize(15f);
            saveBtn.setTypeface(UiTheme.SANS_MEDIUM);
            saveBtn.setGravity(Gravity.CENTER);
            saveBtn.setTextColor(UiTheme.ON_MINT);
            saveBtn.setBackground(UiTheme.rippleBox(this, UiTheme.MINT, 12f, 0, 0, 0x3304241C));
            saveBtn.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 12), UiTheme.dp(this, 18), UiTheme.dp(this, 12));
            saveBtn.setOnClickListener(v -> stopRecording("save"));
            actions.addView(saveBtn, new LinearLayout.LayoutParams(0, -2, 1f));
            pad.addView(actions);
        }
        bottomDock.addView(pad);
    }

    private void refreshCurrentContent() {
        updateHeaderStatus();
        contentContainer.removeAllViews();
        if (detailRecordingId != null) {
            renderRecordingDetail(detailRecordingId);
        } else if (activeTab == TAB_RECORDINGS) {
            renderRecordingsList();
        } else if (activeTab == TAB_CARDS) {
            renderCardsList();
        } else {
            renderSettings();
        }
    }

    // -------------------------------------------------------------------------
    // Recordings List Tab
    // -------------------------------------------------------------------------

    private void renderRecordingsList() {
        List<InboxDb.RecordingItem> items = InboxDb.get(this).listRecordings(this, searchQuery, recordingFilter);
        if (items.isEmpty()) {
            contentContainer.addView(buildEmptyState(
                    searchQuery.isEmpty() && "all".equals(recordingFilter)
                            ? "No recordings yet"
                            : "No matching recordings",
                    searchQuery.isEmpty() && "all".equals(recordingFilter)
                            ? "Record a thought from your Galaxy Watch 8 Classic or tap Record below. Voice notes are saved offline first, then transcribed and turned into structured idea cards."
                            : "Try clearing your search or switching the filter chip above."));
            return;
        }

        for (InboxDb.RecordingItem item : items) {
            contentContainer.addView(buildRecordingRowCard(item));
            contentContainer.addView(UiTheme.spacer(this, 1, 10));
        }
    }

    private View buildRecordingRowCard(InboxDb.RecordingItem item) {
        LinearLayout card = UiTheme.col(this);
        card.setBackground(UiTheme.rippleBox(this, UiTheme.BG_CARD, 16f, UiTheme.STROKE_SUBTLE, 1f, 0x2298E6CE));
        card.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            detailRecordingId = item.id;
            contentScroll.scrollTo(0, 0);
            refreshChromeAndContent();
        });

        // Row 1: Source badge + Timestamp + Stage pill
        LinearLayout top = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        String srcLabel = "watch".equals(item.source) ? "⌚ Watch" : "📱 Phone";
        top.addView(UiTheme.pillBadge(this, srcLabel, UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0));
        top.addView(UiTheme.spacer(this, 8, 1));

        TextView timeTv = new TextView(this);
        timeTv.setText(UiTheme.formatTimestamp(this, item.capturedAtMs));
        timeTv.setTextSize(12f);
        timeTv.setTextColor(UiTheme.TEXT_SECONDARY);
        timeTv.setSingleLine(true);
        top.addView(timeTv, new LinearLayout.LayoutParams(0, -2, 1f));

        top.addView(buildStageBadge(item));
        card.addView(top);
        card.addView(UiTheme.spacer(this, 1, 9));

        // Row 2: Title
        TextView titleTv = new TextView(this);
        titleTv.setText(item.displayTitle());
        titleTv.setTextSize(16f);
        titleTv.setTypeface(UiTheme.SANS_MEDIUM);
        titleTv.setTextColor(UiTheme.TEXT_PRIMARY);
        titleTv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(titleTv);

        // Row 3: Transcript preview or helpful status hint
        card.addView(UiTheme.spacer(this, 1, 5));
        TextView previewTv = new TextView(this);
        previewTv.setTextSize(13.5f);
        previewTv.setLineSpacing(0f, 1.22f);
        previewTv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        previewTv.setMaxLines(3);
        previewTv.setEllipsize(TextUtils.TruncateAt.END);
        if (!item.transcriptText.trim().isEmpty()) {
            previewTv.setText(item.transcriptText.trim());
            previewTv.setTextColor(UiTheme.TEXT_SECONDARY);
        } else if ("local_only".equals(item.syncStage)) {
            previewTv.setText("Saved locally on this phone. Configure or enable server sync in Settings to transcribe.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        } else if ("queued".equals(item.syncStage)) {
            previewTv.setText("Queued for encrypted upload as soon as server connectivity is available.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        } else if ("failed".equals(item.syncStage)) {
            previewTv.setText("Transcription failed" + (!item.errorKind.isEmpty() ? " (" + item.errorKind + ")" : "") + ". Tap to retry.");
            previewTv.setTextColor(UiTheme.CORAL_FG);
        } else if ("needs_review".equals(item.syncStage)) {
            previewTv.setText("Low speech or language confidence — marked for manual review. Tap to listen or retry.");
            previewTv.setTextColor(UiTheme.AMBER_FG);
        } else {
            previewTv.setText("Audio stored on server. Waiting for next Whisper / Hermes worker run.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        }
        card.addView(previewTv);

        // Row 4: Footer info (Duration · Language · Local/Remote indicator · Open prompt)
        card.addView(UiTheme.spacer(this, 1, 10));
        LinearLayout meta = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        StringBuilder info = new StringBuilder();
        if (item.durationMs > 0) {
            info.append("▶ ").append(UiTheme.formatDuration(item.durationMs));
        } else if (item.audioBytes > 0) {
            info.append("▶ ").append(UiTheme.formatBytes(item.audioBytes));
        } else {
            info.append("▶ Audio");
        }
        if (!item.transcriptLang.isEmpty()) {
            info.append("  ·  ").append(item.transcriptLang.toUpperCase(Locale.ROOT));
        }
        info.append(item.hasLocalAudio ? "  ·  Cached" : "  ·  Server");

        TextView metaLeft = new TextView(this);
        metaLeft.setText(info.toString());
        metaLeft.setTextSize(12f);
        metaLeft.setTypeface(UiTheme.MONO);
        metaLeft.setTextColor(UiTheme.TEXT_MUTED);
        meta.addView(metaLeft, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView openHint = new TextView(this);
        openHint.setText("View details →");
        openHint.setTextSize(12.5f);
        openHint.setTypeface(UiTheme.SANS_MEDIUM);
        openHint.setTextColor(UiTheme.MINT);
        meta.addView(openHint);
        card.addView(meta);

        return card;
    }

    private TextView buildStageBadge(InboxDb.RecordingItem item) {
        int clarifyCount = 0;
        int openCount = 0;
        for (InboxDb.CardItem ci : item.cards) {
            if (!"archived".equals(ci.state)) openCount++;
            if (ci.needsAnswer()) clarifyCount++;
        }
        if (clarifyCount > 0) {
            return UiTheme.pillBadge(this, "Needs answer", UiTheme.AMBER_FG, UiTheme.AMBER_BG, UiTheme.AMBER_STROKE);
        }
        switch (item.syncStage) {
            case "interpreted":
                String lbl = openCount > 0 ? openCount + (openCount == 1 ? " card" : " cards") : "Interpreted";
                return UiTheme.pillBadge(this, lbl, UiTheme.MINT, UiTheme.MINT_DIM_BG, UiTheme.STROKE_STRONG);
            case "transcribed":
                return UiTheme.pillBadge(this, "Transcribed", UiTheme.BLUE_FG, UiTheme.BLUE_BG, 0);
            case "needs_review":
                return UiTheme.pillBadge(this, "Needs review", UiTheme.AMBER_FG, UiTheme.AMBER_BG, UiTheme.AMBER_STROKE);
            case "failed":
                return UiTheme.pillBadge(this, "Failed", UiTheme.CORAL_FG, UiTheme.CORAL_BG, UiTheme.CORAL_STROKE);
            case "queued":
                return UiTheme.pillBadge(this, "Queued", UiTheme.AMBER_FG, UiTheme.AMBER_BG, UiTheme.AMBER_STROKE);
            case "local_only":
                return UiTheme.pillBadge(this, "Local only", UiTheme.TEXT_SECONDARY, UiTheme.BG_ELEVATED, UiTheme.STROKE_SUBTLE);
            default:
                return UiTheme.pillBadge(this, "Server received", UiTheme.TEXT_SECONDARY, UiTheme.BG_ELEVATED, UiTheme.STROKE_SUBTLE);
        }
    }

    // -------------------------------------------------------------------------
    // Recording Detail Screen (Playback + Full Transcript + Hermes Idea Cards)
    // -------------------------------------------------------------------------

    private void renderRecordingDetail(String recordingId) {
        InboxDb.RecordingItem item = InboxDb.get(this).getRecording(this, recordingId);
        if (item == null) {
            detailRecordingId = null;
            refreshChromeAndContent();
            return;
        }

        // Back bar
        LinearLayout backRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        TextView backBtn = UiTheme.actionChip(this, "← Back", false, v -> {
            releasePlayer();
            detailRecordingId = null;
            refreshChromeAndContent();
        });
        backRow.addView(backBtn);
        backRow.addView(UiTheme.spacer(this, 10, 1));

        TextView srcBadge = UiTheme.pillBadge(
                this,
                "watch".equals(item.source) ? "⌚ Watch capture" : "📱 Phone capture",
                UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0);
        backRow.addView(srcBadge);
        backRow.addView(UiTheme.flexSpacer(this));
        backRow.addView(buildStageBadge(item));
        contentContainer.addView(backRow);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // Title & date
        TextView heading = new TextView(this);
        heading.setText(item.displayTitle());
        heading.setTextSize(20f);
        heading.setTypeface(UiTheme.SANS_MEDIUM);
        heading.setTextColor(UiTheme.TEXT_PRIMARY);
        heading.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        contentContainer.addView(heading);
        contentContainer.addView(UiTheme.spacer(this, 1, 4));

        TextView subTime = new TextView(this);
        subTime.setText(UiTheme.formatTimestamp(this, item.capturedAtMs));
        subTime.setTextSize(13f);
        subTime.setTextColor(UiTheme.TEXT_SECONDARY);
        contentContainer.addView(subTime);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 1. Audio Player Card
        LinearLayout playerCard = UiTheme.col(this);
        playerCard.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 16f, UiTheme.STROKE_SUBTLE, 1f));
        playerCard.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));

        LinearLayout pControls = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        boolean isThisPlaying = recordingId.equals(playingRecordingId) && player != null && playerPrepared && player.isPlaying();
        detailPlayBtn = UiTheme.actionChip(this, isThisPlaying ? "❚❚  Pause" : "▶  Play audio", true, v -> togglePlayback(item));
        pControls.addView(detailPlayBtn);
        pControls.addView(UiTheme.spacer(this, 8, 1));

        pControls.addView(UiTheme.actionChip(this, "-10s", false, v -> seekRelative(-10_000)));
        pControls.addView(UiTheme.spacer(this, 6, 1));
        pControls.addView(UiTheme.actionChip(this, "+10s", false, v -> seekRelative(10_000)));
        pControls.addView(UiTheme.flexSpacer(this));

        detailTimeLabel = new TextView(this);
        detailTimeLabel.setTypeface(UiTheme.MONO);
        detailTimeLabel.setTextSize(12.5f);
        detailTimeLabel.setTextColor(UiTheme.TEXT_SECONDARY);
        detailTimeLabel.setText("0:00 / " + UiTheme.formatDuration(item.durationMs));
        pControls.addView(detailTimeLabel);
        playerCard.addView(pControls);

        detailSeekBar = new SeekBar(this);
        detailSeekBar.setMax(1000);
        detailSeekBar.getProgressDrawable().setColorFilter(UiTheme.MINT, PorterDuff.Mode.SRC_IN);
        detailSeekBar.getThumb().setColorFilter(UiTheme.MINT, PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(-1, -2);
        sblp.topMargin = UiTheme.dp(this, 10);
        detailSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && player != null && playerPrepared) {
                    int dur = player.getDuration();
                    if (dur > 0 && detailTimeLabel != null) {
                        long pos = (dur * (long) progress) / 1000L;
                        detailTimeLabel.setText(UiTheme.formatDuration(pos) + " / " + UiTheme.formatDuration(dur));
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { userSeeking = true; }
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userSeeking = false;
                if (player != null && playerPrepared) {
                    int dur = player.getDuration();
                    if (dur > 0) {
                        player.seekTo((int) ((dur * (long) seekBar.getProgress()) / 1000L));
                    }
                }
            }
        });
        playerCard.addView(detailSeekBar, sblp);

        TextView audioInfo = new TextView(this);
        audioInfo.setTextSize(11.5f);
        audioInfo.setTextColor(UiTheme.TEXT_MUTED);
        File localFile = LocalArchive.findLocalAudio(this, item.id);
        if (localFile != null) {
            audioInfo.setText("Stored on phone · AAC/M4A · " + UiTheme.formatBytes(localFile.length()));
        } else {
            audioInfo.setText("Stored on private server · Downloads over HTTPS when played");
        }
        playerCard.addView(audioInfo);
        contentContainer.addView(playerCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 2. Transcript Section
        LinearLayout trCard = UiTheme.col(this);
        trCard.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 16f, UiTheme.STROKE_SUBTLE, 1f));
        trCard.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));

        LinearLayout trHeader = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        TextView trLabel = new TextView(this);
        trLabel.setText("TRANSCRIPT");
        trLabel.setTextSize(11.5f);
        trLabel.setTypeface(UiTheme.SANS_MEDIUM);
        trLabel.setLetterSpacing(0.08f);
        trLabel.setTextColor(UiTheme.TEXT_MUTED);
        trHeader.addView(trLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!item.transcriptLang.isEmpty()) {
            trHeader.addView(UiTheme.pillBadge(
                    this,
                    item.transcriptLang.toUpperCase(Locale.ROOT),
                    UiTheme.MINT_BRIGHT, UiTheme.BG_ELEVATED, UiTheme.STROKE_SUBTLE));
        }
        trCard.addView(trHeader);
        trCard.addView(UiTheme.spacer(this, 1, 10));

        TextView trBody = new TextView(this);
        trBody.setTextSize(15f);
        trBody.setLineSpacing(0f, 1.35f);
        trBody.setTextIsSelectable(true);
        trBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        if (!item.transcriptText.trim().isEmpty()) {
            trBody.setText(item.transcriptText.trim());
            trBody.setTextColor(UiTheme.TEXT_PRIMARY);
        } else if ("failed".equals(item.syncStage) || "needs_review".equals(item.syncStage)) {
            trBody.setText("No ready transcript (" + item.syncStage.replace('_', ' ') + "). You can re-queue this audio for Whisper transcription.");
            trBody.setTextColor(UiTheme.AMBER_FG);
        } else if ("local_only".equals(item.syncStage) || "queued".equals(item.syncStage)) {
            trBody.setText("Transcript will appear once this recording is uploaded to your private server and processed by local faster-whisper.");
            trBody.setTextColor(UiTheme.TEXT_MUTED);
        } else {
            trBody.setText("Server received audio. Waiting for next faster-whisper worker tick.");
            trBody.setTextColor(UiTheme.TEXT_MUTED);
        }
        trCard.addView(trBody);
        trCard.addView(UiTheme.spacer(this, 1, 12));

        LinearLayout trActions = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        if (!item.transcriptText.trim().isEmpty()) {
            trActions.addView(UiTheme.actionChip(this, "Copy", false, v -> copyText("Transcript", item.transcriptText.trim())));
            trActions.addView(UiTheme.spacer(this, 8, 1));
            trActions.addView(UiTheme.actionChip(this, "Share text", false, v -> sharePlainText(item.displayTitle(), item.transcriptText.trim())));
            trActions.addView(UiTheme.spacer(this, 8, 1));
        }
        if (Vault.hasConfig(this) && ("failed".equals(item.syncStage) || "needs_review".equals(item.syncStage))) {
            trActions.addView(UiTheme.actionChip(this, "Retry Whisper", true, v -> runAsyncAction("Re-queued for transcription", () -> {
                ServerApi.retryTranscript(this, item.id);
            })));
        } else if (Vault.hasConfig(this)) {
            trActions.addView(UiTheme.actionChip(this, "Refresh", false, v -> triggerBackgroundSync(true)));
        }
        trCard.addView(trActions);
        contentContainer.addView(trCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 16));

        // 3. Hermes Idea Cards Section
        TextView cardsTitle = new TextView(this);
        cardsTitle.setText("HERMES IDEA CARDS (" + item.cards.size() + ")");
        cardsTitle.setTextSize(12f);
        cardsTitle.setTypeface(UiTheme.SANS_MEDIUM);
        cardsTitle.setLetterSpacing(0.08f);
        cardsTitle.setTextColor(UiTheme.TEXT_MUTED);
        contentContainer.addView(cardsTitle);
        contentContainer.addView(UiTheme.spacer(this, 1, 8));

        if (item.cards.isEmpty()) {
            LinearLayout emptyCards = UiTheme.col(this);
            emptyCards.setBackground(UiTheme.box(this, UiTheme.BG_ELEVATED, 14f, UiTheme.STROKE_SUBTLE, 1f));
            emptyCards.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 13), UiTheme.dp(this, 14), UiTheme.dp(this, 13));
            TextView msg = new TextView(this);
            msg.setText("No idea cards yet. Once faster-whisper produces a ready transcript, Hermes splits distinct thoughts into research plans or clarification cards.");
            msg.setTextSize(13f);
            msg.setTextColor(UiTheme.TEXT_SECONDARY);
            emptyCards.addView(msg);
            contentContainer.addView(emptyCards);
        } else {
            for (InboxDb.CardItem ci : item.cards) {
                contentContainer.addView(buildHermesCardView(ci, false));
                contentContainer.addView(UiTheme.spacer(this, 1, 10));
            }
        }

        // 4. Storage & Record Diagnostics Card
        contentContainer.addView(UiTheme.spacer(this, 1, 8));
        LinearLayout metaCard = UiTheme.col(this);
        metaCard.setBackground(UiTheme.box(this, UiTheme.BG_ELEVATED, 14f, UiTheme.STROKE_SUBTLE, 1f));
        metaCard.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 12), UiTheme.dp(this, 14), UiTheme.dp(this, 12));

        TextView idTv = new TextView(this);
        idTv.setText("Capture ID · " + item.id);
        idTv.setTextSize(11.5f);
        idTv.setTypeface(UiTheme.MONO);
        idTv.setTextColor(UiTheme.TEXT_MUTED);
        idTv.setOnClickListener(v -> copyText("Capture UUID", item.id));
        metaCard.addView(idTv);

        boolean onServer = !"local_only".equals(item.syncStage) && !"queued".equals(item.syncStage);
        if (localFile != null) {
            metaCard.addView(UiTheme.spacer(this, 1, 10));
            if (onServer) {
                metaCard.addView(UiTheme.actionChip(this, "Remove cached audio from phone", false, v -> {
                    releasePlayer();
                    if (localFile.delete()) {
                        Toast.makeText(this, "Removed phone audio copy (server copy & transcript kept)", Toast.LENGTH_SHORT).show();
                        refreshCurrentContent();
                    }
                }));
            } else {
                metaCard.addView(UiTheme.actionChip(this, "Delete unuploaded local recording", false, v -> {
                    new AlertDialog.Builder(this)
                            .setTitle("Delete local recording?")
                            .setMessage("This recording has not been uploaded to the server yet and cannot be recovered.")
                            .setPositiveButton("Delete", (d, w) -> {
                                releasePlayer();
                                InboxDb.get(this).deleteLocalRecordCompletely(this, item.id);
                                detailRecordingId = null;
                                refreshChromeAndContent();
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                }));
            }
        }
        contentContainer.addView(metaCard);
        updatePlaybackUi();
    }

    // -------------------------------------------------------------------------
    // Hermes Idea Cards Tab & Shared Card Renderer
    // -------------------------------------------------------------------------

    private void renderCardsList() {
        List<InboxDb.CardItem> cards = InboxDb.get(this).listCards(this, searchQuery, cardFilter);
        if (cards.isEmpty()) {
            contentContainer.addView(buildEmptyState(
                    "No idea cards here",
                    "Hermes splits each transcribed voice note into distinct thought cards—proposing concrete research plans or asking one focused clarification question."));
            return;
        }
        for (InboxDb.CardItem ci : cards) {
            contentContainer.addView(buildHermesCardView(ci, true));
            contentContainer.addView(UiTheme.spacer(this, 1, 10));
        }
    }

    private View buildHermesCardView(InboxDb.CardItem ci, boolean showSourceJump) {
        LinearLayout box = UiTheme.col(this);
        boolean needsQ = ci.needsAnswer();
        box.setBackground(UiTheme.box(
                this,
                UiTheme.BG_CARD,
                16f,
                needsQ ? UiTheme.AMBER_STROKE : UiTheme.STROKE_SUBTLE,
                1f));
        box.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));

        // Badges row
        LinearLayout badges = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        if ("research".equals(ci.mode)) {
            badges.addView(UiTheme.pillBadge(this, "RESEARCH", UiTheme.MINT, UiTheme.MINT_DIM_BG, UiTheme.STROKE_STRONG));
        } else {
            badges.addView(UiTheme.pillBadge(this, "INVESTIGATE", UiTheme.BLUE_FG, UiTheme.BLUE_BG, 0));
        }
        if (needsQ) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "NEEDS CLARIFICATION", UiTheme.AMBER_FG, UiTheme.AMBER_BG, UiTheme.AMBER_STROKE));
        } else if ("revisit".equals(ci.state)) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "ANSWER QUEUED", UiTheme.AMBER_FG, UiTheme.AMBER_BG, 0));
        } else if ("archived".equals(ci.state)) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "ARCHIVED", UiTheme.TEXT_MUTED, UiTheme.BG_ELEVATED, 0));
        }
        if (ci.shared) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "SHARED", UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0));
        }
        box.addView(badges);
        box.addView(UiTheme.spacer(this, 1, 9));

        // Card Title
        TextView title = new TextView(this);
        title.setText(ci.title);
        title.setTextSize(17f);
        title.setTypeface(UiTheme.SANS_MEDIUM);
        title.setTextColor(UiTheme.TEXT_PRIMARY);
        title.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        box.addView(title);

        // Grounding Quote from Transcript
        if (!ci.quote.isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 8));
            LinearLayout quoteBox = UiTheme.row(this, Gravity.TOP);
            quoteBox.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 10f, 0, 0));
            quoteBox.setPadding(UiTheme.dp(this, 10), UiTheme.dp(this, 8), UiTheme.dp(this, 10), UiTheme.dp(this, 8));
            View bar = new View(this);
            bar.setBackground(UiTheme.box(this, UiTheme.STROKE_STRONG, 2f, 0, 0));
            quoteBox.addView(bar, new LinearLayout.LayoutParams(UiTheme.dp(this, 3), -1));
            quoteBox.addView(UiTheme.spacer(this, 9, 1));

            TextView qText = new TextView(this);
            qText.setText("“" + ci.quote + "”");
            qText.setTextSize(13f);
            qText.setTextColor(UiTheme.TEXT_SECONDARY);
            qText.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            quoteBox.addView(qText, new LinearLayout.LayoutParams(0, -2, 1f));
            box.addView(quoteBox);
        }

        // Clarification question callout
        if (!ci.question.trim().isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 10));
            LinearLayout qCallout = UiTheme.col(this);
            qCallout.setBackground(UiTheme.box(this, UiTheme.AMBER_BG, 12f, UiTheme.AMBER_STROKE, 1f));
            qCallout.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 10), UiTheme.dp(this, 12), UiTheme.dp(this, 10));

            TextView qHead = new TextView(this);
            qHead.setText("Clarification needed");
            qHead.setTextSize(11.5f);
            qHead.setTypeface(UiTheme.SANS_MEDIUM);
            qHead.setTextColor(UiTheme.AMBER_FG);
            qCallout.addView(qHead);
            qCallout.addView(UiTheme.spacer(this, 1, 3));

            TextView qBody = new TextView(this);
            qBody.setText(ci.question.trim());
            qBody.setTextSize(14f);
            qBody.setTextColor(UiTheme.TEXT_PRIMARY);
            qBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            qCallout.addView(qBody);
            box.addView(qCallout);
        }

        // Finding
        if (!ci.finding.trim().isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 10));
            TextView fLabel = new TextView(this);
            fLabel.setText("Assessment");
            fLabel.setTextSize(11.5f);
            fLabel.setTypeface(UiTheme.SANS_MEDIUM);
            fLabel.setTextColor(UiTheme.TEXT_MUTED);
            box.addView(fLabel);
            box.addView(UiTheme.spacer(this, 1, 3));

            TextView fBody = new TextView(this);
            fBody.setText(ci.finding.trim());
            fBody.setTextSize(14f);
            fBody.setLineSpacing(0f, 1.28f);
            fBody.setTextColor(UiTheme.TEXT_PRIMARY);
            fBody.setTextIsSelectable(true);
            fBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            box.addView(fBody);
        }

        // Proposed Research Plan
        if (!ci.plan.trim().isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 10));
            TextView pLabel = new TextView(this);
            pLabel.setText("Proposed research plan");
            pLabel.setTextSize(11.5f);
            pLabel.setTypeface(UiTheme.SANS_MEDIUM);
            pLabel.setTextColor(UiTheme.MINT);
            box.addView(pLabel);
            box.addView(UiTheme.spacer(this, 1, 3));

            TextView pBody = new TextView(this);
            pBody.setText(ci.plan.trim());
            pBody.setTextSize(14f);
            pBody.setLineSpacing(0f, 1.28f);
            pBody.setTextColor(UiTheme.TEXT_PRIMARY);
            pBody.setTextIsSelectable(true);
            pBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            box.addView(pBody);
        }

        // Action row
        box.addView(UiTheme.spacer(this, 1, 12));
        HorizontalScrollView actScroll = new HorizontalScrollView(this);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = UiTheme.row(this, Gravity.CENTER_VERTICAL);

        if ("open".equals(ci.state) && !ci.question.trim().isEmpty() && Vault.hasConfig(this)) {
            actions.addView(UiTheme.actionChip(this, "Answer question", true, v -> promptCardAnswer(ci)));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        if ("open".equals(ci.state) && Vault.hasConfig(this)) {
            String shareLbl = ci.shared ? "Unshare briefing" : "Share to briefing";
            actions.addView(UiTheme.actionChip(this, shareLbl, false, v -> {
                String act = ci.shared ? "unshare" : "share";
                runAsyncAction(ci.shared ? "Removed from briefing" : "Shared to Paperband briefing", () -> {
                    ServerApi.cardAction(this, ci.id, ci.captureId, act, null);
                });
            }));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        if (Vault.hasConfig(this)) {
            boolean isArch = "archived".equals(ci.state);
            actions.addView(UiTheme.actionChip(this, isArch ? "Restore" : "Archive", false, v -> {
                String act = isArch ? "reopen" : "archive";
                runAsyncAction(isArch ? "Card restored" : "Card archived", () -> {
                    ServerApi.cardAction(this, ci.id, ci.captureId, act, null);
                });
            }));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        if (showSourceJump) {
            actions.addView(UiTheme.actionChip(this, "Source recording →", false, v -> {
                detailRecordingId = ci.captureId;
                contentScroll.scrollTo(0, 0);
                refreshChromeAndContent();
            }));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        actions.addView(UiTheme.actionChip(this, "Copy", false, v -> {
            StringBuilder sb = new StringBuilder(ci.title);
            if (!ci.quote.isEmpty()) sb.append("\nQuote: \"").append(ci.quote).append("\"");
            if (!ci.question.isEmpty()) sb.append("\nQuestion: ").append(ci.question);
            if (!ci.finding.isEmpty()) sb.append("\nAssessment: ").append(ci.finding);
            if (!ci.plan.isEmpty()) sb.append("\nPlan:\n").append(ci.plan);
            copyText("Idea card", sb.toString());
        }));

        actScroll.addView(actions);
        box.addView(actScroll);
        return box;
    }

    private void promptCardAnswer(InboxDb.CardItem ci) {
        LinearLayout wrap = UiTheme.col(this);
        int p = UiTheme.dp(this, 18);
        wrap.setPadding(p, UiTheme.dp(this, 10), p, 0);

        EditText input = new EditText(this);
        input.setHint("Write your clarification…");
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        wrap.addView(input);

        new AlertDialog.Builder(this)
                .setTitle(ci.title)
                .setMessage(ci.question)
                .setView(wrap)
                .setPositiveButton("Send answer", (d, w) -> {
                    String ans = input.getText().toString().trim();
                    if (ans.isEmpty()) {
                        Toast.makeText(this, "Answer cannot be empty", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    runAsyncAction("Clarification saved for next Hermes run", () -> {
                        ServerApi.cardAction(this, ci.id, ci.captureId, "answer", ans);
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // -------------------------------------------------------------------------
    // Settings Tab
    // -------------------------------------------------------------------------

    private void renderSettings() {
        boolean configured = Vault.hasConfig(this);
        String currentUrl = Vault.baseUrl(this);
        InboxDb.Stats stats = InboxDb.get(this).getStats(this);

        // 1. Server & Sync Section
        LinearLayout serverCard = buildSettingsSection(
                "SERVER & SYNC",
                configured ? "Encrypted credentials stored in Android Keystore" : "Local-only mode (no server configured)");

        EditText urlInput = buildStyledInput("HTTPS base URL (e.g. https://ideas.example.com)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (!currentUrl.isEmpty()) urlInput.setText(currentUrl);
        serverCard.addView(urlInput);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        EditText tokenInput = buildStyledInput(
                configured ? "Bearer token (leave blank to keep current)" : "Upload / sync token (32+ chars)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenInput.setSaveEnabled(false);
        tokenInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        serverCard.addView(tokenInput);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        TextView diagResult = new TextView(this);
        diagResult.setTextSize(12.5f);
        diagResult.setVisibility(View.GONE);
        serverCard.addView(diagResult);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        LinearLayout srvBtns = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        srvBtns.addView(UiTheme.actionChip(this, "Save & sync", true, v -> {
            String u = urlInput.getText().toString().trim();
            String t = tokenInput.getText().toString().trim();
            try {
                if (configured && t.isEmpty()) {
                    Vault.updateBaseUrlKeepingToken(this, u);
                } else {
                    Vault.save(this, u, t);
                }
                tokenInput.setText("");
                Vault.setSyncEnabled(this, true);
                Delivery.schedule(this);
                Toast.makeText(this, "Server credentials saved", Toast.LENGTH_SHORT).show();
                refreshChromeAndContent();
                triggerBackgroundSync(true);
            } catch (Exception ex) {
                Toast.makeText(this, "Check HTTPS URL and 32+ char token", Toast.LENGTH_LONG).show();
            }
        }));
        srvBtns.addView(UiTheme.spacer(this, 8, 1));
        srvBtns.addView(UiTheme.actionChip(this, "Test connection", false, v -> {
            String u = urlInput.getText().toString().trim();
            String t = tokenInput.getText().toString().trim();
            diagResult.setVisibility(View.VISIBLE);
            diagResult.setTextColor(UiTheme.TEXT_SECONDARY);
            diagResult.setText("Testing HTTPS endpoint…");
            bg.execute(() -> {
                ServerApi.StatusReport rep = ServerApi.testConnection(this, u, t);
                ui.post(() -> {
                    diagResult.setTextColor(rep.ok ? UiTheme.MINT : UiTheme.CORAL_FG);
                    diagResult.setText(rep.message);
                });
            });
        }));
        serverCard.addView(srvBtns);

        serverCard.addView(UiTheme.spacer(this, 1, 12));
        serverCard.addView(buildSwitchRow(
                "Automatic background sync",
                "Upload queued notes and fetch Whisper transcripts automatically",
                Vault.syncEnabled(this),
                checked -> {
                    Vault.setSyncEnabled(this, checked);
                    if (checked) {
                        Delivery.schedule(this);
                        triggerBackgroundSync(false);
                    }
                    updateHeaderStatus();
                }));

        if (configured) {
            serverCard.addView(UiTheme.spacer(this, 1, 10));
            serverCard.addView(UiTheme.actionChip(this, "Disconnect & clear Keystore token", false, v -> {
                new AlertDialog.Builder(this)
                        .setTitle("Clear server credentials?")
                        .setMessage("Future recordings will stay local on your phone until a server is configured again. Local recordings and synced transcripts remain on this phone.")
                        .setPositiveButton("Disconnect", (d, w) -> {
                            Vault.clearCredentials(this);
                            refreshChromeAndContent();
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }));
        }
        contentContainer.addView(serverCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 2. Recording & Controls Section
        LinearLayout recCard = buildSettingsSection(
                "RECORDING & CONTROLS",
                "Customize capture behavior, audio bitrate, and haptics");

        recCard.addView(buildSwitchRow(
                "Auto-record on phone app launch",
                "Off by default so you can browse transcripts calmly. The phone Home Screen Widget always records in one tap.",
                Vault.autoRecordOnLaunch(this, false),
                checked -> Vault.setAutoRecordOnLaunch(this, checked)));
        recCard.addView(UiTheme.spacer(this, 1, 10));

        recCard.addView(buildSwitchRow(
                "Haptic vibration cues",
                "Vibrate briefly when mic starts (45 ms) and when saved locally (100 ms)",
                Vault.hapticsEnabled(this),
                checked -> Vault.setHapticsEnabled(this, checked)));
        recCard.addView(UiTheme.spacer(this, 1, 12));

        recCard.addView(buildOptionLabel("Audio encoding quality"));
        int curBitrate = Vault.audioBitrate(this);
        LinearLayout brRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        brRow.addView(buildSegmentChoice("Standard · 64 kbps", curBitrate == 64000, () -> {
            Vault.setAudioBitrate(this, 64000);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        brRow.addView(UiTheme.spacer(this, 8, 1));
        brRow.addView(buildSegmentChoice("High · 128 kbps", curBitrate == 128000, () -> {
            Vault.setAudioBitrate(this, 128000);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        recCard.addView(brRow);
        recCard.addView(UiTheme.spacer(this, 1, 12));

        recCard.addView(buildOptionLabel("Maximum single note duration"));
        int curMax = Vault.maxDurationSec(this);
        LinearLayout durRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        durRow.addView(buildSegmentChoice("2 minutes", curMax == 120, () -> {
            Vault.setMaxDurationSec(this, 120);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        durRow.addView(UiTheme.spacer(this, 8, 1));
        durRow.addView(buildSegmentChoice("5 minutes (max)", curMax == 300, () -> {
            Vault.setMaxDurationSec(this, 300);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        recCard.addView(durRow);

        contentContainer.addView(recCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 3. Storage & Audio Retention Section
        String storageSummary = stats.pendingUploads + " pending upload · "
                + stats.archivedAudioCount + " cached audio files ("
                + UiTheme.formatBytes(stats.archivedAudioBytes) + ")";
        LinearLayout storeCard = buildSettingsSection("STORAGE & RETENTION", storageSummary);

        storeCard.addView(buildOptionLabel("Local audio copy after server upload"));
        int ret = Vault.retentionDays(this);
        LinearLayout retRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        retRow.addView(buildSegmentChoice("Keep forever", ret == -1, () -> {
            Vault.setRetentionDays(this, -1);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        retRow.addView(UiTheme.spacer(this, 6, 1));
        retRow.addView(buildSegmentChoice("30 days", ret == 30, () -> {
            Vault.setRetentionDays(this, 30);
            LocalArchive.pruneExpired(this);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        retRow.addView(UiTheme.spacer(this, 6, 1));
        retRow.addView(buildSegmentChoice("Server only", ret == 0, () -> {
            Vault.setRetentionDays(this, 0);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        storeCard.addView(retRow);

        if (stats.archivedAudioCount > 0) {
            storeCard.addView(UiTheme.spacer(this, 1, 12));
            storeCard.addView(UiTheme.actionChip(
                    this,
                    "Clear " + stats.archivedAudioCount + " uploaded audio cache files",
                    false,
                    v -> new AlertDialog.Builder(this)
                            .setTitle("Clear local audio cache?")
                            .setMessage("Only already-uploaded M4A files in local cache will be removed. Pending uploads, transcripts, and server backups are preserved.")
                            .setPositiveButton("Clear cache", (d, w) -> {
                                releasePlayer();
                                int n = LocalArchive.clearAllArchived(this);
                                Toast.makeText(this, "Cleared " + n + " cached audio files", Toast.LENGTH_SHORT).show();
                                refreshCurrentContent();
                            })
                            .setNegativeButton("Cancel", null)
                            .show()));
        }
        contentContainer.addView(storeCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 4. Galaxy Watch 8 Classic Companion Card
        long lastWatch = Vault.prefs(this).getLong("last_watch_relay_ms", 0L);
        String watchSub = lastWatch > 0
                ? "Last watch note relayed " + UiTheme.formatRelativeAgo(lastWatch)
                : "No watch notes relayed to this phone yet";
        LinearLayout watchCard = buildSettingsSection("GALAXY WATCH 8 CLASSIC", watchSub);

        TextView tip = new TextView(this);
        tip.setText("• Watch Tile (Widget): Swipe left from your watch face → Add tile → Idea Inbox for a large one-tap Record widget.\n"
                + "• Watch Face Complication: Long-press your watch face → Customize → assign a complication slot to Idea Inbox.\n"
                + "• Watch Sync: Open Idea Inbox on the watch once → Setup → Enable phone relay.");
        tip.setTextSize(13f);
        tip.setLineSpacing(0f, 1.3f);
        tip.setTextColor(UiTheme.TEXT_SECONDARY);
        watchCard.addView(tip);
        contentContainer.addView(watchCard);
    }

    private LinearLayout buildSettingsSection(String heading, String subtitle) {
        LinearLayout card = UiTheme.col(this);
        card.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 16f, UiTheme.STROKE_SUBTLE, 1f));
        card.setPadding(UiTheme.dp(this, 16), UiTheme.dp(this, 15), UiTheme.dp(this, 16), UiTheme.dp(this, 15));

        TextView h = new TextView(this);
        h.setText(heading);
        h.setTextSize(11.5f);
        h.setTypeface(UiTheme.SANS_MEDIUM);
        h.setLetterSpacing(0.08f);
        h.setTextColor(UiTheme.MINT);
        card.addView(h);

        if (subtitle != null && !subtitle.isEmpty()) {
            card.addView(UiTheme.spacer(this, 1, 3));
            TextView sub = new TextView(this);
            sub.setText(subtitle);
            sub.setTextSize(12.5f);
            sub.setTextColor(UiTheme.TEXT_SECONDARY);
            card.addView(sub);
        }
        card.addView(UiTheme.spacer(this, 1, 12));
        return card;
    }

    private EditText buildStyledInput(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(UiTheme.TEXT_MUTED);
        et.setTextColor(UiTheme.TEXT_PRIMARY);
        et.setTextSize(14f);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 11f, UiTheme.STROKE_SUBTLE, 1f));
        et.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 11), UiTheme.dp(this, 12), UiTheme.dp(this, 11));
        return et;
    }

    interface BoolHandler {
        void onChanged(boolean checked);
    }

    private View buildSwitchRow(String title, String subtitle, boolean initial, BoolHandler handler) {
        LinearLayout row = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        LinearLayout textCol = UiTheme.col(this);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14.5f);
        t.setTypeface(UiTheme.SANS_MEDIUM);
        t.setTextColor(UiTheme.TEXT_PRIMARY);
        textCol.addView(t);

        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextSize(12f);
        sub.setTextColor(UiTheme.TEXT_SECONDARY);
        textCol.addView(sub);

        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(UiTheme.spacer(this, 10, 1));

        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((btn, isChecked) -> handler.onChanged(isChecked));
        row.addView(sw);
        return row;
    }

    private TextView buildOptionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTypeface(UiTheme.SANS_MEDIUM);
        tv.setTextColor(UiTheme.TEXT_SECONDARY);
        tv.setPadding(0, 0, 0, UiTheme.dp(this, 6));
        return tv;
    }

    private TextView buildSegmentChoice(String label, boolean selected, Runnable onSelect) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(UiTheme.SANS_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(selected ? UiTheme.ON_MINT : UiTheme.TEXT_SECONDARY);
        tv.setBackground(UiTheme.rippleBox(
                this,
                selected ? UiTheme.MINT : UiTheme.BG_INPUT,
                10f,
                selected ? 0 : UiTheme.STROKE_SUBTLE,
                selected ? 0f : 1f,
                0x3398E6CE));
        tv.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 9), UiTheme.dp(this, 8), UiTheme.dp(this, 9));
        tv.setOnClickListener(v -> {
            if (!selected) onSelect.run();
        });
        return tv;
    }

    private View buildEmptyState(String title, String body) {
        LinearLayout card = UiTheme.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f));
        card.setPadding(UiTheme.dp(this, 24), UiTheme.dp(this, 30), UiTheme.dp(this, 24), UiTheme.dp(this, 30));

        TextView h = new TextView(this);
        h.setText(title);
        h.setTextSize(17f);
        h.setTypeface(UiTheme.SANS_MEDIUM);
        h.setTextColor(UiTheme.TEXT_PRIMARY);
        h.setGravity(Gravity.CENTER);
        card.addView(h);
        card.addView(UiTheme.spacer(this, 1, 8));

        TextView b = new TextView(this);
        b.setText(body);
        b.setTextSize(13.5f);
        b.setLineSpacing(0f, 1.3f);
        b.setTextColor(UiTheme.TEXT_SECONDARY);
        b.setGravity(Gravity.CENTER);
        card.addView(b);
        return card;
    }

    // -------------------------------------------------------------------------
    // Playback, Recording, Sync & Utility Actions
    // -------------------------------------------------------------------------

    private void togglePlayback(InboxDb.RecordingItem item) {
        if (Recorder.active) {
            Toast.makeText(this, "Finish current recording before playing audio", Toast.LENGTH_SHORT).show();
            return;
        }
        if (item.id.equals(playingRecordingId) && player != null && playerPrepared) {
            if (player.isPlaying()) {
                player.pause();
            } else {
                player.start();
            }
            updatePlaybackUi();
            return;
        }

        releasePlayer();
        if (detailPlayBtn != null) detailPlayBtn.setText("Loading…");
        bg.execute(() -> {
            try {
                File audioFile = ServerApi.ensureAudioFile(this, item);
                ui.post(() -> startPlayerWithFile(item.id, audioFile));
            } catch (Exception ex) {
                ui.post(() -> {
                    if (detailPlayBtn != null) detailPlayBtn.setText("▶  Play audio");
                    Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void startPlayerWithFile(String recId, File audioFile) {
        if (isFinishing() || isDestroyed() || !recId.equals(detailRecordingId)) return;
        releasePlayer();
        try {
            player = new MediaPlayer();
            playingRecordingId = recId;
            player.setDataSource(audioFile.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                playerPrepared = true;
                int dur = mp.getDuration();
                if (dur > 0) InboxDb.get(this).updateDuration(recId, dur);
                mp.start();
                updatePlaybackUi();
            });
            player.setOnCompletionListener(mp -> {
                mp.seekTo(0);
                updatePlaybackUi();
            });
            player.prepareAsync();
        } catch (Exception ex) {
            releasePlayer();
            Toast.makeText(this, "Unable to play audio", Toast.LENGTH_SHORT).show();
        }
    }

    private void seekRelative(int deltaMs) {
        if (player != null && playerPrepared) {
            int dur = player.getDuration();
            int next = Math.max(0, Math.min(dur, player.getCurrentPosition() + deltaMs));
            player.seekTo(next);
            updatePlaybackUi();
        }
    }

    private void updatePlaybackUi() {
        if (detailRecordingId == null || detailPlayBtn == null || detailSeekBar == null || detailTimeLabel == null) {
            return;
        }
        if (detailRecordingId.equals(playingRecordingId) && player != null && playerPrepared) {
            boolean playing = player.isPlaying();
            detailPlayBtn.setText(playing ? "❚❚  Pause" : "▶  Play audio");
            int dur = Math.max(1, player.getDuration());
            int pos = player.getCurrentPosition();
            if (!userSeeking) {
                detailSeekBar.setProgress((int) ((pos * 1000L) / dur));
                detailTimeLabel.setText(UiTheme.formatDuration(pos) + " / " + UiTheme.formatDuration(dur));
            }
        }
    }

    private void releasePlayer() {
        playerPrepared = false;
        playingRecordingId = null;
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        Recorder.status = "Starting…";
        startForegroundService(new Intent(this, Recorder.class).setAction("record"));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 1 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording();
        } else {
            Toast.makeText(this, "Microphone permission is required to record ideas", Toast.LENGTH_LONG).show();
        }
    }

    private void stopRecording(String action) {
        startService(new Intent(this, Recorder.class).setAction(action));
    }

    private void triggerBackgroundSync(boolean explicitUserTap) {
        if (syncing || !Vault.hasConfig(this)) return;
        if (!explicitUserTap && !Vault.syncEnabled(this)) return;
        syncing = true;
        updateHeaderStatus();
        bg.execute(() -> {
            try {
                String msg = ServerApi.syncAll(this);
                ui.post(() -> {
                    syncing = false;
                    updateHeaderStatus();
                    if (activeTab != TAB_SETTINGS) refreshCurrentContent();
                    if (explicitUserTap) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception ex) {
                ui.post(() -> {
                    syncing = false;
                    updateHeaderStatus();
                    if (explicitUserTap) {
                        Toast.makeText(this, "Sync failed: " + ex.getMessage(), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    interface ThrowingTask {
        void run() throws Exception;
    }

    private void runAsyncAction(String successToast, ThrowingTask task) {
        bg.execute(() -> {
            try {
                task.run();
                ui.post(() -> {
                    Toast.makeText(this, successToast, Toast.LENGTH_SHORT).show();
                    refreshCurrentContent();
                });
            } catch (Exception ex) {
                ui.post(() -> Toast.makeText(this, "Error: " + ex.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void copyText(String label, String value) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, value));
            Toast.makeText(this, label + " copied", Toast.LENGTH_SHORT).show();
        }
    }

    private void sharePlainText(String subject, String body) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, subject);
        send.putExtra(Intent.EXTRA_TEXT, body);
        startActivity(Intent.createChooser(send, "Share transcript"));
    }
}
