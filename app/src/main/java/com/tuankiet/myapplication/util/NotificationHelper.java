package com.tuankiet.myapplication.util;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.CommentItem;

public class NotificationHelper {

    private static final String CHANNEL_ID = "social_ai_channel";
    private static final String CHANNEL_NAME = "SocialAI Notifications";
    public static final String EXTRA_COMMENT_ID = "target_comment_id";
    public static final int REQ_POST_NOTIFICATIONS = 1033;

    public static boolean hasNotificationPermission(Context context) {
        if (context == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled();
    }

    /**
     * Xin quyền runtime POST_NOTIFICATIONS trên Android 13+ (API 33+) để hiển thị thông báo trên máy thật.
     */
    public static void requestNotificationPermissionIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        createNotificationChannel(activity);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                        activity,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_POST_NOTIFICATIONS
                );
            }
        }
    }

    public static String buildExcerpt(String rawContent, int maxLength) {
        if (rawContent == null) {
            return "";
        }
        String normalized = rawContent.replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        int safeMax = Math.max(20, maxLength);
        if (normalized.length() <= safeMax) {
            return normalized;
        }
        return normalized.substring(0, safeMax - 3).trim() + "...";
    }

    public static void createNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription(context.getString(R.string.notification_description));
            channel.enableVibration(true);

            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    public static void showNotification(Context context, String title, String message) {
        showNotification(context, title, message, -1L);
    }

    public static void showNotification(Context context, String title, String message, long commentId) {
        if (context == null) {
            return;
        }
        createNotificationChannel(context);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        Intent intent = new Intent(context, MainActivity.class);
        intent.putExtra("target_tab", R.id.nav_inbox);
        if (commentId > 0) {
            intent.putExtra(EXTRA_COMMENT_ID, commentId);
        }
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int requestCode = commentId > 0 ? (int) (commentId & 0x7fffffff)
                : (int) (System.currentTimeMillis() & 0x7fffffff);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0));

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_sparkles)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true);

        int notificationId = commentId > 0
                ? (int) (10000 + (commentId & 0x3fffffff))
                : (int) (System.currentTimeMillis() & 0x7fffffff);

        try {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build());
        } catch (SecurityException ignored) {
            // Android 13+ permission may be pending
        }
    }

    public static void showCommentNotification(Context context, CommentItem item) {
        if (context == null || item == null) {
            return;
        }
        String channelName=item.getPlatform()!=null?item.getPlatform().getDisplayName():"SocialAI";
        String author=item.getAuthorName()!=null&&!item.getAuthorName().trim().isEmpty()?item.getAuthorName():context.getString(R.string.notification_user);
        boolean alert=com.tuankiet.myapplication.agent.CommentSafetyPolicy.shouldShowSafetyAlert(item);
        String title=context.getString(alert?R.string.notification_safety:item.isAutoReplied()?R.string.notification_replied:R.string.notification_comment,
            author,channelName);
        String message=buildExcerpt(item.getContent(),120);
        if(alert)message+="\n"+com.tuankiet.myapplication.agent.CommentSafetyPolicy.getSafetyBannerSummary(context,item);
        else if(item.isAutoReplied())message+="\n"+buildExcerpt(item.getReplyText(),90);
        showNotification(context,title,message,item.getId());
    }

    public static void showPostPublishedNotification(Context context, String title, String message, String postUrl) {
        if (context == null) {
            return;
        }
        createNotificationChannel(context);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        PendingIntent pendingIntent;
        if (postUrl != null && !postUrl.trim().isEmpty() && (postUrl.startsWith("http://") || postUrl.startsWith("https://"))) {
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(postUrl));
            browserIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pendingIntent = PendingIntent.getActivity(
                    context, (int) System.currentTimeMillis(), browserIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
            );
        } else {
            Intent intent = new Intent(context, MainActivity.class);
            intent.putExtra("target_tab", R.id.nav_home);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            pendingIntent = PendingIntent.getActivity(
                    context, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
            );
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_sparkles)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true);

        try {
            NotificationManagerCompat.from(context).notify((int) System.currentTimeMillis(), builder.build());
        } catch (SecurityException ignored) {
        }
    }
}
