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
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Capture extends Activity {
    static final String EXTRA_OPEN_RECORDING_ID = "open_recording_id";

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
    private boolean wasEnding = false;
    private Object backCallbackObj = null;
    private boolean backCallbackRegistered = false;

    // Pre-recording countdown state (prevents accidental instant mic start)
    private boolean countdownActive = false;
    private long countdownDeadlineMs = 0L;
    private long countdownTotalMs = 3000L;
    private TextView countdownLabelView;
    private View countdownFillBar;
    private int countdownTrackWidthPx = 0;

    // Stable root containers so search input never drops focus
    private LinearLayout rootShell;
    private TextView headerSubtitle;
    private LinearLayout syncPillBox;
    private ImageView syncPillIcon;
    private TextView syncPillText;
    private LinearLayout tabsRow;
    private LinearLayout searchAndFilterBox;
    private EditText searchInput;
    private ImageView clearSearchBtn;
    private LinearLayout filterChipsRow;
    private ScrollView contentScroll;
    private LinearLayout contentContainer;
    private LinearLayout bottomDock;

    // Live recorder dock references
    private TextView liveTimerView;
    private final View[] waveBars = new View[16];
    private final float[] waveLevels = new float[16];

    // Audio playback state
    private MediaPlayer player;
    private String playingRecordingId = null;
    private boolean playerPrepared = false;
    private boolean userSeeking = false;
    private LinearLayout detailPlayChip;
    private TextView detailTimeLabel;
    private SeekBar detailSeekBar;

    private final Runnable liveTicker = new Runnable() {
        @Override
        public void run() {
            if (countdownActive) {
                long remainingMs = countdownDeadlineMs - SystemClock.elapsedRealtime();
                if (remainingMs <= 0L) {
                    countdownActive = false;
                    rebuildBottomDock();
                    startMicrophoneImmediate();
                } else {
                    int secLeft = Math.max(1, (int) Math.ceil(remainingMs / 1000.0));
                    if (countdownLabelView != null) {
                        countdownLabelView.setText("Recording starts in " + secLeft + "s");
                    }
                    if (countdownFillBar != null) {
                        View parent = (View) countdownFillBar.getParent();
                        int maxW = parent != null ? parent.getWidth() : countdownTrackWidthPx;
                        if (maxW > 0) {
                            float frac = Math.max(0f, Math.min(1f, remainingMs / (float) countdownTotalMs));
                            ViewGroup.LayoutParams lp = countdownFillBar.getLayoutParams();
                            lp.width = Math.max(UiTheme.dp(Capture.this, 4), Math.round(maxW * frac));
                            countdownFillBar.setLayoutParams(lp);
                        }
                    }
                    ui.postDelayed(this, 45L);
                    return;
                }
            }

            boolean nowActive = Recorder.active;
            boolean nowEnding = nowActive && Recorder.endingCountdown;
            if (nowActive != wasRecorderActive || nowEnding != wasEnding) {
                wasRecorderActive = nowActive;
                wasEnding = nowEnding;
                rebuildBottomDock();
                if (!nowActive) {
                    refreshCurrentContent();
                    triggerBackgroundSync(false);
                }
            }
            if (nowEnding && countdownLabelView != null) {
                long remMs = Math.max(0L, Recorder.endingDeadlineMs - SystemClock.elapsedRealtime());
                int secLeft = Math.max(1, (int) Math.ceil(remMs / 1000.0));
                countdownLabelView.setText("Saving in " + secLeft + "s");
                if (countdownFillBar != null) {
                    View parent = (View) countdownFillBar.getParent();
                    int maxW = parent != null ? parent.getWidth() : countdownTrackWidthPx;
                    if (maxW > 0 && Recorder.endingTotalMs > 0) {
                        float frac = Math.max(0f, Math.min(1f, remMs / (float) Recorder.endingTotalMs));
                        ViewGroup.LayoutParams lp = countdownFillBar.getLayoutParams();
                        lp.width = Math.max(UiTheme.dp(Capture.this, 4), Math.round(maxW * frac));
                        countdownFillBar.setLayoutParams(lp);
                    }
                }
            } else if (nowActive && liveTimerView != null) {
                long elapsedMs = Recorder.elapsedRecordingMs();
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
            ui.postDelayed(this, nowEnding ? 45L : (Recorder.active ? 120L : 320L));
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
        String openId = intent.getStringExtra(EXTRA_OPEN_RECORDING_ID);
        if (openId != null && !openId.isEmpty()) {
            cancelCountdown(false);
            detailRecordingId = openId;
            activeTab = TAB_RECORDINGS;
            refreshChromeAndContent();
            return;
        }
        String action = intent.getAction();
        if (Vault.ACTION_RECORD.equals(action)) {
            detailRecordingId = null;
            activeTab = TAB_RECORDINGS;
            refreshChromeAndContent();
            if (!Recorder.active) requestRecordingWithTimer();
        } else if (coldStart && Intent.ACTION_MAIN.equals(action)
                && Vault.autoRecordOnLaunch(this, false) && !Recorder.active) {
            requestRecordingWithTimer();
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
        cancelCountdown(false);
        syncBackCallback(false);
        releasePlayer();
        bg.shutdownNow();
        super.onDestroy();
    }

    private boolean hasInternalBackState() {
        return countdownActive || detailRecordingId != null || !searchQuery.isEmpty() || activeTab != TAB_RECORDINGS;
    }

    private boolean handleInternalBack() {
        if (countdownActive) {
            cancelCountdown(true);
            return true;
        }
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
        iconBadge.setBackground(UiTheme.box(this, UiTheme.MINT_DIM_BG, 11f, UiTheme.STROKE_STRONG, 1f));
        ImageView iconImg = new ImageView(this);
        iconImg.setImageResource(R.drawable.ic_mic_tile);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                UiTheme.dp(this, 21), UiTheme.dp(this, 21), Gravity.CENTER);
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
        UiTheme.applyTabularNums(headerSubtitle);
        titleCol.addView(headerSubtitle);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(UiTheme.spacer(this, 8, 1));

        syncPillBox = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        syncPillBox.setPadding(UiTheme.dp(this, 11), UiTheme.dp(this, 7), UiTheme.dp(this, 12), UiTheme.dp(this, 7));
        syncPillBox.setClickable(true);
        syncPillBox.setFocusable(true);
        UiTheme.attachPressScale(syncPillBox);
        syncPillIcon = UiTheme.icon(this, R.drawable.ic_sync, 13.5f, UiTheme.MINT_BRIGHT);
        syncPillBox.addView(syncPillIcon);
        syncPillBox.addView(UiTheme.spacer(this, 5.5f, 1));
        syncPillText = new TextView(this);
        syncPillText.setTextSize(12f);
        syncPillText.setTypeface(UiTheme.SANS_MEDIUM);
        syncPillText.setSingleLine(true);
        UiTheme.applyTabularNums(syncPillText);
        syncPillBox.addView(syncPillText);
        syncPillBox.setOnClickListener(v -> {
            if (!Vault.hasConfig(this)) {
                cancelCountdown(false);
                detailRecordingId = null;
                activeTab = TAB_SETTINGS;
                refreshChromeAndContent();
            } else {
                triggerBackgroundSync(true);
            }
        });
        header.addView(syncPillBox, new LinearLayout.LayoutParams(-2, -2));
        rootShell.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // 2. Segmented Tabs Row (concentric: 14dp outer - 4dp pad = 10dp inner tab)
        tabsRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        tabsRow.setBackground(UiTheme.box(this, UiTheme.BG_ELEVATED, 14f, UiTheme.STROKE_SUBTLE, 1f));
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.setMargins(UiTheme.dp(this, 18), UiTheme.dp(this, 2), UiTheme.dp(this, 18), UiTheme.dp(this, 10));
        tabsRow.setPadding(UiTheme.dp(this, 4), UiTheme.dp(this, 4), UiTheme.dp(this, 4), UiTheme.dp(this, 4));
        rootShell.addView(tabsRow, tabsLp);

        // 3. Persistent Search + Filter Bar
        searchAndFilterBox = UiTheme.col(this);
        searchAndFilterBox.setPadding(UiTheme.dp(this, 18), 0, UiTheme.dp(this, 18), UiTheme.dp(this, 8));

        LinearLayout searchBar = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        searchBar.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 12f, UiTheme.STROKE_SUBTLE, 1f));
        searchBar.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 2), UiTheme.dp(this, 8), UiTheme.dp(this, 2));

        searchBar.addView(UiTheme.icon(this, R.drawable.ic_search, 16f, UiTheme.TEXT_MUTED));
        searchBar.addView(UiTheme.spacer(this, 8, 1));

        searchInput = new EditText(this);
        searchInput.setBackground(null);
        searchInput.setHint("Search transcripts, titles, plans…");
        searchInput.setHintTextColor(UiTheme.TEXT_MUTED);
        searchInput.setTextColor(UiTheme.TEXT_PRIMARY);
        searchInput.setTextSize(15f);
        searchInput.setSingleLine(true);
        searchInput.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        searchInput.setPadding(0, UiTheme.dp(this, 9), 0, UiTheme.dp(this, 9));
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

        clearSearchBtn = new ImageView(this);
        clearSearchBtn.setImageResource(R.drawable.ic_close);
        clearSearchBtn.setColorFilter(UiTheme.TEXT_SECONDARY, PorterDuff.Mode.SRC_IN);
        clearSearchBtn.setContentDescription("Clear search");
        int cp = UiTheme.dp(this, 7);
        clearSearchBtn.setPadding(cp, cp, cp, cp);
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(v -> searchInput.setText(""));
        searchBar.addView(clearSearchBtn, new LinearLayout.LayoutParams(UiTheme.dp(this, 30), UiTheme.dp(this, 30)));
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
        contentContainer.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 4), UiTheme.dp(this, 18), UiTheme.dp(this, 22));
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
        String sub = stats.totalRecordings == 1 ? "1 recording" : (stats.totalRecordings + " recordings");
        if (stats.clarificationsNeeded > 0) {
            sub += " · " + (stats.clarificationsNeeded == 1
                    ? "1 needs answer"
                    : (stats.clarificationsNeeded + " need answer"));
        } else if (stats.openCards > 0) {
            sub += " · " + (stats.openCards == 1 ? "1 open card" : (stats.openCards + " open cards"));
        }
        headerSubtitle.setText(sub);

        int fg;
        if (syncing) {
            fg = UiTheme.MINT;
            syncPillIcon.setVisibility(View.VISIBLE);
            syncPillText.setText("Syncing…");
            syncPillBox.setBackground(UiTheme.box(this, UiTheme.MINT_DIM_BG, 999f, UiTheme.STROKE_STRONG, 1f));
        } else if (!Vault.hasConfig(this)) {
            fg = UiTheme.AMBER_FG;
            syncPillIcon.setVisibility(View.GONE);
            syncPillText.setText("Set up sync");
            syncPillBox.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else if (!Vault.syncEnabled(this)) {
            fg = UiTheme.AMBER_FG;
            syncPillIcon.setVisibility(View.GONE);
            syncPillText.setText("Sync paused");
            syncPillBox.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else if (stats.pendingUploads > 0) {
            fg = UiTheme.AMBER_FG;
            syncPillIcon.setVisibility(View.VISIBLE);
            syncPillText.setText(stats.pendingUploads + " queued");
            syncPillBox.setBackground(UiTheme.rippleBox(this, UiTheme.AMBER_BG, 999f, UiTheme.AMBER_STROKE, 1f, 0x33FFFFFF));
        } else {
            fg = UiTheme.MINT_BRIGHT;
            syncPillIcon.setVisibility(View.VISIBLE);
            long last = Vault.prefs(this).getLong("last_sync_ms", 0L);
            syncPillText.setText(last > 0 ? UiTheme.formatRelativeAgo(last) : "Sync");
            syncPillBox.setBackground(UiTheme.rippleBox(this, UiTheme.BG_CARD, 999f, UiTheme.STROKE_SUBTLE, 1f, 0x3398E6CE));
        }
        syncPillText.setTextColor(fg);
        syncPillIcon.setColorFilter(fg, PorterDuff.Mode.SRC_IN);
    }

    private void rebuildTabs() {
        tabsRow.removeAllViews();
        InboxDb.Stats stats = InboxDb.get(this).getStats(this);
        String cardsLabel = stats.openCards > 0 ? "Idea cards (" + stats.openCards + ")" : "Idea cards";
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
            UiTheme.applyTabularNums(tab);
            tab.setTextColor(sel ? UiTheme.ON_MINT : UiTheme.TEXT_SECONDARY);
            tab.setBackground(sel
                    ? UiTheme.box(this, UiTheme.MINT, 10f, 0, 0)
                    : UiTheme.rippleBox(this, 0x00000000, 10f, 0, 0, 0x2298E6CE));
            tab.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 9), UiTheme.dp(this, 8), UiTheme.dp(this, 9));
            tab.setOnClickListener(v -> {
                if (activeTab != tabIdx) {
                    if (tabIdx == TAB_SETTINGS && countdownActive) {
                        cancelCountdown(true);
                    }
                    activeTab = tabIdx;
                    refreshChromeAndContent();
                }
            });
            tabsRow.addView(tab, new LinearLayout.LayoutParams(0, -2, 1f));
        }
    }

    private void rebuildFilterChips() {
        filterChipsRow.removeAllViews();
        Object[][] defs = activeTab == TAB_RECORDINGS
                ? new Object[][]{
                        {"all", "All", 0},
                        {"watch", "Watch", R.drawable.ic_watch},
                        {"phone", "Phone", R.drawable.ic_phone},
                        {"pending", "Queued", 0},
                        {"ready", "Transcribed", 0},
                        {"attention", "Needs attention", 0}
                }
                : new Object[][]{
                        {"open", "Open", 0},
                        {"clarify", "Needs answer", 0},
                        {"research", "Research plans", 0},
                        {"shared", "Shared", 0},
                        {"archived", "Archived", 0}
                };
        String current = activeTab == TAB_RECORDINGS ? recordingFilter : cardFilter;
        for (int i = 0; i < defs.length; i++) {
            final String key = (String) defs[i][0];
            String label = (String) defs[i][1];
            int iconRes = (Integer) defs[i][2];
            boolean sel = key.equals(current);
            int fg = sel ? UiTheme.ON_MINT : UiTheme.TEXT_SECONDARY;

            LinearLayout chip = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            chip.setBackground(UiTheme.rippleBox(
                    this,
                    sel ? UiTheme.MINT : UiTheme.BG_CARD,
                    999f,
                    sel ? 0 : UiTheme.STROKE_SUBTLE,
                    sel ? 0f : 1f,
                    0x3398E6CE));
            chip.setPadding(UiTheme.dp(this, iconRes != 0 ? 11 : 13), UiTheme.dp(this, 6.5f),
                    UiTheme.dp(this, 13), UiTheme.dp(this, 6.5f));
            UiTheme.attachPressScale(chip);
            if (iconRes != 0) {
                chip.addView(UiTheme.icon(this, iconRes, 13f, fg));
                chip.addView(UiTheme.spacer(this, 5, 1));
            }
            TextView tv = new TextView(this);
            tv.setText(label);
            tv.setTextSize(12.5f);
            tv.setTypeface(UiTheme.SANS_MEDIUM);
            tv.setTextColor(fg);
            tv.setSingleLine(true);
            chip.addView(tv);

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
        countdownLabelView = null;
        countdownFillBar = null;
        for (int i = 0; i < waveBars.length; i++) waveBars[i] = null;

        boolean live = Recorder.active;
        if (!live && !countdownActive && activeTab == TAB_SETTINGS && detailRecordingId == null) {
            bottomDock.setVisibility(View.GONE);
            return;
        }
        bottomDock.setVisibility(View.VISIBLE);

        View topHairline = new View(this);
        topHairline.setBackgroundColor(UiTheme.STROKE_SUBTLE);
        bottomDock.addView(topHairline, new LinearLayout.LayoutParams(-1, 1));

        LinearLayout pad = UiTheme.col(this);
        pad.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 12), UiTheme.dp(this, 18), UiTheme.dp(this, 14));

        if (countdownActive) {
            long rem = Math.max(0L, countdownDeadlineMs - SystemClock.elapsedRealtime());
            int secLeft = Math.max(1, (int) Math.ceil(rem / 1000.0));

            countdownLabelView = new TextView(this);
            countdownLabelView.setText("Recording starts in " + secLeft + "s");
            countdownLabelView.setTextSize(14f);
            countdownLabelView.setTypeface(UiTheme.SANS_MEDIUM);
            countdownLabelView.setTextColor(UiTheme.RED_FG);
            UiTheme.applyTabularNums(countdownLabelView);
            pad.addView(countdownLabelView);
            pad.addView(UiTheme.spacer(this, 1, 8));

            FrameLayout track = new FrameLayout(this);
            track.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 4f, UiTheme.STROKE_SUBTLE, 1f));
            countdownFillBar = new View(this);
            countdownFillBar.setBackground(UiTheme.box(this, UiTheme.RED_FG, 4f, 0, 0));
            countdownTrackWidthPx = getResources().getDisplayMetrics().widthPixels - UiTheme.dp(this, 36);
            track.addView(countdownFillBar, new FrameLayout.LayoutParams(countdownTrackWidthPx, UiTheme.dp(this, 6)));
            pad.addView(track, new LinearLayout.LayoutParams(-1, UiTheme.dp(this, 6)));
            pad.addView(UiTheme.spacer(this, 1, 11));

            LinearLayout actions = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            LinearLayout cancelBtn = UiTheme.iconActionChip(this, R.drawable.ic_close, "Cancel", false, v -> cancelCountdown(true));
            actions.addView(cancelBtn, new LinearLayout.LayoutParams(0, -2, 1f));
            actions.addView(UiTheme.spacer(this, 10, 1));

            LinearLayout startNowBtn = UiTheme.iconActionChip(this, R.drawable.ic_mic_tile, "Record now", true, v -> {
                countdownActive = false;
                syncBackCallback(hasInternalBackState());
                rebuildBottomDock();
                startMicrophoneImmediate();
            });
            actions.addView(startNowBtn, new LinearLayout.LayoutParams(0, -2, 1f));
            pad.addView(actions);
        } else if (live && Recorder.endingCountdown) {
            long remEnd = Math.max(0L, Recorder.endingDeadlineMs - SystemClock.elapsedRealtime());
            int secEnd = Math.max(1, (int) Math.ceil(remEnd / 1000.0));

            countdownLabelView = new TextView(this);
            countdownLabelView.setText("Saving in " + secEnd + "s");
            countdownLabelView.setTextSize(14f);
            countdownLabelView.setTypeface(UiTheme.SANS_MEDIUM);
            countdownLabelView.setTextColor(UiTheme.RED_FG);
            UiTheme.applyTabularNums(countdownLabelView);
            pad.addView(countdownLabelView);
            pad.addView(UiTheme.spacer(this, 1, 8));

            FrameLayout endTrack = new FrameLayout(this);
            endTrack.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 4f, UiTheme.STROKE_SUBTLE, 1f));
            countdownFillBar = new View(this);
            countdownFillBar.setBackground(UiTheme.box(this, UiTheme.RED_FG, 4f, 0, 0));
            countdownTrackWidthPx = getResources().getDisplayMetrics().widthPixels - UiTheme.dp(this, 36);
            endTrack.addView(countdownFillBar, new FrameLayout.LayoutParams(countdownTrackWidthPx, UiTheme.dp(this, 6)));
            pad.addView(endTrack, new LinearLayout.LayoutParams(-1, UiTheme.dp(this, 6)));
            pad.addView(UiTheme.spacer(this, 1, 11));

            LinearLayout endActions = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            LinearLayout dismissBtn = UiTheme.row(this, Gravity.CENTER);
            dismissBtn.setBackground(UiTheme.rippleBox(this, UiTheme.RED_BG, 10f, UiTheme.RED_STROKE, 1f, 0x33FFFFFF));
            dismissBtn.setPadding(UiTheme.dp(this, 10), UiTheme.dp(this, 10), UiTheme.dp(this, 10), UiTheme.dp(this, 10));
            dismissBtn.setClickable(true);
            dismissBtn.setFocusable(true);
            UiTheme.attachPressScale(dismissBtn);
            dismissBtn.addView(UiTheme.icon(this, R.drawable.ic_close, 14f, UiTheme.RED_FG));
            dismissBtn.addView(UiTheme.spacer(this, 5, 1));
            TextView dismissText = new TextView(this);
            dismissText.setText("Discard");
            dismissText.setTextSize(13f);
            dismissText.setTypeface(UiTheme.SANS_MEDIUM);
            dismissText.setTextColor(UiTheme.RED_FG);
            dismissBtn.addView(dismissText);
            dismissBtn.setOnClickListener(v -> stopRecording("discard"));
            endActions.addView(dismissBtn, new LinearLayout.LayoutParams(0, -2, 1f));
            endActions.addView(UiTheme.spacer(this, 8, 1));
            endActions.addView(UiTheme.actionChip(this, "Keep recording", false, v -> stopRecording("resume")),
                    new LinearLayout.LayoutParams(0, -2, 1.2f));
            endActions.addView(UiTheme.spacer(this, 8, 1));
            endActions.addView(UiTheme.actionChip(this, "Save now", true, v -> stopRecording("save")),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            pad.addView(endActions);
        } else if (!live) {
            LinearLayout recBtn = UiTheme.row(this, Gravity.CENTER);
            recBtn.setBackground(UiTheme.rippleBox(this, UiTheme.MINT, 14f, 0, 0, 0x3304241C));
            recBtn.setPadding(UiTheme.dp(this, 16), UiTheme.dp(this, 14), UiTheme.dp(this, 16), UiTheme.dp(this, 14));
            recBtn.setClickable(true);
            recBtn.setFocusable(true);
            UiTheme.attachPressScale(recBtn);
            recBtn.addView(UiTheme.icon(this, R.drawable.ic_mic_tile, 18f, UiTheme.ON_MINT));
            recBtn.addView(UiTheme.spacer(this, 9, 1));

            TextView lbl = new TextView(this);
            int delay = Vault.recordDelaySec(this);
            lbl.setText("Record new idea");
            lbl.setTextSize(15.5f);
            lbl.setTypeface(UiTheme.SANS_MEDIUM);
            lbl.setTextColor(UiTheme.ON_MINT);
            recBtn.addView(lbl);

            recBtn.setOnClickListener(v -> {
                releasePlayer();
                requestRecordingWithTimer();
            });
            pad.addView(recBtn, new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout topRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
            View liveDot = new View(this);
            liveDot.setBackground(UiTheme.box(this, UiTheme.MINT, 99f, 0, 0));
            topRow.addView(liveDot, new LinearLayout.LayoutParams(UiTheme.dp(this, 9), UiTheme.dp(this, 9)));
            topRow.addView(UiTheme.spacer(this, 8, 1));

            liveTimerView = new TextView(this);
            liveTimerView.setText("Recording  0:00");
            liveTimerView.setTextSize(14f);
            liveTimerView.setTypeface(UiTheme.MONO);
            liveTimerView.setTextColor(UiTheme.TEXT_PRIMARY);
            UiTheme.applyTabularNums(liveTimerView);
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
            LinearLayout discardBtn = UiTheme.row(this, Gravity.CENTER);
            discardBtn.setBackground(UiTheme.rippleBox(this, UiTheme.CORAL_BG, 11f, UiTheme.CORAL_STROKE, 1f, 0x33FFFFFF));
            discardBtn.setPadding(UiTheme.dp(this, 16), UiTheme.dp(this, 12), UiTheme.dp(this, 16), UiTheme.dp(this, 12));
            discardBtn.setClickable(true);
            discardBtn.setFocusable(true);
            UiTheme.attachPressScale(discardBtn);
            TextView dText = new TextView(this);
            dText.setText("Discard");
            dText.setTextSize(14f);
            dText.setTypeface(UiTheme.SANS_MEDIUM);
            dText.setTextColor(UiTheme.CORAL_FG);
            discardBtn.addView(dText);
            discardBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("Discard voice draft?")
                    .setMessage("This recording will be deleted immediately.")
                    .setPositiveButton("Discard draft", (d, w) -> stopRecording("discard"))
                    .setNegativeButton("Continue recording", null)
                    .show());
            actions.addView(discardBtn, new LinearLayout.LayoutParams(-2, -2));
            actions.addView(UiTheme.spacer(this, 10, 1));

            LinearLayout saveBtn = UiTheme.row(this, Gravity.CENTER);
            saveBtn.setBackground(UiTheme.rippleBox(this, UiTheme.MINT, 11f, 0, 0, 0x3304241C));
            saveBtn.setPadding(UiTheme.dp(this, 18), UiTheme.dp(this, 12), UiTheme.dp(this, 18), UiTheme.dp(this, 12));
            saveBtn.setClickable(true);
            saveBtn.setFocusable(true);
            UiTheme.attachPressScale(saveBtn);
            saveBtn.addView(UiTheme.icon(this, R.drawable.ic_stop, 16f, UiTheme.ON_MINT));
            saveBtn.addView(UiTheme.spacer(this, 7, 1));
            TextView sText = new TextView(this);
            sText.setText("Stop and save");
            sText.setTextSize(15f);
            sText.setTypeface(UiTheme.SANS_MEDIUM);
            sText.setTextColor(UiTheme.ON_MINT);
            saveBtn.addView(sText);
            saveBtn.setOnClickListener(v -> stopRecording("end_timer"));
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
            boolean filtered = !searchQuery.isEmpty() || !"all".equals(recordingFilter);
            contentContainer.addView(buildEmptyState(
                    filtered ? "No matching recordings" : "No recordings yet",
                    filtered
                            ? "No recordings match your current search or filter selection."
                            : "Record a thought from your Galaxy Watch 8 Classic or tap Record below. Voice notes are saved offline first, then transcribed and organized into idea cards.",
                    filtered ? () -> {
                        recordingFilter = "all";
                        if (searchInput != null) searchInput.setText("");
                        refreshChromeAndContent();
                    } : null));
            return;
        }

        for (InboxDb.RecordingItem item : items) {
            contentContainer.addView(buildRecordingRowCard(item));
            contentContainer.addView(UiTheme.spacer(this, 1, 10));
        }
    }

    private View buildRecordingRowCard(InboxDb.RecordingItem item) {
        LinearLayout card = UiTheme.col(this);
        card.setBackground(UiTheme.rippleBox(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f, 0x2298E6CE));
        card.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            detailRecordingId = item.id;
            contentScroll.scrollTo(0, 0);
            refreshChromeAndContent();
        });

        LinearLayout top = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        boolean isWatch = "watch".equals(item.source);
        top.addView(UiTheme.iconPillBadge(
                this,
                isWatch ? R.drawable.ic_watch : R.drawable.ic_phone,
                isWatch ? "Watch" : "Phone",
                UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0));
        top.addView(UiTheme.spacer(this, 8, 1));

        TextView timeTv = new TextView(this);
        timeTv.setText(UiTheme.formatTimestamp(this, item.capturedAtMs));
        timeTv.setTextSize(12f);
        timeTv.setTextColor(UiTheme.TEXT_SECONDARY);
        timeTv.setSingleLine(true);
        UiTheme.applyTabularNums(timeTv);
        top.addView(timeTv, new LinearLayout.LayoutParams(0, -2, 1f));

        top.addView(buildStageBadge(item));
        card.addView(top);
        card.addView(UiTheme.spacer(this, 1, 9));

        TextView titleTv = new TextView(this);
        titleTv.setText(item.displayTitle());
        titleTv.setTextSize(16f);
        titleTv.setTypeface(UiTheme.SANS_MEDIUM);
        titleTv.setTextColor("ignored".equals(item.syncStage) ? UiTheme.TEXT_SECONDARY : UiTheme.TEXT_PRIMARY);
        titleTv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(titleTv);

        card.addView(UiTheme.spacer(this, 1, 5));
        TextView previewTv = new TextView(this);
        previewTv.setTextSize(13.5f);
        previewTv.setLineSpacing(0f, 1.38f);
        previewTv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        previewTv.setMaxLines(3);
        previewTv.setEllipsize(TextUtils.TruncateAt.END);
        if ("ignored".equals(item.syncStage)) {
            String tr = item.transcriptText.trim();
            previewTv.setText(tr.isEmpty()
                    ? "Hermes marked this capture as an accidental trigger with no intended note."
                    : "Skipped as accidental trigger: “" + tr + "”");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        } else if (!item.transcriptText.trim().isEmpty()) {
            previewTv.setText(item.transcriptText.trim());
            previewTv.setTextColor(UiTheme.TEXT_SECONDARY);
        } else if ("local_only".equals(item.syncStage)) {
            previewTv.setText("Saved locally on this phone. Enable server sync in Settings to transcribe.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        } else if ("queued".equals(item.syncStage)) {
            previewTv.setText("Queued for encrypted upload when server connectivity returns.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        } else if ("failed".equals(item.syncStage)) {
            previewTv.setText("Transcription failed" + (!item.errorKind.isEmpty() ? " (" + item.errorKind + ")" : "") + ". Tap to open and retry.");
            previewTv.setTextColor(UiTheme.CORAL_FG);
        } else if ("needs_review".equals(item.syncStage)) {
            previewTv.setText("Low speech or language confidence. Tap to listen or retry transcription.");
            previewTv.setTextColor(UiTheme.AMBER_FG);
        } else {
            previewTv.setText("Audio stored on server. Waiting for next Whisper and Hermes worker tick.");
            previewTv.setTextColor(UiTheme.TEXT_MUTED);
        }
        card.addView(previewTv);

        card.addView(UiTheme.spacer(this, 1, 10));
        LinearLayout meta = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        meta.addView(UiTheme.icon(this, R.drawable.ic_play, 12f, UiTheme.TEXT_MUTED));
        meta.addView(UiTheme.spacer(this, 5, 1));

        StringBuilder info = new StringBuilder();
        if (item.durationMs > 0) {
            info.append(UiTheme.formatDuration(item.durationMs));
        } else if (item.audioBytes > 0) {
            info.append(UiTheme.formatBytes(item.audioBytes));
        } else {
            info.append("Audio");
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
        UiTheme.applyTabularNums(metaLeft);
        meta.addView(metaLeft, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView openHint = new TextView(this);
        openHint.setText("Details");
        openHint.setTextSize(12.5f);
        openHint.setTypeface(UiTheme.SANS_MEDIUM);
        openHint.setTextColor(UiTheme.MINT);
        meta.addView(openHint);
        card.addView(meta);

        return card;
    }

    private View buildStageBadge(InboxDb.RecordingItem item) {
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
            case "ignored":
                return UiTheme.pillBadge(this, "Ignored", UiTheme.TEXT_MUTED, UiTheme.BG_ELEVATED, UiTheme.STROKE_SUBTLE);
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
                return UiTheme.pillBadge(this, "Received", UiTheme.TEXT_SECONDARY, UiTheme.BG_ELEVATED, UiTheme.STROKE_SUBTLE);
        }
    }

    // -------------------------------------------------------------------------
    // Recording Detail Screen
    // -------------------------------------------------------------------------

    private void renderRecordingDetail(String recordingId) {
        InboxDb.RecordingItem item = InboxDb.get(this).getRecording(this, recordingId);
        if (item == null) {
            detailRecordingId = null;
            refreshChromeAndContent();
            return;
        }

        LinearLayout backRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        LinearLayout backBtn = UiTheme.iconActionChip(this, R.drawable.ic_back, "Recordings", false, v -> {
            releasePlayer();
            detailRecordingId = null;
            refreshChromeAndContent();
        });
        backRow.addView(backBtn);
        backRow.addView(UiTheme.spacer(this, 10, 1));

        boolean isWatch = "watch".equals(item.source);
        backRow.addView(UiTheme.iconPillBadge(
                this,
                isWatch ? R.drawable.ic_watch : R.drawable.ic_phone,
                isWatch ? "Watch" : "Phone",
                UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0));
        backRow.addView(UiTheme.flexSpacer(this));
        backRow.addView(buildStageBadge(item));
        contentContainer.addView(backRow);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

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
        UiTheme.applyTabularNums(subTime);
        contentContainer.addView(subTime);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 1. Audio Player Card
        LinearLayout playerCard = UiTheme.col(this);
        playerCard.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f));
        playerCard.setPadding(UiTheme.dp(this, 15), UiTheme.dp(this, 14), UiTheme.dp(this, 15), UiTheme.dp(this, 14));

        LinearLayout pControls = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        boolean isThisPlaying = recordingId.equals(playingRecordingId) && player != null && playerPrepared && player.isPlaying();
        detailPlayChip = UiTheme.iconActionChip(
                this,
                isThisPlaying ? R.drawable.ic_pause : R.drawable.ic_play,
                isThisPlaying ? "Pause" : "Play audio",
                true,
                v -> togglePlayback(item));
        pControls.addView(detailPlayChip);
        pControls.addView(UiTheme.spacer(this, 8, 1));

        pControls.addView(UiTheme.actionChip(this, "-10s", false, v -> seekRelative(-10_000)));
        pControls.addView(UiTheme.spacer(this, 6, 1));
        pControls.addView(UiTheme.actionChip(this, "+10s", false, v -> seekRelative(10_000)));
        pControls.addView(UiTheme.flexSpacer(this));

        detailTimeLabel = new TextView(this);
        detailTimeLabel.setTypeface(UiTheme.MONO);
        detailTimeLabel.setTextSize(12.5f);
        detailTimeLabel.setTextColor(UiTheme.TEXT_SECONDARY);
        UiTheme.applyTabularNums(detailTimeLabel);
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
        trCard.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f));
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
        trBody.setTextSize(15.5f);
        trBody.setLineSpacing(0f, 1.45f);
        trBody.setTextIsSelectable(true);
        trBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        if (!item.transcriptText.trim().isEmpty()) {
            trBody.setText(item.transcriptText.trim());
            trBody.setTextColor(UiTheme.TEXT_PRIMARY);
        } else if ("failed".equals(item.syncStage) || "needs_review".equals(item.syncStage)) {
            trBody.setText("No ready transcript (" + item.syncStage.replace('_', ' ') + "). Re-queue this audio to run faster-whisper again.");
            trBody.setTextColor(UiTheme.AMBER_FG);
        } else if ("local_only".equals(item.syncStage) || "queued".equals(item.syncStage)) {
            trBody.setText("Transcript appears once this recording uploads to your private server and finishes local faster-whisper transcription.");
            trBody.setTextColor(UiTheme.TEXT_MUTED);
        } else {
            trBody.setText("Server received audio. Waiting for next faster-whisper worker tick.");
            trBody.setTextColor(UiTheme.TEXT_MUTED);
        }
        trCard.addView(trBody);
        trCard.addView(UiTheme.spacer(this, 1, 12));

        LinearLayout trActions = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        if (!item.transcriptText.trim().isEmpty()) {
            trActions.addView(UiTheme.actionChip(this, "Copy text", false, v -> copyText("Transcript", item.transcriptText.trim())));
            trActions.addView(UiTheme.spacer(this, 8, 1));
            trActions.addView(UiTheme.actionChip(this, "Share text", false, v -> sharePlainText(item.displayTitle(), item.transcriptText.trim())));
            trActions.addView(UiTheme.spacer(this, 8, 1));
        }
        if (Vault.hasConfig(this) && ("failed".equals(item.syncStage) || "needs_review".equals(item.syncStage))) {
            trActions.addView(UiTheme.actionChip(this, "Retry Whisper", true, v -> runAsyncAction("Re-queued for transcription", () -> {
                ServerApi.retryTranscript(this, item.id);
            })));
        } else if (Vault.hasConfig(this)) {
            trActions.addView(UiTheme.iconActionChip(this, R.drawable.ic_sync, "Refresh", false, v -> triggerBackgroundSync(true)));
        }
        trCard.addView(trActions);
        contentContainer.addView(trCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 16));

        // 3. Hermes Idea Cards Section
        TextView cardsTitle = new TextView(this);
        cardsTitle.setText("HERMES IDEA CARDS (" + item.cards.size() + ")");
        cardsTitle.setTextSize(11.5f);
        cardsTitle.setTypeface(UiTheme.SANS_MEDIUM);
        cardsTitle.setLetterSpacing(0.08f);
        cardsTitle.setTextColor(UiTheme.TEXT_MUTED);
        UiTheme.applyTabularNums(cardsTitle);
        contentContainer.addView(cardsTitle);
        contentContainer.addView(UiTheme.spacer(this, 1, 8));

        if (item.cards.isEmpty()) {
            LinearLayout emptyCards = UiTheme.col(this);
            emptyCards.setBackground(UiTheme.box(this, UiTheme.BG_ELEVATED, 14f, UiTheme.STROKE_SUBTLE, 1f));
            emptyCards.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 13), UiTheme.dp(this, 14), UiTheme.dp(this, 13));
            TextView msg = new TextView(this);
            if ("ignored".equals(item.syncStage)) {
                msg.setText("Hermes classified this capture as an accidental trigger and skipped creating cards.");
            } else {
                msg.setText("No idea cards yet. Once faster-whisper produces a ready transcript, Hermes splits distinct thoughts into research plans or clarification cards.");
            }
            msg.setTextSize(13f);
            msg.setLineSpacing(0f, 1.35f);
            msg.setTextColor(UiTheme.TEXT_SECONDARY);
            emptyCards.addView(msg);
            contentContainer.addView(emptyCards);
        } else {
            for (InboxDb.CardItem ci : item.cards) {
                contentContainer.addView(buildHermesCardView(ci, false));
                contentContainer.addView(UiTheme.spacer(this, 1, 10));
            }
        }

        // 4. Storage & Record Diagnostics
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
                metaCard.addView(UiTheme.actionChip(this, "Remove phone audio copy", false, v -> {
                    releasePlayer();
                    if (localFile.delete()) {
                        Toast.makeText(this, "Removed local audio copy (server copy and transcript kept)", Toast.LENGTH_SHORT).show();
                        refreshCurrentContent();
                    }
                }));
            } else {
                metaCard.addView(UiTheme.actionChip(this, "Delete local recording", false, v -> {
                    new AlertDialog.Builder(this)
                            .setTitle("Delete local recording?")
                            .setMessage("This recording has not uploaded to the server yet and cannot be recovered.")
                            .setPositiveButton("Delete recording", (d, w) -> {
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
            boolean filtered = !searchQuery.isEmpty() || !"open".equals(cardFilter);
            contentContainer.addView(buildEmptyState(
                    filtered ? "No matching idea cards" : "No open idea cards",
                    filtered
                            ? "No cards match your current search or filter selection."
                            : "Hermes splits each transcribed voice note into distinct thought cards, proposing concrete research plans or asking one focused clarification question.",
                    filtered ? () -> {
                        cardFilter = "open";
                        if (searchInput != null) searchInput.setText("");
                        refreshChromeAndContent();
                    } : null));
            return;
        }
        for (InboxDb.CardItem ci : cards) {
            contentContainer.addView(buildHermesCardView(ci, true));
            contentContainer.addView(UiTheme.spacer(this, 1, 10));
        }
    }

    private View buildHermesCardView(InboxDb.CardItem ci, boolean showSourceJump) {
        // Concentric geometry: 18dp outer radius - 14dp padding -> 8-10dp inner elements
        LinearLayout box = UiTheme.col(this);
        boolean needsQ = ci.needsAnswer();
        box.setBackground(UiTheme.box(
                this,
                UiTheme.BG_CARD,
                18f,
                needsQ ? UiTheme.AMBER_STROKE : UiTheme.STROKE_SUBTLE,
                1f));
        box.setPadding(UiTheme.dp(this, 14), UiTheme.dp(this, 14), UiTheme.dp(this, 14), UiTheme.dp(this, 14));

        LinearLayout badges = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        if ("research".equals(ci.mode)) {
            badges.addView(UiTheme.pillBadge(this, "Research", UiTheme.MINT, UiTheme.MINT_DIM_BG, UiTheme.STROKE_STRONG));
        } else {
            badges.addView(UiTheme.pillBadge(this, "Investigate", UiTheme.BLUE_FG, UiTheme.BLUE_BG, 0));
        }
        if (needsQ) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "Needs answer", UiTheme.AMBER_FG, UiTheme.AMBER_BG, UiTheme.AMBER_STROKE));
        } else if ("revisit".equals(ci.state)) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "Answer queued", UiTheme.AMBER_FG, UiTheme.AMBER_BG, 0));
        } else if ("archived".equals(ci.state)) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "Archived", UiTheme.TEXT_MUTED, UiTheme.BG_ELEVATED, 0));
        }
        if (ci.shared) {
            badges.addView(UiTheme.spacer(this, 6, 1));
            badges.addView(UiTheme.pillBadge(this, "Shared", UiTheme.MINT_BRIGHT, UiTheme.MINT_DIM_BG, 0));
        }
        box.addView(badges);
        box.addView(UiTheme.spacer(this, 1, 9));

        TextView title = new TextView(this);
        title.setText(ci.title);
        title.setTextSize(17f);
        title.setTypeface(UiTheme.SANS_MEDIUM);
        title.setTextColor(UiTheme.TEXT_PRIMARY);
        title.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        box.addView(title);

        // Uniform 1dp inset quote surface (no side-stripe border per impeccable rules)
        if (!ci.quote.isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 8));
            LinearLayout quoteBox = UiTheme.col(this);
            quoteBox.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 9f, UiTheme.STROKE_SUBTLE, 1f));
            quoteBox.setPadding(UiTheme.dp(this, 11), UiTheme.dp(this, 8), UiTheme.dp(this, 11), UiTheme.dp(this, 8));

            TextView qText = new TextView(this);
            qText.setText("“" + ci.quote + "”");
            qText.setTextSize(13f);
            qText.setLineSpacing(0f, 1.35f);
            qText.setTextColor(UiTheme.TEXT_SECONDARY);
            qText.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            quoteBox.addView(qText);
            box.addView(quoteBox);
        }

        if (!ci.question.trim().isEmpty()) {
            box.addView(UiTheme.spacer(this, 1, 10));
            LinearLayout qCallout = UiTheme.col(this);
            qCallout.setBackground(UiTheme.box(this, UiTheme.AMBER_BG, 10f, UiTheme.AMBER_STROKE, 1f));
            qCallout.setPadding(UiTheme.dp(this, 12), UiTheme.dp(this, 10), UiTheme.dp(this, 12), UiTheme.dp(this, 10));

            TextView qHead = new TextView(this);
            qHead.setText("Clarification question");
            qHead.setTextSize(11.5f);
            qHead.setTypeface(UiTheme.SANS_MEDIUM);
            qHead.setTextColor(UiTheme.AMBER_FG);
            qCallout.addView(qHead);
            qCallout.addView(UiTheme.spacer(this, 1, 3));

            TextView qBody = new TextView(this);
            qBody.setText(ci.question.trim());
            qBody.setTextSize(14f);
            qBody.setLineSpacing(0f, 1.35f);
            qBody.setTextColor(UiTheme.TEXT_PRIMARY);
            qBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            qCallout.addView(qBody);
            box.addView(qCallout);
        }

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
            fBody.setLineSpacing(0f, 1.4f);
            fBody.setTextColor(UiTheme.TEXT_PRIMARY);
            fBody.setTextIsSelectable(true);
            fBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            box.addView(fBody);
        }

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
            pBody.setLineSpacing(0f, 1.4f);
            pBody.setTextColor(UiTheme.TEXT_PRIMARY);
            pBody.setTextIsSelectable(true);
            pBody.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            box.addView(pBody);
        }

        box.addView(UiTheme.spacer(this, 1, 12));
        HorizontalScrollView actScroll = new HorizontalScrollView(this);
        actScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actions = UiTheme.row(this, Gravity.CENTER_VERTICAL);

        if ("open".equals(ci.state) && !ci.question.trim().isEmpty() && Vault.hasConfig(this)) {
            actions.addView(UiTheme.actionChip(this, "Answer question", true, v -> promptCardAnswer(ci)));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        if ("open".equals(ci.state) && Vault.hasConfig(this)) {
            String shareLbl = ci.shared ? "Remove from briefing" : "Share to briefing";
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
            actions.addView(UiTheme.actionChip(this, isArch ? "Restore card" : "Archive card", false, v -> {
                String act = isArch ? "reopen" : "archive";
                runAsyncAction(isArch ? "Card restored" : "Card archived", () -> {
                    ServerApi.cardAction(this, ci.id, ci.captureId, act, null);
                });
            }));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        if (showSourceJump) {
            actions.addView(UiTheme.actionChip(this, "Open recording", false, v -> {
                detailRecordingId = ci.captureId;
                contentScroll.scrollTo(0, 0);
                refreshChromeAndContent();
            }));
            actions.addView(UiTheme.spacer(this, 8, 1));
        }

        actions.addView(UiTheme.actionChip(this, "Copy card", false, v -> {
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
        input.setHint("Type your clarification…");
        input.setTextSize(16f);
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
                        Toast.makeText(this, "Enter an answer before sending", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    runAsyncAction("Clarification queued for next Hermes run", () -> {
                        ServerApi.cardAction(this, ci.id, ci.captureId, "answer", ans);
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // -------------------------------------------------------------------------
    // Settings Tab (Persistent field labels + pre-record delay + sentence case)
    // -------------------------------------------------------------------------

    private void renderSettings() {
        boolean configured = Vault.hasConfig(this);
        String currentUrl = Vault.baseUrl(this);
        InboxDb.Stats stats = InboxDb.get(this).getStats(this);

        // 1. Server & Sync Section
        LinearLayout serverCard = buildSettingsSection(
                "SERVER AND SYNC",
                configured ? "Encrypted credentials stored in Android Keystore" : "Local-only mode (no server configured)");

        serverCard.addView(buildOptionLabel("Server HTTPS base URL"));
        EditText urlInput = buildStyledInput("https://ideas.example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (!currentUrl.isEmpty()) urlInput.setText(currentUrl);
        serverCard.addView(urlInput);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        serverCard.addView(buildOptionLabel(configured
                ? "Bearer token (leave empty to keep saved Keystore token)"
                : "Bearer token (minimum 32 characters)"));
        EditText tokenInput = buildStyledInput(
                configured ? "Saved in Android Keystore" : "Paste IDEA_UPLOAD_TOKEN",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenInput.setSaveEnabled(false);
        tokenInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        serverCard.addView(tokenInput);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        TextView diagResult = new TextView(this);
        diagResult.setTextSize(12.5f);
        diagResult.setVisibility(View.GONE);
        UiTheme.applyTabularNums(diagResult);
        serverCard.addView(diagResult);
        serverCard.addView(UiTheme.spacer(this, 1, 10));

        LinearLayout srvBtns = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        srvBtns.addView(UiTheme.actionChip(this, "Save and sync", true, v -> {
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
                diagResult.setVisibility(View.VISIBLE);
                diagResult.setTextColor(UiTheme.CORAL_FG);
                diagResult.setText("Enter an https:// URL without query parameters and a token of at least 32 characters.");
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
                "Upload queued notes and pull Whisper transcripts automatically",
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
            serverCard.addView(UiTheme.actionChip(this, "Clear saved server token", false, v -> {
                new AlertDialog.Builder(this)
                        .setTitle("Clear saved server token?")
                        .setMessage("Future recordings will stay local on this phone until a server is configured again. Cached recordings and synced transcripts remain on this phone.")
                        .setPositiveButton("Clear token", (d, w) -> {
                            Vault.clearCredentials(this);
                            refreshChromeAndContent();
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }));
        }
        contentContainer.addView(serverCard);
        contentContainer.addView(UiTheme.spacer(this, 1, 14));

        // 2. Recording & Safety Timer Section
        LinearLayout recCard = buildSettingsSection(
                "RECORDING AND TIMER",
                "Guard against accidental triggers and tune audio capture");

        recCard.addView(buildOptionLabel("Timer before recording starts"));
        int curDelay = Vault.recordDelaySec(this);
        LinearLayout delayRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        delayRow.addView(buildSegmentChoice("Off", curDelay == 0, () -> {
            Vault.setRecordDelaySec(this, 0);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        delayRow.addView(UiTheme.spacer(this, 6, 1));
        delayRow.addView(buildSegmentChoice("3s timer", curDelay == 3, () -> {
            Vault.setRecordDelaySec(this, 3);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        delayRow.addView(UiTheme.spacer(this, 6, 1));
        delayRow.addView(buildSegmentChoice("5s timer", curDelay == 5, () -> {
            Vault.setRecordDelaySec(this, 5);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        recCard.addView(delayRow);
        recCard.addView(UiTheme.spacer(this, 1, 12));

        recCard.addView(buildOptionLabel("Timer before recording is saved"));
        int curEnd = Vault.endRecordDelaySec(this);
        LinearLayout endRow = UiTheme.row(this, Gravity.CENTER_VERTICAL);
        endRow.addView(buildSegmentChoice("Off", curEnd == 0, () -> {
            Vault.setEndRecordDelaySec(this, 0);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        endRow.addView(UiTheme.spacer(this, 6, 1));
        endRow.addView(buildSegmentChoice("3s timer", curEnd == 3, () -> {
            Vault.setEndRecordDelaySec(this, 3);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        endRow.addView(UiTheme.spacer(this, 6, 1));
        endRow.addView(buildSegmentChoice("5s timer", curEnd == 5, () -> {
            Vault.setEndRecordDelaySec(this, 5);
            refreshCurrentContent();
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        recCard.addView(endRow);
        recCard.addView(UiTheme.spacer(this, 1, 12));

        recCard.addView(buildSwitchRow(
                "Start recording on app launch",
                "Off by default so opening the app shows your inbox. Uses the cancel timer above.",
                Vault.autoRecordOnLaunch(this, false),
                checked -> Vault.setAutoRecordOnLaunch(this, checked)));
        recCard.addView(UiTheme.spacer(this, 1, 10));

        recCard.addView(buildSwitchRow(
                "Haptic vibration cues",
                "Vibrate when recording begins (45 ms) and when saved locally (100 ms)",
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
        LinearLayout storeCard = buildSettingsSection("STORAGE AND RETENTION", storageSummary);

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
                    "Clear " + stats.archivedAudioCount + " cached audio files",
                    false,
                    v -> new AlertDialog.Builder(this)
                            .setTitle("Clear local audio cache?")
                            .setMessage("Only uploaded M4A files in phone cache will be removed. Pending uploads, transcripts, and server backups are preserved.")
                            .setPositiveButton("Clear audio cache", (d, w) -> {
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

        // 4. Galaxy Watch 8 Classic Card
        long lastWatch = Vault.prefs(this).getLong("last_watch_relay_ms", 0L);
        String watchSub = lastWatch > 0
                ? "Last watch note relayed " + UiTheme.formatRelativeAgo(lastWatch)
                : "No watch notes relayed to this phone yet";
        LinearLayout watchCard = buildSettingsSection("GALAXY WATCH 8 CLASSIC", watchSub);

        TextView tip = new TextView(this);
        tip.setText("Watch Tiles: Swipe left from your watch face and add either the full-size Idea Inbox Tile or the Compact Pill Tile for quick wrist capture.\n\n"
                + "Watch Face Complication: Long-press your watch face, tap Customize, and assign any slot to Idea Inbox Record.");
        tip.setTextSize(13f);
        tip.setLineSpacing(0f, 1.38f);
        tip.setTextColor(UiTheme.TEXT_SECONDARY);
        watchCard.addView(tip);
        contentContainer.addView(watchCard);
    }

    private LinearLayout buildSettingsSection(String heading, String subtitle) {
        LinearLayout card = UiTheme.col(this);
        card.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f));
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
            UiTheme.applyTabularNums(sub);
            card.addView(sub);
        }
        card.addView(UiTheme.spacer(this, 1, 12));
        return card;
    }

    private EditText buildStyledInput(String examplePlaceholder, int inputType) {
        EditText et = new EditText(this);
        et.setHint(examplePlaceholder);
        et.setHintTextColor(UiTheme.TEXT_MUTED);
        et.setTextColor(UiTheme.TEXT_PRIMARY);
        et.setTextSize(16f); // >= 16sp input floor per better-typography
        et.setInputType(inputType);
        et.setTypeface(UiTheme.SANS_REGULAR);
        et.setSingleLine(true);
        et.setBackground(UiTheme.box(this, UiTheme.BG_INPUT, 10f, UiTheme.STROKE_SUBTLE, 1f));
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
        sub.setTextSize(12.5f);
        sub.setLineSpacing(0f, 1.3f);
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
        tv.setPadding(UiTheme.dp(this, 8), UiTheme.dp(this, 10), UiTheme.dp(this, 8), UiTheme.dp(this, 10));
        UiTheme.attachPressScale(tv);
        tv.setOnClickListener(v -> {
            if (!selected) onSelect.run();
        });
        return tv;
    }

    private View buildEmptyState(String title, String body, Runnable resetAction) {
        LinearLayout card = UiTheme.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(UiTheme.box(this, UiTheme.BG_CARD, 18f, UiTheme.STROKE_SUBTLE, 1f));
        card.setPadding(UiTheme.dp(this, 24), UiTheme.dp(this, 28), UiTheme.dp(this, 24), UiTheme.dp(this, 28));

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
        b.setLineSpacing(0f, 1.38f);
        b.setTextColor(UiTheme.TEXT_SECONDARY);
        b.setGravity(Gravity.CENTER);
        card.addView(b);

        if (resetAction != null) {
            card.addView(UiTheme.spacer(this, 1, 14));
            card.addView(UiTheme.actionChip(this, "Reset filters", false, v -> resetAction.run()));
        }
        return card;
    }

    // -------------------------------------------------------------------------
    // Pre-Recording Timer, Playback, Sync & Utility Actions
    // -------------------------------------------------------------------------

    private void requestRecordingWithTimer() {
        if (Recorder.active) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            return;
        }
        int delaySec = Vault.recordDelaySec(this);
        if (delaySec <= 0) {
            startMicrophoneImmediate();
            return;
        }
        countdownTotalMs = delaySec * 1000L;
        countdownDeadlineMs = SystemClock.elapsedRealtime() + countdownTotalMs;
        countdownActive = true;
        syncBackCallback(true);
        rebuildBottomDock();
        ui.removeCallbacks(liveTicker);
        ui.post(liveTicker);
    }

    private void cancelCountdown(boolean showToast) {
        if (!countdownActive) return;
        countdownActive = false;
        syncBackCallback(hasInternalBackState());
        rebuildBottomDock();
        if (showToast) {
            Toast.makeText(this, "Recording cancelled", Toast.LENGTH_SHORT).show();
        }
    }

    private void startMicrophoneImmediate() {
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
            requestRecordingWithTimer();
        } else {
            Toast.makeText(this, "Allow microphone permission to record voice notes", Toast.LENGTH_LONG).show();
        }
    }

    private void stopRecording(String action) {
        startService(new Intent(this, Recorder.class).setAction(action));
    }

    private void setPlayChipState(boolean playing, boolean loading) {
        if (detailPlayChip == null) return;
        detailPlayChip.removeAllViews();
        if (loading) {
            TextView tv = new TextView(this);
            tv.setText("Loading…");
            tv.setTextSize(13f);
            tv.setTypeface(UiTheme.SANS_MEDIUM);
            tv.setTextColor(UiTheme.ON_MINT);
            detailPlayChip.addView(tv);
            return;
        }
        detailPlayChip.addView(UiTheme.icon(this, playing ? R.drawable.ic_pause : R.drawable.ic_play, 14.5f, UiTheme.ON_MINT));
        detailPlayChip.addView(UiTheme.spacer(this, 6, 1));
        TextView tv = new TextView(this);
        tv.setText(playing ? "Pause" : "Play audio");
        tv.setTextSize(13f);
        tv.setTypeface(UiTheme.SANS_MEDIUM);
        tv.setTextColor(UiTheme.ON_MINT);
        detailPlayChip.addView(tv);
    }

    private void togglePlayback(InboxDb.RecordingItem item) {
        if (Recorder.active || countdownActive) {
            Toast.makeText(this, "Finish or cancel recording before playing audio", Toast.LENGTH_SHORT).show();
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
        setPlayChipState(false, true);
        bg.execute(() -> {
            try {
                File audioFile = ServerApi.ensureAudioFile(this, item);
                ui.post(() -> startPlayerWithFile(item.id, audioFile));
            } catch (Exception ex) {
                ui.post(() -> {
                    setPlayChipState(false, false);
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
            Toast.makeText(this, "Unable to play audio file", Toast.LENGTH_SHORT).show();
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
        if (detailRecordingId == null || detailPlayChip == null || detailSeekBar == null || detailTimeLabel == null) {
            return;
        }
        if (detailRecordingId.equals(playingRecordingId) && player != null && playerPrepared) {
            boolean playing = player.isPlaying();
            setPlayChipState(playing, false);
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
