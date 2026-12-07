package com.tuankiet.myapplication.ui.create;

import android.view.View;
import android.widget.*;
import androidx.test.core.app.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class CreateWebImagesLiveTest {
    @Test public void createFlowAutomaticallyFindsUpToThreeImagesAndAllowsSelection() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("liveImages")));
        android.content.Context app=ApplicationProvider.getApplicationContext();
        SecurePreferenceManager prefs=SecurePreferenceManager.getInstance(app);
        boolean demo=prefs.isDemoMode();
        prefs.setDemoMode(true); // Exercise image automation without consuming the user's LLM quota.
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.navigateToTab(R.id.nav_create);activity.getSupportFragmentManager().executePendingTransactions();
                ((EditText)activity.findViewById(R.id.etTopic)).setText("coffee cup cafe");
                ((CheckBox)activity.findViewById(R.id.cbFacebook)).setChecked(true);
                activity.findViewById(R.id.btnStartGenerate).performClick();
            });
            AtomicBoolean ready=new AtomicBoolean();long deadline=System.currentTimeMillis()+70000;
            while(!ready.get()&&System.currentTimeMillis()<deadline) {
                scenario.onActivity(activity -> ready.set(activity.findViewById(R.id.containerStep3).getVisibility()==View.VISIBLE));
                if(!ready.get())Thread.sleep(300);
            }
            assertTrue("Create flow did not reach review",ready.get());
            scenario.onActivity(activity -> {
                LinearLayout chooser=activity.findViewById(R.id.webImageChoices);
                assertEquals("Web image choices must be visible",View.VISIBLE,chooser.getVisibility());
                LinearLayout row=(LinearLayout)chooser.getChildAt(0);
                assertTrue("Show one to three available images",row.getChildCount()>=1&&row.getChildCount()<=3);
                int chosen=Math.min(1,row.getChildCount()-1);
                String selected=String.valueOf(row.getChildAt(chosen).getTag());
                row.getChildAt(chosen).performClick();
                assertEquals(selected,activity.findViewById(R.id.ivReviewImagePreview).getTag());
                assertTrue(((LinearLayout)chooser.getChildAt(0)).getChildAt(chosen).isSelected());
                android.os.Bundle report=new android.os.Bundle();
                report.putString("stream","Create flow: "+row.getChildCount()+" available downloaded images; selection verified\n");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
                chooser.requestRectangleOnScreen(new android.graphics.Rect(0,0,chooser.getWidth(),chooser.getHeight()),true);
            });
            AtomicBoolean thumbnailsReady=new AtomicBoolean();long imageDeadline=System.currentTimeMillis()+5000;
            while(!thumbnailsReady.get()&&System.currentTimeMillis()<imageDeadline) {
                scenario.onActivity(activity -> {
                    LinearLayout chooser=activity.findViewById(R.id.webImageChoices);
                    LinearLayout row=(LinearLayout)chooser.getChildAt(0);
                    boolean loaded=true;
                    for(int i=0;i<row.getChildCount();i++)
                        loaded&=((ImageView)row.getChildAt(i)).getDrawable() instanceof android.graphics.drawable.BitmapDrawable;
                    thumbnailsReady.set(loaded);
                });
                if(!thumbnailsReady.get())Thread.sleep(100);
            }
            assertTrue("All three thumbnails must render",thumbnailsReady.get());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            android.graphics.Bitmap screenshot=InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            if(screenshot!=null) {
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(app.getFilesDir(),"web-images-acceptance.png"))) {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                } finally {screenshot.recycle();}
            }
        } finally {prefs.setDemoMode(demo);}
    }
}
