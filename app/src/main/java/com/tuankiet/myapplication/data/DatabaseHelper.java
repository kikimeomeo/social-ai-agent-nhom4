package com.tuankiet.myapplication.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.tuankiet.myapplication.model.AgentLog;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.CommentItem;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

public class DatabaseHelper extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "social_ai.db";
    private static final int DATABASE_VERSION = 10;

    private static DatabaseHelper instance;

    private static void createUsageTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS llm_usage (request_id TEXT PRIMARY KEY, timestamp INTEGER NOT NULL, " +
            "provider TEXT NOT NULL, requested_model TEXT NOT NULL, actual_model TEXT NOT NULL, http_status INTEGER, " +
            "outcome TEXT NOT NULL, input_tokens INTEGER, output_tokens INTEGER, total_tokens INTEGER, " +
            "reported_cost TEXT, estimated_cost TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_llm_usage_time ON llm_usage(timestamp)");
    }

    private static void upgradeF789(SQLiteDatabase db) {
        createUsageTable(db);
        createPostMetricsTable(db);
        addColumnIfMissing(db,"post_channel_metrics","reach","INTEGER");
        addColumnIfMissing(db,"post_channel_metrics","followers","INTEGER");
    }

    private static void createThreadsPublicationsTable(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS threads_publications (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        "threads_post_id TEXT NOT NULL UNIQUE, " +
                        "permalink TEXT, " +
                        "content TEXT NOT NULL, " +
                        "published_at INTEGER NOT NULL" +
                        ")"
        );
    }

    private static void createAnalyticsHistoryTable(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS analytics_history (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        "timestamp INTEGER NOT NULL, " +
                        "platform TEXT NOT NULL, " +
                        "reach INTEGER DEFAULT 0, " +
                        "likes INTEGER DEFAULT 0, " +
                        "comments INTEGER DEFAULT 0, " +
                        "shares INTEGER DEFAULT 0, " +
                        "follower_count INTEGER DEFAULT 0" +
                        ")"
        );
    }

    private static void createPostMetricsTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS post_channel_metrics (" +
                "post_id INTEGER NOT NULL, platform TEXT NOT NULL, external_id TEXT NOT NULL, " +
                "likes INTEGER, comments INTEGER, shares INTEGER, updated_at INTEGER, " +
                "PRIMARY KEY(post_id, platform))");
    }

    public void savePublishedChannel(long postId, SocialPlatform platform, String externalId) {
        if (postId <= 0 || externalId == null || externalId.trim().isEmpty()) return;
        ContentValues values = new ContentValues();
        values.put("post_id", postId);
        values.put("platform", platform.name());
        values.put("external_id", externalId.trim());
        SQLiteDatabase db = getWritableDatabase();
        db.insertWithOnConflict("post_channel_metrics", null, values, SQLiteDatabase.CONFLICT_IGNORE);
        // Changing identity invalidates metrics belonging to the previous remote post.
        ContentValues reset = new ContentValues();
        reset.putNull("likes"); reset.putNull("comments"); reset.putNull("shares"); reset.putNull("updated_at");
        reset.putNull("reach"); reset.putNull("followers");
        reset.put("external_id", externalId.trim());
        db.update("post_channel_metrics", reset, "post_id = ? AND platform = ? AND external_id != ?",
                new String[]{String.valueOf(postId), platform.name(), externalId.trim()});
        ContentValues remoteId = new ContentValues();
        remoteId.put(platform == SocialPlatform.FACEBOOK ? "fb_post_id" : "threads_post_id", externalId.trim());
        db.update("posts", remoteId, "id = ?", new String[]{String.valueOf(postId)});
    }

    public static class ChannelPost {
        public final long postId;
        public final SocialPlatform platform;
        public final String externalId;
        ChannelPost(long postId, SocialPlatform platform, String externalId) {
            this.postId = postId; this.platform = platform; this.externalId = externalId;
        }
    }

    public void recoverPublishedChannelIds() {
        // Older versions stored Threads IDs separately, keyed by the exact permalink.
        try (Cursor c = getReadableDatabase().rawQuery("SELECT p.id, t.threads_post_id FROM posts p " +
                "JOIN threads_publications t ON p.threads_post_url = t.permalink " +
                "WHERE p.published_threads = 1 AND p.threads_post_url IS NOT NULL AND p.threads_post_url != ''", null)) {
            while (c.moveToNext()) savePublishedChannel(c.getLong(0), SocialPlatform.THREADS, c.getString(1));
        }
        // Only recover Facebook IDs from the canonical numeric URL generated by this app.
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id, fb_post_url FROM posts WHERE published_fb = 1", null)) {
            while (c.moveToNext()) {
                String url = c.getString(1);
                if (url != null && url.matches("https://www\\.facebook\\.com/[0-9]+(_[0-9]+)?"))
                    savePublishedChannel(c.getLong(0), SocialPlatform.FACEBOOK, url.substring(url.lastIndexOf('/') + 1));
            }
        }
    }

    public List<ChannelPost> getPublishedChannels() {
        List<ChannelPost> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT m.post_id, m.platform, m.external_id " +
                "FROM post_channel_metrics m JOIN posts p ON p.id = m.post_id " +
                "WHERE (m.platform = 'FACEBOOK' AND p.published_fb = 1) " +
                "OR (m.platform = 'THREADS' AND p.published_threads = 1)", null)) {
            while (c.moveToNext()) result.add(new ChannelPost(c.getLong(0), SocialPlatform.valueOf(c.getString(1)), c.getString(2)));
        }
        return result;
    }

    public void saveChannelMetrics(ChannelPost post, int likes, int comments, int shares) {
        saveChannelMetrics(post,likes,comments,shares,-1,-1);
    }

    public void saveChannelMetrics(ChannelPost post,int likes,int comments,int shares,int reach,int followers) {
        ContentValues values = new ContentValues();
        if(reach>=0)values.put("reach",reach);else values.putNull("reach");
        if(followers>=0)values.put("followers",followers);else values.putNull("followers");
        values.put("likes", likes); values.put("comments", comments);
        if (shares >= 0) values.put("shares", shares);
        values.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("post_channel_metrics", values, "post_id = ? AND platform = ? AND external_id = ?",
                new String[]{String.valueOf(post.postId), post.platform.name(), post.externalId});
    }

    public int[] getPostMetrics(long postId) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT SUM(likes), SUM(comments), SUM(shares), " +
                "COUNT(updated_at), COUNT(shares) FROM post_channel_metrics WHERE post_id = ?",
                new String[]{String.valueOf(postId)})) {
            if (c.moveToFirst()) return new int[]{c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4)};
        }
        return new int[5];
    }

    public static class ChannelMetricSnapshot {
        public final SocialPlatform platform;
        public final int likes;
        public final int comments;
        public final int shares;
        public final boolean hasShares;
        public int reach=-1, followers=-1;
        public double engagementRate(){return followers>0?(likes+comments)*100.0/followers:-1;}

        public ChannelMetricSnapshot(SocialPlatform platform, int likes, int comments, int shares, boolean hasShares) {
            this.platform = platform;
            this.likes = likes;
            this.comments = comments;
            this.shares = shares;
            this.hasShares = hasShares;
        }
    }

    public List<ChannelMetricSnapshot> getPostChannelMetrics(long postId) {
        List<ChannelMetricSnapshot> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT platform, likes, comments, shares, reach, followers FROM post_channel_metrics " +
                        "WHERE post_id = ? AND updated_at IS NOT NULL ORDER BY platform",
                new String[]{String.valueOf(postId)})) {
            while (c.moveToNext()) {
                try {
                    SocialPlatform plat = SocialPlatform.valueOf(c.getString(0));
                    int likes = c.isNull(1) ? 0 : c.getInt(1);
                    int comments = c.isNull(2) ? 0 : c.getInt(2);
                    boolean hasShares = !c.isNull(3);
                    int shares = hasShares ? c.getInt(3) : 0;
                    ChannelMetricSnapshot metric=new ChannelMetricSnapshot(plat,likes,comments,shares,hasShares);
                    metric.reach=c.isNull(4)?-1:c.getInt(4);metric.followers=c.isNull(5)?-1:c.getInt(5);
                    list.add(metric);
                } catch (Exception ignored) {}
            }
        }
        return list;
    }

    public int[] getChannelTotals(SocialPlatform platform) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT SUM(m.likes), SUM(m.comments), SUM(m.shares), COUNT(m.updated_at) " +
                "FROM post_channel_metrics m JOIN posts p ON p.id = m.post_id WHERE m.platform = ? AND " +
                "((m.platform = 'FACEBOOK' AND p.published_fb = 1) OR (m.platform = 'THREADS' AND p.published_threads = 1))",
                new String[]{platform.name()})) {
            if (c.moveToFirst()) return new int[]{c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3)};
        }
        return new int[4];
    }

    public static synchronized DatabaseHelper getInstance(Context context) {
        if (instance == null) {
            instance = new DatabaseHelper(context.getApplicationContext());
        }
        return instance;
    }

    public DatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        // Table Posts
        db.execSQL("CREATE TABLE posts (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "topic TEXT, " +
                "tone TEXT, " +
                "content_fb TEXT, " +
                "content_threads TEXT, " +
                "content_li TEXT, " +
                "status TEXT, " +
                "target_fb INTEGER, " +
                "target_threads INTEGER DEFAULT 0, " +
                "target_li INTEGER, " +
                "created_at INTEGER, " +
                "image_url TEXT, " +
                "image_prompt TEXT, " +
                "image_options TEXT, " +
                "image_search_page INTEGER DEFAULT 0, " +
                "reach INTEGER, " +
                "likes INTEGER, " +
                "comments INTEGER, " +
                "shares INTEGER, " +
                "idempotency_key TEXT, " +
                "fb_post_id TEXT, " +
                "threads_post_id TEXT, " +
                "fb_post_url TEXT, " +
                "threads_post_url TEXT, " +
                "publish_error TEXT, " +
                "retry_count INTEGER DEFAULT 0, " +
                "published_fb INTEGER DEFAULT 0, " +
                "published_threads INTEGER DEFAULT 0, " +
                "fb_channel_status TEXT, " +
                "threads_channel_status TEXT, " +
                "fb_error TEXT, " +
                "threads_error TEXT)");

        // Table Comments
        db.execSQL("CREATE TABLE comments (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "platform TEXT, " +
                "post_title TEXT, " +
                "post_content TEXT, " +
                "author_name TEXT, " +
                "author_initial TEXT, " +
                "content TEXT, " +
                "time_ago TEXT, " +
                "external_comment_id TEXT, " +
                "category TEXT, " +
                "is_answered INTEGER, " +
                "reply_text TEXT, " +
                "ai_suggested_reply TEXT, " +
                "is_negative_flagged INTEGER, " +
                "risk_warning TEXT, " +
                "is_faq INTEGER DEFAULT 0, " +
                "has_personal_info INTEGER DEFAULT 0, " +
                "ai_confidence REAL DEFAULT 1.0, " +
                "auto_replied INTEGER DEFAULT 0, " +
                "auto_reply_blocked_reason TEXT)");

        // Table Accounts
        db.execSQL("CREATE TABLE accounts (" +
                "id TEXT PRIMARY KEY, " +
                "platform TEXT, " +
                "account_name TEXT, " +
                "handle TEXT, " +
                "is_connected INTEGER, " +
                "follower_count INTEGER, " +
                "avatar_initial TEXT, " +
                "status_message TEXT)");

        // Table Agent Logs
        db.execSQL("CREATE TABLE agent_logs (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "timestamp INTEGER, " +
                "step_name TEXT, " +
                "agent_role TEXT, " +
                "prompt_used TEXT, " +
                "output_snippet TEXT, " +
                "tokens_used INTEGER, " +
                "cost_estimate REAL, " +
                "duration_ms INTEGER, " +
                "model_name TEXT)");

        createThreadsPublicationsTable(db);
        createAnalyticsHistoryTable(db);
        createPostMetricsTable(db);
        upgradeF789(db);
    }

    @Override
    public void onUpgrade(
            SQLiteDatabase db,
            int oldVersion,
            int newVersion
    ) {
        if (oldVersion < 10) upgradeF789(db);
        if (oldVersion < 9) addColumnIfMissing(db, "posts", "image_options", "TEXT");
        if (oldVersion < 9) addColumnIfMissing(db, "posts", "image_search_page", "INTEGER DEFAULT 0");
        if (oldVersion < 2) {
            createThreadsPublicationsTable(db);
        }
        if (oldVersion < 3) {
            createAnalyticsHistoryTable(db);
            addColumnIfMissing(db, "posts", "content_threads", "TEXT");
            addColumnIfMissing(db, "posts", "target_threads", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "post_content", "TEXT");
            addColumnIfMissing(db, "comments", "external_comment_id", "TEXT");
            addColumnIfMissing(db, "comments", "is_faq", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "has_personal_info", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "ai_confidence", "REAL DEFAULT 1.0");
            addColumnIfMissing(db, "comments", "auto_replied", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "auto_reply_blocked_reason", "TEXT");
            // Migrate legacy seeded LinkedIn comments to Threads so Inbox reflects Facebook & Threads scope
            db.execSQL("UPDATE comments SET platform = 'THREADS' WHERE platform = 'LINKEDIN'");
        }
        if (oldVersion < 4) {
            // Ensure comments columns exist even if upgrading from v3 created by another branch
            addColumnIfMissing(db, "comments", "post_content", "TEXT");
            addColumnIfMissing(db, "comments", "external_comment_id", "TEXT");
            addColumnIfMissing(db, "comments", "is_faq", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "has_personal_info", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "ai_confidence", "REAL DEFAULT 1.0");
            addColumnIfMissing(db, "comments", "auto_replied", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "comments", "auto_reply_blocked_reason", "TEXT");
            db.execSQL("UPDATE comments SET platform = 'THREADS' WHERE platform = 'LINKEDIN'");

            // Add new columns to posts table for F5 Offline Queue & Idempotency
            addColumnIfMissing(db, "posts", "idempotency_key", "TEXT");
            addColumnIfMissing(db, "posts", "fb_post_url", "TEXT");
            addColumnIfMissing(db, "posts", "threads_post_url", "TEXT");
            addColumnIfMissing(db, "posts", "publish_error", "TEXT");
            addColumnIfMissing(db, "posts", "retry_count", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "posts", "content_threads", "TEXT");
            addColumnIfMissing(db, "posts", "target_threads", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "posts", "published_fb", "INTEGER DEFAULT 0");
            addColumnIfMissing(db, "posts", "published_threads", "INTEGER DEFAULT 0");
        }
        if (oldVersion < 5) {
            // Migrate legacy LinkedIn-only posts/logs to Threads scope on existing installs
            db.execSQL("UPDATE posts SET content_threads = content_li " +
                    "WHERE (content_threads IS NULL OR TRIM(content_threads) = '') " +
                    "AND content_li IS NOT NULL AND TRIM(content_li) != ''");
            db.execSQL("UPDATE posts SET target_threads = 1, target_li = 0 " +
                    "WHERE target_li = 1 AND target_threads = 0");
            db.execSQL("UPDATE agent_logs SET step_name = 'Threads Sub-agent', agent_role = 'Threads Concise Writer' " +
                    "WHERE step_name = 'LinkedIn Sub-agent'");
        }
        if (oldVersion < 8) {
            addColumnIfMissing(db, "posts", "fb_post_id", "TEXT");
            addColumnIfMissing(db, "posts", "threads_post_id", "TEXT");
        }
        if (oldVersion < 7) {
            createPostMetricsTable(db);
            addColumnIfMissing(db, "posts", "fb_post_id", "TEXT");
            addColumnIfMissing(db, "posts", "threads_post_id", "TEXT");
        }
        if (oldVersion < 6) {
            addColumnIfMissing(db, "posts", "fb_channel_status", "TEXT");
            addColumnIfMissing(db, "posts", "threads_channel_status", "TEXT");
            addColumnIfMissing(db, "posts", "fb_error", "TEXT");
            addColumnIfMissing(db, "posts", "threads_error", "TEXT");
        }
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly()) {
            upgradeF789(db);
            addColumnIfMissing(db, "posts", "image_options", "TEXT");
            addColumnIfMissing(db, "posts", "image_search_page", "INTEGER DEFAULT 0");
        }
    }

    private static void addColumnIfMissing(SQLiteDatabase db, String table, String columnName, String columnType) {
        boolean exists = false;
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIdx = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                if (nameIdx >= 0 && columnName.equalsIgnoreCase(cursor.getString(nameIdx))) {
                    exists = true;
                    break;
                }
            }
        }
        if (!exists) {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + columnName + " " + columnType);
        }
    }

    public long saveThreadsPublication(
            String threadsPostId,
            String permalink,
            String content
    ) {
        if (threadsPostId == null || threadsPostId.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    "Threads Post ID không được để trống"
            );
        }

        ContentValues cv = new ContentValues();

        cv.put("threads_post_id", threadsPostId.trim());
        cv.put("permalink", permalink != null ? permalink.trim() : "");
        cv.put("content", content != null ? content : "");
        cv.put("published_at", System.currentTimeMillis());

        SQLiteDatabase db = getWritableDatabase();

        return db.insertWithOnConflict(
                "threads_publications",
                null,
                cv,
                SQLiteDatabase.CONFLICT_REPLACE
        );
    }

    // --- Posts Operations ---
    public long insertPost(Post post) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("topic", post.getTopic());
        cv.put("tone", post.getTone());
        cv.put("content_fb", post.getContentFacebook());
        cv.put("content_li", post.getContentLinkedIn());
        cv.put("content_threads", post.getContentThreads());
        cv.put("status", post.getStatus());
        cv.put("target_fb", post.isTargetFacebook() ? 1 : 0);
        cv.put("target_li", post.isTargetLinkedIn() ? 1 : 0);
        cv.put("target_threads", post.isTargetThreads() ? 1 : 0);
        cv.put("created_at", post.getCreatedAt());
        cv.put("image_url", post.getImageUrl());
        cv.put("image_prompt", post.getImagePrompt());
        cv.put("image_options", post.getImageOptionsJson());
        cv.put("image_search_page", post.getImageVariantIndex());
        cv.put("reach", post.getReachCount());
        cv.put("likes", post.getLikeCount());
        cv.put("comments", post.getCommentCount());
        cv.put("shares", post.getShareCount());
        cv.put("idempotency_key", post.getIdempotencyKey());
        cv.put("fb_post_url", post.getFbPostUrl());
        cv.put("threads_post_url", post.getThreadsPostUrl());
        cv.put("publish_error", post.getPublishError());
        cv.put("retry_count", post.getRetryCount());
        cv.put("published_fb", post.isPublishedFacebook() ? 1 : 0);
        cv.put("published_threads", post.isPublishedThreads() ? 1 : 0);
        cv.put("fb_channel_status", post.getFbChannelStatus());
        cv.put("threads_channel_status", post.getThreadsChannelStatus());
        cv.put("fb_error", post.getFbError());
        cv.put("threads_error", post.getThreadsError());
        cv.put("fb_post_id", post.getFbPostId());
        cv.put("threads_post_id", post.getThreadsPostId());
        long id = db.insert("posts", null, cv);
        if (id > 0 && post.getId() == 0) {
            post.setId(id);
        }
        return id;
    }

    private Post cursorToPost(Cursor cursor) {
        Post post = new Post();
        post.setId(cursor.getLong(cursor.getColumnIndexOrThrow("id")));
        post.setTopic(cursor.getString(cursor.getColumnIndexOrThrow("topic")));
        post.setTone(cursor.getString(cursor.getColumnIndexOrThrow("tone")));
        post.setContentFacebook(cursor.getString(cursor.getColumnIndexOrThrow("content_fb")));
        post.setContentLinkedIn(cursor.getString(cursor.getColumnIndexOrThrow("content_li")));
        post.setStatus(cursor.getString(cursor.getColumnIndexOrThrow("status")));
        post.setTargetFacebook(cursor.getInt(cursor.getColumnIndexOrThrow("target_fb")) == 1);
        post.setTargetLinkedIn(cursor.getInt(cursor.getColumnIndexOrThrow("target_li")) == 1);
        post.setCreatedAt(cursor.getLong(cursor.getColumnIndexOrThrow("created_at")));
        post.setImageUrl(cursor.getString(cursor.getColumnIndexOrThrow("image_url")));
        post.setImagePrompt(cursor.getString(cursor.getColumnIndexOrThrow("image_prompt")));
        int imageOptionsColumn = cursor.getColumnIndex("image_options");
        if (imageOptionsColumn >= 0) post.setImageOptionsJson(cursor.getString(imageOptionsColumn));
        int imagePageColumn = cursor.getColumnIndex("image_search_page");
        if (imagePageColumn >= 0 && !cursor.isNull(imagePageColumn))
            post.setImageVariantIndex(cursor.getInt(imagePageColumn));
        post.setReachCount(cursor.getInt(cursor.getColumnIndexOrThrow("reach")));
        post.setLikeCount(cursor.getInt(cursor.getColumnIndexOrThrow("likes")));
        post.setCommentCount(cursor.getInt(cursor.getColumnIndexOrThrow("comments")));
        post.setShareCount(cursor.getInt(cursor.getColumnIndexOrThrow("shares")));

        int colContentThreads = cursor.getColumnIndex("content_threads");
        if (colContentThreads != -1 && !cursor.isNull(colContentThreads)) {
            post.setContentThreads(cursor.getString(colContentThreads));
        }

        int colTargetThreads = cursor.getColumnIndex("target_threads");
        if (colTargetThreads != -1 && !cursor.isNull(colTargetThreads)) {
            post.setTargetThreads(cursor.getInt(colTargetThreads) == 1);
        }

        int colPubFb = cursor.getColumnIndex("published_fb");
        if (colPubFb != -1 && !cursor.isNull(colPubFb)) {
            post.setPublishedFacebook(cursor.getInt(colPubFb) == 1);
        }

        int colPubThreads = cursor.getColumnIndex("published_threads");
        if (colPubThreads != -1 && !cursor.isNull(colPubThreads)) {
            post.setPublishedThreads(cursor.getInt(colPubThreads) == 1);
        }

        int colIdempotency = cursor.getColumnIndex("idempotency_key");
        if (colIdempotency != -1 && !cursor.isNull(colIdempotency)) {
            post.setIdempotencyKey(cursor.getString(colIdempotency));
        }

        int colFbUrl = cursor.getColumnIndex("fb_post_url");
        if (colFbUrl != -1 && !cursor.isNull(colFbUrl)) {
            post.setFbPostUrl(cursor.getString(colFbUrl));
        }

        int colThreadsUrl = cursor.getColumnIndex("threads_post_url");
        if (colThreadsUrl != -1 && !cursor.isNull(colThreadsUrl)) {
            post.setThreadsPostUrl(cursor.getString(colThreadsUrl));
        }

        int colError = cursor.getColumnIndex("publish_error");
        if (colError != -1 && !cursor.isNull(colError)) {
            post.setPublishError(cursor.getString(colError));
        }

        int colRetry = cursor.getColumnIndex("retry_count");
        if (colRetry != -1 && !cursor.isNull(colRetry)) {
            post.setRetryCount(cursor.getInt(colRetry));
        }

        int colFbChStatus = cursor.getColumnIndex("fb_channel_status");
        if (colFbChStatus != -1 && !cursor.isNull(colFbChStatus)) {
            post.setFbChannelStatus(cursor.getString(colFbChStatus));
        }

        int colThChStatus = cursor.getColumnIndex("threads_channel_status");
        if (colThChStatus != -1 && !cursor.isNull(colThChStatus)) {
            post.setThreadsChannelStatus(cursor.getString(colThChStatus));
        }

        int colFbErr = cursor.getColumnIndex("fb_error");
        if (colFbErr != -1 && !cursor.isNull(colFbErr)) {
            post.setFbError(cursor.getString(colFbErr));
        }

        int colThErr = cursor.getColumnIndex("threads_error");
        if (colThErr != -1 && !cursor.isNull(colThErr)) {
            post.setThreadsError(cursor.getString(colThErr));
        }

        int colFbPostId = cursor.getColumnIndex("fb_post_id");
        if (colFbPostId != -1 && !cursor.isNull(colFbPostId)) {
            post.setFbPostId(cursor.getString(colFbPostId));
        }

        int colThreadsPostId = cursor.getColumnIndex("threads_post_id");
        if (colThreadsPostId != -1 && !cursor.isNull(colThreadsPostId)) {
            post.setThreadsPostId(cursor.getString(colThreadsPostId));
        }

        return post;
    }

    public List<Post> getAllPosts() {
        List<Post> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM posts ORDER BY created_at DESC", null)) {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    list.add(cursorToPost(cursor));
                } while (cursor.moveToNext());
            }
        }
        return list;
    }

    public Post getPostById(long id) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM posts WHERE id = ?", new String[]{String.valueOf(id)})) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursorToPost(cursor);
            }
        }
        return null;
    }

    public Post getPostByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.trim().isEmpty()) return null;
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM posts WHERE idempotency_key = ?", new String[]{idempotencyKey.trim()})) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursorToPost(cursor);
            }
        }
        return null;
    }

    public List<Post> getPendingPosts() {
        List<Post> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM posts WHERE status = ? ORDER BY created_at ASC", new String[]{Post.STATUS_PENDING})) {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    list.add(cursorToPost(cursor));
                } while (cursor.moveToNext());
            }
        }
        return list;
    }

    public void updatePost(Post post) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("topic", post.getTopic());
        cv.put("tone", post.getTone());
        cv.put("content_fb", post.getContentFacebook());
        cv.put("content_li", post.getContentLinkedIn());
        cv.put("content_threads", post.getContentThreads());
        cv.put("status", post.getStatus());
        cv.put("target_fb", post.isTargetFacebook() ? 1 : 0);
        cv.put("target_threads", post.isTargetThreads() ? 1 : 0);
        cv.put("target_li", post.isTargetLinkedIn() ? 1 : 0);
        cv.put("image_url", post.getImageUrl());
        cv.put("image_prompt", post.getImagePrompt());
        cv.put("image_options", post.getImageOptionsJson());
        cv.put("image_search_page", post.getImageVariantIndex());
        cv.put("reach", post.getReachCount());
        cv.put("likes", post.getLikeCount());
        cv.put("comments", post.getCommentCount());
        cv.put("shares", post.getShareCount());
        cv.put("idempotency_key", post.getIdempotencyKey());
        cv.put("fb_post_url", post.getFbPostUrl());
        cv.put("threads_post_url", post.getThreadsPostUrl());
        cv.put("publish_error", post.getPublishError());
        cv.put("retry_count", post.getRetryCount());
        cv.put("published_fb", post.isPublishedFacebook() ? 1 : 0);
        cv.put("published_threads", post.isPublishedThreads() ? 1 : 0);
        cv.put("fb_channel_status", post.getFbChannelStatus());
        cv.put("threads_channel_status", post.getThreadsChannelStatus());
        cv.put("fb_error", post.getFbError());
        cv.put("threads_error", post.getThreadsError());
        cv.put("fb_post_id", post.getFbPostId());
        cv.put("threads_post_id", post.getThreadsPostId());
        db.update("posts", cv, "id = ?", new String[]{String.valueOf(post.getId())});
    }

    public interface PostTableGateway {
        int deleteMetricsByPostId(long postId);
        int deletePostById(long postId);
    }

    public static long parseValidPostId(String postId) {
        if (postId == null || postId.trim().isEmpty()) {
            return -1L;
        }
        try {
            long parsed = Long.parseLong(postId.trim());
            return parsed > 0 ? parsed : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    public static boolean deletePostWithGateway(String postId, PostTableGateway gateway) {
        long parsedId = parseValidPostId(postId);
        if (parsedId <= 0 || gateway == null) {
            return false;
        }
        gateway.deleteMetricsByPostId(parsedId);
        return gateway.deletePostById(parsedId) > 0;
    }

    public boolean deletePost(String postId) {
        long parsedId = parseValidPostId(postId);
        if (parsedId <= 0) {
            return false;
        }
        return deletePost(parsedId);
    }

    public boolean deletePost(long postId) {
        if (postId <= 0) {
            return false;
        }
        final SQLiteDatabase db = getWritableDatabase();
        return deletePostWithGateway(String.valueOf(postId), new PostTableGateway() {
            @Override
            public int deleteMetricsByPostId(long id) {
                return db.delete("post_channel_metrics", "post_id = ?", new String[]{String.valueOf(id)});
            }

            @Override
            public int deletePostById(long id) {
                return db.delete("posts", "id = ?", new String[]{String.valueOf(id)});
            }
        });
    }

    // --- Comments Operations ---
    public long insertComment(CommentItem item) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("platform", item.getPlatform() != null ? item.getPlatform().name() : SocialPlatform.FACEBOOK.name());
        cv.put("post_title", item.getPostTitle());
        cv.put("post_content", item.getPostContent());
        cv.put("author_name", item.getAuthorName());
        cv.put("author_initial", item.getAuthorInitial());
        cv.put("content", item.getContent());
        cv.put("time_ago", item.getTimeAgo());
        cv.put("external_comment_id", item.getExternalCommentId());
        cv.put("category", item.getCategory());
        cv.put("is_answered", item.isAnswered() ? 1 : 0);
        cv.put("reply_text", item.getReplyText());
        cv.put("ai_suggested_reply", item.getAiSuggestedReply());
        cv.put("is_negative_flagged", item.isNegativeFlagged() ? 1 : 0);
        cv.put("risk_warning", item.getRiskWarning());
        cv.put("is_faq", item.isFaq() ? 1 : 0);
        cv.put("has_personal_info", item.hasPersonalInfo() ? 1 : 0);
        cv.put("ai_confidence", item.getAiConfidence());
        cv.put("auto_replied", item.isAutoReplied() ? 1 : 0);
        cv.put("auto_reply_blocked_reason", item.getAutoReplyBlockedReason());
        long rowId = db.insert("comments", null, cv);
        if (rowId > 0) {
            item.setId(rowId);
        }
        return rowId;
    }

    public List<CommentItem> getAllComments() {
        List<CommentItem> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM comments ORDER BY id DESC", null)) {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    list.add(readCommentFromCursor(cursor));
                } while (cursor.moveToNext());
            }
        }
        return list;
    }

    public CommentItem getCommentById(long commentId) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM comments WHERE id = ? LIMIT 1",
                new String[]{String.valueOf(commentId)})) {
            if (cursor != null && cursor.moveToFirst()) {
                return readCommentFromCursor(cursor);
            }
        }
        return null;
    }

    public boolean commentExistsByExternalId(String externalCommentId) {
        if (externalCommentId == null || externalCommentId.trim().isEmpty()) {
            return false;
        }
        SQLiteDatabase db = getReadableDatabase();
        String cleanId = externalCommentId.trim();
        try (Cursor cursor = db.rawQuery(
                "SELECT 1 FROM comments WHERE external_comment_id = ? OR time_ago LIKE ? LIMIT 1",
                new String[]{cleanId, "%ID:" + cleanId + "%"})) {
            return cursor != null && cursor.moveToFirst();
        }
    }

    public static String selectPostContentForContext(String rawPostTitle,
                                                     SocialPlatform platform,
                                                     String contentFb,
                                                     String contentThreads,
                                                     String contentLi) {
        boolean preferThreads = (platform == SocialPlatform.THREADS)
                || (rawPostTitle != null && rawPostTitle.trim().regionMatches(true, 0, "[Threads]", 0, 9));
        if (preferThreads) {
            if (contentThreads != null && !contentThreads.trim().isEmpty()) return contentThreads;
            if (contentFb != null && !contentFb.trim().isEmpty()) return contentFb;
            if (contentLi != null && !contentLi.trim().isEmpty()) return contentLi;
            return null;
        }
        if (contentFb != null && !contentFb.trim().isEmpty()) return contentFb;
        if (contentThreads != null && !contentThreads.trim().isEmpty()) return contentThreads;
        if (contentLi != null && !contentLi.trim().isEmpty()) return contentLi;
        return null;
    }

    public String findPostContentByTitle(String postTitle) {
        return findPostContentByTitle(postTitle, null);
    }

    public String findPostContentByTitle(String postTitle, SocialPlatform preferredPlatform) {
        if (postTitle == null || postTitle.trim().isEmpty()) {
            return null;
        }
        String normalized = postTitle.trim()
                .replaceFirst("(?i)^\\[Threads\\]\\s*", "")
                .replaceFirst("(?i)^\\[Facebook\\]\\s*", "");
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery(
                "SELECT content_fb, content_threads, content_li FROM posts WHERE topic = ? ORDER BY created_at DESC LIMIT 1",
                new String[]{normalized})) {
            if (cursor != null && cursor.moveToFirst()) {
                return selectPostContentForContext(
                        postTitle,
                        preferredPlatform,
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2)
                );
            }
        }
        return null;
    }

    private CommentItem readCommentFromCursor(Cursor cursor) {
        CommentItem item = new CommentItem();
        item.setId(cursor.getLong(cursor.getColumnIndexOrThrow("id")));
        String platStr = cursor.getString(cursor.getColumnIndexOrThrow("platform"));
        try {
            item.setPlatform(SocialPlatform.valueOf(platStr));
        } catch (Exception e) {
            item.setPlatform(SocialPlatform.FACEBOOK);
        }
        item.setPostTitle(cursor.getString(cursor.getColumnIndexOrThrow("post_title")));
        int postContentIdx = cursor.getColumnIndex("post_content");
        if (postContentIdx >= 0) item.setPostContent(cursor.getString(postContentIdx));
        item.setAuthorName(cursor.getString(cursor.getColumnIndexOrThrow("author_name")));
        item.setAuthorInitial(cursor.getString(cursor.getColumnIndexOrThrow("author_initial")));
        item.setContent(cursor.getString(cursor.getColumnIndexOrThrow("content")));
        item.setTimeAgo(cursor.getString(cursor.getColumnIndexOrThrow("time_ago")));
        int extIdIdx = cursor.getColumnIndex("external_comment_id");
        if (extIdIdx >= 0) item.setExternalCommentId(cursor.getString(extIdIdx));
        item.setCategory(cursor.getString(cursor.getColumnIndexOrThrow("category")));
        item.setAnswered(cursor.getInt(cursor.getColumnIndexOrThrow("is_answered")) == 1);
        item.setReplyText(cursor.getString(cursor.getColumnIndexOrThrow("reply_text")));
        item.setAiSuggestedReply(cursor.getString(cursor.getColumnIndexOrThrow("ai_suggested_reply")));
        item.setNegativeFlagged(cursor.getInt(cursor.getColumnIndexOrThrow("is_negative_flagged")) == 1);
        item.setRiskWarning(cursor.getString(cursor.getColumnIndexOrThrow("risk_warning")));

        int faqIdx = cursor.getColumnIndex("is_faq");
        if (faqIdx >= 0) item.setFaq(cursor.getInt(faqIdx) == 1);
        int piiIdx = cursor.getColumnIndex("has_personal_info");
        if (piiIdx >= 0) item.setHasPersonalInfo(cursor.getInt(piiIdx) == 1);
        int confIdx = cursor.getColumnIndex("ai_confidence");
        if (confIdx >= 0 && !cursor.isNull(confIdx)) {
            item.setAiConfidence(cursor.getDouble(confIdx));
        } else {
            item.setAiConfidence(0.90);
        }
        int autoIdx = cursor.getColumnIndex("auto_replied");
        if (autoIdx >= 0) item.setAutoReplied(cursor.getInt(autoIdx) == 1);
        int blockedIdx = cursor.getColumnIndex("auto_reply_blocked_reason");
        if (blockedIdx >= 0) item.setAutoReplyBlockedReason(cursor.getString(blockedIdx));

        return item;
    }

    public void updateCommentReply(long commentId, String replyText) {
        updateCommentReply(commentId, replyText, false);
    }

    public void updateCommentReply(long commentId, String replyText, boolean autoReplied) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("is_answered", 1);
        cv.put("reply_text", replyText);
        cv.put("auto_replied", autoReplied ? 1 : 0);
        db.update("comments", cv, "id = ?", new String[]{String.valueOf(commentId)});
    }

    public void updateCommentAnalysis(CommentItem item) {
        if (item == null || item.getId() <= 0) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("category", item.getCategory());
        cv.put("ai_suggested_reply", item.getAiSuggestedReply());
        cv.put("is_negative_flagged", item.isNegativeFlagged() ? 1 : 0);
        cv.put("risk_warning", item.getRiskWarning());
        cv.put("is_faq", item.isFaq() ? 1 : 0);
        cv.put("has_personal_info", item.hasPersonalInfo() ? 1 : 0);
        cv.put("ai_confidence", item.getAiConfidence());
        cv.put("auto_reply_blocked_reason", item.getAutoReplyBlockedReason());
        db.update("comments", cv, "id = ?", new String[]{String.valueOf(item.getId())});
    }

    // --- Accounts Operations ---
    public void insertOrUpdateAccount(SocialAccount account) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("id", account.getId());
        cv.put("platform", account.getPlatform().name());
        cv.put("account_name", account.getAccountName());
        cv.put("handle", account.getHandle());
        cv.put("is_connected", account.isConnected() ? 1 : 0);
        cv.put("follower_count", account.getFollowerCount());
        cv.put("avatar_initial", account.getAvatarInitial());
        cv.put("status_message", account.getStatusMessage());
        db.insertWithOnConflict("accounts", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public List<SocialAccount> getAllAccounts() {
        List<SocialAccount> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT * FROM accounts", null)) {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    SocialAccount acc = new SocialAccount();
                    acc.setId(cursor.getString(cursor.getColumnIndexOrThrow("id")));
                    acc.setPlatform(SocialPlatform.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("platform"))));
                    acc.setAccountName(cursor.getString(cursor.getColumnIndexOrThrow("account_name")));
                    acc.setHandle(cursor.getString(cursor.getColumnIndexOrThrow("handle")));
                    acc.setConnected(cursor.getInt(cursor.getColumnIndexOrThrow("is_connected")) == 1);
                    acc.setFollowerCount(cursor.getInt(cursor.getColumnIndexOrThrow("follower_count")));
                    acc.setAvatarInitial(cursor.getString(cursor.getColumnIndexOrThrow("avatar_initial")));
                    acc.setStatusMessage(cursor.getString(cursor.getColumnIndexOrThrow("status_message")));
                    list.add(acc);
                } while (cursor.moveToNext());
            }
        }
        return list;
    }

    // --- Agent Logs Operations ---
    private void ensureAgentLogModelColumn(SQLiteDatabase db) {
        try {
            db.execSQL("ALTER TABLE agent_logs ADD COLUMN model_name TEXT");
        } catch (Exception ignored) {
        }
    }

    public long insertLog(AgentLog log) {
        SQLiteDatabase db = getWritableDatabase();
        ensureAgentLogModelColumn(db);
        ContentValues cv = new ContentValues();
        cv.put("timestamp", log.getTimestamp());
        cv.put("step_name", log.getStepName());
        cv.put("agent_role", log.getAgentRole());
        cv.put("prompt_used", log.getPromptUsed());
        cv.put("output_snippet", log.getOutputSnippet());
        cv.put("tokens_used", log.getTokensUsed());
        cv.put("cost_estimate", log.getCostEstimate());
        cv.put("duration_ms", log.getDurationMs());
        cv.put("model_name", log.getModelName() != null ? log.getModelName() : "gemini-3.1-flash-lite");
        return db.insert("agent_logs", null, cv);
    }

    public List<AgentLog> getAllLogs() {
        List<AgentLog> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        ensureAgentLogModelColumn(db);
        try (Cursor cursor = db.rawQuery("SELECT * FROM agent_logs ORDER BY timestamp DESC", null)) {
            if (cursor != null && cursor.moveToFirst()) {
                do {
                    AgentLog log = new AgentLog();
                    log.setId(cursor.getLong(cursor.getColumnIndexOrThrow("id")));
                    log.setTimestamp(cursor.getLong(cursor.getColumnIndexOrThrow("timestamp")));
                    log.setStepName(cursor.getString(cursor.getColumnIndexOrThrow("step_name")));
                    log.setAgentRole(cursor.getString(cursor.getColumnIndexOrThrow("agent_role")));
                    log.setPromptUsed(cursor.getString(cursor.getColumnIndexOrThrow("prompt_used")));
                    log.setOutputSnippet(cursor.getString(cursor.getColumnIndexOrThrow("output_snippet")));
                    log.setTokensUsed(cursor.getInt(cursor.getColumnIndexOrThrow("tokens_used")));
                    log.setCostEstimate(cursor.getDouble(cursor.getColumnIndexOrThrow("cost_estimate")));
                    log.setDurationMs(cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")));
                    int modelIdx = cursor.getColumnIndex("model_name");
                    if (modelIdx != -1 && !cursor.isNull(modelIdx)) {
                        log.setModelName(cursor.getString(modelIdx));
                    } else {
                        log.setModelName("gemini-3.1-flash-lite");
                    }
                    list.add(log);
                } while (cursor.moveToNext());
            }
        }
        return list;
    }

    public void clearAllLogs() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("agent_logs", null, null);
    }

    public boolean isDatabaseEmpty() {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM accounts", null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getInt(0) == 0;
            }
        }
        return true;
    }

    public boolean insertUsage(com.tuankiet.myapplication.model.LlmUsageEvent event) {
        ContentValues values=new ContentValues();
        values.put("request_id",event.id);values.put("timestamp",event.timestamp);
        values.put("provider",event.provider);values.put("requested_model",event.requestedModel);
        values.put("actual_model",event.actualModel);values.put("http_status",event.httpStatus);values.put("outcome",event.outcome);
        if(event.inputTokens!=null)values.put("input_tokens",event.inputTokens);
        if(event.outputTokens!=null)values.put("output_tokens",event.outputTokens);
        if(event.totalTokens!=null)values.put("total_tokens",event.totalTokens);
        if(event.reportedCost!=null)values.put("reported_cost",event.reportedCost.toPlainString());
        java.math.BigDecimal estimate=com.tuankiet.myapplication.util.LlmPricing.estimate(event);
        if(estimate!=null)values.put("estimated_cost",estimate.toPlainString());
        return getWritableDatabase().insertWithOnConflict("llm_usage",null,values,SQLiteDatabase.CONFLICT_IGNORE)!=-1;
    }

    public static final class UsageSummary {
        public long requests,tokens,unknownTokens,reportedRequests,estimatedRequests,unknownCosts;
        public java.math.BigDecimal reportedCost=java.math.BigDecimal.ZERO,estimatedCost=java.math.BigDecimal.ZERO;
    }
    public UsageSummary getUsageSummary(long fromInclusive,long toExclusive) {
        UsageSummary summary=new UsageSummary();
        try(Cursor cursor=getReadableDatabase().rawQuery("SELECT total_tokens,reported_cost,estimated_cost FROM llm_usage " +
                "WHERE timestamp>=? AND timestamp<?",new String[]{String.valueOf(fromInclusive),String.valueOf(toExclusive)})) {
            while(cursor.moveToNext()) {
                summary.requests++;
                if(cursor.isNull(0))summary.unknownTokens++;else summary.tokens+=cursor.getLong(0);
                if(!cursor.isNull(1)) {summary.reportedRequests++;summary.reportedCost=summary.reportedCost.add(new java.math.BigDecimal(cursor.getString(1)));}
                else if(!cursor.isNull(2)) {summary.estimatedRequests++;summary.estimatedCost=summary.estimatedCost.add(new java.math.BigDecimal(cursor.getString(2)));}
                else summary.unknownCosts++;
            }
        }
        return summary;
    }
    public List<com.tuankiet.myapplication.model.LlmUsageEvent> getRecentUsage(int limit) {
        List<com.tuankiet.myapplication.model.LlmUsageEvent> result=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT request_id,timestamp,provider,requested_model,actual_model,http_status,outcome," +
                "input_tokens,output_tokens,total_tokens,reported_cost FROM llm_usage ORDER BY timestamp DESC LIMIT ?",
                new String[]{String.valueOf(Math.max(1,Math.min(100,limit)))})) {
            while(c.moveToNext()) {
                com.tuankiet.myapplication.model.LlmUsageEvent e=new com.tuankiet.myapplication.model.LlmUsageEvent(c.getString(2),c.getString(3));
                e.id=c.getString(0);e.timestamp=c.getLong(1);e.actualModel=c.getString(4);e.httpStatus=c.getInt(5);e.outcome=c.getString(6);
                e.inputTokens=c.isNull(7)?null:c.getLong(7);e.outputTokens=c.isNull(8)?null:c.getLong(8);e.totalTokens=c.isNull(9)?null:c.getLong(9);
                if(!c.isNull(10))e.reportedCost=new java.math.BigDecimal(c.getString(10));result.add(e);
            }
        }
        return result;
    }

    public long upsertDailyAnalyticsSnapshot(String platform, int reach, int likes, int comments, int shares, int followerCount) {
        String targetPlatform = platform != null ? platform : "ALL";
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startOfDay = cal.getTimeInMillis();

        ContentValues cv = new ContentValues();
        cv.put("timestamp", System.currentTimeMillis());
        cv.put("platform", targetPlatform);
        cv.put("reach", reach);
        cv.put("likes", likes);
        cv.put("comments", comments);
        cv.put("shares", shares);
        cv.put("follower_count", followerCount);

        SQLiteDatabase db = getWritableDatabase();
        long existingId = -1L;
        try (Cursor cursor = db.rawQuery(
                "SELECT id FROM analytics_history WHERE platform = ? AND timestamp >= ? ORDER BY timestamp DESC LIMIT 1",
                new String[]{targetPlatform, String.valueOf(startOfDay)})) {
            if (cursor.moveToFirst()) {
                existingId = cursor.getLong(0);
            }
        }
        if (existingId > 0) {
            // A partial sync must not overwrite a measurement already observed today with "unknown".
            if(reach<0)cv.remove("reach");if(likes<0)cv.remove("likes");if(comments<0)cv.remove("comments");
            if(shares<0)cv.remove("shares");if(followerCount<0)cv.remove("follower_count");
            db.update("analytics_history", cv, "id = ?", new String[]{String.valueOf(existingId)});
            return existingId;
        }
        return db.insert("analytics_history", null, cv);
    }

    public long insertAnalyticsSnapshot(String platform, int reach, int likes, int comments, int shares, int followerCount) {
        ContentValues cv = new ContentValues();
        cv.put("timestamp", System.currentTimeMillis());
        cv.put("platform", platform != null ? platform : "ALL");
        cv.put("reach", reach);
        cv.put("likes", likes);
        cv.put("comments", comments);
        cv.put("shares", shares);
        cv.put("follower_count", followerCount);
        SQLiteDatabase db = getWritableDatabase();
        return db.insert("analytics_history", null, cv);
    }

    public List<AnalyticsData.DayMetric> getAnalyticsHistory() {
        return getChannelHistory(false);
    }

    public static long recentWeekStart(long now) {
        Calendar day=Calendar.getInstance();day.setTimeInMillis(now);
        day.set(Calendar.HOUR_OF_DAY,0);day.set(Calendar.MINUTE,0);day.set(Calendar.SECOND,0);day.set(Calendar.MILLISECOND,0);
        day.add(Calendar.DAY_OF_MONTH,-6);return day.getTimeInMillis();
    }

    private List<AnalyticsData.DayMetric> getChannelHistory(boolean followers) {
        long now=System.currentTimeMillis(),start=recentWeekStart(now);
        java.text.SimpleDateFormat keyFormat=new java.text.SimpleDateFormat("yyyy-MM-dd",Locale.US);
        java.text.SimpleDateFormat labelFormat=new java.text.SimpleDateFormat("dd/MM",Locale.getDefault());
        java.util.LinkedHashMap<String,int[]> days=new java.util.LinkedHashMap<>();
        Calendar day=Calendar.getInstance();day.setTimeInMillis(start);
        for(int i=0;i<7;i++){days.put(keyFormat.format(day.getTime()),new int[]{-1,-1});day.add(Calendar.DAY_OF_MONTH,1);}
        String value=followers?"follower_count":"CASE WHEN likes<0 OR comments<0 THEN -1 ELSE likes+comments END";
        try(Cursor c=getReadableDatabase().rawQuery("SELECT timestamp,platform,"+value+" FROM analytics_history " +
                "WHERE timestamp>=? AND timestamp<=? AND platform IN ('FACEBOOK','THREADS') ORDER BY timestamp,id",
                new String[]{String.valueOf(start),String.valueOf(now)})) {
            while(c.moveToNext()) {
                int[] values=days.get(keyFormat.format(new java.util.Date(c.getLong(0))));
                if(values!=null&&!c.isNull(2)&&c.getInt(2)>=0)values["FACEBOOK".equals(c.getString(1))?0:1]=c.getInt(2);
            }
        }
        List<AnalyticsData.DayMetric> result=new ArrayList<>();boolean any=false;
        day.setTimeInMillis(start);
        for(int[] values:days.values()) {
            any|=values[0]>=0||values[1]>=0;
            result.add(new AnalyticsData.DayMetric(labelFormat.format(day.getTime()),values[0],values[1]));day.add(Calendar.DAY_OF_MONTH,1);
        }
        return any?result:new ArrayList<>();
    }

    /** Observed positive changes in cumulative counters in this calendar window; first samples are baselines. */
    public int getObservedWeeklyEngagement() {
        long start=recentWeekStart(System.currentTimeMillis());
        java.util.Map<String,Integer> previous=new java.util.HashMap<>();
        for(String platform:new String[]{"FACEBOOK","THREADS"}) {
            try(Cursor c=getReadableDatabase().rawQuery("SELECT likes+comments FROM analytics_history WHERE platform=? " +
                    "AND timestamp<? AND likes>=0 AND comments>=0 ORDER BY timestamp DESC,id DESC LIMIT 1",
                    new String[]{platform,String.valueOf(start)})){if(c.moveToFirst())previous.put(platform,c.getInt(0));}
        }
        int growth=0,pairs=0;
        try(Cursor c=getReadableDatabase().rawQuery("SELECT platform,likes+comments FROM analytics_history WHERE timestamp>=? AND timestamp<=? " +
                "AND platform IN ('FACEBOOK','THREADS') AND likes>=0 AND comments>=0 ORDER BY timestamp,id",
                new String[]{String.valueOf(start),String.valueOf(System.currentTimeMillis())})) {
            while(c.moveToNext()) {
                String platform=c.getString(0);int value=c.getInt(1);Integer old=previous.put(platform,value);
                if(old!=null){growth+=Math.max(0,value-old);pairs++;}
            }
        }
        return pairs==0?-1:growth;
    }

    public int getLatestFollowerCount(SocialPlatform platform) {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT follower_count FROM analytics_history WHERE platform=? " +
                "AND follower_count>=0 ORDER BY timestamp DESC,id DESC LIMIT 1",new String[]{platform.name()})) {
            return c.moveToFirst()?c.getInt(0):-1;
        }
    }

    public String getRealTopPerformingPost() {
        String sql = "SELECT p.topic, SUM(m.likes), SUM(m.comments) FROM post_channel_metrics m " +
                "JOIN posts p ON p.id = m.post_id WHERE m.updated_at IS NOT NULL " +
                "GROUP BY p.id ORDER BY SUM(m.likes + m.comments) DESC LIMIT 1";
        try (Cursor c = getReadableDatabase().rawQuery(sql, null)) {
            if (c.moveToFirst()) return c.getString(0) + " (♥ " + c.getInt(1) + " · 💬 " + c.getInt(2) + ")";
        }
        return "Chưa có bài viết đủ dữ liệu tương tác";
    }

    public List<AnalyticsData.DayMetric> getFollowerTrendHistory() {
        return getChannelHistory(true);
    }
}
