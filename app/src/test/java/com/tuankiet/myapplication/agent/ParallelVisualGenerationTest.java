package com.tuankiet.myapplication.agent;

import com.tuankiet.myapplication.model.*;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParallelVisualGenerationTest {
    @Test public void imageSearchAndWritingOverlapAndSelectedImageIsPackaged()throws Exception {
        ExecutorService outer=Executors.newSingleThreadExecutor(),workers=Executors.newFixedThreadPool(3);
        CountDownLatch visualStarted=new CountDownLatch(1),writerStarted=new CountDownLatch(1),done=new CountDownLatch(1);
        AtomicReference<Post> result=new AtomicReference<>();AtomicReference<String> error=new AtomicReference<>();
        try {
            AIAgentOrchestrator orchestrator=new AIAgentOrchestrator(outer,workers,Runnable::run,log->{},input->{
                writerStarted.countDown();assertTrue("Search must start before writing completes",visualStarted.await(2,TimeUnit.SECONDS));
                return new AIAgentOrchestrator.ChannelGenerationResult(input.platform,"Draft text with a question?","prompt",
                        0,0,0,0,"test",1,false,null);
            },(topic,content,platform,previous,index)->{
                visualStarted.countDown();
                try {assertTrue("Writing must run while image task is still active",writerStarted.await(2,TimeUnit.SECONDS));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new CancellationException();}
                return new PostIllustrationGenerator.GeneratedIllustration("file:///test/portrait.jpg","","Web",false,0);
            },new LLMConfig());
            orchestrator.generatePost("User input","Chuyên gia","Tiếng Việt","Tăng tương tác","Everyone",true,true,false,
                    new AIAgentOrchestrator.AgentCallback(){
                        public void onStepChanged(int step,String title,String agent){}
                        public void onStreamFacebookChunk(String text){}
                        public void onStreamThreadsChunk(String text){}
                        public void onStreamLinkedInChunk(String text){}
                        public void onCompleted(Post post){result.set(post);done.countDown();}
                        public void onError(String message){error.set(message);done.countDown();}
                    });
            assertTrue(done.await(5,TimeUnit.SECONDS));assertNull(error.get());assertNotNull(result.get());
            assertEquals("file:///test/portrait.jpg",result.get().getImageUrl());
        }finally{outer.shutdownNow();workers.shutdownNow();}
    }
}
