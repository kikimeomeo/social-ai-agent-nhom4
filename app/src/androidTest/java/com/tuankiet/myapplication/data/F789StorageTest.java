package com.tuankiet.myapplication.data;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.tuankiet.myapplication.model.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import static org.junit.Assert.*;

public class F789StorageTest {
    @Test public void recentUsageIncludesEstimatedCostWithoutOverwritingReportedZero() {
        LlmUsageEvent request = event(System.currentTimeMillis());
        request.reportedCost = null;
        assertTrue(helper.insertUsage(request));
        ContentValues update = new ContentValues();
        update.put("estimated_cost", "0.0000123");
        helper.getWritableDatabase().update("llm_usage", update, "request_id=?", new String[]{request.id});
        LlmUsageEvent recent = helper.getRecentUsage(1).get(0);
        assertNull(recent.reportedCost);
        assertEquals(new BigDecimal("0.0000123"), recent.estimatedCost);
        update.put("reported_cost", "0");
        helper.getWritableDatabase().update("llm_usage", update, "request_id=?", new String[]{request.id});
        recent = helper.getRecentUsage(1).get(0);
        assertEquals(BigDecimal.ZERO, recent.reportedCost);
        assertEquals(new BigDecimal("0.0000123"), recent.estimatedCost);
        assertEquals(BigDecimal.ZERO, helper.getUsageSummary(0, System.currentTimeMillis() + 1000).estimatedCost);
    }

    private Context app,isolated;
    private DatabaseHelper helper;
    private String name;
    @Before public void setup() {
        app=ApplicationProvider.getApplicationContext();name="f789-"+UUID.randomUUID()+".db";
        isolated=new ContextWrapper(app) {
            @Override public java.io.File getDatabasePath(String ignored){return app.getDatabasePath(name);}
            @Override public SQLiteDatabase openOrCreateDatabase(String ignored,int mode,SQLiteDatabase.CursorFactory factory){return app.openOrCreateDatabase(name,mode,factory);}
            @Override public SQLiteDatabase openOrCreateDatabase(String ignored,int mode,SQLiteDatabase.CursorFactory factory,android.database.DatabaseErrorHandler error){return app.openOrCreateDatabase(name,mode,factory,error);}
        };
        helper=new DatabaseHelper(isolated);helper.getWritableDatabase();
    }
    @After public void cleanup(){helper.close();app.deleteDatabase(name);}
    private LlmUsageEvent event(long timestamp) {
        LlmUsageEvent event=new LlmUsageEvent(LLMConfig.PROVIDER_GROQ,"openai/gpt-oss-20b");event.timestamp=timestamp;
        event.inputTokens=2L;event.outputTokens=1L;event.totalTokens=3L;event.reportedCost=new BigDecimal("0.0000007");event.outcome="success";
        return event;
    }
    @Test public void concurrentUsageWritesAreExactAndRequestIdsDeduplicate() throws Exception {
        ExecutorService executor=Executors.newFixedThreadPool(4);List<Future<?>> futures=new ArrayList<>();
        try {
            for(int i=0;i<80;i++)futures.add(executor.submit(()->{
                LlmUsageEvent event=event(System.currentTimeMillis());assertTrue(helper.insertUsage(event));assertFalse(helper.insertUsage(event));
            }));
            for(Future<?> future:futures)future.get(20,TimeUnit.SECONDS);
        }finally{executor.shutdownNow();}
        DatabaseHelper.UsageSummary summary=helper.getUsageSummary(0,Long.MAX_VALUE);
        assertEquals(80,summary.requests);assertEquals(240,summary.tokens);assertEquals(0,summary.unknownTokens);
        assertEquals(new BigDecimal("0.0000560"),summary.reportedCost);
    }
    @Test public void monthlyBoundariesUnknownTokensAndCostSourcesStaySeparate() {
        Calendar month=Calendar.getInstance();month.set(Calendar.DAY_OF_MONTH,1);month.set(Calendar.HOUR_OF_DAY,0);
        month.set(Calendar.MINUTE,0);month.set(Calendar.SECOND,0);month.set(Calendar.MILLISECOND,0);
        long start=month.getTimeInMillis();month.add(Calendar.MONTH,1);long end=month.getTimeInMillis();
        helper.insertUsage(event(start-1));helper.insertUsage(event(start));helper.insertUsage(event(end));
        LlmUsageEvent unknown=new LlmUsageEvent(LLMConfig.PROVIDER_GEMINI,"gemini-3.5-flash-lite");unknown.timestamp=start+1;helper.insertUsage(unknown);
        DatabaseHelper.UsageSummary summary=helper.getUsageSummary(start,end);
        assertEquals(2,summary.requests);assertEquals(3,summary.tokens);assertEquals(1,summary.unknownTokens);
        assertEquals(1,summary.reportedRequests);assertEquals(1,summary.unknownCosts);assertEquals(0,summary.estimatedRequests);
    }
    @Test public void v9UpgradePreservesPostsAndAddsUsageAndMetricColumns() {
        Post post=new Post();post.setTopic("migration fixture");post.setStatus(Post.STATUS_DRAFT);long id=helper.insertPost(post);
        SQLiteDatabase db=helper.getWritableDatabase();db.execSQL("DROP TABLE llm_usage");
        db.execSQL("ALTER TABLE post_channel_metrics DROP COLUMN reach");db.execSQL("ALTER TABLE post_channel_metrics DROP COLUMN followers");
        db.setVersion(9);helper.close();helper=new DatabaseHelper(isolated);
        assertEquals(10,helper.getWritableDatabase().getVersion());assertEquals("migration fixture",helper.getPostById(id).getTopic());
        assertTrue(helper.insertUsage(event(System.currentTimeMillis())));
        helper.savePublishedChannel(id,SocialPlatform.FACEBOOK,"123_456");
        helper.saveChannelMetrics(helper.getPublishedChannels().isEmpty()?new DatabaseHelper.ChannelPost(id,SocialPlatform.FACEBOOK,"123_456"):
            helper.getPublishedChannels().get(0),10,5,2,42,100);
        DatabaseHelper.ChannelMetricSnapshot metric=helper.getPostChannelMetrics(id).get(0);
        assertEquals(15.0,metric.engagementRate(),0.00001);assertEquals(42,metric.reach);
    }
    private void snapshot(int daysAgo,int interactions,int followers) {
        Calendar time=Calendar.getInstance();time.add(Calendar.DAY_OF_MONTH,-daysAgo);
        ContentValues values=new ContentValues();values.put("timestamp",time.getTimeInMillis());values.put("platform","FACEBOOK");
        values.put("likes",interactions);values.put("comments",0);values.put("shares",0);values.put("follower_count",followers);
        helper.getWritableDatabase().insertOrThrow("analytics_history",null,values);
    }
    @Test public void calendarWeekExcludesOldPointsAndDoesNotTreatMissingFollowersAsZero() {
        snapshot(8,10,-1);snapshot(6,12,-1);snapshot(0,17,-1);
        List<AnalyticsData.DayMetric> history=helper.getAnalyticsHistory();assertEquals(7,history.size());
        assertEquals(12,history.get(0).getTotal());assertFalse(history.get(1).isKnown());assertEquals(17,history.get(6).getTotal());
        assertTrue(helper.getFollowerTrendHistory().isEmpty());
        assertEquals(7,helper.getObservedWeeklyEngagement()); // Growth observed in the window, not the lifetime total 17.
    }
    @Test public void firstMeasurementIsBaselineAndDailyUpsertKeepsOneRecord() {
        helper.upsertDailyAnalyticsSnapshot("FACEBOOK",-1,30,2,1,-1);
        assertEquals(-1,helper.getObservedWeeklyEngagement());
        helper.upsertDailyAnalyticsSnapshot("FACEBOOK",-1,35,3,1,100);
        try(android.database.Cursor cursor=helper.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM analytics_history WHERE platform='FACEBOOK'",null)){
            assertTrue(cursor.moveToFirst());assertEquals(1,cursor.getInt(0));
        }
        assertEquals(100,helper.getLatestFollowerCount(SocialPlatform.FACEBOOK));
        assertEquals(38,helper.getAnalyticsHistory().get(6).getTotal());
        helper.upsertDailyAnalyticsSnapshot("FACEBOOK",-1,-1,-1,-1,120);
        assertEquals(38,helper.getAnalyticsHistory().get(6).getTotal());
        assertEquals(120,helper.getLatestFollowerCount(SocialPlatform.FACEBOOK));
    }
    @Test public void periodicAnalyticsRegistrationDoesNotCreateDuplicateJobs() throws Exception {
        com.tuankiet.myapplication.worker.AnalyticsSyncWorker.schedule(app);
        com.tuankiet.myapplication.worker.AnalyticsSyncWorker.schedule(app);
        List<androidx.work.WorkInfo> jobs=androidx.work.WorkManager.getInstance(app)
            .getWorkInfosForUniqueWork(com.tuankiet.myapplication.worker.AnalyticsSyncWorker.WORK_NAME).get(10,TimeUnit.SECONDS);
        assertEquals(1,jobs.size());assertFalse(jobs.get(0).getState().isFinished());
    }
}
