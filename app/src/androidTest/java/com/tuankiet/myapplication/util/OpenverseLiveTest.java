package com.tuankiet.myapplication.util;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.*;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class OpenverseLiveTest {
    @Test public void anonymousApiReturnsCreditsAndDownloadableImage()throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("liveImages")));
        WebImageSearch.Result result=OpenverseImageSearch.search("coffee cup",0,Collections.emptySet(),8000);
        android.os.Bundle report=new android.os.Bundle();
        report.putString("stream","Openverse: "+result.attempts+"; candidates="+result.images.size()+"\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(0,report);
        assertFalse("Openverse must return real results",result.images.isEmpty());
        boolean downloaded=false;
        for(WebImageSearch.Candidate option:result.images) {
            assertNotNull(option.license);assertFalse(option.license.isEmpty());
            try {
                String local=WebImageDownloader.download(ApplicationProvider.getApplicationContext(),option.imageUrl);
                File file=new File(android.net.Uri.parse(local).getPath());assertTrue(file.length()>0);file.delete();
                downloaded=true;break;
            }catch(IOException ignored) { }
        }
        assertTrue("At least one live Openverse image must download",downloaded);
    }
}
