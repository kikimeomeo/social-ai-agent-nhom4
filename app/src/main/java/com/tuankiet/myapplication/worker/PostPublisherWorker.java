package com.tuankiet.myapplication.worker;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.model.WebImageOption;
import com.tuankiet.myapplication.util.NotificationHelper;
import com.tuankiet.myapplication.util.RealSocialPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * F5: WorkManager Worker for Multi-Channel Offline Queue & Autonomous Publishing
 * Features:
 * - Offline Queue: Automatically triggers when network becomes available
 * - Idempotency (Anti-duplicate): Ensures no duplicate posts even if invoked multiple times or retried
 * - Error Handling: Automatic exponential retry on network/rate-limit errors, clear failure classification
 * - Traceability: Saves post URLs / permalinks and notifies user
 */
public class PostPublisherWorker extends Worker {

    public static final String TAG = "PostPublisherWorker";
    public static final String UNIQUE_WORK_NAME = "social_ai_offline_publisher";
    public static final int MAX_RETRY = 3;

    public static final String KEY_POST_ID = "key_post_id";
    public static final String KEY_IDEMPOTENCY_KEY = "key_idempotency_key";

    public static final String OUTPUT_ERROR_MESSAGE = "output_error_message";
    public static final String OUTPUT_POST_ID = "output_post_id";
    public static final String OUTPUT_FB_URL = "output_fb_url";
    public static final String OUTPUT_THREADS_URL = "output_threads_url";
    public static final String OUTPUT_THREADS_WARNING = "output_threads_warning";

    private static final Object PUBLISH_LOCK = new Object();
    private static final String LOCK_PREFS_NAME = "post_publisher_locks";
    private static final String KEY_LOCK_SESSION_PREFIX = "lock_session_";
    private static final String KEY_LOCK_TIME_PREFIX = "lock_time_";
    public static final long STALE_PUBLISHING_TIMEOUT_MS = 3L * 60L * 1000L;
    private static final String PROCESS_SESSION_ID = UUID.randomUUID().toString();

    private volatile long activePostId = -1L;

    public PostPublisherWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    private static String str(Context context, @StringRes int resId, Object... args) {
        Context localized = ContextCompat.getContextForLanguage(context);
        return args.length > 0 ? localized.getString(resId, args) : localized.getString(resId);
    }

    public static boolean isPostLockedOrFinalized(String status) {
        return Post.STATUS_PUBLISHED.equals(status)
                || Post.STATUS_HANDED_OFF.equals(status)
                || Post.STATUS_PUBLISHING.equals(status);
    }

    public static boolean isPublishingLockStale(
            String lockSessionId,
            String currentSessionId,
            long lockStartedAtMillis,
            long nowMillis,
            long staleTimeoutMillis) {
        if (lockSessionId == null || lockSessionId.trim().isEmpty()) {
            return true;
        }
        if (!lockSessionId.equals(currentSessionId)) {
            return true;
        }
        if (lockStartedAtMillis <= 0L) {
            return true;
        }
        return nowMillis - lockStartedAtMillis >= staleTimeoutMillis;
    }

    public static void applyFinalizedDuplicateState(Post duplicate, Post primary) {
        if (duplicate == null || primary == null) return;
        duplicate.setStatus(primary.getStatus());
        duplicate.setPublishedFacebook(primary.isPublishedFacebook());
        duplicate.setPublishedThreads(primary.isPublishedThreads());
        duplicate.setFbChannelStatus(primary.getFbChannelStatus());
        duplicate.setThreadsChannelStatus(primary.getThreadsChannelStatus());
        duplicate.setFbPostUrl(primary.getFbPostUrl());
        duplicate.setThreadsPostUrl(primary.getThreadsPostUrl());
        duplicate.setFbPostId(primary.getFbPostId());
        duplicate.setThreadsPostId(primary.getThreadsPostId());
        duplicate.setFbError(primary.getFbError());
        duplicate.setThreadsError(primary.getThreadsError());
        duplicate.setPublishError(primary.getPublishError());
    }

    private static SharedPreferences getLockPrefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(LOCK_PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void recordPublishingLock(Context context, long postId) {
        getLockPrefs(context).edit()
                .putString(KEY_LOCK_SESSION_PREFIX + postId, PROCESS_SESSION_ID)
                .putLong(KEY_LOCK_TIME_PREFIX + postId, System.currentTimeMillis())
                .commit();
    }

    private static void clearPublishingLock(Context context, long postId) {
        getLockPrefs(context).edit()
                .remove(KEY_LOCK_SESSION_PREFIX + postId)
                .remove(KEY_LOCK_TIME_PREFIX + postId)
                .commit();
    }

    private static boolean isPostPublishingLockStale(Context context, long postId) {
        SharedPreferences lockPrefs = getLockPrefs(context);
        String session = lockPrefs.getString(KEY_LOCK_SESSION_PREFIX + postId, "");
        long startedAt = lockPrefs.getLong(KEY_LOCK_TIME_PREFIX + postId, 0L);
        return isPublishingLockStale(
                session,
                PROCESS_SESSION_ID,
                startedAt,
                System.currentTimeMillis(),
                STALE_PUBLISHING_TIMEOUT_MS
        );
    }

    private static boolean resetPublishingPostToPending(Context context, DatabaseHelper dbHelper, long postId) {
        Post current = dbHelper.getPostById(postId);
        if (current == null || !Post.STATUS_PUBLISHING.equals(current.getStatus())) {
            clearPublishingLock(context, postId);
            return false;
        }
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("status", Post.STATUS_PENDING);
        if (Post.STATUS_PUBLISHING.equals(current.getFbChannelStatus())) {
            cv.put("fb_channel_status", Post.STATUS_PENDING);
        }
        if (Post.STATUS_PUBLISHING.equals(current.getThreadsChannelStatus())) {
            cv.put("threads_channel_status", Post.STATUS_PENDING);
        }
        int updated = db.update(
                "posts",
                cv,
                "id = ? AND status = ?",
                new String[]{String.valueOf(postId), Post.STATUS_PUBLISHING}
        );
        clearPublishingLock(context, postId);
        return updated == 1;
    }

    private static void recoverOrphanedPublishingPosts(Context context, DatabaseHelper dbHelper) {
        List<Long> publishingIds = new ArrayList<>();
        try (Cursor c = dbHelper.getReadableDatabase().rawQuery(
                "SELECT id FROM posts WHERE status = ?",
                new String[]{Post.STATUS_PUBLISHING})) {
            while (c.moveToNext()) {
                publishingIds.add(c.getLong(0));
            }
        }
        for (Long postId : publishingIds) {
            if (isPostPublishingLockStale(context, postId)) {
                Log.w(TAG, "Recovering stale/orphaned STATUS_PUBLISHING post " + postId + " back to PENDING_QUEUE.");
                resetPublishingPostToPending(context, dbHelper, postId);
            }
        }
    }

    private static Post findLockedOrFinalizedPostByKey(DatabaseHelper dbHelper, String effectiveKey) {
        if (effectiveKey == null || effectiveKey.trim().isEmpty()) {
            return null;
        }
        long matchedId = -1L;
        try (Cursor c = dbHelper.getReadableDatabase().rawQuery(
                "SELECT id FROM posts WHERE idempotency_key = ? AND status IN (?, ?, ?) "
                        + "ORDER BY CASE status WHEN ? THEN 0 WHEN ? THEN 1 ELSE 2 END, id ASC LIMIT 1",
                new String[]{
                        effectiveKey.trim(),
                        Post.STATUS_PUBLISHED,
                        Post.STATUS_HANDED_OFF,
                        Post.STATUS_PUBLISHING,
                        Post.STATUS_PUBLISHED,
                        Post.STATUS_HANDED_OFF
                })) {
            if (c.moveToFirst()) {
                matchedId = c.getLong(0);
            }
        }
        return matchedId > 0 ? dbHelper.getPostById(matchedId) : null;
    }

    private static void syncDuplicatePostFromPrimary(DatabaseHelper dbHelper, long duplicatePostId, Post primary) {
        Post duplicate = dbHelper.getPostById(duplicatePostId);
        if (duplicate != null && !isPostLockedOrFinalized(duplicate.getStatus())) {
            applyFinalizedDuplicateState(duplicate, primary);
            dbHelper.updatePost(duplicate);
        }
    }

    public static boolean isAllTargetedChannelsPublished(Post post) {
        if (post == null) return false;
        boolean hasAnyTarget = post.isTargetFacebook() || post.isTargetThreads();
        if (!hasAnyTarget) return false;
        if (post.isTargetFacebook() && !post.isPublishedFacebook()) return false;
        if (post.isTargetThreads() && !post.isPublishedThreads()) return false;
        return true;
    }

    public static boolean shouldAttemptChannel(boolean targeted, boolean alreadyPublished, String channelStatus) {
        return targeted && !alreadyPublished && !Post.STATUS_FAILED.equals(channelStatus);
    }

    public static boolean shouldRetryAfterAttempt(int retryCount, boolean hasRetryableError) {
        return hasRetryableError && retryCount < MAX_RETRY;
    }

    public static String resolveThreadsImageUrl(Post post) {
        if (post == null) return null;
        WebImageOption selectedWeb = post.getSelectedWebImage();
        if (selectedWeb != null && RealSocialPublisher.isPublicHttpsUrl(selectedWeb.imageUrl)) {
            return selectedWeb.imageUrl.trim();
        }
        String rawImage = post.getImageUrl();
        return (rawImage != null && !rawImage.trim().isEmpty()) ? rawImage.trim() : null;
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);

        long targetPostId = getInputData().getLong(KEY_POST_ID, -1L);
        String idempotencyKey = getInputData().getString(KEY_IDEMPOTENCY_KEY);

        Log.d(TAG, "Starting PostPublisherWorker: targetPostId=" + targetPostId + ", idempotencyKey=" + idempotencyKey);

        if (targetPostId > 0) {
            Post post = dbHelper.getPostById(targetPostId);
            if (post == null && idempotencyKey != null && !idempotencyKey.trim().isEmpty()) {
                post = dbHelper.getPostByIdempotencyKey(idempotencyKey);
            }
            if (post == null) {
                Log.e(TAG, "Post not found with ID: " + targetPostId);
                return Result.failure(new Data.Builder()
                        .putString(OUTPUT_ERROR_MESSAGE, str(context, R.string.f5_post_not_found, targetPostId))
                        .build());
            }
            return processPostPublishing(context, dbHelper, post, idempotencyKey).result;
        } else {
            // Recover any orphaned STATUS_PUBLISHING posts from a killed process before querying PENDING_QUEUE
            synchronized (PUBLISH_LOCK) {
                recoverOrphanedPublishingPosts(context, dbHelper);
            }
            // Process all pending posts in the queue
            List<Post> pendingPosts = dbHelper.getPendingPosts();
            Log.d(TAG, "Processing pending queue with " + pendingPosts.size() + " posts");

            boolean hasRetryable = false;
            for (Post p : pendingPosts) {
                if (isStopped()) {
                    hasRetryable = true;
                    break;
                }
                PublishAttempt attempt = processPostPublishing(context, dbHelper, p, p.getIdempotencyKey());
                if (attempt.retryable) {
                    hasRetryable = true;
                }
            }

            if (hasRetryable) {
                return Result.retry();
            }
            return Result.success();
        }
    }

    @Override
    public void onStopped() {
        super.onStopped();
        long postIdToReset = activePostId;
        if (postIdToReset > 0) {
            synchronized (PUBLISH_LOCK) {
                DatabaseHelper dbHelper = DatabaseHelper.getInstance(getApplicationContext());
                if (resetPublishingPostToPending(getApplicationContext(), dbHelper, postIdToReset)) {
                    Log.w(TAG, "Worker stopped mid-flight; reset post " + postIdToReset + " to PENDING_QUEUE.");
                }
            }
        }
    }

    /** Keep retry intent in app code instead of inspecting WorkManager's internal result classes. */
    private static final class PublishAttempt {
        final Result result;
        final boolean retryable;

        PublishAttempt(Result result, boolean retryable) {
            this.result = result;
            this.retryable = retryable;
        }
    }

    private PublishAttempt processPostPublishing(Context context, DatabaseHelper dbHelper, Post initialPost, String inputIdempotencyKey) {
        Post post;
        synchronized (PUBLISH_LOCK) {
            // --- 1. CHỐNG TRÙNG LẶP & KHÓA NGUYÊN TỬ TRONG DB ---
            String effectiveKey = (inputIdempotencyKey != null && !inputIdempotencyKey.trim().isEmpty())
                    ? inputIdempotencyKey.trim()
                    : (initialPost.getIdempotencyKey() != null ? initialPost.getIdempotencyKey().trim() : "");
            if (!effectiveKey.isEmpty()) {
                Post existingByKey = findLockedOrFinalizedPostByKey(dbHelper, effectiveKey);
                if (existingByKey != null && Post.STATUS_PUBLISHING.equals(existingByKey.getStatus())) {
                    if (isPostPublishingLockStale(context, existingByKey.getId())) {
                        Log.w(TAG, "Recovering stale STATUS_PUBLISHING lock on post " + existingByKey.getId());
                        resetPublishingPostToPending(context, dbHelper, existingByKey.getId());
                    } else {
                        Log.i(TAG, "Idempotency key check: key=" + effectiveKey + " is actively PUBLISHING on post "
                                + existingByKey.getId() + ". Returning retry.");
                        return new PublishAttempt(Result.retry(), true);
                    }
                } else if (existingByKey != null && isPostLockedOrFinalized(existingByKey.getStatus())) {
                    if (existingByKey.getId() != initialPost.getId()) {
                        syncDuplicatePostFromPrimary(dbHelper, initialPost.getId(), existingByKey);
                    }
                    Log.i(TAG, "Idempotency key check: key=" + effectiveKey + " already handled on post "
                            + existingByKey.getId() + " (" + existingByKey.getStatus() + "). Skipping.");
                    return new PublishAttempt(Result.success(buildOutputData(existingByKey, null)), false);
                }
            }

            Post fresh = dbHelper.getPostById(initialPost.getId());
            if (fresh == null) {
                return new PublishAttempt(Result.failure(new Data.Builder()
                        .putString(OUTPUT_ERROR_MESSAGE, str(context, R.string.f5_post_not_found, initialPost.getId()))
                        .build()), false);
            }

            if (Post.STATUS_PUBLISHING.equals(fresh.getStatus())) {
                if (isPostPublishingLockStale(context, fresh.getId())) {
                    Log.w(TAG, "Recovering stale STATUS_PUBLISHING lock on post " + fresh.getId());
                    resetPublishingPostToPending(context, dbHelper, fresh.getId());
                    fresh = dbHelper.getPostById(fresh.getId());
                    if (fresh == null) {
                        return new PublishAttempt(Result.failure(new Data.Builder()
                                .putString(OUTPUT_ERROR_MESSAGE, str(context, R.string.f5_post_not_found, initialPost.getId()))
                                .build()), false);
                    }
                } else {
                    Log.i(TAG, "Post " + fresh.getId() + " is actively PUBLISHING. Returning retry.");
                    return new PublishAttempt(Result.retry(), true);
                }
            } else if (isPostLockedOrFinalized(fresh.getStatus())) {
                Log.i(TAG, "Idempotency check: Post " + fresh.getId() + " is already " + fresh.getStatus() + ". Skipping.");
                return new PublishAttempt(Result.success(buildOutputData(fresh, null)), false);
            }

            if (isAllTargetedChannelsPublished(fresh)) {
                Log.i(TAG, "Idempotency check: All target channels already published for post " + fresh.getId());
                fresh.setStatus(Post.STATUS_PUBLISHED);
                dbHelper.updatePost(fresh);
                return new PublishAttempt(Result.success(buildOutputData(fresh, null)), false);
            }

            if (fresh.getRetryCount() >= MAX_RETRY) {
                String maxRetryErr = str(context, R.string.f5_max_retry_exceeded, MAX_RETRY);
                if (fresh.getPublishError() != null && !fresh.getPublishError().trim().isEmpty()) {
                    maxRetryErr = fresh.getPublishError().trim() + "\n" + maxRetryErr;
                }
                fresh.setStatus(Post.STATUS_FAILED);
                fresh.setPublishError(maxRetryErr);
                if (shouldAttemptChannel(fresh.isTargetFacebook(), fresh.isPublishedFacebook(), fresh.getFbChannelStatus())) {
                    fresh.setFbChannelStatus(Post.STATUS_FAILED);
                }
                if (shouldAttemptChannel(fresh.isTargetThreads(), fresh.isPublishedThreads(), fresh.getThreadsChannelStatus())) {
                    fresh.setThreadsChannelStatus(Post.STATUS_FAILED);
                }
                dbHelper.updatePost(fresh);
                return new PublishAttempt(Result.failure(buildFailureData(fresh, maxRetryErr)), false);
            }

            boolean attemptFb = shouldAttemptChannel(fresh.isTargetFacebook(), fresh.isPublishedFacebook(), fresh.getFbChannelStatus());
            boolean attemptThreads = shouldAttemptChannel(fresh.isTargetThreads(), fresh.isPublishedThreads(), fresh.getThreadsChannelStatus());
            if (!attemptFb && !attemptThreads) {
                String existingErr = fresh.getPublishError() != null ? fresh.getPublishError() : "";
                fresh.setStatus(Post.STATUS_FAILED);
                dbHelper.updatePost(fresh);
                return new PublishAttempt(Result.failure(buildFailureData(fresh, existingErr)), false);
            }

            // Atomic conditional SQLite update to STATUS_PUBLISHING before any network call
            SQLiteDatabase db = dbHelper.getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("status", Post.STATUS_PUBLISHING);
            int nextRetryCount = fresh.getRetryCount() + 1;
            cv.put("retry_count", nextRetryCount);
            if (attemptFb) {
                cv.put("fb_channel_status", Post.STATUS_PUBLISHING);
            }
            if (attemptThreads) {
                cv.put("threads_channel_status", Post.STATUS_PUBLISHING);
            }
            int updatedRows = db.update(
                    "posts",
                    cv,
                    "id = ? AND (status IS NULL OR status NOT IN (?, ?, ?))",
                    new String[]{
                            String.valueOf(fresh.getId()),
                            Post.STATUS_PUBLISHED,
                            Post.STATUS_HANDED_OFF,
                            Post.STATUS_PUBLISHING
                    }
            );
            if (updatedRows != 1) {
                Post latest = dbHelper.getPostById(fresh.getId());
                if (latest != null && (Post.STATUS_PUBLISHED.equals(latest.getStatus())
                        || Post.STATUS_HANDED_OFF.equals(latest.getStatus()))) {
                    Log.i(TAG, "Atomic publishing lock missed; post " + fresh.getId() + " already finalized (" + latest.getStatus() + ").");
                    return new PublishAttempt(Result.success(buildOutputData(latest, null)), false);
                }
                Log.i(TAG, "Atomic publishing lock missed for post " + fresh.getId() + ". Returning retry.");
                return new PublishAttempt(Result.retry(), true);
            }

            recordPublishingLock(context, fresh.getId());
            activePostId = fresh.getId();
            fresh.setRetryCount(nextRetryCount);
            fresh.setStatus(Post.STATUS_PUBLISHING);
            if (attemptFb) {
                fresh.setFbChannelStatus(Post.STATUS_PUBLISHING);
            }
            if (attemptThreads) {
                fresh.setThreadsChannelStatus(Post.STATUS_PUBLISHING);
            }
            post = fresh;
        }

        try {
        SecurePreferenceManager secPrefs = SecurePreferenceManager.getInstance(context);
        boolean anyRetryable = false;
        boolean anyPermanentFailure = false;
        StringBuilder errorSummary = new StringBuilder();
        String threadsWarning = null;

        // --- 2. XUẤT BẢN ĐỘC LẬP LÊN FACEBOOK ---
        if (shouldAttemptChannel(post.isTargetFacebook(), post.isPublishedFacebook(), post.getFbChannelStatus())) {
            String fbToken = secPrefs.getFacebookPageToken();
            String fbPageId = secPrefs.getFacebookPageId();

            if (fbToken != null && !fbToken.trim().isEmpty() && fbPageId != null && !fbPageId.trim().isEmpty()) {
                Log.d(TAG, "Publishing to Facebook Page via Meta Graph API...");
                RealSocialPublisher.PublishResult fbRes = RealSocialPublisher.postToFacebookPageSync(
                        context, fbPageId, fbToken, post.getContentFacebook(), post.getImageUrl()
                );

                if (fbRes.success) {
                    post.setPublishedFacebook(true);
                    post.setFbPostUrl(fbRes.postUrl);
                    post.setFbPostId(fbRes.postId);

                    dbHelper.savePublishedChannel(post.getId(), SocialPlatform.FACEBOOK, fbRes.postId);

                    post.setFbChannelStatus(Post.STATUS_PUBLISHED);
                    post.setFbError(null);
                    dbHelper.updatePost(post);
                    Log.d(TAG, "Facebook post successful: " + fbRes.postUrl);
                } else {
                    Log.w(TAG, "Facebook post failed (retryable=" + fbRes.isRetryable + "): " + fbRes.errorMessage);
                    post.setFbError(fbRes.errorMessage);
                    if (fbRes.isRetryable) {
                        anyRetryable = true;
                        post.setFbChannelStatus(Post.STATUS_PENDING);
                        errorSummary.append(str(context, R.string.f5_fb_retry_prefix, fbRes.errorMessage)).append("\n");
                    } else {
                        anyPermanentFailure = true;
                        post.setFbChannelStatus(Post.STATUS_FAILED);
                        errorSummary.append(str(context, R.string.f5_fb_error_prefix, fbRes.errorMessage)).append("\n");
                    }
                    dbHelper.updatePost(post);
                }
            } else {
                anyPermanentFailure = true;
                String missingMsg = str(context, R.string.f5_fb_missing_credentials);
                post.setPublishedFacebook(false);
                post.setFbPostUrl(null);
                post.setFbChannelStatus(Post.STATUS_FAILED);
                post.setFbError(missingMsg);
                errorSummary.append(str(context, R.string.f5_fb_error_prefix, missingMsg)).append("\n");
                dbHelper.updatePost(post);
            }
        }

        // --- 3. XUẤT BẢN ĐỘC LẬP LÊN THREADS ---
        if (shouldAttemptChannel(post.isTargetThreads(), post.isPublishedThreads(), post.getThreadsChannelStatus())) {
            String threadsToken = secPrefs.getThreadsToken();
            String threadsUserId = secPrefs.getThreadsUserId();

            if (threadsToken != null && !threadsToken.trim().isEmpty()) {
                Log.d(TAG, "Publishing to Threads via Official API...");
                String resolvedThreadsImage = resolveThreadsImageUrl(post);
                RealSocialPublisher.PublishResult threadsRes = RealSocialPublisher.postToThreadsSync(
                        context, threadsUserId, threadsToken, post.getContentThreads(), resolvedThreadsImage
                );

                if (threadsRes.success) {
                    post.setPublishedThreads(true);
                    post.setThreadsPostUrl(threadsRes.postUrl);
                    post.setThreadsPostId(threadsRes.postId);

                    dbHelper.savePublishedChannel(post.getId(), SocialPlatform.THREADS, threadsRes.postId);

                    post.setThreadsChannelStatus(Post.STATUS_PUBLISHED);
                    if (threadsRes.warningMessage != null && !threadsRes.warningMessage.trim().isEmpty()) {
                        threadsWarning = threadsRes.warningMessage.trim();
                        post.setThreadsError(threadsWarning);
                        final String warningToShow = threadsWarning;
                        new Handler(Looper.getMainLooper()).post(() ->
                                Toast.makeText(context, warningToShow, Toast.LENGTH_LONG).show()
                        );
                        NotificationHelper.showNotification(
                                context,
                                str(context, R.string.f5_threads_image_warning_title),
                                threadsWarning
                        );
                    } else {
                        post.setThreadsError(null);
                    }
                    dbHelper.saveThreadsPublication(threadsRes.postId, threadsRes.postUrl, post.getContentThreads());
                    dbHelper.updatePost(post);
                    Log.d(TAG, "Threads post successful: " + threadsRes.postUrl);
                } else {
                    Log.w(TAG, "Threads post failed (retryable=" + threadsRes.isRetryable + "): " + threadsRes.errorMessage);
                    post.setThreadsError(threadsRes.errorMessage);
                    if (threadsRes.isRetryable) {
                        anyRetryable = true;
                        post.setThreadsChannelStatus(Post.STATUS_PENDING);
                        errorSummary.append(str(context, R.string.f5_threads_retry_prefix, threadsRes.errorMessage)).append("\n");
                    } else {
                        anyPermanentFailure = true;
                        post.setThreadsChannelStatus(Post.STATUS_FAILED);
                        errorSummary.append(str(context, R.string.f5_threads_error_prefix, threadsRes.errorMessage)).append("\n");
                    }
                    dbHelper.updatePost(post);
                }
            } else {
                anyPermanentFailure = true;
                String missingMsg = str(context, R.string.f5_threads_missing_credentials);
                post.setPublishedThreads(false);
                post.setThreadsPostUrl(null);
                post.setThreadsChannelStatus(Post.STATUS_FAILED);
                post.setThreadsError(missingMsg);
                errorSummary.append(str(context, R.string.f5_threads_error_prefix, missingMsg)).append("\n");
                dbHelper.updatePost(post);
            }
        }

        // --- 4. XỬ LÝ TRẠNG THÁI TỔNG HỢP ---
        if (anyRetryable) {
            if (shouldRetryAfterAttempt(post.getRetryCount(), true)) {
                String combinedErr = errorSummary.toString().trim();
                post.setStatus(Post.STATUS_PENDING);
                post.setPublishError(combinedErr);
                dbHelper.updatePost(post);
                return new PublishAttempt(Result.retry(), true);
            } else {
                // Reached MAX_RETRY: finalize retryable channels as FAILED
                if (post.isTargetFacebook() && !post.isPublishedFacebook() && Post.STATUS_PENDING.equals(post.getFbChannelStatus())) {
                    post.setFbChannelStatus(Post.STATUS_FAILED);
                }
                if (post.isTargetThreads() && !post.isPublishedThreads() && Post.STATUS_PENDING.equals(post.getThreadsChannelStatus())) {
                    post.setThreadsChannelStatus(Post.STATUS_FAILED);
                }
                errorSummary.append(str(context, R.string.f5_max_retry_exceeded, MAX_RETRY));
                anyPermanentFailure = true;
            }
        }

        boolean priorChannelFailed = (post.isTargetFacebook() && !post.isPublishedFacebook() && Post.STATUS_FAILED.equals(post.getFbChannelStatus()))
                || (post.isTargetThreads() && !post.isPublishedThreads() && Post.STATUS_FAILED.equals(post.getThreadsChannelStatus()));

        if (anyPermanentFailure || priorChannelFailed) {
            String combinedErr = errorSummary.toString().trim();
            if (combinedErr.isEmpty()) {
                combinedErr = post.getPublishError() != null ? post.getPublishError() : "";
            }
            post.setStatus(Post.STATUS_FAILED);
            post.setPublishError(combinedErr);
            dbHelper.updatePost(post);
            NotificationHelper.showNotification(
                    context,
                    str(context, R.string.f5_notif_publish_error_title),
                    str(context, R.string.f5_notif_publish_error_body, post.getTopic(), combinedErr)
            );
            return new PublishAttempt(Result.failure(buildFailureData(post, combinedErr)), false);
        }

        // --- 5. HOÀN THÀNH XUẤT BẢN & LƯU VẾT ---
        post.setStatus(Post.STATUS_PUBLISHED);
        post.setPublishError(null);
        dbHelper.updatePost(post);

        String mainUrl = post.getThreadsPostUrl();
        if (mainUrl == null || mainUrl.isEmpty()) {
            mainUrl = post.getFbPostUrl();
        }

        String successBody = str(context, R.string.f5_notif_publish_success_body, post.getTopic());
        if (threadsWarning != null) {
            successBody = successBody + "\n" + threadsWarning;
        }
        NotificationHelper.showPostPublishedNotification(
                context,
                str(context, R.string.f5_notif_publish_success_title),
                successBody,
                mainUrl
        );

        return new PublishAttempt(Result.success(buildOutputData(post, threadsWarning)), false);
        } finally {
            activePostId = -1L;
            clearPublishingLock(context, post.getId());
        }
    }

    private Data buildOutputData(Post post, String threadsWarning) {
        Data.Builder builder = new Data.Builder()
                .putLong(OUTPUT_POST_ID, post.getId())
                .putString(OUTPUT_FB_URL, post.getFbPostUrl() != null ? post.getFbPostUrl() : "")
                .putString(OUTPUT_THREADS_URL, post.getThreadsPostUrl() != null ? post.getThreadsPostUrl() : "");
        if (threadsWarning != null && !threadsWarning.isEmpty()) {
            builder.putString(OUTPUT_THREADS_WARNING, threadsWarning);
        }
        return builder.build();
    }

    private Data buildFailureData(Post post, String combinedErr) {
        return new Data.Builder()
                .putLong(OUTPUT_POST_ID, post.getId())
                .putString(OUTPUT_FB_URL, post.getFbPostUrl() != null ? post.getFbPostUrl() : "")
                .putString(OUTPUT_THREADS_URL, post.getThreadsPostUrl() != null ? post.getThreadsPostUrl() : "")
                .putString(OUTPUT_ERROR_MESSAGE, combinedErr != null ? combinedErr : "")
                .build();
    }

    /**
     * Enqueue a specific post for publishing with idempotency key and exponential backoff retry.
     */
    public static UUID schedulePostPublish(Context context, long postId, String idempotencyKey) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        if (idempotencyKey == null || idempotencyKey.trim().isEmpty()) {
            idempotencyKey = UUID.randomUUID().toString();
        }

        Data inputData = new Data.Builder()
                .putLong(KEY_POST_ID, postId)
                .putString(KEY_IDEMPOTENCY_KEY, idempotencyKey)
                .build();

        OneTimeWorkRequest publishRequest = new OneTimeWorkRequest.Builder(PostPublisherWorker.class)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(inputData)
                .addTag("publish_post_" + postId)
                .build();

        WorkManager.getInstance(context).enqueueUniqueWork(
                "publish_post_" + postId,
                ExistingWorkPolicy.KEEP,
                publishRequest
        );

        return publishRequest.getId();
    }

    /**
     * Enqueue the global offline publisher to process all pending posts when network connects.
     */
    public static void scheduleOfflinePublisher(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        OneTimeWorkRequest publishRequest = new OneTimeWorkRequest.Builder(PostPublisherWorker.class)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(UNIQUE_WORK_NAME)
                .build();

        WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                publishRequest
        );
    }
}
