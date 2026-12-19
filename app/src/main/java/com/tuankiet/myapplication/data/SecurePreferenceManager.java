package com.tuankiet.myapplication.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.ApiProvider;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.AesEncryptionUtil;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class SecurePreferenceManager {
    private static final String PREF_NAME = "social_ai_secure_prefs";
    private static final String KEY_PROVIDER = "key_provider";
    private static final String KEY_API_KEY = "key_api_key";
    private static final String KEY_DEMO_MODE = "key_demo_mode";
    private static final String KEY_TOKENS = "key_tokens";
    private static final String KEY_COST = "key_cost";
    private static final String KEY_MODEL_POST = "key_model_post";
    private static final String KEY_MODEL_COMMENT = "key_model_comment";
    private static final String KEY_MODEL_IMAGE = "key_model_image";
    private static final String LEGACY_ENCRYPTION_PREFIX = "ENC_AES_";

    // OAuth Keys
    private static final String KEY_FB_TOKEN = "oauth_fb_token";
    private static final String KEY_FB_REFRESH = "oauth_fb_refresh";
    private static final String KEY_FB_EXPIRY = "oauth_fb_expiry";
    private static final String KEY_FB_PAGE_ID = "oauth_fb_page_id";
    private static final String KEY_FB_PAGE_NAME = "oauth_fb_page_name";

    private static final String KEY_LI_TOKEN = "oauth_li_token";
    private static final String KEY_LI_REFRESH = "oauth_li_refresh";
    private static final String KEY_LI_EXPIRY = "oauth_li_expiry";

    private static final String KEY_THREADS_TOKEN = "threads_access_token";
    private static final String KEY_FB_PAGE_TOKEN = "fb_page_access_token";
    private static final String KEY_FB_PAGE_EXPIRY = "fb_page_token_expiry";
    private static final String KEY_CONTROLLED_AUTO_REPLY = "controlled_auto_reply_enabled";
    private static final String KEY_LAST_COMMENT_SYNC_TIME = "last_comment_sync_time";
    private static final String KEY_THREADS_REFRESH = "threads_refresh_token";
    private static final String KEY_THREADS_EXPIRY = "threads_expiry";
    private static final String KEY_THREADS_USER_ID = "threads_user_id";
    private static final String KEY_THREADS_USERNAME = "threads_username";

    private final SharedPreferences prefs;
    private static SecurePreferenceManager instance;

    private SecurePreferenceManager(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized SecurePreferenceManager getInstance(Context context) {
        if (instance == null) {
            instance = new SecurePreferenceManager(context);
        }
        return instance;
    }

    // --- HARDWARE-BACKED AES-256-GCM ENCRYPTION HELPERS ---
    private String encryptSecret(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return "AES2:" + AesEncryptionUtil.encrypt(raw);
    }

    private String decryptSecret(String stored) {
        if (stored == null || stored.isEmpty()) return "";

        if (stored.startsWith("AES2:")) {
            String payload = stored.substring(5);
            String result = AesEncryptionUtil.decrypt(payload);
            return payload.equals(result) ? "" : result;
        }
        // Hỗ trợ tương thích ngược nếu chứa tiền tố XOR cũ
        if (stored.startsWith(LEGACY_ENCRYPTION_PREFIX)) {
            try {
                String encoded = stored.substring(LEGACY_ENCRYPTION_PREFIX.length());
                byte[] bytes = Base64.decode(encoded, Base64.NO_WRAP);
                for (int i = 0; i < bytes.length; i++) {
                    bytes[i] = (byte) (bytes[i] ^ 0x5A);
                }
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (Exception e) {
                return stored;
            }
        }

        return AesEncryptionUtil.decrypt(stored);
    }

    private String slot(String provider, String field) { return "api_v2_" + provider + "_" + field; }

    public String getSelectedProvider() { return prefs.getString(KEY_PROVIDER, LLMConfig.PROVIDER_GEMINI); }

    public LLMConfig getConfig() {
        String selected = getSelectedProvider();
        if (!ApiProvider.supported(selected)) selected = LLMConfig.PROVIDER_GEMINI;
        LLMConfig config = getConfig(selected);
        if (!isConnectionVerified(config) || !isFreeCatalogChecked(selected)) config.setDemoMode(true);
        return config;
    }

    public LLMConfig getConfig(String provider) {
        if (!ApiProvider.supported(provider)) throw new IllegalArgumentException("Unsupported provider");
        boolean legacy = provider.equals(getSelectedProvider());
        String def = ApiProvider.defaults(provider).get(0);
        String key = prefs.getString(slot(provider, "key"), legacy ? prefs.getString(KEY_API_KEY, "") : "");
        String post = prefs.getString(slot(provider, "post"), legacy ? prefs.getString(KEY_MODEL_POST, def) : def);
        String comment = prefs.getString(slot(provider, "comment"), legacy ? prefs.getString(KEY_MODEL_COMMENT, def) : def);
        String image = prefs.getString(slot(provider, "image"), legacy ? prefs.getString(KEY_MODEL_IMAGE, def) : def);
        return new LLMConfig(provider, decryptSecret(key), prefs.getBoolean(KEY_DEMO_MODE, true),
                prefs.getInt(KEY_TOKENS, 0), prefs.getFloat(KEY_COST, 0f),
                ApiProvider.allowed(provider, post) ? post : def,
                ApiProvider.allowed(provider, comment) ? comment : def,
                ApiProvider.allowed(provider, image) ? image : def);
    }

    private String fingerprint(LLMConfig c) {
        try {
            String text = c.getProvider() + "\n" + c.getApiKey() + "\n" + c.getPostGenerationModel()
                    + "\n" + c.getCommentClassificationModel() + "\n" + c.getImagePromptModel();
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(hash, Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public void saveVerifiedConfig(LLMConfig c, boolean catalogChecked) {
        if (!catalogChecked || c.getApiKey().isEmpty() || !ApiProvider.allowed(c.getProvider(), c.getPostGenerationModel())
                || !ApiProvider.allowed(c.getProvider(), c.getCommentClassificationModel())
                || !ApiProvider.allowed(c.getProvider(), c.getImagePromptModel())) throw new IllegalArgumentException("Invalid configuration");
        String encrypted = encryptSecret(c.getApiKey());
        prefs.edit().putString(slot(c.getProvider(), "key"), encrypted)
                .putString(slot(c.getProvider(), "post"), c.getPostGenerationModel())
                .putString(slot(c.getProvider(), "comment"), c.getCommentClassificationModel())
                .putString(slot(c.getProvider(), "image"), c.getImagePromptModel())
                .putBoolean(slot(c.getProvider(), "catalog_checked"), true)
                .putString(slot(c.getProvider(), "verified"), fingerprint(c))
                .putLong(slot(c.getProvider(), "verified_at"), System.currentTimeMillis())
                .putString(KEY_PROVIDER, c.getProvider()).putBoolean(KEY_DEMO_MODE, c.isDemoMode()).apply();
    }

    public boolean isConnectionVerified(LLMConfig c) {
        return !c.getApiKey().isEmpty() && fingerprint(c).equals(prefs.getString(slot(c.getProvider(), "verified"), ""));
    }

    public boolean isActiveConfig(LLMConfig c) {
        return c.getProvider().equals(getSelectedProvider())
                && !getConfig().isDemoMode() && isConnectionVerified(c)
                && isFreeCatalogChecked(c.getProvider());
    }

    public boolean isFreeCatalogChecked(String provider) { return prefs.getBoolean(slot(provider, "catalog_checked"), false); }

    public synchronized void recordValidationUsage(String provider, String model, Integer tokens, String reportedCost) {
        com.google.gson.JsonArray history;
        try { history = com.google.gson.JsonParser.parseString(prefs.getString("api_validation_usage", "[]")).getAsJsonArray(); }
        catch (RuntimeException e) { history = new com.google.gson.JsonArray(); }
        com.google.gson.JsonObject record = new com.google.gson.JsonObject();
        record.addProperty("provider", provider); record.addProperty("model", model);
        record.addProperty("tokens", tokens); record.addProperty("reported_cost", reportedCost);
        record.addProperty("timestamp", System.currentTimeMillis());
        history.add(record);
        while (history.size() > 100) history.remove(0);
        prefs.edit().putString("api_validation_usage", history.toString()).apply();
    }

    private static final int MODEL_CACHE_VERSION = 2;
    private static final long MODEL_CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1000L;

    private java.util.List<String> supportedModels(String provider, java.util.List<String> models) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        for (String model : models)
            if (model != null && ApiProvider.allowed(provider, model.trim())) result.add(model.trim());
        return new java.util.ArrayList<>(result);
    }

    public void cacheModels(String provider, java.util.List<String> models) {
        java.util.List<String> filtered = supportedModels(provider, models);
        prefs.edit().putString(slot(provider, "models"), android.text.TextUtils.join("\n", filtered))
                .putInt(slot(provider, "models_version"), MODEL_CACHE_VERSION)
                .putLong(slot(provider, "models_checked_at"), System.currentTimeMillis()).apply();
    }

    public java.util.List<String> getCachedModels(String provider) {
        String cacheKey = slot(provider, "models");
        String cached = prefs.getString(cacheKey, "");
        // OpenRouter's free IDs are dynamic: old/unversioned catalogs must not
        // keep retired :free routes in the dropdown indefinitely.
        long age = System.currentTimeMillis() - prefs.getLong(slot(provider, "models_checked_at"), 0);
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider)
                && (prefs.getInt(slot(provider, "models_version"), 0) != MODEL_CACHE_VERSION
                || age < 0 || age >= MODEL_CACHE_MAX_AGE_MS)) {
            if (!cached.isEmpty()) prefs.edit().remove(cacheKey).apply();
            return ApiProvider.defaults(provider);
        }
        java.util.List<String> result = supportedModels(provider, java.util.Arrays.asList(cached.split("\n")));
        String cleaned = android.text.TextUtils.join("\n", result);
        if (!cached.equals(cleaned)) prefs.edit().putString(cacheKey, cleaned).apply();
        return result.isEmpty() ? ApiProvider.defaults(provider) : result;
    }

    public void saveConfig(String provider, String apiKey, boolean demo) {
        LLMConfig c = getConfig(provider);
        saveConfig(provider, apiKey, demo, c.getPostGenerationModel(), c.getCommentClassificationModel(), c.getImagePromptModel());
    }

    public void saveConfig(String provider, String apiKey, boolean demo, String post, String comment, String image) {
        saveConfig(provider, apiKey, demo, post, comment, image, isFreeCatalogChecked(provider));
    }

    public void saveConfig(String provider, String apiKey, boolean demo, String post, String comment, String image, boolean catalogChecked) {
        if (!ApiProvider.allowed(provider, post) || !ApiProvider.allowed(provider, comment) || !ApiProvider.allowed(provider, image))
            throw new IllegalArgumentException("Model is not in the supported free catalog");
        LLMConfig candidate = new LLMConfig(provider, apiKey.trim(), demo, 0, 0, post, comment, image);
        if (!demo && (!isConnectionVerified(candidate) || !catalogChecked)) throw new IllegalStateException("Verify connection and model catalog first");
        String encrypted = encryptSecret(candidate.getApiKey()); // Complete encryption before modifying preferences.
        prefs.edit().putString(slot(provider, "key"), encrypted)
                .putString(slot(provider, "post"), post).putString(slot(provider, "comment"), comment)
                .putString(slot(provider, "image"), image).putBoolean(slot(provider, "catalog_checked"), catalogChecked)
                .putString(KEY_PROVIDER, provider).putBoolean(KEY_DEMO_MODE, demo).apply();
    }

    public void setDemoMode(boolean isDemo) {
        prefs.edit().putBoolean(KEY_DEMO_MODE, isDemo).apply();
    }

    public boolean isDemoMode() {
        return prefs.getBoolean(KEY_DEMO_MODE, true);
    }

    public synchronized void addTokens(int tokens, double cost) {
        int currentTokens = prefs.getInt(KEY_TOKENS, 0);
        float currentCost = prefs.getFloat(KEY_COST, 0.0f);

        String todayKey = "tokens_day_" + new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        String todayCostKey = "cost_day_" + new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        int currentDayTokens = prefs.getInt(todayKey, 0);
        float currentDayCost = prefs.getFloat(todayCostKey, 0.0f);

        String monthKey = "tokens_month_" + new SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(new Date());
        String monthCostKey = "cost_month_" + new SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(new Date());
        int currentMonthTokens = prefs.getInt(monthKey, 0);
        float currentMonthCost = prefs.getFloat(monthCostKey, 0.0f);

        prefs.edit()
                .putInt(KEY_TOKENS, currentTokens + tokens)
                .putFloat(KEY_COST, (float) (currentCost + cost))
                .putInt(todayKey, currentDayTokens + tokens)
                .putFloat(todayCostKey, (float) (currentDayCost + cost))
                .putInt(monthKey, currentMonthTokens + tokens)
                .putFloat(monthCostKey, (float) (currentMonthCost + cost))
                .apply();
    }

    public int getTodayTokens() {
        String todayKey = "tokens_day_" + new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        return prefs.getInt(todayKey, 0);
    }

    public float getTodayCost() {
        String todayCostKey = "cost_day_" + new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
        return prefs.getFloat(todayCostKey, 0.0f);
    }

    public int getThisMonthTokens() {
        String monthKey = "tokens_month_" + new SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(new Date());
        return prefs.getInt(monthKey, 0);
    }

    public float getThisMonthCost() {
        String monthCostKey = "cost_month_" + new SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(new Date());
        return prefs.getFloat(monthCostKey, 0.0f);
    }

    public void resetTokenStats() {
        SharedPreferences.Editor editor = prefs.edit()
                .putInt(KEY_TOKENS, 0)
                .putFloat(KEY_COST, 0.0f);
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("tokens_day_")
                    || key.startsWith("cost_day_")
                    || key.startsWith("tokens_month_")
                    || key.startsWith("cost_month_")) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    // --- OAuth 2.0 Token Storage ---
    public void saveFacebookToken(String pageId, String pageName, String accessToken, long expiresInSeconds) {
        long safeExpiresIn = expiresInSeconds > 0 ? expiresInSeconds : 60L * 86400L;
        long expiryTime = System.currentTimeMillis() + (safeExpiresIn * 1000L);
        prefs.edit()
                .putString(KEY_FB_TOKEN, encryptSecret(accessToken != null ? accessToken.trim() : ""))
                .remove(KEY_FB_PAGE_TOKEN)
                .remove(KEY_FB_PAGE_EXPIRY)
                .putString(KEY_FB_PAGE_ID, pageId != null ? pageId.trim() : "")
                .putString(KEY_FB_PAGE_NAME, pageName != null ? pageName.trim() : "")
                .putLong(KEY_FB_EXPIRY, expiryTime)
                .apply();
    }

    public String getFacebookToken() {
        return decryptSecret(prefs.getString(KEY_FB_TOKEN, ""));
    }

    public String getFacebookPageId() {
        return prefs.getString(KEY_FB_PAGE_ID, "");
    }

    public String getFacebookPageName() {
        return prefs.getString(KEY_FB_PAGE_NAME, "");
    }

    public long getFacebookTokenExpiry() {
        return prefs.getLong(KEY_FB_EXPIRY, 0L);
    }

    public long getThreadsTokenExpiry() {
        return prefs.getLong(KEY_THREADS_EXPIRY, 0L);
    }

    public static boolean isExpiryTimestampExpired(long expiryMillis, long nowMillis) {
        return expiryMillis > 0L && nowMillis >= expiryMillis;
    }

    public static boolean isChannelConnectedState(boolean dbConnected, String token, boolean tokenExpired) {
        return dbConnected && token != null && !token.trim().isEmpty() && !tokenExpired;
    }

    public static boolean hasDedicatedFacebookPageToken(String primaryOAuthToken, String effectivePageToken) {
        String primary = primaryOAuthToken != null ? primaryOAuthToken.trim() : "";
        String page = effectivePageToken != null ? effectivePageToken.trim() : "";
        return !page.isEmpty() && !page.equals(primary);
    }

    public boolean hasDedicatedFacebookPageToken() {
        return hasDedicatedFacebookPageToken(getFacebookToken(), getFacebookPageToken());
    }

    public static boolean isFacebookTokenExpiredState(
            String primaryOAuthToken,
            String effectivePageToken,
            long oauthExpiryMillis,
            long dedicatedPageExpiryMillis,
            long nowMillis) {
        if (hasDedicatedFacebookPageToken(primaryOAuthToken, effectivePageToken)) {
            return isExpiryTimestampExpired(dedicatedPageExpiryMillis, nowMillis);
        }
        String primary = primaryOAuthToken != null ? primaryOAuthToken.trim() : "";
        if (primary.isEmpty()) {
            return true;
        }
        return isExpiryTimestampExpired(oauthExpiryMillis, nowMillis);
    }

    public static boolean isFacebookChannelConnectedState(
            boolean dbConnected,
            String primaryOAuthToken,
            String effectivePageToken,
            long oauthExpiryMillis,
            long dedicatedPageExpiryMillis,
            long nowMillis) {
        if (hasDedicatedFacebookPageToken(primaryOAuthToken, effectivePageToken)) {
            return !isExpiryTimestampExpired(dedicatedPageExpiryMillis, nowMillis);
        }
        return isChannelConnectedState(
                dbConnected,
                primaryOAuthToken,
                isFacebookTokenExpiredState(primaryOAuthToken, effectivePageToken, oauthExpiryMillis, dedicatedPageExpiryMillis, nowMillis)
        );
    }

    public boolean isFacebookTokenExpired() {
        return isFacebookTokenExpiredState(
                getFacebookToken(),
                getFacebookPageToken(),
                prefs.getLong(KEY_FB_EXPIRY, 0L),
                prefs.getLong(KEY_FB_PAGE_EXPIRY, 0L),
                System.currentTimeMillis()
        );
    }

    public void clearFacebookToken() {
        prefs.edit()
                .remove(KEY_FB_TOKEN)
                .remove(KEY_FB_PAGE_TOKEN)
                .remove(KEY_FB_PAGE_EXPIRY)
                .remove(KEY_FB_REFRESH)
                .remove(KEY_FB_EXPIRY)
                .remove(KEY_FB_PAGE_ID)
                .remove(KEY_FB_PAGE_NAME)
                .apply();
    }

    public void markTokenExpired(SocialPlatform platform) {
        if (platform == SocialPlatform.FACEBOOK) {
            if (hasDedicatedFacebookPageToken()) {
                prefs.edit().putLong(KEY_FB_PAGE_EXPIRY, 1L).apply();
            } else {
                prefs.edit().putLong(KEY_FB_EXPIRY, 1L).apply();
            }
        } else if (platform == SocialPlatform.THREADS) {
            prefs.edit().putLong(KEY_THREADS_EXPIRY, 1L).apply();
        } else if (platform == SocialPlatform.LINKEDIN) {
            prefs.edit().putLong(KEY_LI_EXPIRY, 1L).apply();
        }
    }

    public void updateFacebookTokenExpiry(String newToken, long expiresInSeconds) {
        long safeExpiresIn = expiresInSeconds > 0 ? expiresInSeconds : 60L * 86400L;
        long expiryTime = System.currentTimeMillis() + (safeExpiresIn * 1000L);
        SharedPreferences.Editor editor = prefs.edit();
        if (newToken != null && !newToken.trim().isEmpty()) {
            String cleanToken = newToken.trim();
            editor.putString(KEY_FB_TOKEN, encryptSecret(cleanToken));
            editor.putLong(KEY_FB_EXPIRY, expiryTime);
            if (!prefs.getString(KEY_FB_PAGE_TOKEN, "").isEmpty()) {
                editor.putString(KEY_FB_PAGE_TOKEN, encryptSecret(cleanToken));
                editor.remove(KEY_FB_PAGE_EXPIRY);
            }
        } else if (hasDedicatedFacebookPageToken()) {
            editor.remove(KEY_FB_PAGE_EXPIRY);
        } else {
            editor.putLong(KEY_FB_EXPIRY, expiryTime);
        }
        editor.apply();
    }

    public void updateThreadsTokenExpiry(long expiresInSeconds) {
        long safeExpiresIn = expiresInSeconds > 0 ? expiresInSeconds : 60L * 86400L;
        long expiryTime = System.currentTimeMillis() + (safeExpiresIn * 1000L);
        prefs.edit().putLong(KEY_THREADS_EXPIRY, expiryTime).apply();
    }

    /**
     * Checks actual channel connection status by combining the DB connected flag,
     * stored token presence, and token expiration timestamp.
     */
    public boolean isChannelEffectivelyConnected(SocialPlatform platform, boolean dbConnected) {
        if (platform == SocialPlatform.FACEBOOK) {
            return isFacebookChannelConnectedState(
                    dbConnected,
                    getFacebookToken(),
                    getFacebookPageToken(),
                    prefs.getLong(KEY_FB_EXPIRY, 0L),
                    prefs.getLong(KEY_FB_PAGE_EXPIRY, 0L),
                    System.currentTimeMillis()
            );
        } else if (platform == SocialPlatform.THREADS) {
            return isChannelConnectedState(dbConnected, getThreadsToken(), isThreadsTokenExpired());
        }
        return false;
    }

    public void saveOAuthToken(SocialPlatform platform, String accessToken, String refreshToken, long expiresInSeconds) {
        long expiryTime = System.currentTimeMillis() + (expiresInSeconds * 1000L);
        SharedPreferences.Editor editor = prefs.edit();

        String encAccess = encryptSecret(accessToken != null ? accessToken.trim() : "");
        String encRefresh = encryptSecret(refreshToken != null ? refreshToken.trim() : "");

        if (platform == SocialPlatform.FACEBOOK) {
            editor.putString(KEY_FB_TOKEN, encAccess);
            editor.putString(KEY_FB_REFRESH, encRefresh);
            editor.putLong(KEY_FB_EXPIRY, expiryTime);
        } else if (platform == SocialPlatform.THREADS) {
            editor.putString(KEY_THREADS_TOKEN, encAccess);
            editor.putString(KEY_THREADS_REFRESH, encRefresh);
            editor.putLong(KEY_THREADS_EXPIRY, expiryTime);
        } else {
            editor.putString(KEY_LI_TOKEN, encAccess);
            editor.putString(KEY_LI_REFRESH, encRefresh);
            editor.putLong(KEY_LI_EXPIRY, expiryTime);
        }
        editor.apply();
    }

    public String getOAuthToken(SocialPlatform platform) {
        if (platform == SocialPlatform.FACEBOOK) {
            return getFacebookToken();
        } else if (platform == SocialPlatform.THREADS) {
            return getThreadsToken();
        } else if (platform == SocialPlatform.LINKEDIN) {
            return decryptSecret(prefs.getString(KEY_LI_TOKEN, ""));
        }
        return "";
    }

    public String getOAuthRefreshToken(SocialPlatform platform) {
        if (platform == SocialPlatform.FACEBOOK) {
            return decryptSecret(prefs.getString(KEY_FB_REFRESH, ""));
        } else if (platform == SocialPlatform.THREADS) {
            return getThreadsRefreshToken();
        } else if (platform == SocialPlatform.LINKEDIN) {
            return decryptSecret(prefs.getString(KEY_LI_REFRESH, ""));
        }
        return "";
    }

    public boolean isTokenExpired(SocialPlatform platform) {
        if (platform == SocialPlatform.FACEBOOK) {
            return isFacebookTokenExpired();
        }
        String token = getOAuthToken(platform);
        if (token == null || token.trim().isEmpty()) {
            return true;
        }

        long expiry;
        if (platform == SocialPlatform.THREADS) {
            expiry = prefs.getLong(KEY_THREADS_EXPIRY, 0L);
        } else if (platform == SocialPlatform.LINKEDIN) {
            expiry = prefs.getLong(KEY_LI_EXPIRY, 0L);
        } else {
            return true;
        }

        return isExpiryTimestampExpired(expiry, System.currentTimeMillis());
    }

    public void clearOAuthToken(SocialPlatform platform) {
        if (platform == SocialPlatform.FACEBOOK) {
            clearFacebookToken();
        } else if (platform == SocialPlatform.THREADS) {
            clearThreadsToken();
        } else {
            prefs.edit()
                    .remove(KEY_LI_TOKEN)
                    .remove(KEY_LI_REFRESH)
                    .remove(KEY_LI_EXPIRY)
                    .apply();
        }
    }

    public void saveThreadsToken(String token) {
        String existingUserId = getThreadsUserId();
        String existingUsername = getThreadsUsername();
        String userId = (existingUserId != null && !existingUserId.trim().isEmpty()) ? existingUserId.trim() : "me";
        String username = (existingUsername != null && !existingUsername.trim().isEmpty()) ? existingUsername.trim() : "threads_user";
        saveThreadsAccount(userId, username, token, getThreadsRefreshToken(), 60L * 86400L);
    }

    public void saveThreadsAccount(String userId, String username, String token, String refreshToken, long expiresInSeconds) {
        long expiryTime = System.currentTimeMillis() + (expiresInSeconds * 1000L);
        prefs.edit()
                .putString(KEY_THREADS_TOKEN, encryptSecret(token != null ? token.trim() : ""))
                .putString(KEY_THREADS_REFRESH, encryptSecret(refreshToken != null ? refreshToken.trim() : ""))
                .putString(KEY_THREADS_USER_ID, userId != null ? userId.trim() : "me")
                .putString(KEY_THREADS_USERNAME, username != null ? username.trim() : "")
                .putLong(KEY_THREADS_EXPIRY, expiryTime)
                .apply();
    }

    public String getThreadsToken() {
        return decryptSecret(prefs.getString(KEY_THREADS_TOKEN, ""));
    }

    public String getThreadsRefreshToken() {
        return decryptSecret(prefs.getString(KEY_THREADS_REFRESH, ""));
    }

    public String getThreadsUserId() {
        return prefs.getString(KEY_THREADS_USER_ID, "me");
    }

    public String getThreadsUsername() {
        return prefs.getString(KEY_THREADS_USERNAME, "");
    }

    public boolean isThreadsTokenExpired() {
        return isTokenExpired(SocialPlatform.THREADS);
    }

    public void clearThreadsToken() {
        prefs.edit()
                .remove(KEY_THREADS_TOKEN)
                .remove(KEY_THREADS_REFRESH)
                .remove(KEY_THREADS_EXPIRY)
                .remove(KEY_THREADS_USER_ID)
                .remove(KEY_THREADS_USERNAME)
                .apply();
    }

    // --- Facebook Page Graph API Credentials ---
    public void saveFacebookPageCredentials(String pageId, String pageAccessToken) {
        String cleanPageId = pageId != null ? pageId.trim() : "";
        String cleanToken = pageAccessToken != null ? pageAccessToken.trim() : "";
        prefs.edit()
                .putString(KEY_FB_PAGE_ID, cleanPageId)
                .putString(KEY_FB_PAGE_TOKEN, encryptSecret(cleanToken))
                .remove(KEY_FB_PAGE_EXPIRY)
                .apply();
    }

    public String getFacebookPageToken() {
        String stored = prefs.getString(KEY_FB_PAGE_TOKEN, "");
        if (!stored.isEmpty()) {
            return decryptSecret(stored);
        }
        return getOAuthToken(SocialPlatform.FACEBOOK);
    }

    public void clearFacebookPageCredentials() {
        prefs.edit()
                .remove(KEY_FB_PAGE_ID)
                .remove(KEY_FB_PAGE_TOKEN)
                .remove(KEY_FB_PAGE_EXPIRY)
                .apply();
    }

    // --- F6 Controlled Auto-Reply & Sync State ---
    public boolean isControlledAutoReplyEnabled() {
        return prefs.getBoolean(KEY_CONTROLLED_AUTO_REPLY, true);
    }

    public void setControlledAutoReplyEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_CONTROLLED_AUTO_REPLY, enabled).apply();
    }

    public long getLastCommentSyncTime() {
        return prefs.getLong(KEY_LAST_COMMENT_SYNC_TIME, 0L);
    }

    public void setLastCommentSyncTime(long timestampMillis) {
        prefs.edit().putLong(KEY_LAST_COMMENT_SYNC_TIME, timestampMillis).apply();
    }

    public long getLastAnalyticsSyncTime() {
        return prefs.getLong("last_analytics_sync_time", 0L);
    }

    public void setLastAnalyticsSyncTime(long timestampMillis) {
        prefs.edit().putLong("last_analytics_sync_time", timestampMillis).apply();
    }

    public void saveFacebookPageId(String pageId) {
        prefs.edit().putString(KEY_FB_PAGE_ID, pageId != null ? pageId.trim() : "").apply();
    }

    public void saveThreadsUserId(String userId) {
        prefs.edit().putString(KEY_THREADS_USER_ID, userId != null ? userId.trim() : "me").apply();
    }
    public long getDailyTokenLimit() { return prefs.getLong("f78_daily_token_limit", 0L); }
    public java.math.BigDecimal getMonthlyCostLimit() {
        try { return new java.math.BigDecimal(prefs.getString("f78_monthly_cost_limit", "0")); }
        catch (NumberFormatException error) { return java.math.BigDecimal.ZERO; }
    }
    public void saveBudgetLimits(long tokens, java.math.BigDecimal cost) {
        if (tokens < 0 || cost == null || cost.signum() < 0) throw new IllegalArgumentException("Invalid budget");
        prefs.edit().putLong("f78_daily_token_limit", tokens)
                .putString("f78_monthly_cost_limit", cost.toPlainString()).apply();
    }
    public boolean hasSavedFacebookPageToken() {
        return !prefs.getString(KEY_FB_PAGE_TOKEN, "").isEmpty();
    }

}
