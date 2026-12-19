package com.tuankiet.myapplication.ui.settings;

import android.content.*;
import android.view.View;
import android.widget.*;
import androidx.test.core.app.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.*;
import com.tuankiet.myapplication.model.*;
import com.tuankiet.myapplication.util.*;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.*;
import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.*;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.assertion.ViewAssertions.*;
import static androidx.test.espresso.action.ViewActions.*;

/** Temporary credentials/settings are restored exactly; no provider HTTP requests are needed. */
public class Pr74ReviewRegressionTest {
    private Context context;
    private SecurePreferenceManager prefs;
    private SharedPreferences stored, cache;
    private Map<String, ?> original, originalCache;
    private List<SocialAccount> originalAccounts;
    @Before public void setup() {
        context = ApplicationProvider.getApplicationContext();
        stored = context.getSharedPreferences("social_ai_secure_prefs", 0);
        cache = context.getSharedPreferences("weekly_insights", 0);
        original = stored.getAll(); originalCache = cache.getAll();
        originalAccounts = DatabaseHelper.getInstance(context).getAllAccounts();
        stored.edit().clear().commit(); cache.edit().clear().commit();
        prefs = SecurePreferenceManager.getInstance(context);
    }
    @After public void restore() {
        restore(stored, original); restore(cache, originalCache);
        for (SocialAccount account : originalAccounts) DatabaseHelper.getInstance(context).insertOrUpdateAccount(account);
    }
    @SuppressWarnings("unchecked") private void restore(SharedPreferences target, Map<String, ?> values) {
        SharedPreferences.Editor editor = target.edit().clear();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            Object value = entry.getValue(); String key = entry.getKey();
            if (value instanceof String) editor.putString(key, (String)value);
            else if (value instanceof Boolean) editor.putBoolean(key, (Boolean)value);
            else if (value instanceof Integer) editor.putInt(key, (Integer)value);
            else if (value instanceof Long) editor.putLong(key, (Long)value);
            else if (value instanceof Float) editor.putFloat(key, (Float)value);
            else if (value instanceof Set) editor.putStringSet(key, (Set<String>)value);
        }
        editor.commit();
    }
    private void verify(String provider) {
        LLMConfig config = prefs.getConfig(provider);
        config.setApiKey("fixture-" + provider); config.setDemoMode(false);
        prefs.saveVerifiedConfig(config, true);
    }
    private SettingsFragment settings(MainActivity activity) {
        activity.navigateToTab(R.id.nav_settings);
        activity.getSupportFragmentManager().executePendingTransactions();
        for (androidx.fragment.app.Fragment fragment : activity.getSupportFragmentManager().getFragments())
            if (fragment instanceof SettingsFragment) return (SettingsFragment)fragment;
        throw new AssertionError("Settings missing");
    }
    private void invoke(Object object, String name) {
        try { Method method = object.getClass().getDeclaredMethod(name); method.setAccessible(true); method.invoke(object); }
        catch (Exception error) { throw new AssertionError(error); }
    }
    @Test public void demoOffActivatesSelectedSavedProviderAndRejectsUnsavedKey() {
        verify(LLMConfig.PROVIDER_GROQ); verify(LLMConfig.PROVIDER_GEMINI); prefs.setDemoMode(true);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                settings(activity);
                activity.findViewById(R.id.rbGroq).performClick();
                ((androidx.appcompat.widget.SwitchCompat)activity.findViewById(R.id.switchDemoMode)).setChecked(false);
                assertEquals(LLMConfig.PROVIDER_GROQ, prefs.getSelectedProvider());
                assertFalse(prefs.getConfig().isDemoMode());
                ((androidx.appcompat.widget.SwitchCompat)activity.findViewById(R.id.switchDemoMode)).setChecked(true);
                activity.findViewById(R.id.rbGemini).performClick();
                ((EditText)activity.findViewById(R.id.etApiKey)).setText("unsaved-key");
                ((androidx.appcompat.widget.SwitchCompat)activity.findViewById(R.id.switchDemoMode)).setChecked(false);
                assertTrue(((androidx.appcompat.widget.SwitchCompat)activity.findViewById(R.id.switchDemoMode)).isChecked());
                assertTrue(prefs.getConfig().isDemoMode());
                assertEquals(LLMConfig.PROVIDER_GROQ, prefs.getSelectedProvider());
            });
        }
    }
    @Test public void demoAndRevokedOrExpiredStatesRenderForBothPlatforms() {
        verify(LLMConfig.PROVIDER_GEMINI); prefs.setDemoMode(true);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                SettingsFragment fragment = settings(activity);
                for (SocialPlatform platform : new SocialPlatform[]{SocialPlatform.FACEBOOK, SocialPlatform.THREADS}) {
                    TextView description = activity.findViewById(platform == SocialPlatform.FACEBOOK ? R.id.tvSettingsFbDesc : R.id.tvSettingsThreadsDesc);
                    fragment.refreshAccountDisplay();
                    assertEquals(activity.getString(R.string.ui_demo_channel_status), description.getText().toString());
                }
                prefs.setDemoMode(false);
                for (SocialPlatform platform : new SocialPlatform[]{SocialPlatform.FACEBOOK, SocialPlatform.THREADS}) {
                    prefs.saveOAuthToken(platform, "fixture-token", "", 3600);
                    SocialAccount revoked = new SocialAccount("revoked", platform, "Fixture", "", false, 0, "", "");
                    TextView view = new TextView(activity);
                    try {
                        Method render = SettingsFragment.class.getDeclaredMethod("renderAccount", TextView.class, SocialPlatform.class, List.class);
                        render.setAccessible(true);
                        render.invoke(fragment, view, platform, Collections.singletonList(revoked));
                        assertEquals(activity.getString(R.string.message_token_expired_reconnect_your_account), view.getText().toString());
                        assertEquals(androidx.core.content.ContextCompat.getColor(activity, R.color.status_red), view.getCurrentTextColor());
                        prefs.saveOAuthToken(platform, "expired", "", -1);
                        revoked.setConnected(true);
                        render.invoke(fragment, view, platform, Collections.singletonList(revoked));
                        assertEquals(activity.getString(R.string.message_token_expired_reconnect_your_account), view.getText().toString());
                    } catch (Exception error) { throw new AssertionError(error); }
                }
            });
        }
    }
    @Test public void editsAfterCredentialSaveOrDisconnectAreNotOverwritten() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                SettingsFragment fragment = settings(activity);
                // Simulate the storage update and completion callback of a successful token validation.
                prefs.saveOAuthToken(SocialPlatform.FACEBOOK, "saved-fb", "", 3600);
                prefs.saveOAuthToken(SocialPlatform.THREADS, "saved-th", "", 3600);
                invoke(fragment, "rememberStoredTokens");
                ((EditText)activity.findViewById(R.id.etSettingsFbToken)).setText("next-fb-draft");
                ((EditText)activity.findViewById(R.id.etSettingsThreadsToken)).setText("next-th-draft");
                activity.navigateToTab(R.id.nav_home); activity.getSupportFragmentManager().executePendingTransactions();
                settings(activity);
                assertEquals("next-fb-draft", ((EditText)activity.findViewById(R.id.etSettingsFbToken)).getText().toString());
                assertEquals("next-th-draft", ((EditText)activity.findViewById(R.id.etSettingsThreadsToken)).getText().toString());
                activity.findViewById(R.id.btnDisconnectFb).performClick();
            });
            onView(withId(R.id.btnSheetPositive)).perform(click());
            scenario.onActivity(activity -> {
                ((EditText)activity.findViewById(R.id.etSettingsFbToken)).setText("after-disconnect");
                activity.navigateToTab(R.id.nav_home); activity.getSupportFragmentManager().executePendingTransactions();
                settings(activity);
                assertEquals("after-disconnect", ((EditText)activity.findViewById(R.id.etSettingsFbToken)).getText().toString());
            });
        }
    }
    @Test public void reportUsesWrappedContextLocaleAndHidesLegacyAdvice() throws Exception {
        prefs.setDemoMode(true);
        android.content.res.Configuration english = new android.content.res.Configuration(context.getResources().getConfiguration());
        english.setLocales(android.os.LocaleList.forLanguageTags("en"));
        Context wrapped = context.createConfigurationContext(english);
        String result = new WeeklyInsightsGenerator(wrapped).generate(true);
        // If the app has an explicit locale, it must take precedence over fallback resource locale.
        String selected = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags();
        assertTrue(result, selected.startsWith("vi") ? result.contains("Báo cáo tại máy") : result.contains("Local report"));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_analytics); activity.getSupportFragmentManager().executePendingTransactions();
                assertEquals(View.GONE, activity.findViewById(R.id.tvNextWeekAdvice).getVisibility());
            });
        }
    }
    @Test public void warningAndLoadingAreShownBeforeFakeHttpResponse() throws Exception {
        assertTrue(NetworkUtils.isNetworkAvailable(context));
        verify(LLMConfig.PROVIDER_GEMINI);
        DatabaseHelper db = DatabaseHelper.getInstance(context);
        LlmUsageEvent usage = new LlmUsageEvent(LLMConfig.PROVIDER_GROQ, "warning-fixture");
        usage.totalTokens = 1000000L; usage.inputTokens = 1000000L; usage.outputTokens = 0L;
        db.insertUsage(usage); prefs.saveBudgetLimits(1, BigDecimal.ZERO);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_analytics); activity.getSupportFragmentManager().executePendingTransactions();
            });
            AtomicBoolean ready = new AtomicBoolean();
            for (int i = 0; i < 100 && !ready.get(); i++) {
                scenario.onActivity(activity -> ready.set(activity.findViewById(R.id.btnWeeklyInsights).isEnabled() &&
                        activity.findViewById(R.id.tvWeeklyBudgetNotice).getVisibility() == View.VISIBLE));
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue(ready.get());
            long used = db.getUsageSummary(0, Long.MAX_VALUE).tokens;
            prefs.saveBudgetLimits(used + used / 5, BigDecimal.ZERO);
            scenario.onActivity(activity -> {
                try {
                    androidx.fragment.app.Fragment fragment = null;
                    for (androidx.fragment.app.Fragment candidate : activity.getSupportFragmentManager().getFragments())
                        if (candidate instanceof com.tuankiet.myapplication.ui.analytics.AnalyticsFragment) fragment = candidate;
                    java.lang.reflect.Field generatorField = fragment.getClass().getDeclaredField("reportGenerator");
                    generatorField.setAccessible(true);
                    Object generator = generatorField.get(fragment);
                    java.lang.reflect.Field serviceField = WeeklyInsightsGenerator.class.getDeclaredField("service");
                    serviceField.setAccessible(true);
                    okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
                        try { if (!release.await(15, java.util.concurrent.TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timeout"); }
                        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException(); }
                        String json = "{\"summary\":\"Fixture weekly report\",\"actions\":[\"one\",\"two\",\"three\"]}";
                        com.google.gson.JsonObject part = new com.google.gson.JsonObject(); part.addProperty("text", json);
                        com.google.gson.JsonArray parts = new com.google.gson.JsonArray(); parts.add(part);
                        com.google.gson.JsonObject content = new com.google.gson.JsonObject(); content.add("parts", parts);
                        com.google.gson.JsonObject candidate = new com.google.gson.JsonObject(); candidate.add("content", content);
                        com.google.gson.JsonArray candidates = new com.google.gson.JsonArray(); candidates.add(candidate);
                        com.google.gson.JsonObject body = new com.google.gson.JsonObject(); body.add("candidates", candidates);
                        return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(200).message("fixture").body(okhttp3.ResponseBody.create(body.toString(), okhttp3.MediaType.get("application/json"))).build();
                    }).build();
                    java.lang.reflect.Constructor<ApiConnectionService> constructor = ApiConnectionService.class.getDeclaredConstructor(okhttp3.OkHttpClient.class);
                    constructor.setAccessible(true); serviceField.set(generator, constructor.newInstance(client));
                    activity.findViewById(R.id.btnWeeklyInsights).performClick();
                } catch (Exception error) { throw new AssertionError(error); }
            });
            ready.set(false);
            for (int i = 0; i < 100 && !ready.get(); i++) {
                scenario.onActivity(activity -> {
                    TextView notice = activity.findViewById(R.id.tvWeeklyBudgetNotice);
                    ready.set(notice.getVisibility() == View.VISIBLE && notice.getText().toString().equals(activity.getString(R.string.f78_budget_warning)));
                    if (ready.get()) {
                        assertEquals(androidx.core.content.ContextCompat.getColor(activity, R.color.status_amber), notice.getCurrentTextColor());
                        assertFalse(activity.findViewById(R.id.btnWeeklyInsights).isEnabled());
                        assertEquals(activity.getString(R.string.f78_report_loading), ((TextView)activity.findViewById(R.id.btnWeeklyInsights)).getText().toString());
                    }
                });
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue("80% warning shown before the HTTP response", ready.get());
            release.countDown();
            ready.set(false);
            for (int i = 0; i < 100 && !ready.get(); i++) {
                scenario.onActivity(activity -> ready.set(((TextView)activity.findViewById(R.id.tvWeeklySummary)).getText().toString().contains("Fixture weekly report")));
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue("Response rendered", ready.get());
        } finally {
            release.countDown();
            db.getWritableDatabase().delete("llm_usage", "request_id=?", new String[]{usage.id});
        }
    }
    @Test public void blockedAutomaticReportIsInlineButUserActionOffersDemo() throws Exception {
        assertTrue("Emulator must be online to exercise budget before network", NetworkUtils.isNetworkAvailable(context));
        verify(LLMConfig.PROVIDER_GEMINI);
        DatabaseHelper db = DatabaseHelper.getInstance(context);
        LlmUsageEvent usage = new LlmUsageEvent(LLMConfig.PROVIDER_GROQ, "fixture");
        usage.totalTokens = 10L; usage.inputTokens = 10L; usage.outputTokens = 0L;
        db.insertUsage(usage); prefs.saveBudgetLimits(1, BigDecimal.ZERO);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_analytics); activity.getSupportFragmentManager().executePendingTransactions();
            });
            AtomicBoolean ready = new AtomicBoolean();
            for (int i = 0; i < 100 && !ready.get(); i++) {
                scenario.onActivity(activity -> ready.set(activity.findViewById(R.id.btnWeeklyInsights).isEnabled() &&
                        activity.findViewById(R.id.tvWeeklyBudgetNotice).getVisibility() == View.VISIBLE));
                if (!ready.get()) Thread.sleep(100);
            }
            assertTrue("Budget result reached UI", ready.get());
            onView(withText(R.string.f78_enable_demo)).check(doesNotExist());
            scenario.onActivity(activity -> activity.findViewById(R.id.btnWeeklyInsights).performClick());
            // A dialog is allowed only for this explicit action.
            for (int i = 0; i < 100; i++) {
                AtomicBoolean finished = new AtomicBoolean();
                scenario.onActivity(activity -> finished.set(activity.findViewById(R.id.btnWeeklyInsights).isEnabled()));
                if (finished.get()) break;
                Thread.sleep(100);
            }
            onView(withText(R.string.f78_enable_demo)).check(matches(isDisplayed())).perform(click());
            assertTrue(prefs.getConfig().isDemoMode());
        } finally {
            db.getWritableDatabase().delete("llm_usage", "request_id=?", new String[]{usage.id});
        }
    }
}
