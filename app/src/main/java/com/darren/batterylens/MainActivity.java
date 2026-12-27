package com.darren.batterylens;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/** Activity shell coordinating lifecycle, system insets, responsive two-pane tabs, and helpers. */
public class MainActivity extends Activity {
    static final String KEY_NOTIF_PROMPTED = "notif_prompted_v1";
    static final String ACTION_OPEN_TRENDS = "com.darren.batterylens.OPEN_TRENDS";
    static final String ACTION_OPEN_SESSIONS = "com.darren.batterylens.OPEN_SESSIONS";
    static final String ACTION_OPEN_SETTINGS = "com.darren.batterylens.OPEN_SETTINGS";

    private UiKit ui;
    private MainExportHelper exportHelper;
    private MainPermissionsHelper permissionsHelper;
    private OverviewPage overviewPage;
    private TrendsPage trendsPage;
    private SessionsPage sessionsPage;
    private SettingsPage settingsPage;

    private TextView autoChip;
    private FrameLayout headerWrap, navWrap;
    private ScrollView contentScroll;
    private final LinearLayout[] pages = new LinearLayout[4];
    private final boolean[] built = new boolean[4];
    private final Button[] tabs = new Button[4];

    private List<CalibrationStore.Session> cachedSessions;
    private CalibrationStore.Estimate cachedEstimate;
    private long lastHistoryRevision = -1L;
    private float lastHistoryDesign = Float.NaN;
    private boolean historyLoading;
    private boolean twoPane;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean receiverRegistered;
    private boolean visible;
    private long lastUiObservation;
    private int selectedPage;
    private int lastChipState;
    private BatteryReadings lastReadings;

    private final Runnable monitorUiListener = () -> {
        if (!isGone() && visible) refreshBattery();
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (!BatteryMonitorService.running) {
                CalibrationStore.reconcileAutoAsync(c);
            }
            refreshBattery(intent);
        }
    };

    private final Runnable liveRefresh = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            long now = SystemClock.elapsedRealtime();
            if (!BatteryMonitorService.running && now - lastUiObservation >= 60_000L) {
                CalibrationStore.reconcileAutoAsync(MainActivity.this);
                lastUiObservation = now;
            }
            refreshBattery(null);
            handler.postDelayed(this, 5_000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLogger.install(this);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build());
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build());
        }
        ui = new UiKit(this);
        exportHelper = new MainExportHelper(this, ui);
        permissionsHelper = new MainPermissionsHelper(this, ui);
        overviewPage = new OverviewPage(ui, this);
        trendsPage = new TrendsPage(ui, this);
        sessionsPage = new SessionsPage(ui, this);
        settingsPage = new SettingsPage(ui, this);
        twoPane = getResources().getConfiguration().screenWidthDp >= 720;

        if (!BatteryMonitorService.running && !CalibrationStore.isAutoEnabled(this)) {
            AppWorker.execute(() -> CalibrationStore.breakCycleContinuity(getApplicationContext()));
        }
        seedDesignCapacityIfNeeded();
        if (savedInstanceState != null) {
            selectedPage = savedInstanceState.getInt("page", 0);
            exportHelper.pendingExportText = savedInstanceState.getString("csv");
            exportHelper.pendingBackupExport = savedInstanceState.getBoolean("backupExport", false);
            sessionsPage.sessionFilter = savedInstanceState.getInt("filter", 0);
            trendsPage.trendMetric = savedInstanceState.getInt("metric", 0);
            trendsPage.trendHours = savedInstanceState.getInt("hours", 6);
            sessionsPage.healthWindowDays = savedInstanceState.getInt("healthWindow", 0);
        } else {
            int shortcutTab = tabFromIntent(getIntent());
            if (shortcutTab >= 0) selectedPage = shortcutTab;
        }
        buildUi();
        configureSystemBars();
        CalibrationStore.reconcileAutoAsync(this);
        CalibrationStore.recordProcessExitInfo(this);
        refreshBattery();
        if (savedInstanceState == null) {
            permissionsHelper.maybeShowOnboardingOrWhatsNew();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int tab = tabFromIntent(intent);
        if (tab >= 0 && built.length > tab) {
            showPage(tab);
        }
    }

    private static int tabFromIntent(Intent intent) {
        if (intent == null) return -1;
        String action = intent.getAction();
        if (ACTION_OPEN_TRENDS.equals(action)) return 1;
        if (ACTION_OPEN_SESSIONS.equals(action)) return 2;
        if (ACTION_OPEN_SETTINGS.equals(action)) return 3;
        return -1;
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(ui.bg));
        View decor = window.getDecorView();
        if (Build.VERSION.SDK_INT >= 35) {
            window.setNavigationBarContrastEnforced(false);
            applySystemBarAppearance(decor, window, ui.lightMode);
        } else if (Build.VERSION.SDK_INT >= 30) {
            configureSystemBarsApi30(window, decor, ui.lightMode);
        } else {
            configureSystemBarsLegacy(window, decor, ui.lightMode);
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private void applySystemBarAppearance(View decor, Window window, boolean light) {
        WindowInsetsController controller = decor != null ? decor.getWindowInsetsController() : window.getInsetsController();
        if (controller != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            controller.setSystemBarsAppearance(light ? mask : 0, mask);
        }
    }

    @android.annotation.SuppressLint("NewApi")
    @SuppressWarnings("deprecation")
    private void configureSystemBarsApi30(Window window, View decor, boolean light) {
        window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        applySystemBarAppearance(decor, window, light);
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBarsLegacy(Window window, View decor, boolean light) {
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (light) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        exportHelper.awaitingDocumentPicker = false;
        BatteryMonitorService.setUiStateListener(monitorUiListener);
        if (CalibrationStore.isAutoEnabled(this) || CalibrationStore.hasActive(this)) {
            permissionsHelper.requestNotificationsOnce();
            if (!BatteryMonitorService.running && !BatteryMonitorService.starting) {
                BatteryMonitorService.start(this);
            }
            MonitorWatchdogJobService.schedule(this);
        }
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(batteryReceiver, filter);
        receiverRegistered = true;
        handler.post(liveRefresh);
    }

    @Override protected void onPause() {
        visible = false;
        BatteryMonitorService.setUiStateListener(null);
        handler.removeCallbacks(liveRefresh);
        if (receiverRegistered) {
            unregisterReceiver(batteryReceiver);
            receiverRegistered = false;
        }
        super.onPause();
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations() && !exportHelper.awaitingDocumentPicker
                && !BatteryMonitorService.running && !BatteryMonitorService.starting) {
            CalibrationStore.finishCheckpointAsync(this, "App left foreground without background monitoring");
            AppWorker.execute(() -> CalibrationStore.breakCycleContinuity(getApplicationContext()));
        }
        SelfMetrics.flush(this);
        releaseHeavyUiCaches();
        super.onStop();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            releaseHeavyUiCaches();
        }
    }

    private void releaseHeavyUiCaches() {
        trendsPage.releaseMemory();
        sessionsPage.releaseMemory();
        overviewPage.releaseMemory();
        cachedSessions = null;
        cachedEstimate = null;
        lastHistoryRevision = -1L;
        CalibrationStore.trimMemory();
        BatteryForecaster.trimMemory();
        SQLiteDatabase.releaseMemory();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", selectedPage);
        state.putString("csv", exportHelper.pendingExportText);
        state.putBoolean("backupExport", exportHelper.pendingBackupExport);
        state.putInt("filter", sessionsPage.sessionFilter);
        state.putInt("metric", trendsPage.trendMetric);
        state.putInt("hours", trendsPage.trendHours);
        state.putInt("healthWindow", sessionsPage.healthWindowDays);
        super.onSaveInstanceState(state);
    }

    private void seedDesignCapacityIfNeeded() {
        if (CalibrationStore.designCapacity(this) > 0) return;
        String model = Build.MODEL == null ? "" : Build.MODEL.toUpperCase(Locale.US);
        if (model.startsWith("SM-S721")) CalibrationStore.setDesignCapacity(this, 4565f);
    }

    private void buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(ui.bg);
        shell.setOnApplyWindowInsetsListener((v, insets) -> {
            applyInsets(shell, insets);
            return insets;
        });

        int maxContentWidth = twoPane ? ui.dp(1040) : ui.dp(640);
        int screenWidthPx = getResources().getDisplayMetrics().widthPixels;
        int constrainedWidth = screenWidthPx > maxContentWidth ? maxContentWidth : ViewGroup.LayoutParams.MATCH_PARENT;

        headerWrap = new FrameLayout(this);
        LinearLayout header = new LinearLayout(this);
        header.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_launcher_foreground);
        mark.setBackground(ui.tileBackground());
        mark.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(ui.text(R.string.header_title, 22, ui.primary, Typeface.BOLD));
        TextView subtitle = ui.text(R.string.header_subtitle, 10, ui.secondary, Typeface.BOLD);
        subtitle.setLetterSpacing(0.08f);
        titles.addView(subtitle, ui.marginTop(1));
        header.addView(titles, ui.weightedParams(1, 10));

        autoChip = ui.chip(R.string.chip_paused, ui.warning);
        autoChip.setOnClickListener(v -> {
            if (selectedPage != 0) showPage(0);
        });
        header.addView(autoChip);
        header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> {
            Rect hit = new Rect();
            autoChip.getHitRect(hit);
            int minTap = ui.dp(48);
            int padX = Math.max(0, (minTap - hit.width()) / 2);
            int padY = Math.max(0, (minTap - hit.height()) / 2);
            hit.inset(-padX, -padY);
            header.setTouchDelegate(new TouchDelegate(hit, autoChip));
        });
        FrameLayout.LayoutParams headerLp = new FrameLayout.LayoutParams(
                constrainedWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.gravity = Gravity.CENTER_HORIZONTAL;
        headerWrap.addView(header, headerLp);
        shell.addView(headerWrap);
        shell.addView(ui.hairlineDivider());

        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentScroll.setVerticalScrollBarEnabled(false);
        FrameLayout centerWrap = new FrameLayout(this);
        LinearLayout pageStack = new LinearLayout(this);
        pageStack.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams stackLp = new FrameLayout.LayoutParams(
                constrainedWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        stackLp.gravity = Gravity.CENTER_HORIZONTAL;
        for (int i = 0; i < pages.length; i++) {
            pages[i] = new LinearLayout(this);
            pages[i].setOrientation(LinearLayout.VERTICAL);
            pages[i].setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(24));
            pageStack.addView(pages[i]);
        }
        centerWrap.addView(pageStack, stackLp);
        contentScroll.addView(centerWrap);
        shell.addView(contentScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        shell.addView(ui.hairlineDivider());
        navWrap = new FrameLayout(this);
        navWrap.setBackgroundColor(ui.surface);
        LinearLayout navigation = new LinearLayout(this);
        navigation.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        int[] labels = {R.string.tab_overview, R.string.tab_trends, R.string.tab_sessions, R.string.tab_settings};
        for (int i = 0; i < pages.length; i++) {
            final int index = i;
            tabs[i] = ui.ghostButton(labels[i]);
            tabs[i].setTextSize(12);
            tabs[i].setSingleLine(true);
            tabs[i].setEllipsize(TextUtils.TruncateAt.END);
            tabs[i].setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10));
            tabs[i].setOnClickListener(v -> showPage(index));
            navigation.addView(tabs[i], ui.weightedParams(1, i == 0 ? 0 : 6));
        }
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                constrainedWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.gravity = Gravity.CENTER_HORIZONTAL;
        navWrap.addView(navigation, navLp);
        shell.addView(navWrap);
        setContentView(shell);
        showPage(selectedPage);
    }

    private void applyInsets(View target, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            boolean imeVisible = ime.bottom > sys.bottom;
            target.setPadding(0, 0, 0, imeVisible ? ime.bottom : 0);
            if (headerWrap != null) headerWrap.setPadding(sys.left, sys.top, sys.right, 0);
            if (contentScroll != null) contentScroll.setPadding(sys.left, 0, sys.right, 0);
            if (navWrap != null) {
                navWrap.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
                navWrap.setPadding(sys.left, 0, sys.right, sys.bottom);
            }
        } else {
            applyInsetsLegacy(insets);
        }
    }

    @SuppressWarnings("deprecation")
    private void applyInsetsLegacy(WindowInsets insets) {
        int left = insets.getSystemWindowInsetLeft();
        int top = insets.getSystemWindowInsetTop();
        int right = insets.getSystemWindowInsetRight();
        int bottom = insets.getSystemWindowInsetBottom();
        if (headerWrap != null) headerWrap.setPadding(left, top, right, 0);
        if (contentScroll != null) contentScroll.setPadding(left, 0, right, 0);
        if (navWrap != null) navWrap.setPadding(left, 0, right, bottom);
    }

    private void ensurePageBuilt(int index) {
        if (built[index]) return;
        built[index] = true;
        if (index == 0) overviewPage.build(pages[0], twoPane);
        else if (index == 1) trendsPage.build(pages[1]);
        else if (index == 2) sessionsPage.build(pages[2]);
        else settingsPage.build(pages[3]);
    }

    void showPage(int index) {
        selectedPage = Math.max(0, Math.min(pages.length - 1, index));
        ensurePageBuilt(selectedPage);
        for (int i = 0; i < pages.length; i++) {
            boolean active = i == selectedPage;
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(active);
            tabs[i].setTextColor(active ? ui.accent : ui.secondary);
            tabs[i].setTypeface(active ? UiKit.SANS_BOLD : UiKit.SANS_REGULAR);
            tabs[i].setBackground(ui.rippleDrawable(active ? ui.accentFill : Color.TRANSPARENT,
                    active ? ui.accentStroke : Color.TRANSPARENT, 14, ui.accentRipple));
        }
        contentScroll.post(() -> contentScroll.scrollTo(0, 0));
        refreshVisiblePage();
    }

    int getSelectedPage() { return selectedPage; }
    boolean isActivityVisible() { return visible; }
    List<CalibrationStore.Session> getCachedSessions() { return cachedSessions; }
    CalibrationStore.Estimate getCachedEstimate() { return cachedEstimate; }
    BatteryReadings getLastReadings() { return lastReadings; }
    boolean isGone() { return isFinishing() || isDestroyed(); }

    void resetOverviewInsights() { overviewPage.resetInsightCache(); }

    void onHistoryCleared() {
        cachedSessions = null;
        cachedEstimate = null;
        lastHistoryRevision = -1L;
    }

    void invalidateHistoryCache() {
        lastHistoryRevision = -1L;
    }

    void requestNotifications() { permissionsHelper.requestNotifications(); }
    boolean areNotificationsAllowed() { return permissionsHelper.areNotificationsAllowed(); }
    void openNotificationSettings() { permissionsHelper.openNotificationSettings(); }
    void openAppSettings() { permissionsHelper.openAppSettings(); }
    void openBatteryOptimizationSettings() { permissionsHelper.openBatteryOptimizationSettings(); }
    void openBatteryUsageSettings() { permissionsHelper.openBatteryUsageSettings(); }
    void showWhatsNew() { permissionsHelper.showWhatsNewDialog(); }

    void exportTrends() { exportHelper.exportTrends(); }
    void exportSessions() { exportHelper.exportSessions(); }
    void exportFullCsv() { exportHelper.exportFullCsv(); }
    void exportBackup() { exportHelper.exportBackup(); }
    void requestRestoreBackup() { exportHelper.requestRestoreBackup(); }
    void pickAutoBackupFolder() { exportHelper.pickAutoBackupFolder(); }
    void shareReportCard(CalibrationStore.Session s, String chargerLabel) {
        exportHelper.shareReportCard(s, chargerLabel);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == MainPermissionsHelper.REQ_NOTIFICATIONS
                && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            BatteryMonitorService.refreshNotification(this);
            refreshBattery();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        exportHelper.handleActivityResult(request, result, data, () -> {
            onHistoryCleared();
            overviewPage.resetInsightCache();
            trendsPage.releaseMemory();
            settingsPage.syncFromPrefs();
            BatteryWidgetUpdater.updateAllIfPinnedAsync(MainActivity.this);
            if (ui.lightMode != UiKit.isLightTheme(MainActivity.this)) {
                recreate();
                return;
            }
            refreshBattery();
        });
    }

    void toggleManualSession() {
        if (CalibrationStore.hasActive(this)) {
            if (!"manual".equals(CalibrationStore.activeSource(this))) {
                toastRes(R.string.toast_auto_already_recording);
                return;
            }
            CalibrationStore.finishSessionAsync(this, (changed, note) -> {
                if (!isGone()) {
                    toast(note);
                    refreshBattery();
                }
            });
        } else {
            CalibrationStore.startSessionAsync(this, "manual", (started, note) -> {
                if (isGone()) return;
                if (started) {
                    requestNotifications();
                    BatteryMonitorService.start(this);
                }
                toast(started ? ui.str(R.string.toast_manual_started) : note);
                refreshBattery();
            });
        }
    }

    void refreshBattery() {
        refreshBattery(null);
    }

    private void refreshBattery(Intent batteryIntent) {
        BatteryReadings r = BatteryReadings.read(this, batteryIntent);
        lastReadings = r;
        if (!BatteryMonitorService.running) {
            TrendStore.observe(this, r);
        }

        boolean autoEnabled = CalibrationStore.isAutoEnabled(this);
        int chipState = BatteryMonitorService.running ? 1 : (autoEnabled && BatteryMonitorService.starting ? 2 : 3);
        if (chipState != lastChipState) {
            lastChipState = chipState;
            int chipColor = chipState == 1 ? ui.accent : (chipState == 2 ? ui.accentBlue : ui.warning);
            int chipFill = Color.argb(38, Color.red(chipColor), Color.green(chipColor), Color.blue(chipColor));
            int chipStroke = Color.argb(120, Color.red(chipColor), Color.green(chipColor), Color.blue(chipColor));
            autoChip.setText(chipState == 1 ? R.string.chip_live
                    : (chipState == 2 ? R.string.chip_starting : R.string.chip_paused));
            autoChip.setBackground(ui.rippleDrawable(chipFill, chipStroke, 16, chipFill));
            autoChip.setTextColor(chipColor);
        }

        requestHistoryIfStale();
        refreshVisiblePage();
        BatteryWidgetUpdater.updateAllIfPinned(this, r);
    }

    private void requestHistoryIfStale() {
        long rev = CalibrationStore.sessionsRevision();
        float design = CalibrationStore.designCapacity(this);
        if (historyLoading) return;
        if (cachedSessions != null && rev == lastHistoryRevision && design == lastHistoryDesign) return;
        historyLoading = true;
        CalibrationStore.requestHistoryAsync(this, (sessions, estimate, loadedRev) -> {
            historyLoading = false;
            if (isGone()) return;
            cachedSessions = sessions;
            cachedEstimate = estimate;
            lastHistoryRevision = loadedRev;
            lastHistoryDesign = CalibrationStore.designCapacity(this);
            refreshVisiblePage();
            BatteryWidgetUpdater.updateAllIfPinnedAsync(this);
        });
    }

    private void refreshVisiblePage() {
        BatteryReadings r = lastReadings;
        if (selectedPage == 0 && built[0]) overviewPage.render(r, cachedSessions, cachedEstimate);
        else if (selectedPage == 1 && built[1]) trendsPage.refresh();
        else if (selectedPage == 2 && built[2]) sessionsPage.render(cachedSessions, CalibrationStore.designCapacity(this));
        else if (selectedPage == 3 && built[3]) settingsPage.renderDiagnostics(r, cachedEstimate);
    }

    String thermalLabel(double c) {
        if (c < 15) return ui.str(R.string.thermal_cool);
        if (c < 35) return ui.str(R.string.thermal_normal);
        if (c < 40) return ui.str(R.string.thermal_warm);
        if (c < 45) return ui.str(R.string.thermal_hot);
        return ui.str(R.string.thermal_very_hot);
    }

    String capacityLevelName(int level) {
        switch (level) {
            case BatteryManager.BATTERY_CAPACITY_LEVEL_CRITICAL: return ui.str(R.string.cap_critical);
            case BatteryManager.BATTERY_CAPACITY_LEVEL_LOW: return ui.str(R.string.cap_low);
            case BatteryManager.BATTERY_CAPACITY_LEVEL_NORMAL: return ui.str(R.string.cap_normal);
            case BatteryManager.BATTERY_CAPACITY_LEVEL_HIGH: return ui.str(R.string.cap_high);
            case BatteryManager.BATTERY_CAPACITY_LEVEL_FULL: return ui.str(R.string.cap_full);
            case BatteryManager.BATTERY_CAPACITY_LEVEL_UNKNOWN: return ui.str(R.string.status_unknown);
            default: return ui.str(R.string.cap_unsupported);
        }
    }

    String healthName(int h) {
        switch (h) {
            case BatteryManager.BATTERY_HEALTH_GOOD: return ui.str(R.string.health_good);
            case BatteryManager.BATTERY_HEALTH_OVERHEAT: return ui.str(R.string.health_overheat);
            case BatteryManager.BATTERY_HEALTH_DEAD: return ui.str(R.string.health_dead);
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE: return ui.str(R.string.health_overvoltage);
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE: return ui.str(R.string.health_failure);
            case BatteryManager.BATTERY_HEALTH_COLD: return ui.str(R.string.health_cold);
            default: return ui.str(R.string.status_unknown);
        }
    }

    String statusName(int s) {
        switch (s) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return ui.str(R.string.status_charging);
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return ui.str(R.string.status_discharging);
            case BatteryManager.BATTERY_STATUS_FULL: return ui.str(R.string.status_full);
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return ui.str(R.string.status_paused);
            default: return ui.str(R.string.status_unknown);
        }
    }

    String plugName(int p) {
        if ((p & BatteryManager.BATTERY_PLUGGED_AC) != 0) return ui.str(R.string.plug_ac);
        if ((p & BatteryManager.BATTERY_PLUGGED_USB) != 0) return ui.str(R.string.plug_usb);
        if ((p & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0) return ui.str(R.string.plug_wireless);
        if (Build.VERSION.SDK_INT >= 33 && (p & BatteryManager.BATTERY_PLUGGED_DOCK) != 0) return ui.str(R.string.plug_dock);
        return ui.str(R.string.plug_battery);
    }

    void toastRes(int resId) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show();
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
