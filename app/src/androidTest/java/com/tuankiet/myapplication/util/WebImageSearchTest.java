package com.tuankiet.myapplication.util;

import android.webkit.*;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class WebImageSearchTest {
    @Test public void stablePartialResultsReturnWithoutWaitingForThreeImages() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        WebImageSearch.Result result=new WebImageSearch.Result();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            WebImageSearch.Session session=new WebImageSearch.Session(ApplicationProvider.getApplicationContext(),
                    "coffee",0,Collections.emptySet(),result,done);
            session.allowProviderFallback=false;
            session.web=new WebView(ApplicationProvider.getApplicationContext()) {
                @Override public void loadUrl(String url) { }
                @Override public void evaluateJavascript(String script,android.webkit.ValueCallback<String> callback) {
                    callback.onReceiveValue(new com.google.gson.Gson().toJson(
                            "{\"blocked\":false,\"images\":[{\"imageUrl\":\"https://example.com/a.jpg\"}]}"));
                }
            };
            session.load();
        });
        assertTrue("Partial result should finish early",done.await(6,TimeUnit.SECONDS));
        assertEquals(1,result.images.size());assertTrue(result.attempts.contains("google:ok"));
    }
    @Test public void challengeOnGoogleSwitchesToBingWithoutInteractingWithChallenge() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        WebImageSearch.Result result=new WebImageSearch.Result();
        List<String> visited=new ArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            WebImageSearch.Session session=new WebImageSearch.Session(ApplicationProvider.getApplicationContext(),
                    "coffee",0,Collections.emptySet(),result,done);
            session.web=new WebView(ApplicationProvider.getApplicationContext()) {
                @Override public void loadUrl(String url) { visited.add(url); }
                @Override public void evaluateJavascript(String script,android.webkit.ValueCallback<String> callback) {
                    String json=visited.size()==1?"{\"blocked\":true,\"images\":[]}":
                            "{\"blocked\":false,\"images\":[{\"imageUrl\":\"https://example.com/a.jpg\"},{\"imageUrl\":\"https://example.com/b.jpg\"},{\"imageUrl\":\"https://example.com/c.jpg\"}]}";
                    callback.onReceiveValue(new com.google.gson.Gson().toJson(json));
                }
            };
            session.load();
        });
        assertTrue(done.await(8,TimeUnit.SECONDS));
        assertEquals(2,visited.size());assertTrue(visited.get(0).contains("google.com"));
        assertTrue(visited.get(1).contains("bing.com"));
        assertTrue(result.attempts.contains("google:login_or_captcha"));
        assertEquals(3,result.images.size());
        assertEquals("Bing Images",result.images.get(0).provider);
    }

    @Test public void extractorExcludesLogoThumbnailsAndDuplicates() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        String[] value=new String[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            WebView web=new WebView(ApplicationProvider.getApplicationContext());
            web.getSettings().setJavaScriptEnabled(true);
            web.setWebViewClient(new WebViewClient() {
                @Override public void onPageFinished(WebView view,String url) {
                    view.evaluateJavascript(WebImageSearch.EXTRACT,raw -> {value[0]=raw;view.destroy();done.countDown();});
                }
            });
            String html="<a href='https://www.google.com/imgres?imgurl=https%3A%2F%2Fexample.com%2Fa.jpg&amp;imgrefurl=https%3A%2F%2Fexample.com%2Fsource'>Image</a>"
                    +"<a href='https://www.google.com/imgres?imgurl=https%3A%2F%2Fexample.com%2Fa.jpg'>Duplicate</a>"
                    +"<a href='https://www.google.com/imgres?imgurl=https%3A%2F%2Fencrypted-tbn0.gstatic.com%2Fthumb'>Thumbnail</a>";
            web.loadDataWithBaseURL("https://www.google.com/search",html,"text/html","UTF-8",null);
        });
        assertTrue(done.await(10,TimeUnit.SECONDS));
        com.google.gson.JsonObject data=com.google.gson.JsonParser.parseString(
                com.google.gson.JsonParser.parseString(value[0]).getAsString()).getAsJsonObject();
        assertEquals(1,data.getAsJsonArray("images").size());
        assertEquals("https://example.com/source",data.getAsJsonArray("images").get(0).getAsJsonObject().get("sourceUrl").getAsString());
    }
}
