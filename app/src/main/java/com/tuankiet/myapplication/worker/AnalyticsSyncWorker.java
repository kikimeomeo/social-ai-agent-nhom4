package com.tuankiet.myapplication.worker;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.*;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.util.RealSocialPublisher;
import java.util.concurrent.TimeUnit;

/** Read-only analytics refresh; never publishes posts or replies. Android may defer periodic work. */
public final class AnalyticsSyncWorker extends Worker {
    public static final String WORK_NAME="analytics-periodic-sync";
    public AnalyticsSyncWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}
    @NonNull @Override public Result doWork() {
        SecurePreferenceManager prefs=SecurePreferenceManager.getInstance(getApplicationContext());
        if(prefs.getFacebookPageToken().trim().isEmpty()&&prefs.getThreadsToken().trim().isEmpty())return Result.success();
        boolean synced=RealSocialPublisher.syncAllPublishedAnalyticsSync(getApplicationContext(),false);
        return synced||getRunAttemptCount()>=2?Result.success():Result.retry();
    }
    public static void schedule(Context context) {
        PeriodicWorkRequest request=new PeriodicWorkRequest.Builder(AnalyticsSyncWorker.class,6,TimeUnit.HOURS)
            .setInitialDelay(15,TimeUnit.MINUTES)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,15,TimeUnit.MINUTES).build();
        WorkManager.getInstance(context.getApplicationContext()).enqueueUniquePeriodicWork(WORK_NAME,ExistingPeriodicWorkPolicy.KEEP,request);
    }
}
