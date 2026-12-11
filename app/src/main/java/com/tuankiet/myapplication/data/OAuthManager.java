package com.tuankiet.myapplication.data;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.StringRes;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.content.ContextCompat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.BuildConfig;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.NotificationHelper;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class OAuthManager {

    public interface OAuthCallback {
        void onSuccess(SocialPlatform platform, String message);
        void onError(String errorMessage);
        default void onUnverified(SocialPlatform platform, String message) {
            onError(message);
        }
    }

    public enum TokenVerificationStatus {
        VERIFIED,
        UNVERIFIED_TRANSIENT,
        EXPIRED_AUTH
    }

    public static final long SHORT_LIVED_EXPIRES_IN_SECONDS = 3600L;
    public static final long LONG_LIVED_EXPIRES_IN_SECONDS = 60L * 86400L;

    private static final String OAUTH_REDIRECT_URI = "https://kikimeomeo.github.io/social-ai-agent-nhom4/oauth-callback.html";

    public static String getMetaAppId() {
        return BuildConfig.META_APP_ID != null ? BuildConfig.META_APP_ID.trim() : "";
    }

    public static String getMetaAppSecret() {
        return BuildConfig.META_APP_SECRET != null ? BuildConfig.META_APP_SECRET.trim() : "";
    }

    public static String getThreadsAppId() {
        return BuildConfig.THREADS_APP_ID != null ? BuildConfig.THREADS_APP_ID.trim() : "";
    }

    public static String getThreadsAppSecret() {
        return BuildConfig.THREADS_APP_SECRET != null ? BuildConfig.THREADS_APP_SECRET.trim() : "";
    }

    private static OAuthManager instance;
    private final Context context;
    private final OkHttpClient httpClient;
    private final Handler mainHandler;

    private OAuthManager(Context context) {
        this.context = context.getApplicationContext();
        this.httpClient = new OkHttpClient();
        this.mainHandler = new Handler(Looper.getMainLooper());
    }

    private String str(@StringRes int resId, Object... args) {
        Context localized = ContextCompat.getContextForLanguage(context);
        return args.length > 0 ? localized.getString(resId, args) : localized.getString(resId);
    }

    private void postError(OAuthCallback callback, String message) {
        if (callback != null) {
            mainHandler.post(() -> callback.onError(message));
        }
    }

    private void postUnverified(OAuthCallback callback, SocialPlatform platform, String message) {
        if (callback != null) {
            mainHandler.post(() -> callback.onUnverified(platform, message));
        }
    }

    private void postSuccess(OAuthCallback callback, SocialPlatform platform, String message) {
        if (callback != null) {
            mainHandler.post(() -> callback.onSuccess(platform, message));
        }
    }

    public static synchronized OAuthManager getInstance(Context context) {
        if (instance == null) {
            instance = new OAuthManager(context);
        }
        return instance;
    }

    /**
     * Mở giao diện OAuth 2.0 trên trình duyệt hệ thống qua Chrome Custom Tabs
     */
    public void launchOAuth(Activity activity, SocialPlatform platform) {
        String authUrl;
        if (platform == SocialPlatform.FACEBOOK) {
            String appId = getMetaAppId();
            if (appId.isEmpty()) {
                Toast.makeText(activity,
                        str(R.string.f1_missing_meta_app_id),
                        Toast.LENGTH_LONG).show();
                return;
            }
            String responseType = getMetaAppSecret().isEmpty() ? "token" : "code";
            authUrl = "https://www.facebook.com/v19.0/dialog/oauth?" +
                    "client_id=" + Uri.encode(appId) +
                    "&redirect_uri=" + Uri.encode(OAUTH_REDIRECT_URI) +
                    "&scope=" + Uri.encode("pages_manage_posts,pages_read_engagement,pages_show_list,pages_read_user_content,public_profile") +
                    "&response_type=" + responseType +
                    "&state=facebook";
        } else {
            String appId = getThreadsAppId();
            if (appId.isEmpty()) {
                Toast.makeText(activity,
                        str(R.string.f1_missing_threads_app_id),
                        Toast.LENGTH_LONG).show();
                return;
            }
            String responseType = getThreadsAppSecret().isEmpty() ? "token" : "code";
            authUrl = "https://threads.net/oauth/authorize?" +
                    "client_id=" + Uri.encode(appId) +
                    "&redirect_uri=" + Uri.encode(OAUTH_REDIRECT_URI) +
                    "&scope=" + Uri.encode("threads_basic,threads_content_publish,threads_read_replies,threads_manage_replies,threads_manage_insights") +
                    "&response_type=" + responseType +
                    "&state=threads";
        }

        try {
            CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder().build();
            customTabsIntent.launchUrl(activity, Uri.parse(authUrl));
        } catch (Exception e) {
            try {
                Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
                activity.startActivity(browserIntent);
            } catch (Exception ex) {
                Toast.makeText(activity, str(R.string.f1_browser_open_error, ex.getMessage()), Toast.LENGTH_SHORT).show();
            }
        }
    }

    /**
     * Xử lý Deep Link OAuth callback khi trình duyệt redirect về socialai://oauth-callback
     */
    public boolean handleDeepLinkCallback(Uri uri, OAuthCallback callback) {
        if (uri == null) {
            return false;
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();

        if (!"socialai".equalsIgnoreCase(scheme) || !"oauth-callback".equalsIgnoreCase(host)) {
            return false;
        }

        // Kiểm tra lỗi từ phía Meta OAuth
        String error = uri.getQueryParameter("error");
        String errorDesc = uri.getQueryParameter("error_description");
        if (error != null) {
            String message = (errorDesc != null && !errorDesc.isEmpty())
                    ? errorDesc
                    : str(R.string.f1_oauth_user_denied, error);
            if (callback != null) {
                callback.onError(message);
            }
            return true;
        }

        String state = uri.getQueryParameter("state");
        String code = uri.getQueryParameter("code");
        String accessToken = uri.getQueryParameter("access_token");

        // Parse fragment (implicit grant: #access_token=...&expires_in=...&state=...)
        String fragment = uri.getFragment();
        if (fragment != null && !fragment.isEmpty()) {
            String[] pairs = fragment.split("&");
            for (String pair : pairs) {
                int idx = pair.indexOf("=");
                if (idx > 0) {
                    String key = pair.substring(0, idx);
                    String val = Uri.decode(pair.substring(idx + 1));
                    if ("access_token".equalsIgnoreCase(key) && (accessToken == null || accessToken.isEmpty())) {
                        accessToken = val;
                    } else if ("state".equalsIgnoreCase(key) && (state == null || state.isEmpty())) {
                        state = val;
                    }
                }
            }
        }

        SocialPlatform platform = SocialPlatform.FACEBOOK;
        if ("threads".equalsIgnoreCase(state)) {
            platform = SocialPlatform.THREADS;
        }

        if (accessToken != null && !accessToken.trim().isEmpty()) {
            if (platform == SocialPlatform.THREADS) {
                fetchAndSaveThreadsProfile(accessToken.trim(), callback);
            } else {
                fetchAndSaveFacebookProfile(accessToken.trim(), callback);
            }
            return true;
        }

        if (code != null && !code.trim().isEmpty()) {
            if (platform == SocialPlatform.THREADS) {
                exchangeThreadsCode(code.trim(), callback);
            } else {
                exchangeFacebookCode(code.trim(), callback);
            }
            return true;
        }

        if (callback != null) {
            callback.onError(str(R.string.f1_oauth_missing_code_or_token));
        }
        return true;
    }

    /**
     * Xác minh và lưu trữ thông tin tài khoản Facebook Page từ Access Token
     */
    public void fetchAndSaveFacebookProfile(String accessToken, OAuthCallback callback) {
        fetchAndSaveFacebookProfile(accessToken, null, LONG_LIVED_EXPIRES_IN_SECONDS, callback);
    }

    public void fetchAndSaveFacebookProfile(String accessToken, long expiresInSeconds, OAuthCallback callback) {
        fetchAndSaveFacebookProfile(accessToken, null, expiresInSeconds, callback);
    }

    public void fetchAndSaveFacebookProfile(String accessToken, String expectedPageId, long expiresInSeconds, OAuthCallback callback) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f1_fb_invalid_token));
            return;
        }

        final String cleanToken = accessToken.trim();
        final String cleanExpectedPageId = expectedPageId != null ? expectedPageId.trim() : "";
        final long safeExpiresIn = expiresInSeconds > 0 ? expiresInSeconds : LONG_LIVED_EXPIRES_IN_SECONDS;
        String accountsUrl = "https://graph.facebook.com/v19.0/me/accounts?fields=id,name,access_token,category,followers_count&access_token=" + Uri.encode(cleanToken);

        Request request = new Request.Builder().url(accountsUrl).get().build();
        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f1_fb_connect_error, e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        try {
                            String json = resp.body().string();
                            JsonObject root = JsonParser.parseString(json).getAsJsonObject();

                            if (root.has("data")) {
                                JsonArray data = root.getAsJsonArray("data");
                                JsonObject matchedPage = null;
                                if (!cleanExpectedPageId.isEmpty()) {
                                    for (int i = 0; i < data.size(); i++) {
                                        JsonObject candidate = data.get(i).getAsJsonObject();
                                        String candidateId = candidate.has("id") && !candidate.get("id").isJsonNull()
                                                ? candidate.get("id").getAsString() : "";
                                        if (cleanExpectedPageId.equals(candidateId)) {
                                            matchedPage = candidate;
                                            break;
                                        }
                                    }
                                } else if (data.size() > 0) {
                                    matchedPage = data.get(0).getAsJsonObject();
                                }

                                if (matchedPage != null) {
                                    String pageId = matchedPage.has("id") ? matchedPage.get("id").getAsString() : cleanExpectedPageId;
                                    String pageName = matchedPage.has("name") ? matchedPage.get("name").getAsString() : "Facebook Page";
                                    String finalToken = matchedPage.has("access_token") ? matchedPage.get("access_token").getAsString() : cleanToken;
                                    int followers = matchedPage.has("followers_count") ? matchedPage.get("followers_count").getAsInt() : 0;
                                    saveFacebookFallback(finalToken, pageName, pageId, followers, safeExpiresIn, callback);
                                    return;
                                }
                            }
                            // User token có 0 page hoặc cần kiểm tra trực tiếp theo Page ID / /me
                            fetchFacebookPageDirectProfile(cleanToken, cleanExpectedPageId, safeExpiresIn, callback);
                        } catch (Exception ex) {
                            fetchFacebookPageDirectProfile(cleanToken, cleanExpectedPageId, safeExpiresIn, callback);
                        }
                    } else {
                        // Page Access Token không hỗ trợ /me/accounts -> fallback sang /{pageId} hoặc /me
                        fetchFacebookPageDirectProfile(cleanToken, cleanExpectedPageId, safeExpiresIn, callback);
                    }
                }
            }
        });
    }

    private void fetchFacebookPageDirectProfile(String cleanToken, String expectedPageId, long expiresInSeconds, OAuthCallback callback) {
        String targetNode = (expectedPageId != null && !expectedPageId.trim().isEmpty()) ? Uri.encode(expectedPageId.trim()) : "me";
        String meUrl = "https://graph.facebook.com/v19.0/" + targetNode + "?fields=id,name,followers_count&access_token=" + Uri.encode(cleanToken);
        Request meReq = new Request.Builder().url(meUrl).get().build();
        httpClient.newCall(meReq).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f1_fb_me_connect_error, e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String pageId = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "";
                            String pageName = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : "Facebook Page";
                            int followers = obj.has("followers_count") && !obj.get("followers_count").isJsonNull() ? obj.get("followers_count").getAsInt() : 0;
                            if (pageId.isEmpty()) {
                                postError(callback, str(R.string.f1_fb_missing_page_id));
                                return;
                            }
                            saveFacebookFallback(cleanToken, pageName, pageId, followers, expiresInSeconds, callback);
                        } catch (Exception e) {
                            postError(callback, str(R.string.f1_fb_parse_error, e.getMessage()));
                        }
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : str(R.string.f1_http_error_code, resp.code());
                        postError(callback, str(R.string.f1_fb_token_rejected, err));
                    }
                }
            }
        });
    }

    private void saveFacebookFallback(String token, String pageName, String pageId, int followers, long expiresInSeconds, OAuthCallback callback) {
        SecurePreferenceManager.getInstance(context).saveFacebookToken(pageId, pageName, token, expiresInSeconds);

        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);
        SocialAccount fbAcc = new SocialAccount(
                "acc_fb_1",
                SocialPlatform.FACEBOOK,
                pageName,
                "@" + pageId,
                true,
                Math.max(0, followers),
                "F",
                str(R.string.f1_fb_status_connected)
        );
        dbHelper.insertOrUpdateAccount(fbAcc);

        postSuccess(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_connect_success, pageName));
    }

    /**
     * Xác minh và lưu trữ thông tin tài khoản Threads từ Access Token
     */
    public void fetchAndSaveThreadsProfile(String accessToken, OAuthCallback callback) {
        fetchAndSaveThreadsProfile(accessToken, LONG_LIVED_EXPIRES_IN_SECONDS, callback);
    }

    public void fetchAndSaveThreadsProfile(String accessToken, long expiresInSeconds, OAuthCallback callback) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f1_threads_invalid_token));
            return;
        }

        final String cleanToken = accessToken.trim();
        final long safeExpiresIn = expiresInSeconds > 0 ? expiresInSeconds : LONG_LIVED_EXPIRES_IN_SECONDS;
        String meUrl = "https://graph.threads.net/v1.0/me?fields=id,username&access_token=" + Uri.encode(cleanToken);

        Request request = new Request.Builder().url(meUrl).get().build();
        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f1_threads_connect_error, e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject root = JsonParser.parseString(rawBody).getAsJsonObject();
                            String userId = root.has("id") && !root.get("id").isJsonNull() ? root.get("id").getAsString().trim() : "";
                            String username = root.has("username") && !root.get("username").isJsonNull() ? root.get("username").getAsString().trim() : "";
                            if (userId.isEmpty() || username.isEmpty()) {
                                postError(callback, str(R.string.f1_threads_parse_error, rawBody));
                                return;
                            }
                            saveThreadsFallback(cleanToken, userId, username, 0, safeExpiresIn, callback);
                        } catch (Exception ex) {
                            postError(callback, str(R.string.f1_threads_parse_error, ex.getMessage()));
                        }
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : str(R.string.f1_http_error_code, resp.code());
                        postError(callback, str(R.string.f1_threads_token_rejected, err));
                    }
                }
            }
        });
    }

    private void saveThreadsFallback(String token, String userId, String username, int followers, long expiresInSeconds, OAuthCallback callback) {
        SecurePreferenceManager.getInstance(context).saveThreadsAccount(userId, username, token, "", expiresInSeconds);

        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);
        SocialAccount thAcc = new SocialAccount(
                "acc_threads_1",
                SocialPlatform.THREADS,
                username,
                "@" + username,
                true,
                Math.max(0, followers),
                "T",
                str(R.string.f1_threads_status_connected)
        );
        dbHelper.insertOrUpdateAccount(thAcc);

        postSuccess(callback, SocialPlatform.THREADS, str(R.string.f1_threads_connect_success, username));
    }

    private void exchangeThreadsCode(String code, OAuthCallback callback) {
        String appId = getThreadsAppId();
        String appSecret = getThreadsAppSecret();
        if (appId.isEmpty() || appSecret.isEmpty()) {
            postError(callback, str(R.string.f1_threads_missing_app_secret));
            return;
        }

        RequestBody body = new FormBody.Builder()
                .add("client_id", appId)
                .add("client_secret", appSecret)
                .add("grant_type", "authorization_code")
                .add("redirect_uri", OAUTH_REDIRECT_URI)
                .add("code", code)
                .build();
        Request request = new Request.Builder()
                .url("https://graph.threads.net/oauth/access_token")
                .post(body)
                .build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f1_threads_code_error, e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String shortToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                    ? obj.get("access_token").getAsString() : "";
                            long parsedShortExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                    ? obj.get("expires_in").getAsLong() : 0L;
                            long shortExpiresIn = resolveShortLivedExpiresIn(parsedShortExp);
                            if (!shortToken.isEmpty()) {
                                exchangeThreadsLongLivedToken(shortToken, shortExpiresIn, appSecret, callback);
                                return;
                            }
                        } catch (Exception ignored) {}
                    }
                    String err = !rawBody.isEmpty() ? rawBody : str(R.string.f1_http_error_code, resp.code());
                    postError(callback, str(R.string.f1_threads_token_exchange_failed, err));
                }
            }
        });
    }

    private void exchangeThreadsLongLivedToken(String shortToken, long shortExpiresIn, String appSecret, OAuthCallback callback) {
        String longLivedUrl = "https://graph.threads.net/access_token?" +
                "grant_type=th_exchange_token" +
                "&client_secret=" + Uri.encode(appSecret) +
                "&access_token=" + Uri.encode(shortToken);
        Request request = new Request.Builder().url(longLivedUrl).get().build();
        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                fetchAndSaveThreadsProfile(shortToken, shortExpiresIn, callback);
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String longToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                    ? obj.get("access_token").getAsString() : "";
                            long parsedLongExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                    ? obj.get("expires_in").getAsLong() : 0L;
                            long longExpiresIn = resolveLongLivedExpiresIn(parsedLongExp);
                            if (!longToken.isEmpty()) {
                                fetchAndSaveThreadsProfile(longToken, longExpiresIn, callback);
                                return;
                            }
                        } catch (Exception ignored) {}
                    }
                }
                fetchAndSaveThreadsProfile(shortToken, shortExpiresIn, callback);
            }
        });
    }

    private void exchangeFacebookCode(String code, OAuthCallback callback) {
        String appId = getMetaAppId();
        String appSecret = getMetaAppSecret();
        if (appId.isEmpty() || appSecret.isEmpty()) {
            postError(callback, str(R.string.f1_fb_missing_app_secret));
            return;
        }

        String tokenUrl = "https://graph.facebook.com/v19.0/oauth/access_token?" +
                "client_id=" + Uri.encode(appId) +
                "&redirect_uri=" + Uri.encode(OAUTH_REDIRECT_URI) +
                "&client_secret=" + Uri.encode(appSecret) +
                "&code=" + Uri.encode(code);
        Request request = new Request.Builder().url(tokenUrl).get().build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f1_fb_code_error, e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String shortToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                    ? obj.get("access_token").getAsString() : "";
                            long parsedShortExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                    ? obj.get("expires_in").getAsLong() : 0L;
                            long shortExpiresIn = resolveShortLivedExpiresIn(parsedShortExp);
                            if (!shortToken.isEmpty()) {
                                exchangeFacebookLongLivedToken(shortToken, shortExpiresIn, appId, appSecret, callback);
                                return;
                            }
                        } catch (Exception ignored) {}
                    }
                    String err = !rawBody.isEmpty() ? rawBody : str(R.string.f1_http_error_code, resp.code());
                    postError(callback, str(R.string.f1_fb_token_exchange_failed, err));
                }
            }
        });
    }

    private void exchangeFacebookLongLivedToken(String shortToken, long shortExpiresIn, String appId, String appSecret, OAuthCallback callback) {
        String longLivedUrl = "https://graph.facebook.com/v19.0/oauth/access_token?" +
                "grant_type=fb_exchange_token" +
                "&client_id=" + Uri.encode(appId) +
                "&client_secret=" + Uri.encode(appSecret) +
                "&fb_exchange_token=" + Uri.encode(shortToken);
        Request request = new Request.Builder().url(longLivedUrl).get().build();
        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                fetchAndSaveFacebookProfile(shortToken, shortExpiresIn, callback);
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String longToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                    ? obj.get("access_token").getAsString() : "";
                            long parsedLongExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                    ? obj.get("expires_in").getAsLong() : 0L;
                            long longExpiresIn = resolveLongLivedExpiresIn(parsedLongExp);
                            if (!longToken.isEmpty()) {
                                fetchAndSaveFacebookProfile(longToken, longExpiresIn, callback);
                                return;
                            }
                        } catch (Exception ignored) {}
                    }
                }
                fetchAndSaveFacebookProfile(shortToken, shortExpiresIn, callback);
            }
        });
    }

    /**
     * Kết nối thủ công tài khoản Facebook với Page ID & Page Access Token
     */
    public void connectFacebookWithToken(String pageId, String pageAccessToken, OAuthCallback callback) {
        if (pageAccessToken == null || pageAccessToken.trim().isEmpty()) {
            if (callback != null) callback.onError(str(R.string.f1_enter_fb_token));
            return;
        }
        String cleanPageId = pageId != null ? pageId.trim() : "";
        fetchAndSaveFacebookProfile(pageAccessToken.trim(), cleanPageId, LONG_LIVED_EXPIRES_IN_SECONDS, callback);
    }

    /**
     * Kết nối thủ công tài khoản Threads với User Access Token
     */
    public void connectThreadsWithToken(String accessToken, OAuthCallback callback) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            if (callback != null) callback.onError(str(R.string.f1_enter_threads_token));
            return;
        }
        fetchAndSaveThreadsProfile(accessToken.trim(), callback);
    }

    /**
     * Tự động kiểm tra và làm mới Token khi khởi động app (F1).
     * Nếu token hết hạn hoặc bị thu hồi sẽ cập nhật trạng thái và báo người dùng kết nối lại.
     */
    public void autoCheckAndRefreshTokensOnStartup(OAuthCallback callback) {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(context);
        String fbToken = prefs.getFacebookToken();
        if (fbToken == null || fbToken.trim().isEmpty()) {
            fbToken = prefs.getFacebookPageToken();
        }
        if (fbToken != null && !fbToken.trim().isEmpty()) {
            checkAndRefreshTokenIfNeeded(SocialPlatform.FACEBOOK, new OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (callback != null) callback.onSuccess(platform, message);
                }

                @Override
                public void onUnverified(SocialPlatform platform, String message) {
                    if (callback != null) callback.onUnverified(platform, message);
                }

                @Override
                public void onError(String errorMessage) {
                    NotificationHelper.showNotification(
                            context,
                            str(R.string.f1_notif_fb_expired_title),
                            str(R.string.f1_notif_fb_expired_body)
                    );
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        }

        String threadsToken = prefs.getThreadsToken();
        if (threadsToken != null && !threadsToken.trim().isEmpty()) {
            checkAndRefreshTokenIfNeeded(SocialPlatform.THREADS, new OAuthCallback() {
                @Override
                public void onSuccess(SocialPlatform platform, String message) {
                    if (callback != null) callback.onSuccess(platform, message);
                }

                @Override
                public void onUnverified(SocialPlatform platform, String message) {
                    if (callback != null) callback.onUnverified(platform, message);
                }

                @Override
                public void onError(String errorMessage) {
                    NotificationHelper.showNotification(
                            context,
                            str(R.string.f1_notif_threads_expired_title),
                            str(R.string.f1_notif_threads_expired_body)
                    );
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        }
    }

    /**
     * Kiểm tra trạng thái Token và tự động làm mới (Refresh Token) theo quy chuẩn F1
     */
    public void checkAndRefreshTokenIfNeeded(SocialPlatform platform, OAuthCallback callback) {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(context);
        String timeStr = new SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).format(new Date());

        if (platform == SocialPlatform.THREADS) {
            String token = prefs.getThreadsToken();
            if (token == null || token.trim().isEmpty()) {
                if (callback != null) callback.onError(str(R.string.f1_threads_token_not_configured));
                return;
            }

            final String cleanToken = token.trim();
            String refreshUrl = "https://graph.threads.net/refresh_access_token?grant_type=th_refresh_token&access_token=" + Uri.encode(cleanToken);
            Request request = new Request.Builder().url(refreshUrl).get().build();

            httpClient.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    updateAccountStatus(SocialPlatform.THREADS, false, str(R.string.f1_status_unverified_network, timeStr));
                    postUnverified(callback, SocialPlatform.THREADS, str(R.string.f1_threads_unverified_network));
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    try (Response resp = response) {
                        String rawBody = resp.body() != null ? resp.body().string() : "";
                        if (resp.isSuccessful() && !rawBody.isEmpty()) {
                            try {
                                JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                                String newToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                        ? obj.get("access_token").getAsString() : cleanToken;
                                long parsedExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                        ? obj.get("expires_in").getAsLong() : 0L;
                                long expiresIn = resolveLongLivedExpiresIn(parsedExp);

                                prefs.saveThreadsAccount(prefs.getThreadsUserId(), prefs.getThreadsUsername(), newToken, "", expiresIn);
                                updateAccountStatus(SocialPlatform.THREADS, true, str(R.string.f1_status_auto_refreshed, timeStr));

                                postSuccess(callback, SocialPlatform.THREADS, str(R.string.f1_threads_refresh_success, expiresIn / 86400L));
                            } catch (Exception e) {
                                updateAccountStatus(SocialPlatform.THREADS, false, str(R.string.f1_status_unverified_response, timeStr));
                                postUnverified(callback, SocialPlatform.THREADS, str(R.string.f1_token_refresh_parse_error, e.getMessage()));
                            }
                        } else {
                            // refresh_access_token trả 400 khi token mới tạo chưa đủ 24h -> kiểm tra lại bằng /me, không tự xoá token
                            verifyThreadsTokenWithMe(cleanToken, timeStr, callback);
                        }
                    }
                }
            });

        } else if (platform == SocialPlatform.FACEBOOK) {
            String token = prefs.getFacebookToken();
            if (token == null || token.trim().isEmpty()) {
                token = prefs.getFacebookPageToken();
            }
            if (token == null || token.trim().isEmpty()) {
                if (callback != null) callback.onError(str(R.string.f1_fb_token_not_configured));
                return;
            }

            final String cleanToken = token.trim();
            String appId = getMetaAppId();
            String appSecret = getMetaAppSecret();

            if (!appId.isEmpty() && !appSecret.isEmpty()) {
                String exchangeUrl = "https://graph.facebook.com/v19.0/oauth/access_token?"
                        + "grant_type=fb_exchange_token"
                        + "&client_id=" + Uri.encode(appId)
                        + "&client_secret=" + Uri.encode(appSecret)
                        + "&fb_exchange_token=" + Uri.encode(cleanToken);
                Request exchangeReq = new Request.Builder().url(exchangeUrl).get().build();
                httpClient.newCall(exchangeReq).enqueue(new Callback() {
                    @Override
                    public void onFailure(Call call, IOException e) {
                        updateAccountStatus(SocialPlatform.FACEBOOK, false, str(R.string.f1_status_unverified_network, timeStr));
                        postUnverified(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_unverified_network));
                    }

                    @Override
                    public void onResponse(Call call, Response response) throws IOException {
                        try (Response resp = response) {
                            int code = resp.code();
                            String rawBody = resp.body() != null ? resp.body().string() : "";
                            if (resp.isSuccessful() && !rawBody.isEmpty()) {
                                try {
                                    JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                                    String newToken = obj.has("access_token") && !obj.get("access_token").isJsonNull()
                                            ? obj.get("access_token").getAsString() : "";
                                    long parsedExp = obj.has("expires_in") && !obj.get("expires_in").isJsonNull()
                                            ? obj.get("expires_in").getAsLong() : 0L;
                                    long expiresIn = resolveLongLivedExpiresIn(parsedExp);
                                    if (!newToken.isEmpty()) {
                                        prefs.updateFacebookTokenExpiry(newToken, expiresIn);
                                        updateAccountStatus(SocialPlatform.FACEBOOK, true, str(R.string.f1_status_auto_refreshed, timeStr));
                                        postSuccess(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_refresh_success, expiresIn / 86400L));
                                        return;
                                    }
                                } catch (Exception ignored) {}
                            }
                            TokenVerificationStatus status = classifyTokenCheckResponse(code, rawBody);
                            if (status == TokenVerificationStatus.EXPIRED_AUTH) {
                                prefs.markTokenExpired(SocialPlatform.FACEBOOK);
                                updateAccountStatus(SocialPlatform.FACEBOOK, false, str(R.string.f1_status_token_expired));
                                postError(callback, str(R.string.f1_fb_token_expired_msg));
                            } else {
                                verifyFacebookTokenWithMe(cleanToken, timeStr, callback);
                            }
                        }
                    }
                });
            } else {
                verifyFacebookTokenWithMe(cleanToken, timeStr, callback);
            }
        }
    }

    private void verifyFacebookTokenWithMe(String cleanToken, String timeStr, OAuthCallback callback) {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(context);
        String checkUrl = "https://graph.facebook.com/v19.0/me?access_token=" + Uri.encode(cleanToken);
        Request request = new Request.Builder().url(checkUrl).get().build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                updateAccountStatus(SocialPlatform.FACEBOOK, false, str(R.string.f1_status_unverified_network, timeStr));
                postUnverified(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_unverified_network));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    int code = resp.code();
                    String errBody = (!resp.isSuccessful() && resp.body() != null) ? resp.body().string() : "";
                    TokenVerificationStatus status = classifyTokenCheckResponse(code, errBody);
                    if (status == TokenVerificationStatus.VERIFIED) {
                        if (prefs.isFacebookTokenExpired()) {
                            prefs.updateFacebookTokenExpiry(null, LONG_LIVED_EXPIRES_IN_SECONDS);
                        }
                        updateAccountStatus(SocialPlatform.FACEBOOK, true, str(R.string.f1_status_token_valid, timeStr));
                        postSuccess(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_token_valid));
                    } else if (status == TokenVerificationStatus.EXPIRED_AUTH) {
                        prefs.markTokenExpired(SocialPlatform.FACEBOOK);
                        updateAccountStatus(SocialPlatform.FACEBOOK, false, str(R.string.f1_status_token_expired));
                        postError(callback, str(R.string.f1_fb_token_expired_msg));
                    } else {
                        updateAccountStatus(SocialPlatform.FACEBOOK, false, str(R.string.f1_status_unverified_http, timeStr, code));
                        postUnverified(callback, SocialPlatform.FACEBOOK, str(R.string.f1_fb_unverified_http, code));
                    }
                }
            }
        });
    }

    private void verifyThreadsTokenWithMe(String cleanToken, String timeStr, OAuthCallback callback) {
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(context);
        String meUrl = "https://graph.threads.net/v1.0/me?fields=id,username&access_token=" + Uri.encode(cleanToken);
        Request meReq = new Request.Builder().url(meUrl).get().build();

        httpClient.newCall(meReq).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                updateAccountStatus(SocialPlatform.THREADS, false, str(R.string.f1_status_unverified_network, timeStr));
                postUnverified(callback, SocialPlatform.THREADS, str(R.string.f1_threads_unverified_network));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    int code = resp.code();
                    String errBody = (!resp.isSuccessful() && resp.body() != null) ? resp.body().string() : "";
                    TokenVerificationStatus status = classifyTokenCheckResponse(code, errBody);
                    if (status == TokenVerificationStatus.VERIFIED) {
                        updateAccountStatus(SocialPlatform.THREADS, true, str(R.string.f1_status_token_valid, timeStr));
                        postSuccess(callback, SocialPlatform.THREADS, str(R.string.f1_threads_token_valid));
                    } else if (status == TokenVerificationStatus.EXPIRED_AUTH) {
                        prefs.markTokenExpired(SocialPlatform.THREADS);
                        updateAccountStatus(SocialPlatform.THREADS, false, str(R.string.f1_status_token_expired));
                        postError(callback, str(R.string.f1_threads_token_expired_msg));
                    } else {
                        updateAccountStatus(SocialPlatform.THREADS, false, str(R.string.f1_status_unverified_http, timeStr, code));
                        postUnverified(callback, SocialPlatform.THREADS, str(R.string.f1_threads_unverified_http, code));
                    }
                }
            }
        });
    }

    public static long resolveShortLivedExpiresIn(long parsedExpiresIn) {
        return parsedExpiresIn > 0 ? parsedExpiresIn : SHORT_LIVED_EXPIRES_IN_SECONDS;
    }

    public static long resolveLongLivedExpiresIn(long parsedExpiresIn) {
        return parsedExpiresIn > 0 ? parsedExpiresIn : LONG_LIVED_EXPIRES_IN_SECONDS;
    }

    public static TokenVerificationStatus classifyTokenCheckResponse(int statusCode, String responseBody) {
        if (statusCode >= 200 && statusCode < 300) {
            return TokenVerificationStatus.VERIFIED;
        }
        if (isTokenAuthExpiredError(statusCode, responseBody)) {
            return TokenVerificationStatus.EXPIRED_AUTH;
        }
        return TokenVerificationStatus.UNVERIFIED_TRANSIENT;
    }

    public static boolean isTokenAuthExpiredError(int statusCode, String responseBody) {
        if (statusCode == 401) {
            return true;
        }
        if (responseBody == null || responseBody.trim().isEmpty()) {
            return false;
        }
        String lower = responseBody.toLowerCase(Locale.ROOT);
        return lower.contains("\"code\":190")
                || lower.contains("\"code\": 190")
                || lower.contains("session has expired")
                || lower.contains("error validating access token");
    }

    private void updateAccountStatus(SocialPlatform platform, boolean isConnected, String statusMsg) {
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);
        List<SocialAccount> accounts = dbHelper.getAllAccounts();
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == platform) {
                acc.setConnected(isConnected);
                acc.setStatusMessage(statusMsg);
                dbHelper.insertOrUpdateAccount(acc);
                break;
            }
        }
    }

    /**
     * Ngắt kết nối kênh và xoá sạch dữ liệu token đã lưu theo quy chuẩn F1
     */
    public void disconnectChannel(SocialPlatform platform) {
        SecurePreferenceManager.getInstance(context).clearOAuthToken(platform);
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);
        List<SocialAccount> accounts = dbHelper.getAllAccounts();
        for (SocialAccount acc : accounts) {
            if (acc.getPlatform() == platform) {
                acc.setConnected(false);
                acc.setStatusMessage(str(R.string.f1_status_disconnected));
                dbHelper.insertOrUpdateAccount(acc);
                break;
            }
        }
    }
}
