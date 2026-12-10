package com.tuankiet.myapplication.ui.settings;

import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import java.math.BigDecimal;
import org.junit.Test;
import static org.junit.Assert.*;

public class Issue72SettingsTest {
    @Test public void weeklyReportIsVisibleWithThreeActions() throws Exception {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(ApplicationProvider.getApplicationContext());
        boolean previousDemo = prefs.isDemoMode();
        prefs.setDemoMode(true);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_analytics);
                activity.getSupportFragmentManager().executePendingTransactions();
            });
            java.util.concurrent.atomic.AtomicBoolean ready = new java.util.concurrent.atomic.AtomicBoolean();
            for (int attempt = 0; attempt < 100 && !ready.get(); attempt++) {
                scenario.onActivity(activity -> {
                    android.widget.TextView report = activity.findViewById(R.id.tvWeeklySummary);
                    ready.set(report.getWidth() > 0 && report.getHeight() > 0 &&
                            report.getText().toString().contains("3. "));
                });
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue("Weekly report occupies visible layout space and has three actions", ready.get());
            capture(scenario, R.id.tvWeeklySummary, "issue72-weekly.png");
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                activity.findViewById(R.id.btnToggleAdvanced).performClick();
            });
            ready.set(false);
            for (int attempt = 0; attempt < 100 && !ready.get(); attempt++) {
                scenario.onActivity(activity -> {
                    android.view.View limit = activity.findViewById(R.id.etDailyTokenLimit);
                    ready.set(limit.isShown() && limit.getWidth() > 0 && limit.getHeight() > 0);
                });
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue("Budget controls are visible after expanding advanced settings", ready.get());
            capture(scenario, R.id.etDailyTokenLimit, "issue72-budget.png");
        } finally { prefs.setDemoMode(previousDemo); }
    }

    private void capture(ActivityScenario<MainActivity> scenario, int target, String filename) throws Exception {
        if (!"true".equals(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("f789Evidence"))) return;
        scenario.onActivity(activity -> {
            android.view.View view = activity.findViewById(target);
            android.view.ViewParent parent = view.getParent();
            while (parent instanceof android.view.View) {
                if (parent instanceof androidx.core.widget.NestedScrollView || parent instanceof android.widget.ScrollView) {
                    android.view.View scroll = (android.view.View) parent;
                    int[] item = new int[2], frame = new int[2];
                    view.getLocationOnScreen(item); scroll.getLocationOnScreen(frame);
                    scroll.scrollTo(0, Math.max(0, scroll.getScrollY() + item[1] - frame[1] - 24));
                    break;
                }
                parent = parent.getParent();
            }
        });
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(150); // Let the scroll/layout frame reach the screenshot surface.
        android.graphics.Bitmap bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        assertNotNull(bitmap);
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(new java.io.File(
                ApplicationProvider.<android.content.Context>getApplicationContext().getFilesDir(), filename))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally { bitmap.recycle(); }
    }

    @Test public void localWeeklyReportIsCachedAndDoesNotConsumeUsage() throws Exception {
        android.content.Context context = ApplicationProvider.getApplicationContext();
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(context);
        boolean originalDemo = prefs.isDemoMode();
        android.content.SharedPreferences cache = context.getSharedPreferences("weekly_insights", 0);
        java.util.Map<String, ?> originalCache = cache.getAll();
        com.tuankiet.myapplication.data.DatabaseHelper db = com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context);
        long before = db.getUsageSummary(0, Long.MAX_VALUE).tokens;
        try {
            prefs.setDemoMode(true);
            com.tuankiet.myapplication.util.WeeklyInsightsGenerator generator =
                    new com.tuankiet.myapplication.util.WeeklyInsightsGenerator(context);
            String first = generator.generate(true);
            assertTrue(first.contains("1. "));
            assertTrue(first.contains("2. "));
            assertTrue(first.contains("3. "));
            assertEquals(first, generator.generate(false));
            assertEquals(first, cache.getString("report", ""));
            assertEquals(before, db.getUsageSummary(0, Long.MAX_VALUE).tokens);
        } finally {
            prefs.setDemoMode(originalDemo);
            android.content.SharedPreferences.Editor restore = cache.edit().clear();
            for (java.util.Map.Entry<String, ?> entry : originalCache.entrySet())
                if (entry.getValue() instanceof String) restore.putString(entry.getKey(), (String) entry.getValue());
            restore.commit();
        }
    }

    @Test public void tokenDraftsSurviveTabChangesWithoutSaving() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                ((EditText)activity.findViewById(R.id.etSettingsFbToken)).setText("unsaved-facebook");
                ((EditText)activity.findViewById(R.id.etSettingsThreadsToken)).setText("unsaved-threads");
                activity.navigateToTab(R.id.nav_home);
                activity.getSupportFragmentManager().executePendingTransactions();
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals("unsaved-facebook", ((EditText)activity.findViewById(R.id.etSettingsFbToken)).getText().toString());
                assertEquals("unsaved-threads", ((EditText)activity.findViewById(R.id.etSettingsThreadsToken)).getText().toString());
                ((EditText)activity.findViewById(R.id.etSettingsFbToken)).setText("");
                activity.navigateToTab(R.id.nav_home);
                activity.getSupportFragmentManager().executePendingTransactions();
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals("", ((EditText)activity.findViewById(R.id.etSettingsFbToken)).getText().toString());
            });
        }
    }

    @Test public void budgetValidationKeepsPreviousLimitsOnInvalidInput() {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(ApplicationProvider.getApplicationContext());
        long previousTokens = prefs.getDailyTokenLimit();
        BigDecimal previousCost = prefs.getMonthlyCostLimit();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_settings);
                activity.getSupportFragmentManager().executePendingTransactions();
                ((EditText)activity.findViewById(R.id.etDailyTokenLimit)).setText("50000");
                ((EditText)activity.findViewById(R.id.etMonthlyCostLimit)).setText("0.1234567");
                activity.findViewById(R.id.btnSaveBudget).performClick();
                assertEquals(50000, prefs.getDailyTokenLimit());
                assertEquals(new BigDecimal("0.1234567"), prefs.getMonthlyCostLimit());
                ((EditText)activity.findViewById(R.id.etDailyTokenLimit)).setText("999999999999999999999999");
                activity.findViewById(R.id.btnSaveBudget).performClick();
                assertEquals(50000, prefs.getDailyTokenLimit());
            });
        } finally { prefs.saveBudgetLimits(previousTokens, previousCost); }
    }
}
