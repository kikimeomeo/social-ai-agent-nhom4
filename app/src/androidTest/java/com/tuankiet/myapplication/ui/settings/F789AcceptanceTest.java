package com.tuankiet.myapplication.ui.settings;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import android.os.ParcelFileDescriptor;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.test.core.app.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tuankiet.myapplication.*;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.model.*;
import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Temporary fixtures are deleted by exact IDs; existing app data and language/network settings are restored. */
public class F789AcceptanceTest {
    private static String shell(String command) throws Exception {
        ParcelFileDescriptor descriptor=InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
        try(InputStream input=new ParcelFileDescriptor.AutoCloseInputStream(descriptor);ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] chunk=new byte[4096];int count;while((count=input.read(chunk))!=-1)bytes.write(chunk,0,count);
            return bytes.toString("UTF-8").trim();
        }
    }
    private void evidence(ActivityScenario<MainActivity> scenario,int target,String filename) throws Exception {
        if(!"true".equals(InstrumentationRegistry.getArguments().getString("f789Evidence")))return;
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity->{
            android.view.View view=activity.findViewById(target);
            android.view.ViewParent ancestor=view.getParent();
            while(ancestor instanceof android.view.View) {
                if(ancestor instanceof android.widget.ScrollView||ancestor instanceof androidx.core.widget.NestedScrollView) {
                    android.view.View scroll=(android.view.View)ancestor;
                    int[] item=new int[2],frame=new int[2];view.getLocationOnScreen(item);scroll.getLocationOnScreen(frame);
                    scroll.scrollTo(0,Math.max(0,scroll.getScrollY()+item[1]-frame[1]-32));break;
                }
                ancestor=ancestor.getParent();
            }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        android.graphics.Bitmap screenshot=InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        if(screenshot!=null)try(FileOutputStream output=new FileOutputStream(new File(
            ApplicationProvider.<Context>getApplicationContext().getFilesDir(),filename))){screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output);screenshot.recycle();}
    }
    private long history(SQLiteDatabase db,int daysAgo,int likes,int followers) {
        Calendar time=Calendar.getInstance();time.add(Calendar.DAY_OF_MONTH,-daysAgo);
        if(daysAgo>0){time.set(Calendar.HOUR_OF_DAY,23);time.set(Calendar.MINUTE,59);time.set(Calendar.SECOND,59);}
        ContentValues value=new ContentValues();value.put("platform","FACEBOOK");value.put("timestamp",time.getTimeInMillis());
        value.put("likes",likes);value.put("comments",0);value.put("shares",0);value.put("follower_count",followers);
        return db.insertOrThrow("analytics_history",null,value);
    }
    @Test public void englishOfflineAnalyticsAndUsageRenderSavedNonzeroData() throws Exception {
        Context app=ApplicationProvider.getApplicationContext();DatabaseHelper helper=DatabaseHelper.getInstance(app);
        String wifi=shell("settings get global wifi_on"),mobile=shell("settings get global mobile_data");
        String locales=android.os.Build.VERSION.SDK_INT>=33?app.getSystemService(android.app.LocaleManager.class).getApplicationLocales().toLanguageTags():AppCompatDelegate.getApplicationLocales().toLanguageTags();
        List<Long> rows=new ArrayList<>();long postId=-1;LlmUsageEvent usage=new LlmUsageEvent(LLMConfig.PROVIDER_GROQ,"openai/gpt-oss-20b");
        LlmUsageEvent laterUsage=new LlmUsageEvent(LLMConfig.PROVIDER_GROQ,"openai/gpt-oss-20b");
        ActivityScenario<MainActivity> scenario=null;
        try {
            shell("svc wifi disable");shell("svc data disable");
            for(int i=0;i<20&&com.tuankiet.myapplication.util.NetworkUtils.isNetworkAvailable(app);i++)Thread.sleep(100);
            usage.inputTokens=5L;usage.outputTokens=2L;usage.totalTokens=7L;usage.reportedCost=java.math.BigDecimal.ZERO;usage.outcome="success";helper.insertUsage(usage);
            SQLiteDatabase db=helper.getWritableDatabase();rows.add(history(db,7,10,100));rows.add(history(db,1,12,100));rows.add(history(db,0,15,100));
            Post post=new Post();post.setTopic("F789 acceptance fixture");post.setStatus(Post.STATUS_PUBLISHED);
            post.setPublishedFacebook(true);post.setContentFacebook("Offline fixture");postId=helper.insertPost(post);
            helper.savePublishedChannel(postId,SocialPlatform.FACEBOOK,"F789_FIXTURE");
            ContentValues metric=new ContentValues();metric.put("likes",10);metric.put("comments",5);metric.put("shares",2);
            metric.put("followers",100);metric.put("reach",42);metric.put("updated_at",System.currentTimeMillis());
            db.update("post_channel_metrics",metric,"post_id=?",new String[]{String.valueOf(postId)});
            scenario=ActivityScenario.launch(MainActivity.class);
            scenario.onActivity(activity->{
                activity.navigateToTab(R.id.nav_settings);activity.getSupportFragmentManager().executePendingTransactions();
                activity.findViewById(R.id.rbEn).performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            java.util.concurrent.atomic.AtomicBoolean english=new java.util.concurrent.atomic.AtomicBoolean();
            for(int i=0;i<30&&!english.get();i++) {
                scenario.onActivity(activity->english.set("en".equals(activity.getResources().getConfiguration().getLocales().get(0).getLanguage())));
                if(!english.get())Thread.sleep(100);
            }
            scenario.onActivity(activity->{
                activity.navigateToTab(R.id.nav_analytics);activity.getSupportFragmentManager().executePendingTransactions();
                assertFalse(com.tuankiet.myapplication.util.NetworkUtils.isNetworkAvailable(activity));
                assertEquals("en",activity.getResources().getConfiguration().getLocales().get(0).getLanguage());
                assertNotNull(activity.findViewById(R.id.customChartView));
                assertEquals(android.view.View.VISIBLE,activity.findViewById(R.id.customChartView).getVisibility());
                String er=((android.widget.TextView)activity.findViewById(R.id.tvFbEr)).getText().toString();
                assertTrue(er,er.contains("15.00%"));assertTrue(er,er.contains("100"));
                String growth=((android.widget.TextView)activity.findViewById(R.id.tvWeeklyGrowth)).getText().toString();
                assertTrue(growth,growth.startsWith("Observed engagement growth"));
            });
            evidence(scenario,R.id.tvFbEr,"f789-analytics-fixture.png");
            scenario.onActivity(activity->{
                activity.navigateToTab(R.id.nav_home);activity.getSupportFragmentManager().executePendingTransactions();
                assertNotNull(activity.findViewById(R.id.tvTotalPostsCount));
                activity.navigateToTab(R.id.nav_inbox);activity.getSupportFragmentManager().executePendingTransactions();
                assertNotNull(activity.findViewById(R.id.rvComments));
                activity.navigateToTab(R.id.nav_settings);activity.getSupportFragmentManager().executePendingTransactions();
                // New usage arrives after Settings loaded; expanding stats must read fresh rows.
                laterUsage.timestamp=System.currentTimeMillis();laterUsage.inputTokens=8L;laterUsage.outputTokens=3L;laterUsage.totalTokens=11L;
                helper.insertUsage(laterUsage);
                activity.findViewById(R.id.btnToggleAdvanced).performClick();
            });
            java.util.concurrent.atomic.AtomicBoolean usageReady = new java.util.concurrent.atomic.AtomicBoolean();
            for (int attempt = 0; attempt < 100 && !usageReady.get(); attempt++) {
                scenario.onActivity(activity -> usageReady.set(((android.widget.TextView)
                        activity.findViewById(R.id.tvRecentUsage)).getText().toString().contains("11 tokens")));
                if (!usageReady.get()) Thread.sleep(100);
            }
            assertTrue("Background usage refresh completed", usageReady.get());
            scenario.onActivity(activity -> {
                String today=((android.widget.TextView)activity.findViewById(R.id.tvTodayTokens)).getText().toString();
                assertTrue(today,today.contains("API recorded:"));assertTrue(today,today.contains("requests"));
                String recent=((android.widget.TextView)activity.findViewById(R.id.tvRecentUsage)).getText().toString();
                assertTrue(recent,recent.contains("openai/gpt-oss-20b"));assertTrue(recent,recent.contains("7 tokens"));assertTrue(recent,recent.contains("11 tokens"));
                try {
                    com.tuankiet.myapplication.agent.AIAgentOrchestrator agent=new com.tuankiet.myapplication.agent.AIAgentOrchestrator(activity);
                    java.lang.reflect.Method error=agent.getClass().getDeclaredMethod("localizedError",String.class);error.setAccessible(true);
                    assertEquals(activity.getString(R.string.ai_cancelled),error.invoke(agent,"Quá trình đã bị hủy"));
                    agent.cancel();
                } catch(Exception e){throw new AssertionError(e);}
            });
            evidence(scenario,R.id.tvTodayTokens,"f789-usage-fixture.png");
        } finally {
            if(scenario!=null)scenario.close();
            SQLiteDatabase db=helper.getWritableDatabase();
            for(long id:rows)db.delete("analytics_history","id=?",new String[]{String.valueOf(id)});
            db.delete("llm_usage","request_id IN (?,?)",new String[]{usage.id,laterUsage.id});
            if(postId>0){db.delete("post_channel_metrics","post_id=?",new String[]{String.valueOf(postId)});db.delete("posts","id=?",new String[]{String.valueOf(postId)});}
            if(android.os.Build.VERSION.SDK_INT>=33)app.getSystemService(android.app.LocaleManager.class).setApplicationLocales(android.os.LocaleList.forLanguageTags(locales));
            else InstrumentationRegistry.getInstrumentation().runOnMainSync(()->AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(locales)));
            if("1".equals(wifi))shell("svc wifi enable");if("1".equals(mobile))shell("svc data enable");
        }
    }
}
