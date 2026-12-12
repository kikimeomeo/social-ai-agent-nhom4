package com.tuankiet.myapplication.util;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.agent.CommentSafetyPolicy;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.CommentItem;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class RealSocialPublisher {

    public interface ApiPublishCallback {
        void onSuccess(String realPostUrl, String postId);
        void onError(String errorMessage);
    }

    public interface FetchCommentsCallback {
        void onResult(int newCommentsCount, String message);
    }

    public interface OnCommentsUpdatedListener {
        void onCommentsUpdated();
    }

    public static class SyncResult {
        public final int newCommentsCount;
        public final int autoRepliedCount;
        public final int blockedCount;
        public final String statusMessage;

        public SyncResult(int newCommentsCount, int autoRepliedCount, int blockedCount, String statusMessage) {
            this.newCommentsCount = newCommentsCount;
            this.autoRepliedCount = autoRepliedCount;
            this.blockedCount = blockedCount;
            this.statusMessage = statusMessage;
        }
    }

    private static final OkHttpClient client = new OkHttpClient();
    private static volatile Handler mainHandler;
    private static volatile Context appContext;
    private static final Set<String> botPublishedReplyIds = Collections.synchronizedSet(new HashSet<>());
    private static boolean isAutoScannerRunning = false;
    private static final AtomicBoolean isScanningInProgress = new AtomicBoolean(false);
    private static boolean hasShownPermissionHint = false;
    private static OnCommentsUpdatedListener commentsUpdatedListener;

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            synchronized (RealSocialPublisher.class) {
                h = mainHandler;
                if (h == null) {
                    h = new Handler(Looper.getMainLooper());
                    mainHandler = h;
                }
            }
        }
        return h;
    }

    private static void captureContext(Context context) {
        if (context != null) {
            appContext = context.getApplicationContext();
        }
    }

    private static String str(@StringRes int resId, String fallback, Object... args) {
        return str(appContext, resId, fallback, args);
    }

    private static String str(Context context, @StringRes int resId, String fallback, Object... args) {
        Context ctx = context != null ? context : appContext;
        if (ctx != null) {
            try {
                Context localized = ContextCompat.getContextForLanguage(ctx);
                return args.length > 0 ? localized.getString(resId, args) : localized.getString(resId);
            } catch (Exception ignored) {}
        }
        return args.length > 0 ? String.format(Locale.ROOT, fallback, args) : fallback;
    }

    private static void postSuccess(ApiPublishCallback callback, String postUrl, String postId) {
        if (callback != null) {
            getMainHandler().post(() -> callback.onSuccess(postUrl, postId));
        }
    }

    private static void postError(ApiPublishCallback callback, String errorMessage) {
        if (callback != null) {
            getMainHandler().post(() -> callback.onError(errorMessage));
        }
    }

    public static void setOnCommentsUpdatedListener(OnCommentsUpdatedListener listener) {
        commentsUpdatedListener = listener;
    }

    public static void notifyCommentsUpdated() {
        getMainHandler().post(() -> {
            if (commentsUpdatedListener != null) {
                commentsUpdatedListener.onCommentsUpdated();
            }
        });
    }

    /**
     * BỘ QUÉT BÌNH LUẬN TỰ ĐỘNG KHI APP ĐANG MỞ (KẾT HỢP CÙNG CommentSyncWorker ĐỊNH KỲ)
     */
    public static void startAutoCommentScanner(Context context) {
        if (isAutoScannerRunning || context == null) return;
        isAutoScannerRunning = true;
        captureContext(context);
        final Context appContext = context.getApplicationContext();

        Runnable scannerRunnable = new Runnable() {
            @Override
            public void run() {
                SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(appContext);
                String threadsToken = prefs.getThreadsToken();
                String fbPageId = prefs.getFacebookPageId();
                String fbToken = prefs.getFacebookPageToken();
                boolean hasAnyRealToken = (threadsToken != null && !threadsToken.trim().isEmpty())
                        || (!fbPageId.isEmpty() && fbToken != null && !fbToken.trim().isEmpty());

                if (hasAnyRealToken && !isScanningInProgress.get() && NetworkUtils.isNetworkAvailable(appContext)) {
                    new Thread(() -> {
                        SyncResult result = syncAllRealCommentsSync(appContext, prefs.isControlledAutoReplyEnabled());
                        if (result.newCommentsCount > 0) {
                            notifyCommentsUpdated();
                        }
                    }).start();
                }
                getMainHandler().postDelayed(this, 30000); // Quét nhẹ mỗi 30 giây khi app foreground
            }
        };

        getMainHandler().postDelayed(scannerRunnable, 5000);
    }

    /**
     * PHƯƠNG ÁN 1: Mở app mạng xã hội thật (Facebook, Threads) và tự động
     * sao chép nội dung AI vào Clipboard để người dùng paste & đăng bài thật ngay lập tức!
     */
    public static void shareToRealApp(Activity activity, SocialPlatform platform, String text) {
        if (activity == null || text == null) return;
        captureContext(activity);

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText("SocialAI Post", text);
            clipboard.setPrimaryClip(clip);
        }

        String targetPackage = "";
        String platformName = "";

        if (platform == SocialPlatform.FACEBOOK) {
            targetPackage = "com.facebook.katana";
            platformName = "Facebook";
        } else if (platform == SocialPlatform.THREADS) {
            targetPackage = "com.instagram.barcelona";
            platformName = "Threads";
        }

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);

        boolean appLaunched = false;
        if (!targetPackage.isEmpty()) {
            intent.setPackage(targetPackage);
            try {
                activity.startActivity(intent);
                appLaunched = true;
                Toast.makeText(activity, str(R.string.f5_share_copied_opening, "Copied content! Opening %1$s...", platformName), Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                appLaunched = false;
            }
        }

        if (!appLaunched) {
            Intent chooser = Intent.createChooser(new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), str(R.string.f5_share_chooser_title, "Share SocialAI post to:"));
            activity.startActivity(chooser);
            Toast.makeText(activity, str(R.string.f5_share_copied_choose, "Content copied! Please choose an app to publish."), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Mở ứng dụng Threads thật (Instagram Threads) để đăng bài
     */
    public static void shareToThreads(Activity activity, String text) {
        if (activity == null || text == null) return;
        captureContext(activity);

        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText("SocialAI Threads", text);
            clipboard.setPrimaryClip(clip);
        }

        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);
        intent.setPackage("com.instagram.barcelona");

        try {
            activity.startActivity(intent);
            Toast.makeText(activity, str(R.string.f5_share_copied_threads, "Content copied! Opening Threads..."), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            try {
                Intent webIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://threads.net"));
                activity.startActivity(webIntent);
                Toast.makeText(activity, str(R.string.f5_share_copied_threads_web, "Content copied! Opening Threads in browser."), Toast.LENGTH_LONG).show();
            } catch (Exception ignored) {}
        }
    }

    /**
     * PHƯƠNG ÁN 3: ĐĂNG TỰ ĐỘNG 100% LÊN THREADS QUA META THREADS API CHÍNH THỐNG
     */
    public static void postToThreadsViaApi(String threadsUserId, String accessToken, String text, ApiPublishCallback callback) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f5_threads_missing_token, "Missing Threads User Access Token!"));
            return;
        }

        final String cleanToken = accessToken.trim();
        final String safeText = (text != null && text.length() > 490)
                ? text.substring(0, 487) + "..."
                : (text != null ? text : "");

        String inputUserId = (threadsUserId == null || threadsUserId.trim().isEmpty()) ? "me" : threadsUserId.trim();

        if (!inputUserId.matches("\\d+")) {
            String meUrl = "https://graph.threads.net/v1.0/me?fields=id,username&access_token=" + Uri.encode(cleanToken);
            Request meReq = new Request.Builder().url(meUrl).get().build();
            client.newCall(meReq).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    postError(callback, str(R.string.f5_threads_me_connect_error, "Threads API (/me) connection error: %1$s", e.getMessage()));
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    try (Response resp = response) {
                        String rawBody = resp.body() != null ? resp.body().string() : "";
                        if (resp.isSuccessful() && !rawBody.isEmpty()) {
                            try {
                                JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                                String resolvedId = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "me";
                                createAndPublishThreadsContainer(resolvedId, cleanToken, safeText, callback);
                            } catch (Exception e) {
                                createAndPublishThreadsContainer("me", cleanToken, safeText, callback);
                            }
                        } else {
                            String err = !rawBody.isEmpty() ? rawBody : "HTTP " + resp.code();
                            postError(callback, str(R.string.f5_threads_token_invalid, "Threads token is invalid or expired: %1$s", err));
                        }
                    }
                }
            });
        } else {
            createAndPublishThreadsContainer(inputUserId, cleanToken, safeText, callback);
        }
    }

    private static void createAndPublishThreadsContainer(String userId, String cleanToken, String safeText, ApiPublishCallback callback) {
        String createUrl = "https://graph.threads.net/v1.0/" + userId + "/threads";

        RequestBody formBody = new FormBody.Builder()
                .add("media_type", "TEXT")
                .add("text", safeText)
                .add("access_token", cleanToken)
                .build();

        Request createReq = new Request.Builder()
                .url(createUrl)
                .post(formBody)
                .build();

        client.newCall(createReq).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f5_threads_server_error, "Threads server connection error: %1$s", e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            if (obj.has("id") && !obj.get("id").isJsonNull()) {
                                String creationId = obj.get("id").getAsString();
                                getMainHandler().postDelayed(() -> publishThreadsContainer(userId, creationId, cleanToken, callback), 1500);
                            } else {
                                postError(callback, str(R.string.f5_threads_missing_creation_id, "Threads did not return a creation_id: %1$s", rawBody));
                            }
                        } catch (Exception e) {
                            postError(callback, str(R.string.f5_threads_parse_error, "Error parsing Threads response: %1$s", e.getMessage()));
                        }
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : "HTTP " + resp.code();
                        if (err.contains("Unsupported post request")) {
                            postError(callback, str(R.string.f5_threads_missing_scope, "Missing 'threads_content_publish' permission: %1$s", err));
                        } else {
                            postError(callback, str(R.string.f5_threads_api_rejected, "Threads API rejected (UserID=%1$s): %2$s", userId, err));
                        }
                    }
                }
            }
        });
    }

    private static void publishThreadsContainer(String userId, String creationId, String accessToken, ApiPublishCallback callback) {
        String publishUrl = "https://graph.threads.net/v1.0/" + userId + "/threads_publish";

        RequestBody body = new FormBody.Builder()
                .add("creation_id", creationId)
                .add("access_token", accessToken.trim())
                .build();

        Request req = new Request.Builder()
                .url(publishUrl)
                .post(body)
                .build();

        client.newCall(req).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f5_threads_publish_connect_error, "Threads publish connection error: %1$s", e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            if (!obj.has("id")
                                    || obj.get("id").isJsonNull()
                                    || obj.get("id").getAsString().trim().isEmpty()) {
                                postError(callback, str(R.string.f5_threads_publish_invalid_id, "Threads Publish API did not return a valid post ID."));
                                return;
                            }

                            String publishedId = obj.get("id").getAsString();
                            botPublishedReplyIds.add(publishedId);

                            // Lấy permalink thật từ Threads API
                            fetchThreadsPermalink(publishedId, accessToken, callback);
                        } catch (Exception e) {
                            postError(callback, str(R.string.f5_threads_decode_id_error, "Error decoding Threads post ID: %1$s", e.getMessage()));
                        }
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : "HTTP " + resp.code();
                        postError(callback, str(R.string.f5_threads_publish_rejected, "Threads Publish API rejected: %1$s", err));
                    }
                }
            }
        });
    }

    private static void fetchThreadsPermalink(
            String publishedId,
            String accessToken,
            ApiPublishCallback callback
    ) {
        String url = "https://graph.threads.net/v1.0/"
                + Uri.encode(publishedId)
                + "?fields=id,permalink";

        Request request = new Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + accessToken.trim())
                .get()
                .build();

        client.newCall(request).enqueue(new Callback() {

            @Override
            public void onFailure(Call call, IOException e) {
                // Bài đã được xuất bản, nhưng chưa lấy được link.
                postSuccess(callback, "", publishedId);
            }

            @Override
            public void onResponse(
                    Call call,
                    Response response
            ) throws IOException {

                String permalink = "";

                try (Response ignored = response) {
                    if (response.isSuccessful()
                            && response.body() != null) {

                        String json = response.body().string();
                        JsonObject obj =
                                JsonParser.parseString(json).getAsJsonObject();

                        if (obj.has("permalink")
                                && !obj.get("permalink").isJsonNull()) {

                            permalink = obj.get("permalink").getAsString();
                        }
                    }
                } catch (Exception e) {
                    // Không coi lỗi lấy link là lỗi xuất bản.
                }

                final String finalPermalink = permalink;

                postSuccess(callback, finalPermalink, publishedId);
            }
        });
    }

    /**
     * ĐỒNG BỘ ĐỒNG THỜI BÌNH LUẬN THẬT TỪ THREADS API & FACEBOOK PAGE GRAPH API (SYNCHRONOUS)
     * Dùng chung cho CommentSyncWorker (WorkManager nền) và Pull-to-refresh.
     * - Phân loại AI 5 nhóm: Câu hỏi, Khen ngợi, Góp ý, Tiêu cực, Spam.
     * - Tự soạn gợi ý theo ngữ cảnh bài đăng.
     * - Chỉ tự động trả lời có kiểm soát khi bật chế độ VÀ đạt CommentSafetyPolicy (Khen ngợi / FAQ, không PII, AI chắc chắn).
     */
    public static SyncResult syncAllRealCommentsSync(Context context, boolean allowAutoReply) {
        if (context == null) {
            return new SyncResult(0, 0, 0, str(R.string.f5_sync_missing_context, "Missing application context."));
        }
        captureContext(context);
        if (!isScanningInProgress.compareAndSet(false, true)) {
            return new SyncResult(0, 0, 0, str(R.string.f5_sync_in_progress, "Comment sync is already in progress, please wait..."));
        }

        Context appContext = context.getApplicationContext();
        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(appContext);
        String threadsToken = prefs.getThreadsToken();
        String fbPageId = prefs.getFacebookPageId();
        String fbToken = prefs.getFacebookPageToken();

        int totalAdded = 0;
        int totalAutoReplied = 0;
        int totalBlocked = 0;
        List<String> syncedChannels = new ArrayList<>();
        List<String> errorNotes = new ArrayList<>();

        try {
            if (threadsToken != null && !threadsToken.trim().isEmpty()) {
                SyncResult threadsRes = syncThreadsCommentsInternal(appContext, threadsToken.trim(), allowAutoReply);
                totalAdded += threadsRes.newCommentsCount;
                totalAutoReplied += threadsRes.autoRepliedCount;
                totalBlocked += threadsRes.blockedCount;
                syncedChannels.add("Threads");
                if (threadsRes.statusMessage != null && threadsRes.statusMessage.startsWith("⚠️")) {
                    errorNotes.add(threadsRes.statusMessage);
                }
            }

            if (fbPageId != null && !fbPageId.trim().isEmpty()
                    && fbToken != null && !fbToken.trim().isEmpty()) {
                SyncResult fbRes = syncFacebookCommentsInternal(appContext, fbPageId.trim(), fbToken.trim(), allowAutoReply);
                totalAdded += fbRes.newCommentsCount;
                totalAutoReplied += fbRes.autoRepliedCount;
                totalBlocked += fbRes.blockedCount;
                syncedChannels.add("Facebook");
                if (fbRes.statusMessage != null && fbRes.statusMessage.startsWith("⚠️")) {
                    errorNotes.add(fbRes.statusMessage);
                }
            }

            prefs.setLastCommentSyncTime(System.currentTimeMillis());
            if (totalAdded > 0) {
                notifyCommentsUpdated();
            }

            String summary;
            if (syncedChannels.isEmpty()) {
                summary = str(R.string.f5_sync_missing_tokens, "Facebook Page or Threads token is not configured.");
            } else if (!errorNotes.isEmpty() && totalAdded == 0) {
                summary = errorNotes.get(0);
            } else if (totalAdded > 0) {
                summary = str(R.string.f5_sync_summary_new, "Synced %1$s: +%2$d new comments", TextUtils.join(" & ", syncedChannels), totalAdded)
                        + (totalAutoReplied > 0 ? str(R.string.f5_sync_summary_bot, " • Auto-replied: %1$d", totalAutoReplied) : "")
                        + (totalBlocked > 0 ? str(R.string.f5_sync_summary_blocked, " • Safety blocked: %1$d", totalBlocked) : "");
            } else {
                summary = str(R.string.f5_sync_summary_none, "Scanned %1$s: No new comments.", TextUtils.join(" & ", syncedChannels));
            }
            return new SyncResult(totalAdded, totalAutoReplied, totalBlocked, summary);
        } finally {
            isScanningInProgress.set(false);
        }
    }

    /**
     * Wrapper bất đồng bộ giữ tương thích ngược cho các caller cũ gọi fetchRealThreadsComments.
     */
    public static void fetchRealThreadsComments(Context context, String accessToken, FetchCommentsCallback callback) {
        captureContext(context);
        if (accessToken == null || accessToken.trim().isEmpty()) {
            if (callback != null) getMainHandler().post(() -> callback.onResult(0, str(R.string.f1_threads_token_not_configured, "Threads token is not configured.")));
            return;
        }
        final Context appContext = context.getApplicationContext();
        final String cleanToken = accessToken.trim();
        new Thread(() -> {
            if (!isScanningInProgress.compareAndSet(false, true)) {
                if (callback != null) {
                    getMainHandler().post(() -> callback.onResult(0, str(R.string.f5_sync_threads_in_progress, "Syncing Threads...")));
                }
                return;
            }
            try {
                boolean allowAutoReply = SecurePreferenceManager.getInstance(appContext).isControlledAutoReplyEnabled();
                SyncResult res = syncThreadsCommentsInternal(appContext, cleanToken, allowAutoReply);
                SecurePreferenceManager.getInstance(appContext).setLastCommentSyncTime(System.currentTimeMillis());
                if (res.newCommentsCount > 0) {
                    notifyCommentsUpdated();
                }
                if (callback != null) {
                    getMainHandler().post(() -> callback.onResult(res.newCommentsCount, res.statusMessage));
                }
            } finally {
                isScanningInProgress.set(false);
            }
        }).start();
    }

    private static SyncResult syncThreadsCommentsInternal(Context appContext, String cleanToken, boolean allowAutoReply) {
        captureContext(appContext);
        int addedCount = 0;
        int autoRepliedCount = 0;
        int blockedCount = 0;

        try {
            // 0. Lấy numeric userId & username từ /me để bỏ qua reply của chính kênh
            String myUserId = "me";
            String myUsername = "";
            String meUrl = "https://graph.threads.net/v1.0/me?fields=id,username&access_token=" + Uri.encode(cleanToken);
            try (Response meResp = client.newCall(new Request.Builder().url(meUrl).get().build()).execute()) {
                if (meResp.isSuccessful() && meResp.body() != null) {
                    JsonObject meObj = JsonParser.parseString(meResp.body().string()).getAsJsonObject();
                    if (meObj.has("id") && !meObj.get("id").isJsonNull()) {
                        myUserId = meObj.get("id").getAsString();
                    }
                    if (meObj.has("username") && !meObj.get("username").isJsonNull()) {
                        myUsername = meObj.get("username").getAsString();
                    }
                }
            } catch (Exception ignored) {}

            // 1. Lấy 5 bài viết mới nhất trên Threads
            String postsUrl = "https://graph.threads.net/v1.0/me/threads?fields=id,text&limit=5&access_token=" + Uri.encode(cleanToken);
            Request postsReq = new Request.Builder().url(postsUrl).get().build();
            try (Response postsResp = client.newCall(postsReq).execute()) {
                if (!postsResp.isSuccessful() || postsResp.body() == null) {
                    String err = postsResp.body() != null ? postsResp.body().string() : "HTTP " + postsResp.code();
                    return new SyncResult(0, 0, 0, str(R.string.f5_sync_threads_read_error, "⚠️ Unable to read Threads posts: %1$s", err));
                }

                JsonObject postsRoot = JsonParser.parseString(postsResp.body().string()).getAsJsonObject();
                if (!postsRoot.has("data")) {
                    return new SyncResult(0, 0, 0, str(R.string.f5_sync_threads_no_posts, "No Threads posts found."));
                }

                JsonArray postsData = postsRoot.getAsJsonArray("data");
                DatabaseHelper db = DatabaseHelper.getInstance(appContext);
                List<CommentItem> existing = db.getAllComments();
                AIAgentOrchestrator agentOrchestrator = new AIAgentOrchestrator(appContext);

                for (int i = 0; i < postsData.size(); i++) {
                    JsonObject postObj = postsData.get(i).getAsJsonObject();
                    String postId = postObj.get("id").getAsString();
                    String fullPostText = (postObj.has("text") && !postObj.get("text").isJsonNull())
                            ? postObj.get("text").getAsString()
                            : str(appContext, R.string.f5_sync_default_threads_post_title, "Threads Post");
                    String shortPostTitle = fullPostText.length() > 48
                            ? fullPostText.substring(0, 45) + "..."
                            : fullPostText;

                    String repliesUrl = "https://graph.threads.net/v1.0/" + postId
                            + "/replies?fields=id,text,username,timestamp&access_token=" + Uri.encode(cleanToken);
                    Request repReq = new Request.Builder().url(repliesUrl).get().build();
                    try (Response repResp = client.newCall(repReq).execute()) {
                        if (repResp.isSuccessful() && repResp.body() != null) {
                            JsonObject repRoot = JsonParser.parseString(repResp.body().string()).getAsJsonObject();
                            if (!repRoot.has("data")) continue;

                            JsonArray repData = repRoot.getAsJsonArray("data");
                            for (int j = 0; j < repData.size(); j++) {
                                JsonObject r = repData.get(j).getAsJsonObject();
                                String replyId = r.get("id").getAsString();
                                String replyText = (r.has("text") && !r.get("text").isJsonNull())
                                        ? r.get("text").getAsString().trim()
                                        : "";
                                String username = (r.has("username") && !r.get("username").isJsonNull())
                                        ? r.get("username").getAsString()
                                        : "threads_user";

                                if (replyText.isEmpty()
                                        || botPublishedReplyIds.contains(replyId)
                                        || (!myUsername.isEmpty() && myUsername.equalsIgnoreCase(username))) {
                                    continue;
                                }

                                if (isDuplicateComment(existing, replyId, replyText)) {
                                    continue;
                                }

                                // Phân loại 5 nhóm bằng AI + kiểm tra PII + độ tin cậy + soạn gợi ý theo ngữ cảnh bài viết
                                CommentSafetyPolicy.CommentAnalysis analysis = agentOrchestrator.analyzeCommentSync(
                                        SocialPlatform.THREADS,
                                        shortPostTitle,
                                        fullPostText,
                                        "@" + username,
                                        replyText
                                );

                                CommentItem comment = new CommentItem();
                                comment.setPlatform(SocialPlatform.THREADS);
                                comment.setPostTitle(shortPostTitle);
                                comment.setPostContent(fullPostText);
                                comment.setAuthorName("@" + username);
                                comment.setAuthorInitial(username.isEmpty() ? "T" : username.substring(0, 1).toUpperCase(Locale.ROOT));
                                comment.setContent(replyText);
                                comment.setTimeAgo(str(appContext, R.string.f5_sync_just_synced, "Just synced"));
                                comment.setExternalCommentId(replyId);
                                CommentSafetyPolicy.applyAnalysisToComment(comment, analysis);

                                CommentSafetyPolicy.AutoReplyDecision decision = CommentSafetyPolicy.evaluateAutoReply(comment);
                                boolean repliedLive = false;
                                if (allowAutoReply && decision.allowed
                                        && comment.getAiSuggestedReply() != null
                                        && !comment.getAiSuggestedReply().trim().isEmpty()) {
                                    String publishedReplyId = replyToThreadsCommentSync(
                                            myUserId, cleanToken, replyId, comment.getAiSuggestedReply()
                                    );
                                    if (publishedReplyId != null) {
                                        botPublishedReplyIds.add(publishedReplyId);
                                        comment.setAnswered(true);
                                        comment.setAutoReplied(true);
                                        comment.setReplyText(comment.getAiSuggestedReply());
                                        repliedLive = true;
                                        autoRepliedCount++;
                                    }
                                } else if (!decision.allowed) {
                                    blockedCount++;
                                }

                                db.insertComment(comment);
                                existing.add(comment);
                                addedCount++;

                                notifyIncomingComment(appContext, comment, repliedLive);
                            }
                        } else if (repResp.code() == 400 || repResp.code() == 403) {
                            String errBody = repResp.body() != null ? repResp.body().string() : "";
                            if (errBody.contains("permission") || errBody.contains("Unsupported get request")) {
                                String permMsg = str(R.string.f5_sync_threads_perm_hint, "⚠️ Reading live Threads comments requires 'threads_read_replies' and 'threads_manage_replies' permissions on the token.");
                                if (!hasShownPermissionHint) {
                                    hasShownPermissionHint = true;
                                    getMainHandler().post(() -> Toast.makeText(appContext, permMsg, Toast.LENGTH_LONG).show());
                                }
                                return new SyncResult(addedCount, autoRepliedCount, blockedCount, permMsg);
                            }
                        }
                    }
                }

                String msg = addedCount > 0
                        ? str(R.string.f5_sync_threads_added, "Synced %1$d new Threads comments.", addedCount)
                        : str(R.string.f5_sync_threads_none, "Scanned Threads: No new comments.");
                return new SyncResult(addedCount, autoRepliedCount, blockedCount, msg);
            }
        } catch (Exception e) {
            return new SyncResult(addedCount, autoRepliedCount, blockedCount, str(R.string.f5_sync_threads_exception, "⚠️ Threads sync error: %1$s", e.getMessage()));
        }
    }

    /**
     * Đọc bình luận thật từ Facebook Page qua Meta Graph API v19.0
     * 1. GET https://graph.facebook.com/v19.0/{page_id}/posts?fields=id,message&limit=5
     * 2. GET https://graph.facebook.com/v19.0/{post_id}/comments?fields=id,message,from,created_time
     */
    private static SyncResult syncFacebookCommentsInternal(Context appContext,
                                                           String pageId,
                                                           String pageAccessToken,
                                                           boolean allowAutoReply) {
        captureContext(appContext);
        int addedCount = 0;
        int autoRepliedCount = 0;
        int blockedCount = 0;

        try {
            String postsUrl = "https://graph.facebook.com/v19.0/" + Uri.encode(pageId)
                    + "/posts?fields=id,message&limit=5&access_token=" + Uri.encode(pageAccessToken);
            try (Response postsResp = client.newCall(new Request.Builder().url(postsUrl).get().build()).execute()) {
                if (!postsResp.isSuccessful() || postsResp.body() == null) {
                    String err = postsResp.body() != null ? postsResp.body().string() : "HTTP " + postsResp.code();
                    return new SyncResult(0, 0, 0, str(R.string.f5_sync_fb_read_error, "⚠️ Unable to read Facebook Page posts: %1$s", err));
                }

                JsonObject postsRoot = JsonParser.parseString(postsResp.body().string()).getAsJsonObject();
                if (!postsRoot.has("data")) {
                    return new SyncResult(0, 0, 0, str(R.string.f5_sync_fb_no_posts, "No Facebook Page posts found."));
                }

                JsonArray postsData = postsRoot.getAsJsonArray("data");
                DatabaseHelper db = DatabaseHelper.getInstance(appContext);
                List<CommentItem> existing = db.getAllComments();
                AIAgentOrchestrator agentOrchestrator = new AIAgentOrchestrator(appContext);

                for (int i = 0; i < postsData.size(); i++) {
                    JsonObject postObj = postsData.get(i).getAsJsonObject();
                    String postId = postObj.get("id").getAsString();
                    String fullPostMessage = (postObj.has("message") && !postObj.get("message").isJsonNull())
                            ? postObj.get("message").getAsString()
                            : str(appContext, R.string.f5_sync_default_fb_post_title, "Facebook Page Post");
                    String shortPostTitle = fullPostMessage.length() > 48
                            ? fullPostMessage.substring(0, 45) + "..."
                            : fullPostMessage;

                    String commentsUrl = "https://graph.facebook.com/v19.0/" + Uri.encode(postId)
                            + "/comments?fields=id,message,from,created_time&limit=15&access_token=" + Uri.encode(pageAccessToken);
                    try (Response cResp = client.newCall(new Request.Builder().url(commentsUrl).get().build()).execute()) {
                        if (!cResp.isSuccessful() || cResp.body() == null) continue;
                        JsonObject cRoot = JsonParser.parseString(cResp.body().string()).getAsJsonObject();
                        if (!cRoot.has("data")) continue;

                        JsonArray cData = cRoot.getAsJsonArray("data");
                        for (int j = 0; j < cData.size(); j++) {
                            JsonObject cObj = cData.get(j).getAsJsonObject();
                            String commentId = cObj.get("id").getAsString();
                            String commentText = (cObj.has("message") && !cObj.get("message").isJsonNull())
                                    ? cObj.get("message").getAsString().trim()
                                    : "";

                            String authorName = str(appContext, R.string.f5_sync_default_fb_author, "Facebook User");
                            String authorId = "";
                            if (cObj.has("from") && cObj.get("from").isJsonObject()) {
                                JsonObject fromObj = cObj.getAsJsonObject("from");
                                if (fromObj.has("name") && !fromObj.get("name").isJsonNull()) {
                                    authorName = fromObj.get("name").getAsString();
                                }
                                if (fromObj.has("id") && !fromObj.get("id").isJsonNull()) {
                                    authorId = fromObj.get("id").getAsString();
                                }
                            }

                            if (commentText.isEmpty()
                                    || pageId.equals(authorId)
                                    || botPublishedReplyIds.contains(commentId)
                                    || isDuplicateComment(existing, commentId, commentText)) {
                                continue;
                            }

                            CommentSafetyPolicy.CommentAnalysis analysis = agentOrchestrator.analyzeCommentSync(
                                    SocialPlatform.FACEBOOK,
                                    shortPostTitle,
                                    fullPostMessage,
                                    authorName,
                                    commentText
                            );

                            CommentItem comment = new CommentItem();
                            comment.setPlatform(SocialPlatform.FACEBOOK);
                            comment.setPostTitle(shortPostTitle);
                            comment.setPostContent(fullPostMessage);
                            comment.setAuthorName(authorName);
                            comment.setAuthorInitial(authorName.isEmpty() ? "F" : authorName.substring(0, 1).toUpperCase(Locale.ROOT));
                            comment.setContent(commentText);
                            comment.setTimeAgo(str(appContext, R.string.f5_sync_just_synced, "Just synced"));
                            comment.setExternalCommentId(commentId);
                            CommentSafetyPolicy.applyAnalysisToComment(comment, analysis);

                            CommentSafetyPolicy.AutoReplyDecision decision = CommentSafetyPolicy.evaluateAutoReply(comment);
                            boolean repliedLive = false;
                            if (allowAutoReply && decision.allowed
                                    && comment.getAiSuggestedReply() != null
                                    && !comment.getAiSuggestedReply().trim().isEmpty()) {
                                String publishedReplyId = replyToFacebookCommentSync(
                                        pageAccessToken, commentId, comment.getAiSuggestedReply()
                                );
                                if (publishedReplyId != null) {
                                    botPublishedReplyIds.add(publishedReplyId);
                                    comment.setAnswered(true);
                                    comment.setAutoReplied(true);
                                    comment.setReplyText(comment.getAiSuggestedReply());
                                    repliedLive = true;
                                    autoRepliedCount++;
                                }
                            } else if (!decision.allowed) {
                                blockedCount++;
                            }

                            db.insertComment(comment);
                            existing.add(comment);
                            addedCount++;

                            notifyIncomingComment(appContext, comment, repliedLive);
                        }
                    }
                }

                String msg = addedCount > 0
                        ? str(R.string.f5_sync_fb_added, "Synced %1$d new Facebook Page comments.", addedCount)
                        : str(R.string.f5_sync_fb_none, "Scanned Facebook Page: No new comments.");
                return new SyncResult(addedCount, autoRepliedCount, blockedCount, msg);
            }
        } catch (Exception e) {
            return new SyncResult(addedCount, autoRepliedCount, blockedCount, str(R.string.f5_sync_fb_exception, "⚠️ Facebook sync error: %1$s", e.getMessage()));
        }
    }

    private static boolean isDuplicateComment(List<CommentItem> existing, String externalId, String commentText) {
        if (existing == null) return false;
        String tagId = "ID:" + externalId;
        for (CommentItem ex : existing) {
            if (externalId != null && externalId.equals(ex.getExternalCommentId())) {
                return true;
            }
            if (ex.getTimeAgo() != null && ex.getTimeAgo().contains(tagId)) {
                return true;
            }
            if (ex.getReplyText() != null && ex.getReplyText().trim().equalsIgnoreCase(commentText)) {
                return true;
            }
        }
        return false;
    }

    private static void notifyIncomingComment(Context appContext, CommentItem comment, boolean repliedLive) {
        if (appContext == null || comment == null) {
            return;
        }
        if(repliedLive)comment.setAutoReplied(true);
        NotificationHelper.showCommentNotification(appContext,comment);
    }

    /**
     * Gửi trả lời bình luận Threads đồng bộ (Synchronous) dành cho Worker & Controlled Auto-Reply Bot
     */
    public static String replyToThreadsCommentSync(String cleanToken, String replyToCommentId, String replyText) {
        if (cleanToken == null || cleanToken.trim().isEmpty() || replyToCommentId == null || replyToCommentId.trim().isEmpty()) {
            return null;
        }
        String token = cleanToken.trim();
        String userId = "me";
        try {
            String meUrl = "https://graph.threads.net/v1.0/me?fields=id&access_token=" + Uri.encode(token);
            try (Response meResp = client.newCall(new Request.Builder().url(meUrl).get().build()).execute()) {
                if (meResp.isSuccessful() && meResp.body() != null) {
                    JsonObject obj = JsonParser.parseString(meResp.body().string()).getAsJsonObject();
                    if (obj.has("id") && !obj.get("id").isJsonNull()) {
                        userId = obj.get("id").getAsString();
                    }
                }
            }
        } catch (Exception ignored) {}
        return replyToThreadsCommentSync(userId, token, replyToCommentId.trim(), replyText);
    }

    private static String replyToThreadsCommentSync(String resolvedUserId, String cleanToken, String replyToCommentId, String replyText) {
        try {
            String createUrl = "https://graph.threads.net/v1.0/" + resolvedUserId + "/threads";
            RequestBody formBody = new FormBody.Builder()
                    .add("media_type", "TEXT")
                    .add("text", replyText)
                    .add("reply_to_id", replyToCommentId)
                    .add("access_token", cleanToken)
                    .build();

            try (Response createResp = client.newCall(new Request.Builder().url(createUrl).post(formBody).build()).execute()) {
                if (!createResp.isSuccessful() || createResp.body() == null) {
                    return null;
                }
                JsonObject createObj = JsonParser.parseString(createResp.body().string()).getAsJsonObject();
                if (!createObj.has("id")) return null;
                String creationId = createObj.get("id").getAsString();

                Thread.sleep(1500);

                String publishUrl = "https://graph.threads.net/v1.0/" + resolvedUserId + "/threads_publish";
                RequestBody pubBody = new FormBody.Builder()
                        .add("creation_id", creationId)
                        .add("access_token", cleanToken)
                        .build();

                try (Response pubResp = client.newCall(new Request.Builder().url(publishUrl).post(pubBody).build()).execute()) {
                    if (pubResp.isSuccessful() && pubResp.body() != null) {
                        JsonObject pubObj = JsonParser.parseString(pubResp.body().string()).getAsJsonObject();
                        String pubId = pubObj.has("id") ? pubObj.get("id").getAsString() : creationId;
                        botPublishedReplyIds.add(pubId);
                        return pubId;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Gửi trả lời bình luận Facebook Page đồng bộ (Synchronous) qua Meta Graph API v19.0
     * POST https://graph.facebook.com/v19.0/{comment_id}/comments
     */
    public static String replyToFacebookCommentSync(String pageAccessToken, String commentId, String replyText) {
        if (pageAccessToken == null || pageAccessToken.trim().isEmpty()
                || commentId == null || commentId.trim().isEmpty()
                || replyText == null || replyText.trim().isEmpty()) {
            return null;
        }
        try {
            String url = "https://graph.facebook.com/v19.0/" + Uri.encode(commentId.trim()) + "/comments";
            RequestBody body = new FormBody.Builder()
                    .add("message", replyText.trim())
                    .add("access_token", pageAccessToken.trim())
                    .build();

            try (Response resp = client.newCall(new Request.Builder().url(url).post(body).build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    JsonObject obj = JsonParser.parseString(resp.body().string()).getAsJsonObject();
                    String newReplyId = obj.has("id") ? obj.get("id").getAsString() : commentId;
                    botPublishedReplyIds.add(newReplyId);
                    return newReplyId;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Trả lời trực tiếp bình luận Facebook Page bất đồng bộ qua Meta Graph API v19.0
     */
    public static void replyToFacebookCommentViaApi(String pageAccessToken,
                                                    String commentId,
                                                    String replyText,
                                                    ApiPublishCallback callback) {
        if (pageAccessToken == null || pageAccessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f5_fb_missing_comment_token, "Missing Facebook Page Access Token!"));
            return;
        }
        if (commentId == null || commentId.trim().isEmpty()) {
            postError(callback, str(R.string.f5_fb_missing_comment_id, "Missing Facebook comment ID!"));
            return;
        }

        String url = "https://graph.facebook.com/v19.0/" + Uri.encode(commentId.trim()) + "/comments";
        RequestBody body = new FormBody.Builder()
                .add("message", replyText != null ? replyText.trim() : "")
                .add("access_token", pageAccessToken.trim())
                .build();

        client.newCall(new Request.Builder().url(url).post(body).build()).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f5_fb_reply_connect_error, "Facebook Graph API connection error: %1$s", e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        String newId = commentId;
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            if (obj.has("id") && !obj.get("id").isJsonNull()) {
                                newId = obj.get("id").getAsString();
                                botPublishedReplyIds.add(newId);
                            }
                        } catch (Exception ignored) {}
                        postSuccess(callback, "https://www.facebook.com/" + newId, newId);
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : "HTTP " + resp.code();
                        postError(callback, str(R.string.f5_fb_reply_rejected, "Facebook Graph API rejected reply: %1$s", err));
                    }
                }
            }
        });
    }

    /**
     * TRẢ LỜI TRỰC TIẾP COMMENT THẬT TRÊN THREADS QUA API (reply_to_id)
     */
    public static void replyToThreadsCommentViaApi(String accessToken, String replyToCommentId, String replyText, ApiPublishCallback callback) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f1_threads_token_not_configured, "Threads token is not configured."));
            return;
        }
        final String cleanToken = accessToken.trim();
        String meUrl = "https://graph.threads.net/v1.0/me?fields=id&access_token=" + Uri.encode(cleanToken);
        client.newCall(new Request.Builder().url(meUrl).get().build()).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f5_threads_reply_connect_error, "Threads connection error: %1$s", e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                String userId = "me";
                try (Response meResp = response) {
                    if (meResp.isSuccessful() && meResp.body() != null) {
                        try {
                            JsonObject obj = JsonParser.parseString(meResp.body().string()).getAsJsonObject();
                            if (obj.has("id") && !obj.get("id").isJsonNull()) userId = obj.get("id").getAsString();
                        } catch (Exception ignored) {}
                    }
                }
                final String resolvedUserId = userId;
                String createUrl = "https://graph.threads.net/v1.0/" + resolvedUserId + "/threads";
                RequestBody formBody = new FormBody.Builder()
                        .add("media_type", "TEXT")
                        .add("text", replyText)
                        .add("reply_to_id", replyToCommentId)
                        .add("access_token", cleanToken)
                        .build();

                client.newCall(new Request.Builder().url(createUrl).post(formBody).build()).enqueue(new Callback() {
                    @Override
                    public void onFailure(Call call, IOException e) {
                        postError(callback, str(R.string.f5_threads_reply_container_error, "Error creating reply container: %1$s", e.getMessage()));
                    }

                    @Override
                    public void onResponse(Call call, Response resp) throws IOException {
                        try (Response replyResp = resp) {
                            String rawBody = replyResp.body() != null ? replyResp.body().string() : "";
                            if (replyResp.isSuccessful() && !rawBody.isEmpty()) {
                                try {
                                    JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                                    String creationId = obj.get("id").getAsString();
                                    getMainHandler().postDelayed(() -> publishThreadsContainer(resolvedUserId, creationId, cleanToken, callback), 1500);
                                } catch (Exception e) {
                                    postError(callback, str(R.string.f5_threads_reply_id_error, "Error reading reply ID: %1$s", e.getMessage()));
                                }
                            } else {
                                String err = !rawBody.isEmpty() ? rawBody : "HTTP " + replyResp.code();
                                postError(callback, str(R.string.f5_threads_reply_rejected, "Threads rejected comment reply: %1$s", err));
                            }
                        }
                    }
                });
            }
        });
    }

    /**
     * PHƯƠNG ÁN 2: Đăng tự động qua Meta Graph API (Dành cho Facebook Page thật khi có Page Access Token)
     * Endpoint: POST https://graph.facebook.com/v19.0/{page_id}/feed
     */
    public static void postToFacebookPageViaApi(String pageId, String pageAccessToken, String message, ApiPublishCallback callback) {
        if (pageId == null || pageId.trim().isEmpty() || pageAccessToken == null || pageAccessToken.trim().isEmpty()) {
            postError(callback, str(R.string.f5_fb_missing_page_or_token, "Missing Page ID or Facebook Page Access Token!"));
            return;
        }

        String url = "https://graph.facebook.com/v19.0/" + pageId.trim() + "/feed";

        RequestBody body = new FormBody.Builder()
                .add("message", message)
                .add("access_token", pageAccessToken.trim())
                .build();

        Request request = new Request.Builder()
                .url(url)
                .post(body)
                .build();

        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                postError(callback, str(R.string.f5_fb_network_error, "Network connection error: %1$s", e.getMessage()));
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                try (Response resp = response) {
                    String rawBody = resp.body() != null ? resp.body().string() : "";
                    if (resp.isSuccessful() && !rawBody.isEmpty()) {
                        try {
                            JsonObject obj = JsonParser.parseString(rawBody).getAsJsonObject();
                            String postId = obj.has("id") && !obj.get("id").isJsonNull() ? obj.get("id").getAsString() : "";
                            String postUrl = "https://www.facebook.com/" + postId;
                            postSuccess(callback, postUrl, postId);
                        } catch (Exception e) {
                            postError(callback, str(R.string.f5_fb_parse_error, "Error parsing Facebook response: %1$s", e.getMessage()));
                        }
                    } else {
                        String err = !rawBody.isEmpty() ? rawBody : "HTTP " + resp.code();
                        postError(callback, str(R.string.f5_fb_api_rejected, "Meta Graph API rejected: %1$s", err));
                    }
                }
            }
        });
    }

    // ==========================================
    // F5: SYNCHRONOUS METHODS FOR WORKMANAGER
    // ==========================================

    public static class PublishResult {
        public final boolean success;
        public final String postUrl;
        public final String postId;
        public final String errorMessage;
        public final boolean isRetryable;
        public final String warningMessage;

        public PublishResult(boolean success, String postUrl, String postId, String errorMessage, boolean isRetryable) {
            this(success, postUrl, postId, errorMessage, isRetryable, null);
        }

        public PublishResult(boolean success, String postUrl, String postId, String errorMessage, boolean isRetryable, String warningMessage) {
            this.success = success;
            this.postUrl = postUrl;
            this.postId = postId;
            this.errorMessage = errorMessage;
            this.isRetryable = isRetryable;
            this.warningMessage = warningMessage;
        }

        public static PublishResult success(String postUrl, String postId) {
            return new PublishResult(true, postUrl, postId, null, false, null);
        }

        public static PublishResult successWithWarning(String postUrl, String postId, String warningMessage) {
            return new PublishResult(true, postUrl, postId, null, false, warningMessage);
        }

        public static PublishResult retryable(String errorMessage) {
            return new PublishResult(false, null, null, errorMessage, true, null);
        }

        public static PublishResult failure(String errorMessage) {
            return new PublishResult(false, null, null, errorMessage, false, null);
        }

        public static PublishResult classifyFacebookHttpError(int code, String errBody) {
            String safeBody = errBody != null ? errBody : "";
            String lower = safeBody.toLowerCase(Locale.ROOT);
            if (code == 429 || lower.contains("rate limit") || lower.contains("too many requests") || code >= 500) {
                return retryable(str(R.string.f5_fb_rate_limit_error, "Facebook API rate limited or server busy (HTTP %1$d): %2$s", code, safeBody));
            } else if (code == 401 || code == 403 || safeBody.contains("OAuthException") || lower.contains("permission")) {
                return failure(str(R.string.f5_fb_auth_error, "Facebook auth error (HTTP %1$d): Token expired or missing permissions. %2$s", code, safeBody));
            } else if (lower.contains("policy") || lower.contains("violation") || lower.contains("blocked")) {
                return failure(str(R.string.f5_fb_policy_error, "Content violates Facebook policy: %1$s", safeBody));
            } else {
                return failure(str(R.string.f5_fb_http_error, "Meta Graph API rejected (HTTP %1$d): %2$s", code, safeBody));
            }
        }

        public static PublishResult classifyThreadsHttpError(int code, String errBody) {
            String safeBody = errBody != null ? errBody : "";
            String lower = safeBody.toLowerCase(Locale.ROOT);
            if (code == 429 || lower.contains("rate limit") || lower.contains("too many requests") || code >= 500) {
                return retryable(str(R.string.f5_threads_rate_limit_error, "Threads server or rate limit error (HTTP %1$d): %2$s", code, safeBody));
            } else if (safeBody.contains("threads_content_publish") || code == 401 || code == 403 || safeBody.contains("OAuthException")) {
                return failure(str(R.string.f5_threads_auth_error, "Missing 'threads_content_publish' permission or invalid token (HTTP %1$d): %2$s", code, safeBody));
            } else if (lower.contains("policy") || lower.contains("violation") || lower.contains("blocked")) {
                return failure(str(R.string.f5_threads_policy_error, "Content violates Threads policy: %1$s", safeBody));
            } else {
                return failure(str(R.string.f5_threads_http_error, "Threads API rejected (HTTP %1$d): %2$s", code, safeBody));
            }
        }
    }

    public static PublishResult classifyFacebookHttpError(int code, String errBody) {
        return PublishResult.classifyFacebookHttpError(code, errBody);
    }

    public static PublishResult classifyThreadsHttpError(int code, String errBody) {
        return PublishResult.classifyThreadsHttpError(code, errBody);
    }

    public static boolean isPublicHttpsUrl(String url) {
        return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("https://");
    }

    public static String detectImageMimeTypeFromName(String fileNameOrPath) {
        if (fileNameOrPath == null) return "image/jpeg";
        String lower = fileNameOrPath.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }

    public static String detectImageMimeType(File file) {
        if (file != null && file.exists() && file.isFile()) {
            byte[] header = new byte[12];
            try (FileInputStream fis = new FileInputStream(file)) {
                int read = fis.read(header);
                if (read >= 4) {
                    if ((header[0] & 0xFF) == 0x89 && header[1] == 0x50 && header[2] == 0x4E && header[3] == 0x47) {
                        return "image/png";
                    }
                    if (header[0] == 'G' && header[1] == 'I' && header[2] == 'F' && header[3] == '8') {
                        return "image/gif";
                    }
                    if (read >= 12 && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                            && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') {
                        return "image/webp";
                    }
                    if ((header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF) {
                        return "image/jpeg";
                    }
                }
            } catch (IOException ignored) {}
            return detectImageMimeTypeFromName(file.getName());
        }
        return "image/jpeg";
    }

    public static PublishResult postToFacebookPageSync(String pageId, String pageAccessToken, String message) {
        return postToFacebookPageSync(pageId, pageAccessToken, message, null);
    }

    public static PublishResult postToFacebookPageSync(Context context, String pageId, String pageAccessToken, String message, String imageUrl) {
        captureContext(context);
        return postToFacebookPageSync(pageId, pageAccessToken, message, imageUrl);
    }

    public static PublishResult postToFacebookPageSync(String pageId, String pageAccessToken, String message, String imageUrl) {
        if (pageId == null || pageId.trim().isEmpty() || pageAccessToken == null || pageAccessToken.trim().isEmpty()) {
            return PublishResult.failure(str(R.string.f5_fb_missing_page_or_token, "Missing Page ID or Facebook Page Access Token!"));
        }

        String cleanPageId = pageId.trim();
        String cleanToken = pageAccessToken.trim();
        String safeMsg = message != null ? message : "";
        String cleanImg = imageUrl != null ? imageUrl.trim() : "";

        Request request = null;
        if (cleanImg.startsWith("http://") || cleanImg.startsWith("https://")) {
            String photoUrl = "https://graph.facebook.com/v19.0/" + cleanPageId + "/photos";
            RequestBody body = new FormBody.Builder()
                    .add("url", cleanImg)
                    .add("caption", safeMsg)
                    .add("access_token", cleanToken)
                    .build();
            request = new Request.Builder().url(photoUrl).post(body).build();
        } else if (!cleanImg.isEmpty()) {
            File localFile = resolveLocalImageFile(cleanImg);
            if (localFile != null && localFile.exists() && localFile.isFile()) {
                String photoUrl = "https://graph.facebook.com/v19.0/" + cleanPageId + "/photos";
                MediaType mediaType = MediaType.parse(detectImageMimeType(localFile));
                MultipartBody multipartBody = new MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("caption", safeMsg)
                        .addFormDataPart("access_token", cleanToken)
                        .addFormDataPart("source", localFile.getName(), RequestBody.create(localFile, mediaType))
                        .build();
                request = new Request.Builder().url(photoUrl).post(multipartBody).build();
            }
        }

        if (request == null) {
            String url = "https://graph.facebook.com/v19.0/" + cleanPageId + "/feed";
            RequestBody body = new FormBody.Builder()
                    .add("message", safeMsg)
                    .add("access_token", cleanToken)
                    .build();
            request = new Request.Builder().url(url).post(body).build();
        }

        try (Response response = client.newCall(request).execute()) {
            if (response.isSuccessful() && response.body() != null) {
                String json = response.body().string();
                JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                String postId = obj.has("post_id")
                        ? obj.get("post_id").getAsString()
                        : (obj.has("id") ? obj.get("id").getAsString() : "");
                String postUrl = "https://www.facebook.com/" + postId;
                return PublishResult.success(postUrl, postId);
            } else {
                int code = response.code();
                String errBody = response.body() != null ? response.body().string() : "";
                return classifyFacebookHttpError(code, errBody);
            }
        } catch (IOException e) {
            return PublishResult.retryable(str(R.string.f5_fb_sync_network_error, "Network error while publishing to Facebook: %1$s", e.getMessage()));
        } catch (Exception e) {
            return PublishResult.failure(str(R.string.f5_fb_sync_process_error, "Error processing Facebook response: %1$s", e.getMessage()));
        }
    }

    private static File resolveLocalImageFile(String imageUriOrPath) {
        if (imageUriOrPath == null || imageUriOrPath.trim().isEmpty()) return null;
        if (imageUriOrPath.startsWith("file://")) {
            String path = Uri.parse(imageUriOrPath).getPath();
            return path != null ? new File(path) : null;
        }
        if (imageUriOrPath.startsWith("/")) {
            return new File(imageUriOrPath);
        }
        return null;
    }

    public static PublishResult postToThreadsSync(String threadsUserId, String accessToken, String text) {
        return postToThreadsSync(threadsUserId, accessToken, text, null);
    }

    public static PublishResult postToThreadsSync(Context context, String threadsUserId, String accessToken, String text, String imageUrl) {
        captureContext(context);
        return postToThreadsSync(threadsUserId, accessToken, text, imageUrl);
    }

    public static PublishResult postToThreadsSync(String threadsUserId, String accessToken, String text, String imageUrl) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            return PublishResult.failure(str(R.string.f5_threads_missing_credentials, "Meta Threads is not connected or Access Token is missing."));
        }

        final String cleanToken = accessToken.trim();
        final String safeText = (text != null && text.length() > 490)
                ? text.substring(0, 487) + "..."
                : (text != null ? text : "");

        String userId = (threadsUserId == null || threadsUserId.trim().isEmpty()) ? "me" : threadsUserId.trim();

        try {
            if (!userId.matches("\\d+")) {
                String meUrl = "https://graph.threads.net/v1.0/me?fields=id,username&access_token=" + Uri.encode(cleanToken);
                Request meReq = new Request.Builder().url(meUrl).get().build();
                try (Response meResp = client.newCall(meReq).execute()) {
                    if (meResp.isSuccessful() && meResp.body() != null) {
                        JsonObject obj = JsonParser.parseString(meResp.body().string()).getAsJsonObject();
                        if (obj.has("id") && !obj.get("id").isJsonNull()) {
                            userId = obj.get("id").getAsString();
                        }
                    } else {
                        int code = meResp.code();
                        String err = meResp.body() != null ? meResp.body().string() : "";
                        return classifyThreadsHttpError(code, err);
                    }
                }
            }

            String createUrl = "https://graph.threads.net/v1.0/" + userId + "/threads";
            FormBody.Builder formBuilder = new FormBody.Builder()
                    .add("text", safeText)
                    .add("access_token", cleanToken);
            String cleanImg = imageUrl != null ? imageUrl.trim() : "";
            String localImageWarning = null;
            if (isPublicHttpsUrl(cleanImg)) {
                formBuilder.add("media_type", "IMAGE")
                        .add("image_url", cleanImg);
            } else {
                formBuilder.add("media_type", "TEXT");
                if (!cleanImg.isEmpty()) {
                    localImageWarning = str(
                            R.string.f5_threads_local_image_warning,
                            "Threads only supports attaching images via public HTTPS URLs; local images cannot be uploaded so this post was published as text."
                    );
                }
            }
            RequestBody formBody = formBuilder.build();
            Request createReq = new Request.Builder().url(createUrl).post(formBody).build();

            String creationId;
            try (Response createResp = client.newCall(createReq).execute()) {
                if (createResp.isSuccessful() && createResp.body() != null) {
                    JsonObject obj = JsonParser.parseString(createResp.body().string()).getAsJsonObject();
                    if (obj.has("id") && !obj.get("id").isJsonNull()) {
                        creationId = obj.get("id").getAsString();
                    } else {
                        return PublishResult.failure(str(R.string.f5_threads_missing_creation_id, "Threads did not return a creation_id: %1$s", ""));
                    }
                } else {
                    int code = createResp.code();
                    String err = createResp.body() != null ? createResp.body().string() : "";
                    return classifyThreadsHttpError(code, err);
                }
            }

            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {}

            String publishUrl = "https://graph.threads.net/v1.0/" + userId + "/threads_publish";
            RequestBody pubBody = new FormBody.Builder()
                    .add("creation_id", creationId)
                    .add("access_token", cleanToken)
                    .build();
            Request pubReq = new Request.Builder().url(publishUrl).post(pubBody).build();

            String publishedId;
            try (Response pubResp = client.newCall(pubReq).execute()) {
                if (pubResp.isSuccessful() && pubResp.body() != null) {
                    JsonObject obj = JsonParser.parseString(pubResp.body().string()).getAsJsonObject();
                    if (obj.has("id") && !obj.get("id").isJsonNull()) {
                        publishedId = obj.get("id").getAsString();
                    } else {
                        return PublishResult.failure(str(R.string.f5_threads_publish_invalid_id, "Threads Publish API did not return a valid post ID."));
                    }
                } else {
                    int code = pubResp.code();
                    String err = pubResp.body() != null ? pubResp.body().string() : "";
                    return classifyThreadsHttpError(code, err);
                }
            }

            botPublishedReplyIds.add(publishedId);

            String permalink = "https://www.threads.net/@" + userId + "/post/" + publishedId;
            try {
                String linkUrl = "https://graph.threads.net/v1.0/" + Uri.encode(publishedId) + "?fields=id,permalink";
                Request linkReq = new Request.Builder()
                        .url(linkUrl)
                        .header("Authorization", "Bearer " + cleanToken)
                        .get()
                        .build();
                try (Response linkResp = client.newCall(linkReq).execute()) {
                    if (linkResp.isSuccessful() && linkResp.body() != null) {
                        JsonObject obj = JsonParser.parseString(linkResp.body().string()).getAsJsonObject();
                        if (obj.has("permalink") && !obj.get("permalink").isJsonNull()) {
                            permalink = obj.get("permalink").getAsString();
                        }
                    }
                }
            } catch (Exception ignored) {}

            if (localImageWarning != null) {
                return PublishResult.successWithWarning(permalink, publishedId, localImageWarning);
            }
            return PublishResult.success(permalink, publishedId);

        } catch (IOException e) {
            return PublishResult.retryable(str(R.string.f5_threads_sync_network_error, "Network error while publishing to Threads: %1$s", e.getMessage()));
        } catch (Exception e) {
            return PublishResult.failure(str(R.string.f5_threads_sync_process_error, "Error processing Threads API: %1$s", e.getMessage()));
        }
    }

    public static class PostMetricsResult {
        public final int reach;
        public final int likes;
        public final int comments;
        public final int shares;

        public PostMetricsResult(int reach, int likes, int comments, int shares) {
            this.reach = reach;
            this.likes = likes;
            this.comments = comments;
            this.shares = shares;
        }
    }

    private static final AtomicBoolean isAnalyticsSyncInProgress = new AtomicBoolean(false);

    public static boolean syncAllPublishedAnalyticsSync(Context context, boolean forceRefresh) {
        if (context == null) return false;
        Context appContext = context.getApplicationContext();
        if (!NetworkUtils.isNetworkAvailable(appContext)) return false;

        SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(appContext);
        if (!forceRefresh) {
            long lastSync = prefs.getLastAnalyticsSyncTime();
            long now = System.currentTimeMillis();
            if (now >= lastSync && now - lastSync < 15 * 60 * 1000L) {
                return false;
            }
        }
        if (!isAnalyticsSyncInProgress.compareAndSet(false, true)) {
            return false;
        }

        try {
            DatabaseHelper db = DatabaseHelper.getInstance(appContext);
            db.recoverPublishedChannelIds();
            int facebookFollowers=fetchRealFollowerCountSync(SocialPlatform.FACEBOOK,prefs.getFacebookPageToken(),prefs.getFacebookPageId());
            int threadsFollowers=fetchRealFollowerCountSync(SocialPlatform.THREADS,prefs.getThreadsToken(),prefs.getThreadsUserId());
            boolean fbMetrics=false,thMetrics=false,fbPosts=false,thPosts=false;
            for (DatabaseHelper.ChannelPost post : db.getPublishedChannels()) {
                if(post.platform==SocialPlatform.FACEBOOK)fbPosts=true;else thPosts=true;
                String token=post.platform==SocialPlatform.FACEBOOK?prefs.getFacebookPageToken():prefs.getThreadsToken();
                PostMetricsResult metrics=fetchRealPostMetricsSync(post.externalId,post.platform,token);
                if(metrics!=null) {
                    int followers=post.platform==SocialPlatform.FACEBOOK?facebookFollowers:threadsFollowers;
                    db.saveChannelMetrics(post,metrics.likes,metrics.comments,metrics.shares,metrics.reach,followers);
                    if(post.platform==SocialPlatform.FACEBOOK)fbMetrics=true;else thMetrics=true;
                }
            }
            // Post interaction history does not depend on follower permissions.
            for(SocialPlatform platform:new SocialPlatform[]{SocialPlatform.FACEBOOK,SocialPlatform.THREADS}) {
                boolean metrics=platform==SocialPlatform.FACEBOOK?fbMetrics:thMetrics;
                int followers=platform==SocialPlatform.FACEBOOK?facebookFollowers:threadsFollowers;
                if(metrics||followers>=0) {
                    int[] totals=db.getChannelTotals(platform);
                    boolean hasPosts=platform==SocialPlatform.FACEBOOK?fbPosts:thPosts;
                    db.upsertDailyAnalyticsSnapshot(platform.name(),-1,
                        metrics||!hasPosts?totals[0]:-1,metrics||!hasPosts?totals[1]:-1,metrics||!hasPosts?totals[2]:-1,followers);
                }
            }
            boolean synced=fbMetrics||thMetrics||facebookFollowers>=0||threadsFollowers>=0;
            if(synced)prefs.setLastAnalyticsSyncTime(System.currentTimeMillis());
            return synced;
        } finally {
            isAnalyticsSyncInProgress.set(false);
        }
    }

    public static PostMetricsResult fetchRealPostMetricsSync(String postId, SocialPlatform platform, String accessToken) {
        if (accessToken == null || accessToken.trim().isEmpty() || postId == null || postId.trim().isEmpty()) {
            return null;
        }
        String cleanToken = accessToken.trim();
        String cleanPostId = postId.trim();

        try {
            if (platform == SocialPlatform.FACEBOOK) {
                // Chỉ đếm bình luận cấp 1 (filter(toplevel)), tránh cộng dồn reply của Bot/Page bên dưới
                String url = "https://graph.facebook.com/v19.0/" + Uri.encode(cleanPostId) +
                        "?fields=shares,likes.summary(true),comments.filter(toplevel).summary(true)&access_token=" + Uri.encode(cleanToken);
                Request req = new Request.Builder().url(url).get().build();
                try (Response resp = client.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        JsonObject obj = JsonParser.parseString(resp.body().string()).getAsJsonObject();
                        int likes = 0;
                        int comments = 0;
                        int shares = 0;

                        if (obj.has("likes") && obj.getAsJsonObject("likes").has("summary")) {
                            likes = obj.getAsJsonObject("likes").getAsJsonObject("summary").get("total_count").getAsInt();
                        }
                        if (obj.has("comments") && obj.getAsJsonObject("comments").has("summary")) {
                            comments = obj.getAsJsonObject("comments").getAsJsonObject("summary").get("total_count").getAsInt();
                        }
                        if (obj.has("shares") && obj.getAsJsonObject("shares").has("count")) {
                            shares = obj.getAsJsonObject("shares").get("count").getAsInt();
                        }
                        if (!obj.has("likes") || !obj.has("comments")) return null;
                        int reach = -1;
                        return new PostMetricsResult(reach, likes, comments, shares);
                    }
                }
            } else if (platform == SocialPlatform.THREADS) {
                for(String requestedMetrics:new String[]{"likes,replies,shares,views","likes,replies"}) {
                    String url="https://graph.threads.net/v1.0/"+Uri.encode(cleanPostId)+"/insights?metric="+requestedMetrics+"&access_token="+Uri.encode(cleanToken);
                    Request req=new Request.Builder().url(url).get().build();
                    try(Response resp=client.newCall(req).execute()) {
                        if(resp.isSuccessful()&&resp.body()!=null) {
                            JsonObject obj=JsonParser.parseString(resp.body().string()).getAsJsonObject();
                            int likes=insightValue(obj,"likes"),replies=insightValue(obj,"replies");
                            if(likes>=0&&replies>=0)return new PostMetricsResult(insightValue(obj,"views"),likes,replies,insightValue(obj,"shares"));
                        }
                        // Optional metrics can be unavailable on a specific account/post.
                        // Do not retry rate limits/authentication failures through another query.
                        if(resp.code()!=400)break;
                    }
                }
            }
        } catch (Exception ignored) {}

        return null;
    }

    private static int insightValue(JsonObject response, String name) {
        if (!response.has("data") || !response.get("data").isJsonArray()) return -1;
        for (com.google.gson.JsonElement element : response.getAsJsonArray("data")) {
            JsonObject item = element.getAsJsonObject();
            if (!item.has("name") || !name.equals(item.get("name").getAsString())) continue;
            if (item.has("total_value") && item.getAsJsonObject("total_value").has("value"))
                return item.getAsJsonObject("total_value").get("value").getAsInt();
            if (item.has("values") && item.getAsJsonArray("values").size() > 0) {
                JsonObject value = item.getAsJsonArray("values").get(0).getAsJsonObject();
                if (value.has("value") && !value.get("value").isJsonNull()) return value.get("value").getAsInt();
            }
        }
        return -1;
    }

    public static int fetchRealFollowerCountSync(SocialPlatform platform, String accessToken, String pageOrUserId) {
        if (accessToken == null || accessToken.trim().isEmpty()) {
            return -1;
        }
        String cleanToken = accessToken.trim();
        try {
            if (platform == SocialPlatform.FACEBOOK) {
                String target = (pageOrUserId != null && !pageOrUserId.trim().isEmpty()) ? pageOrUserId.trim() : "me";
                String url = "https://graph.facebook.com/v19.0/" + target + "?fields=followers_count&access_token=" + Uri.encode(cleanToken);
                Request req = new Request.Builder().url(url).get().build();
                try (Response resp = client.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        JsonObject obj = JsonParser.parseString(resp.body().string()).getAsJsonObject();
                        if (obj.has("followers_count")) {
                            return obj.get("followers_count").getAsInt();

                        }
                    }
                }
            } else if (platform == SocialPlatform.THREADS) {
                String target = pageOrUserId != null && !pageOrUserId.trim().isEmpty() ? pageOrUserId.trim() : "me";
                String url = "https://graph.threads.net/v1.0/" + Uri.encode(target)
                        + "/threads_insights?metric=followers_count&access_token=" + Uri.encode(cleanToken);
                Request req = new Request.Builder().url(url).get().build();
                try (Response resp = client.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        return insightValue(JsonParser.parseString(resp.body().string()).getAsJsonObject(), "followers_count");
                    }
                }
            }
        } catch (Exception ignored) {}

        return -1;
    }
}
