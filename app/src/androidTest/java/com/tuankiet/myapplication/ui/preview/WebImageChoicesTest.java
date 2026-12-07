package com.tuankiet.myapplication.ui.preview;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.widget.LinearLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import com.tuankiet.myapplication.MainActivity;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.*;
import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebImageChoicesTest {
    @Test public void fullPreviewSelectsSecondImageAndReturnsItsSourceWithoutPublishing() throws Exception {
        List<File> files=new ArrayList<>();
        Post post=new Post();post.setTopic("Coffee");post.setContentFacebook("Coffee time");
        post.setTargetFacebook(true);post.setStatus(Post.STATUS_DRAFT);
        List<WebImageOption> options=new ArrayList<>();
        for(int i=0;i<3;i++) {
            File file=File.createTempFile("image-choice-",".jpg",ApplicationProvider.<android.content.Context>getApplicationContext().getCacheDir());
            files.add(file);Bitmap image=Bitmap.createBitmap(300,200,Bitmap.Config.ARGB_8888);
            image.eraseColor(new int[]{Color.BLUE,Color.GREEN,Color.RED}[i]);
            try(FileOutputStream out=new FileOutputStream(file)){image.compress(Bitmap.CompressFormat.JPEG,85,out);}
            image.recycle();
            WebImageOption option=new WebImageOption();option.localUri=android.net.Uri.fromFile(file).toString();
            option.sourceUrl="https://example.com/photo/"+i;option.provider="Google Images";options.add(option);
            option.creator="Test Author";option.license="by";option.licenseVersion="4.0";
            option.licenseUrl="https://creativecommons.org/licenses/by/4.0/";option.attribution="Photo by Test Author";
        }
        post.setImageOptions(options);post.setImageUrl(options.get(0).localUri);
        Post[] returned=new Post[1];
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                PreviewDialogFragment dialog=PreviewDialogFragment.newInstance(post,SocialPlatform.FACEBOOK);
                dialog.setOnPreviewActionListener(new PreviewDialogFragment.OnPreviewActionListener() {
                    public void onPostUpdated(Post updated){returned[0]=updated;}
                    public void onApprovedForPublish(Post approved,SocialPlatform platform){fail("Selection must not publish");}
                });
                dialog.showNow(activity.getSupportFragmentManager(),"image-choice-test");
                LinearLayout chooser=dialog.requireView().findViewById(R.id.webImageChoices);
                assertEquals(android.view.View.VISIBLE,chooser.getVisibility());
                LinearLayout row=(LinearLayout)chooser.getChildAt(0);
                assertEquals(3,row.getChildCount());assertTrue(row.getChildAt(0).isSelected());
                row.getChildAt(1).performClick();
                row=(LinearLayout)chooser.getChildAt(0);assertTrue(row.getChildAt(1).isSelected());
                StringBuilder credits=new StringBuilder();
                for(int i=1;i<chooser.getChildCount();i++)
                    if(chooser.getChildAt(i) instanceof android.widget.TextView)
                        credits.append(((android.widget.TextView)chooser.getChildAt(i)).getText());
                assertTrue(credits.toString().contains("Test Author"));assertTrue(credits.toString().contains("BY 4.0"));
                dialog.requireView().findViewById(R.id.btnDismiss).performClick();
            });
            assertNotNull(returned[0]);assertEquals(options.get(1).localUri,returned[0].getImageUrl());
            assertEquals(options.get(1).sourceUrl,returned[0].getSelectedWebImage().sourceUrl);
            assertEquals(options.get(1).licenseUrl,returned[0].getSelectedWebImage().licenseUrl);
            assertFalse(returned[0].isUserApproved());
            assertEquals("Preview edits must not mutate the original before confirmation",options.get(0).localUri,post.getImageUrl());
        } finally {for(File file:files)file.delete();}
    }
}
