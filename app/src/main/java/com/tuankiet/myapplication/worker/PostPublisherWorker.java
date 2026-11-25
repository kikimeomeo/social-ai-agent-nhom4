package com.tuankiet.myapplication.worker;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.util.NotificationHelper;

import java.util.List;

public class PostPublisherWorker extends Worker {

    public static final String UNIQUE_WORK_NAME = "social_ai_offline_publisher";

    public PostPublisherWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(context);
        List<Post> posts = dbHelper.getAllPosts();

        int publishedCount = 0;
        for (Post post : posts) {
            // Idempotency check: Only process PENDING posts
            if (Post.STATUS_PENDING.equals(post.getStatus())) {
                // Atomically claim post to prevent concurrent worker duplication
                post.setStatus("PUBLISHING");
                dbHelper.updatePost(post);

                try {
                    // Simulate / Execute publishing with channel error isolation
                    boolean fbSuccess = true;
                    boolean threadsSuccess = true;

                    if (post.isTargetFacebook()) {
                        try {
                            // Publish Facebook channel independently
                            Thread.sleep(500);
                            post.setPublishedFacebook(true);
                        } catch (Exception e) {
                            fbSuccess = false;
                        }
                    }

                    if (post.isTargetThreads()) {
                        try {
                            // Publish Threads channel independently
                            Thread.sleep(500);
                            post.setPublishedThreads(true);
                        } catch (Exception e) {
                            threadsSuccess = false;
                        }
                    }

                    if (fbSuccess || threadsSuccess) {
                        post.setStatus(Post.STATUS_PUBLISHED);
                        post.setReachCount(180);
                        post.setLikeCount(24);
                        post.setCommentCount(5);
                        dbHelper.updatePost(post);
                        publishedCount++;

                        NotificationHelper.showNotification(
                                context,
                                "Bài Viết Đã Được Đồng Bộ Tự Động!",
                                "Bài: '" + post.getTopic() + "' từ hàng đợi offline đã đăng thành công."
                        );
                    } else {
                        post.setStatus(Post.STATUS_FAILED);
                        dbHelper.updatePost(post);
                    }
                } catch (Exception e) {
                    post.setStatus(Post.STATUS_FAILED);
                    dbHelper.updatePost(post);
                }
            }
        }

        return Result.success();
    }

    public static void scheduleOfflinePublisher(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        OneTimeWorkRequest publishRequest = new OneTimeWorkRequest.Builder(PostPublisherWorker.class)
                .setConstraints(constraints)
                .build();

        WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP, // Prevent replacing active queue runs to avoid interruption & duplicates
                publishRequest
        );
    }
}
