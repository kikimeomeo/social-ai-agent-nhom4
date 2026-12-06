package com.tuankiet.myapplication.ui.create;

import android.view.View;
import android.widget.*;
import androidx.test.core.app.*;
import androidx.test.platform.app.InstrumentationRegistry;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.*;
import com.tuankiet.myapplication.ui.preview.PreviewDialogFragment;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

/** Local fixtures exercise UI state without spending quota or publishing. */
public class ReviewStateRegressionTest {
    @Test public void portraitAndLandscapeKeepAspectRatioInCreateAndFullPreview()throws Exception {
        Post original=fixture();
        for(int i=0;i<2;i++) {
            android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(i==0?600:1000,i==0?1000:500,android.graphics.Bitmap.Config.ARGB_8888);
            try(FileOutputStream out=new FileOutputStream(files.get(i))){bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,out);}
            bitmap.recycle();
        }
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->prepare(activity,original));
            awaitImage(scenario,R.id.ivReviewImagePreview,false);
            scenario.onActivity(activity->{
                ImageView image=activity.findViewById(R.id.ivReviewImagePreview);
                assertEquals(ImageView.ScaleType.FIT_CENTER,image.getScaleType());assertTrue(image.getHeight()>image.getWidth());
                activity.findViewById(R.id.btnOpenPreviewDialog).performClick();activity.getSupportFragmentManager().executePendingTransactions();
            });
            awaitImage(scenario,R.id.ivPreviewImage,true);
            scenario.onActivity(activity->{
                PreviewDialogFragment dialog=(PreviewDialogFragment)activity.getSupportFragmentManager().findFragmentByTag("PreviewDialogFragment");
                ImageView image=dialog.requireView().findViewById(R.id.ivPreviewImage);
                assertEquals(ImageView.ScaleType.FIT_CENTER,image.getScaleType());assertTrue(image.getHeight()>image.getWidth());
                LinearLayout choices=dialog.requireView().findViewById(R.id.webImageChoices);
                ((LinearLayout)choices.getChildAt(0)).getChildAt(1).performClick();
            });
            awaitImage(scenario,R.id.ivPreviewImage,true);
            scenario.onActivity(activity->{
                PreviewDialogFragment dialog=(PreviewDialogFragment)activity.getSupportFragmentManager().findFragmentByTag("PreviewDialogFragment");
                ImageView image=dialog.requireView().findViewById(R.id.ivPreviewImage);
                assertTrue("Landscape frame should be wider than high",image.getWidth()>image.getHeight());
                dialog.requireView().findViewById(R.id.btnDismiss).performClick();
            });
            awaitImage(scenario,R.id.ivReviewImagePreview,false);
            scenario.onActivity(activity->{ImageView image=activity.findViewById(R.id.ivReviewImagePreview);assertTrue(image.getWidth()>image.getHeight());});
        }
    }
    private void awaitImage(ActivityScenario<MainActivity> scenario,int id,boolean dialog)throws Exception {
        java.util.concurrent.atomic.AtomicBoolean loaded=new java.util.concurrent.atomic.AtomicBoolean();
        long deadline=System.currentTimeMillis()+6000;
        while(!loaded.get()&&System.currentTimeMillis()<deadline) {
            scenario.onActivity(activity->{
                View root=dialog?((PreviewDialogFragment)activity.getSupportFragmentManager().findFragmentByTag("PreviewDialogFragment")).requireView():activity.findViewById(android.R.id.content);
                ImageView image=root.findViewById(id);
                loaded.set(image.getDrawable() instanceof android.graphics.drawable.BitmapDrawable&&image.getWidth()>0&&image.getHeight()>0);
            });
            if(!loaded.get())Thread.sleep(100);
        }
        assertTrue("Image must render",loaded.get());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();Thread.sleep(150);
    }
    private final List<File> files=new ArrayList<>();
    @After public void cleanup() {for(File file:files)file.delete();}
    private Post fixture() throws Exception {
        Post post=new Post();post.setTopic("Review state");post.setContentFacebook("Facebook draft");
        post.setContentThreads("Threads draft");post.setTargetFacebook(true);post.setTargetThreads(true);
        post.setStatus(Post.STATUS_DRAFT);
        List<WebImageOption> options=new ArrayList<>();
        for(int i=0;i<3;i++) {
            File file=File.createTempFile("review-state-",".jpg",ApplicationProvider.<android.content.Context>getApplicationContext().getCacheDir());
            files.add(file);android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(300,200,android.graphics.Bitmap.Config.ARGB_8888);
            try(FileOutputStream out=new FileOutputStream(file)){image.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,out);}
            image.recycle();WebImageOption option=new WebImageOption();option.localUri=android.net.Uri.fromFile(file).toString();
            option.sourceUrl="https://example.com/source/"+i;option.provider="Google Images";options.add(option);
        }
        post.setImageOptions(options);post.setImageUrl(options.get(0).localUri);return post;
    }
    private CreatePostFragment fragment(MainActivity activity) {
        for(androidx.fragment.app.Fragment f:activity.getSupportFragmentManager().getFragments())
            if(f instanceof CreatePostFragment)return (CreatePostFragment)f;
        throw new AssertionError("Create fragment missing");
    }
    private Object call(CreatePostFragment fragment,String name,Class<?>[] types,Object... args) {
        try {Method method=CreatePostFragment.class.getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(fragment,args);}
        catch(Exception e){throw new AssertionError(e);}
    }
    private Post post(MainActivity activity) {
        try {Field field=CreatePostFragment.class.getDeclaredField("currentPost");field.setAccessible(true);return (Post)field.get(fragment(activity));}
        catch(Exception e){throw new AssertionError(e);}
    }
    private void prepare(MainActivity activity,Post post) {
        activity.navigateToTab(R.id.nav_create);activity.getSupportFragmentManager().executePendingTransactions();
        CreatePostFragment f=fragment(activity);
        try {Field field=CreatePostFragment.class.getDeclaredField("currentPost");field.setAccessible(true);field.set(f,post);}
        catch(Exception e){throw new AssertionError(e);}
        call(f,"bindReviewData",new Class<?>[]{Post.class},post);
        call(f,"goToStep",new Class<?>[]{int.class},3);
    }
    @Test public void pendingSearchStaysLockedAcrossThumbnailClickAndLateRender() throws Exception {
        Post original=fixture();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                prepare(activity,original);
                call(fragment(activity),"setReviewImageLoading",new Class<?>[]{boolean.class},true);
                LinearLayout choices=activity.findViewById(R.id.webImageChoices);
                View second=((LinearLayout)choices.getChildAt(0)).getChildAt(1);
                assertFalse(second.isEnabled());second.performClick();
                assertEquals(original.getImageOptions().get(0).localUri,original.getImageUrl());
                // Rendering another preview while the request is pending must not end it.
                call(fragment(activity),"bindReviewImage",new Class<?>[]{Post.class,String.class},original,null);
            });
            Thread.sleep(500);InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                assertFalse(activity.findViewById(R.id.btnPublishNow).isEnabled());
                assertFalse(activity.findViewById(R.id.btnRegenerateImage).isEnabled());
                assertFalse(activity.findViewById(R.id.btnOpenPreviewDialog).isEnabled());
                assertEquals(View.VISIBLE,activity.findViewById(R.id.overlayReviewImageLoading).getVisibility());
                call(fragment(activity),"setReviewImageLoading",new Class<?>[]{boolean.class},false);
                assertTrue(activity.findViewById(R.id.btnPublishNow).isEnabled());
                LinearLayout choices=activity.findViewById(R.id.webImageChoices);
                ((LinearLayout)choices.getChildAt(0)).getChildAt(1).performClick();
                assertEquals(original.getImageOptions().get(1).localUri,original.getImageUrl());
            });
        }
    }
    @Test public void recreationKeepsUnsavedTextSelectedImageAndPlatform() throws Exception {
        Post original=fixture();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                prepare(activity,original);
                com.google.android.material.tabs.TabLayout tabs=activity.findViewById(R.id.tabPlatformReview);
                tabs.getTabAt(1).select();
                ((EditText)activity.findViewById(R.id.etReviewContent)).setText("Edited Threads draft");
                LinearLayout choices=activity.findViewById(R.id.webImageChoices);
                ((LinearLayout)choices.getChildAt(0)).getChildAt(1).performClick();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();scenario.recreate();
            scenario.onActivity(activity -> {
                assertEquals(View.VISIBLE,activity.findViewById(R.id.containerStep3).getVisibility());
                assertEquals("Edited Threads draft",((EditText)activity.findViewById(R.id.etReviewContent)).getText().toString());
                Post restored=post(activity);assertEquals("Facebook draft",restored.getContentFacebook());
                assertEquals("Edited Threads draft",restored.getContentThreads());
                assertEquals(original.getImageOptions().get(1).localUri,restored.getImageUrl());
                assertEquals(3,restored.getImageOptions().size());
            });
        }
    }
    @Test public void recreatedFullPreviewKeepsEditsAndReattachesParentCallback() throws Exception {
        Post original=fixture();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                prepare(activity,original);activity.findViewById(R.id.btnOpenPreviewDialog).performClick();
                activity.getSupportFragmentManager().executePendingTransactions();
                PreviewDialogFragment dialog=(PreviewDialogFragment)activity.getSupportFragmentManager().findFragmentByTag("PreviewDialogFragment");
                LinearLayout choices=dialog.requireView().findViewById(R.id.webImageChoices);
                ((LinearLayout)choices.getChildAt(0)).getChildAt(1).performClick();
                ((EditText)dialog.requireView().findViewById(R.id.etPostContent)).setText("Edited full preview");
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();scenario.recreate();
            scenario.onActivity(activity -> {
                PreviewDialogFragment dialog=(PreviewDialogFragment)activity.getSupportFragmentManager().findFragmentByTag("PreviewDialogFragment");
                assertNotNull(dialog);assertEquals("Edited full preview",((EditText)dialog.requireView().findViewById(R.id.etPostContent)).getText().toString());
                dialog.requireView().findViewById(R.id.btnDismiss).performClick();
                assertEquals("Edited full preview",post(activity).getContentFacebook());
                assertEquals(original.getImageOptions().get(1).localUri,post(activity).getImageUrl());
            });
        }
    }
    @Test public void legacyAttachmentDoesNotClaimToBeATemplate() throws Exception {
        Post legacy=fixture();legacy.setImageOptions(null);
        android.content.Context context=ApplicationProvider.getApplicationContext();
        assertEquals(context.getString(R.string.web_image_attachment),PostIllustrationGenerator.sourceLabel(context,legacy));
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                prepare(activity,legacy);
                assertEquals(activity.getString(R.string.web_image_attachment),((TextView)activity.findViewById(R.id.tvImageSourceBadge)).getText().toString());
                PreviewDialogFragment dialog=PreviewDialogFragment.newInstance(legacy,SocialPlatform.FACEBOOK);
                dialog.showNow(activity.getSupportFragmentManager(),"legacy-label");
                assertEquals(activity.getString(R.string.web_image_attachment),((TextView)dialog.requireView().findViewById(R.id.tvPreviewImageSource)).getText().toString());
            });
        }
        legacy.setImageUrl(android.net.Uri.fromFile(new File(context.getFilesDir(),"generated_images/fb_tpl_123.png")).toString());
        assertEquals(context.getString(R.string.web_image_template),PostIllustrationGenerator.sourceLabel(context,legacy));
    }
}
