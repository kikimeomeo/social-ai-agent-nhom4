package com.tuankiet.myapplication.util;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class WebImageSearchLiveTest {
    @Test public void integratedOrchestratorFindsImagesWithoutCallingAnAiImageApi() throws Exception {
        assumeTrue("Opt-in network test", "true".equals(InstrumentationRegistry.getArguments().getString("liveImages")));
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        PostIllustrationGenerator.GeneratedIllustration[] result=new PostIllustrationGenerator.GeneratedIllustration[1];
        String[] error=new String[1];
        com.tuankiet.myapplication.agent.AIAgentOrchestrator orchestrator=new com.tuankiet.myapplication.agent.AIAgentOrchestrator(ApplicationProvider.getApplicationContext());
        orchestrator.regeneratePostImage("Coffee cup cafe","Coffee time",com.tuankiet.myapplication.model.SocialPlatform.FACEBOOK,
                "coffee cup cafe",0,new com.tuankiet.myapplication.agent.AIAgentOrchestrator.ImageGenerationCallback(){
                    public void onSuccess(PostIllustrationGenerator.GeneratedIllustration image){result[0]=image;done.countDown();}
                    public void onError(String message){error[0]=message;done.countDown();}
                });
        try {
            assertTrue(done.await(60,java.util.concurrent.TimeUnit.SECONDS));
            assertNull(error[0]);assertNotNull(result[0]);
            assertTrue("Expected one to three available downloads",result[0].imageOptions.size()>=1&&result[0].imageOptions.size()<=3);
            assertEquals(result[0].imageOptions.get(0).localUri,result[0].imageUri);
            assertFalse(result[0].generatedByRealImageApi);
            android.os.Bundle report=new android.os.Bundle();
            report.putString("stream","Integrated image search: "+result[0].imageOptions.size()+" downloaded choices; first selected\n");
            InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
            java.util.Set<String> previousUrls=new java.util.HashSet<>();
            for(com.tuankiet.myapplication.model.WebImageOption option:result[0].imageOptions)previousUrls.add(option.imageUrl);
            java.util.concurrent.CountDownLatch next=new java.util.concurrent.CountDownLatch(1);
            java.util.List<com.tuankiet.myapplication.model.WebImageOption> previous=new java.util.ArrayList<>(result[0].imageOptions);
            result[0]=null;
            orchestrator.regeneratePostImage("Coffee cup cafe","Coffee time",com.tuankiet.myapplication.model.SocialPlatform.FACEBOOK,
                    "coffee cup cafe",1,previous,new com.tuankiet.myapplication.agent.AIAgentOrchestrator.ImageGenerationCallback(){
                        public void onSuccess(PostIllustrationGenerator.GeneratedIllustration image){result[0]=image;next.countDown();}
                        public void onError(String message){error[0]=message;next.countDown();}
                    });
            assertTrue(next.await(60,java.util.concurrent.TimeUnit.SECONDS));assertNull(error[0]);assertNotNull(result[0]);
            assertFalse("Find other images should return a new downloadable group",result[0].imageOptions.isEmpty());
            for(com.tuankiet.myapplication.model.WebImageOption option:result[0].imageOptions)
                assertFalse("Previous image must not repeat",previousUrls.contains(option.imageUrl));
            report.putString("stream","Find other images: "+result[0].imageOptions.size()+" new downloaded choices, no repeated URL\n");
            InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
        } finally {orchestrator.cancel();}
    }

    @Test public void publicSearchReturnsDistinctCandidatesAndDownloadsAvailableImages() throws Exception {
        assumeTrue("Opt-in network test", "true".equals(InstrumentationRegistry.getArguments().getString("liveImages")));
        WebImageSearch.Result result=WebImageSearch.search(ApplicationProvider.getApplicationContext(), "coffee cup cafe");
        android.os.Bundle report=new android.os.Bundle();
        report.putString("stream", "Search attempts: "+result.attempts+"; images="+result.images.size()+"\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
        assertTrue("Expected up to three available candidates; attempts="+result.attempts,result.images.size()>=1&&result.images.size()<=3);
        java.util.Set<String> unique=new java.util.HashSet<>();
        for(WebImageSearch.Candidate image:result.images)unique.add(image.imageUrl);
        assertEquals(result.images.size(),unique.size());
        for(WebImageSearch.Candidate image:result.images)assertTrue(image.imageUrl.startsWith("https://"));
        int downloaded=0;
        for(WebImageSearch.Candidate image:result.images) {
            try {
                image.localUri=WebImageDownloader.download(ApplicationProvider.getApplicationContext(),image.imageUrl);
                downloaded++;
                java.io.File file=new java.io.File(android.net.Uri.parse(image.localUri).getPath());
                assertTrue(file.length()>0);
                android.graphics.BitmapFactory.Options bounds=new android.graphics.BitmapFactory.Options();
                bounds.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.getPath(),bounds);
                report.putString("stream","Downloaded "+android.net.Uri.parse(image.imageUrl).getHost()+": "+bounds.outWidth+"x"+bounds.outHeight+"\n");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
            } catch(java.io.IOException e) {
                report.putString("stream","Download failed for "+android.net.Uri.parse(image.imageUrl).getHost()+": "+e.getMessage()+"\n");
                InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
            }
        }
        // A public result may reject downloads (e.g. 429); WebImageService fills from
        // the next provider. The deterministic chooser test verifies the full three-slot UI.
        assertTrue("At least one result must be an available downloadable image",downloaded>0);
    }
}
