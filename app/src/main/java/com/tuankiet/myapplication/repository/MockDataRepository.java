package com.tuankiet.myapplication.repository;

import android.content.Context;

import com.tuankiet.myapplication.agent.CommentSafetyPolicy;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.model.AgentLog;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.CommentItem;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialAccount;
import com.tuankiet.myapplication.model.SocialPlatform;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MockDataRepository {
    private final DatabaseHelper dbHelper;
    private static MockDataRepository instance;

    public static synchronized MockDataRepository getInstance(Context context) {
        if (instance == null) {
            instance = new MockDataRepository(context);
        }
        return instance;
    }

    private MockDataRepository(Context context) {
        dbHelper = DatabaseHelper.getInstance(context);

    }

    public void seedInitialDataIfNeeded() {
        // Account and follower data are populated by authenticated synchronization.
    }



    public List<Post> getPosts() {
        return dbHelper.getAllPosts();
    }

    public void addPost(Post post) {
        dbHelper.insertPost(post);
    }

    public void updatePost(Post post) {
        if (post == null) return;
        if (post.getId() > 0) {
            dbHelper.updatePost(post);
        } else {
            dbHelper.insertPost(post);
        }
    }



    public List<CommentItem> getComments() {
        return dbHelper.getAllComments();
    }

    public CommentItem getCommentById(long commentId) {
        return dbHelper.getCommentById(commentId);
    }

    public void replyToComment(long commentId, String reply) {
        dbHelper.updateCommentReply(commentId, reply, false);
    }

    public void replyToComment(long commentId, String reply, boolean autoReplied) {
        dbHelper.updateCommentReply(commentId, reply, autoReplied);
    }

    public void updateCommentAnalysis(CommentItem item) {
        dbHelper.updateCommentAnalysis(item);
    }

    public String findPostContentByTitle(String postTitle) {
        return dbHelper.findPostContentByTitle(postTitle);
    }

    public List<SocialAccount> getAccounts() {
        return withDisconnectedDefaults(dbHelper.getAllAccounts());
    }

    // Supply safe display rows without inserting fictional measurements or posts into SQLite.
    static List<SocialAccount> withDisconnectedDefaults(List<SocialAccount> stored) {
        List<SocialAccount> accounts = new ArrayList<>(stored);
        for (SocialPlatform platform : new SocialPlatform[]{SocialPlatform.FACEBOOK, SocialPlatform.THREADS}) {
            boolean found = false;
            for (SocialAccount account : stored) if (account.getPlatform() == platform) found = true;
            if (!found) accounts.add(new SocialAccount("unconnected-" + platform.name(), platform,
                    platform == SocialPlatform.FACEBOOK ? "Facebook Page" : "Threads", "", false, 0, "", ""));
        }
        return accounts;
    }

    public void updateAccountStatus(SocialAccount account) {
        dbHelper.insertOrUpdateAccount(account);
    }

    public AnalyticsData getAnalyticsData() {
        AnalyticsData data = new AnalyticsData();
        List<Post> posts = dbHelper.getAllPosts();
        List<CommentItem> comments = dbHelper.getAllComments();

        data.setTotalPostsCreated(posts.size());

        int pendingCount = 0;
        for (CommentItem c : comments) {
            if (!c.isAnswered() && (c.getPlatform() == SocialPlatform.FACEBOOK || c.getPlatform() == SocialPlatform.THREADS)) {
                pendingCount++;
            }
        }
        data.setPendingComments(pendingCount);

        int[] facebook = dbHelper.getChannelTotals(SocialPlatform.FACEBOOK);
        int[] threads = dbHelper.getChannelTotals(SocialPlatform.THREADS);
        // Reach is unavailable until the platform supplies a reach metric.
        int fbReach = 0, fbLikes = facebook[0], fbComments = facebook[1];
        int thReach = 0, thLikes = threads[0], thComments = threads[1];

        int fbFollowers=dbHelper.getLatestFollowerCount(SocialPlatform.FACEBOOK);
        int thFollowers=dbHelper.getLatestFollowerCount(SocialPlatform.THREADS);
        double fbRate=fbFollowers>0&&facebook[3]>0?(fbLikes+fbComments)*100.0/fbFollowers:-1;
        double thRate=thFollowers>0&&threads[3]>0?(thLikes+thComments)*100.0/thFollowers:-1;
        data.setFacebookFollowers(fbFollowers);data.setThreadsFollowers(thFollowers);

        data.setFacebookReach(fbReach);
        data.setFacebookLikes(fbLikes);
        data.setFacebookComments(fbComments);
        data.setFacebookEngagementRate(fbRate);

        data.setThreadsReach(thReach);
        data.setThreadsLikes(thLikes);
        data.setThreadsComments(thComments);
        data.setThreadsEngagementRate(thRate);

        data.setWeeklyEngagement(dbHelper.getObservedWeeklyEngagement());
        data.setTopPerformingPost(dbHelper.getRealTopPerformingPost());
        data.setWeeklyAiSummary("Chưa có dữ liệu reach từ nền tảng.");
        data.setNextWeekAdvice("Đề xuất: Duy trì đăng bài đều đặn trên cả hai kênh.");

        List<AnalyticsData.DayMetric> timeline = dbHelper.getAnalyticsHistory();
        data.setWeeklyTimeline(timeline);

        return data;
    }
}

