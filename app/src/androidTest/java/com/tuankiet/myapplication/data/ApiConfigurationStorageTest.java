package com.tuankiet.myapplication.data;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.util.AesEncryptionUtil;
import java.lang.reflect.Constructor;
import java.util.UUID;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ApiConfigurationStorageTest {
    private SecurePreferenceManager manager;
    private SharedPreferences stored;

    @Before public void setup() throws Exception {
        Context app = ApplicationProvider.getApplicationContext();
        String isolatedName = "api-config-test-" + UUID.randomUUID();
        stored = app.getSharedPreferences(isolatedName, Context.MODE_PRIVATE);
        Context isolated = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return stored; }
        };
        Constructor<SecurePreferenceManager> constructor = SecurePreferenceManager.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        manager = constructor.newInstance(isolated);
    }

    @After public void cleanup() { stored.edit().clear().commit(); }

    private LLMConfig config(String provider, String key) {
        LLMConfig config = manager.getConfig(provider);
        config.setApiKey(key); config.setDemoMode(false); return config;
    }

    @Test public void credentialsAndModelsRemainSeparateAfterSwitching() {
        LLMConfig gemini = config(LLMConfig.PROVIDER_GEMINI, "test-gemini-secret");
        manager.saveVerifiedConfig(gemini, true);
        LLMConfig groq = config(LLMConfig.PROVIDER_GROQ, "test-groq-secret");
        groq.setCommentClassificationModel("openai/gpt-oss-120b");
        groq.setImagePromptModel("openai/gpt-oss-120b");
        manager.saveVerifiedConfig(groq, true);
        assertEquals("test-gemini-secret", manager.getConfig(LLMConfig.PROVIDER_GEMINI).getApiKey());
        assertEquals("test-groq-secret", manager.getConfig().getApiKey());
        assertEquals("openai/gpt-oss-120b", manager.getConfig().getCommentClassificationModel());
        assertEquals("openai/gpt-oss-120b", manager.getConfig().getImagePromptModel());
        assertFalse(manager.getConfig().isDemoMode());
        for (Object value : stored.getAll().values()) {
            assertFalse(String.valueOf(value).contains("test-gemini-secret"));
            assertFalse(String.valueOf(value).contains("test-groq-secret"));
        }
    }

    @Test public void invalidDraftCannotReplaceWorkingConfiguration() {
        manager.saveVerifiedConfig(config(LLMConfig.PROVIDER_GEMINI, "working-secret"), true);
        LLMConfig bad = config(LLMConfig.PROVIDER_OPENROUTER, "candidate-secret");
        bad.setPostGenerationModel("openai/gpt-4o-mini");
        try { manager.saveVerifiedConfig(bad, true); fail("Paid model must be rejected"); }
        catch (IllegalArgumentException expected) { }
        assertEquals("working-secret", manager.getConfig().getApiKey());
        bad = config(LLMConfig.PROVIDER_GROQ, "unchecked-secret");
        try { manager.saveConfig(bad.getProvider(), bad.getApiKey(), false); fail("Unverified draft must be rejected"); }
        catch (IllegalStateException expected) { }
        assertEquals(LLMConfig.PROVIDER_GEMINI, manager.getSelectedProvider());
    }

    @Test public void oldConfigIsRetainedButRequiresRevalidation() {
        stored.edit().putString("key_provider", LLMConfig.PROVIDER_GEMINI)
                .putString("key_api_key", AesEncryptionUtil.encrypt("old-secret"))
                .putBoolean("key_demo_mode", false).putString("key_model_post", "gemini-1.5-flash").commit();
        assertEquals("old-secret", manager.getConfig(LLMConfig.PROVIDER_GEMINI).getApiKey());
        assertEquals("gemini-3.5-flash-lite", manager.getConfig().getPostGenerationModel());
        assertTrue(manager.getConfig().isDemoMode());
        manager.saveVerifiedConfig(config(LLMConfig.PROVIDER_GEMINI, "old-secret"), true);
        assertFalse(manager.getConfig().isDemoMode());
    }

    @Test public void verificationBelongsToExactKeyAndModels() {
        LLMConfig original = config(LLMConfig.PROVIDER_GROQ, "key-a");
        manager.saveVerifiedConfig(original, true);
        assertTrue(manager.isConnectionVerified(original));
        original.setApiKey("key-b"); assertFalse(manager.isConnectionVerified(original));
        original.setApiKey("key-a"); original.setPostGenerationModel("openai/gpt-oss-120b");
        assertFalse(manager.isConnectionVerified(original));
    }

    @Test public void verifiedConfigurationIsActiveOnlyForSelectedProviderOutsideDemo() {
        LLMConfig gemini = config(LLMConfig.PROVIDER_GEMINI, "isolated-gemini");
        manager.saveVerifiedConfig(gemini, true);
        assertTrue(manager.isActiveConfig(gemini));
        manager.setDemoMode(true);
        assertTrue(manager.isConnectionVerified(gemini));
        assertFalse("A verified key does not disable Demo", manager.isActiveConfig(gemini));
        LLMConfig groq = config(LLMConfig.PROVIDER_GROQ, "isolated-groq");
        manager.saveVerifiedConfig(groq, true);
        assertTrue(manager.isConnectionVerified(gemini));
        assertFalse("Saved inactive provider must not appear connected", manager.isActiveConfig(gemini));
        assertTrue(manager.isActiveConfig(groq));
        groq.setApiKey("unsaved-key");
        assertFalse(manager.isActiveConfig(groq));
    }
    @Test public void cachedModelsDropRetiredAndRestrictedLegacyIds() {
        manager.cacheModels(LLMConfig.PROVIDER_GEMINI, java.util.Arrays.asList(
                "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite-preview"));
        assertEquals(java.util.Arrays.asList("gemini-3.5-flash-lite"),
                manager.getCachedModels(LLMConfig.PROVIDER_GEMINI));
        assertFalse(manager.getCachedModels(LLMConfig.PROVIDER_GROQ).contains("llama-3.3-70b-versatile"));
    }
    @Test public void oldUnfilteredCacheIsCleanedWithoutChangingSavedCredentials() {
        String provider=LLMConfig.PROVIDER_GEMINI;
        manager.saveVerifiedConfig(config(provider,"preserved-test-secret"),true);
        stored.edit().putString("api_v2_"+provider+"_models",
            "gemini-2.5-flash-lite\ngemini-2.5-flash\ngemini-3.5-flash-lite\ngemini-3.5-flash-lite").commit();
        assertEquals(java.util.Arrays.asList("gemini-3.5-flash-lite"),manager.getCachedModels(provider));
        assertEquals("gemini-3.5-flash-lite",stored.getString("api_v2_"+provider+"_models",""));
        assertEquals("preserved-test-secret",manager.getConfig(provider).getApiKey());
    }
    @Test public void expiredOrUnversionedRouterCatalogCannotShowRetiredFreeIds() {
        String provider=LLMConfig.PROVIDER_OPENROUTER;
        String slot="api_v2_"+provider+"_";
        stored.edit().putString(slot+"models","old/retired:free").commit();
        assertEquals(java.util.Arrays.asList("openrouter/free"),manager.getCachedModels(provider));
        manager.cacheModels(provider,java.util.Arrays.asList("current/text:free"));
        assertEquals(java.util.Arrays.asList("current/text:free"),manager.getCachedModels(provider));
        stored.edit().putLong(slot+"models_checked_at",System.currentTimeMillis()-25*60*60*1000L).commit();
        assertEquals(java.util.Arrays.asList("openrouter/free"),manager.getCachedModels(provider));
    }
}
