package com.tuankiet.myapplication.util;

import android.graphics.Bitmap;
import androidx.test.core.app.ApplicationProvider;
import java.io.*;
import okhttp3.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebImageDownloaderTest {
    private OkHttpClient response(byte[] data,int code) {
        return new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                .body(ResponseBody.create(data,MediaType.get("image/jpeg"))).build()).build();
    }
    private void rejected(String url,OkHttpClient client) throws Exception {
        try {WebImageDownloader.download(ApplicationProvider.getApplicationContext(),url,8000,client);fail("Invalid image accepted");}
        catch(IOException expected) { }
    }
    @Test public void rejectsUnsafeSchemesOversizedFilesRedirectsAndNonImages() throws Exception {
        byte[] html="<html>Not an image</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        rejected("http://example.com/image",response(html,200));
        rejected("data:image/jpeg;base64,AA==",response(html,200));
        rejected("https://example.com/image",response(html,302));
        rejected("https://example.com/image",response(html,429));
        rejected("https://example.com/image",response(html,200));
        rejected("https://example.com/image",response(new byte[8*1024*1024+1],200));
    }
    @Test public void savesValidImageAndRejectsTinyImages() throws Exception {
        Bitmap image=Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();image.compress(Bitmap.CompressFormat.JPEG,80,bytes);image.recycle();
        android.content.Context context=ApplicationProvider.getApplicationContext();
        String uri=WebImageDownloader.download(context,"https://example.com/image",8000,response(bytes.toByteArray(),200));
        File file=new File(android.net.Uri.parse(uri).getPath());
        try {assertTrue(file.isFile());assertTrue(file.getCanonicalPath().startsWith(context.getFilesDir().getCanonicalPath()));}
        finally {file.delete();}
        image=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);bytes.reset();
        image.compress(Bitmap.CompressFormat.JPEG,80,bytes);image.recycle();
        rejected("https://example.com/tiny",response(bytes.toByteArray(),200));
    }

    @Test public void followsRelativeAndCrossHostHttpsRedirectsAndSavesImage() throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();bitmap.compress(Bitmap.CompressFormat.JPEG,80,bytes);bitmap.recycle();
        java.util.List<String> visited=new java.util.ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
            visited.add(chain.request().url().toString());
            Response.Builder response=new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Fixture");
            if(visited.size()<3)return response.code(visited.size()==1?301:302)
                .header("Location",visited.size()==1?"/second":"https://cdn.example.org/image.jpg")
                .body(ResponseBody.create(new byte[0],null)).build();
            return response.code(200).body(ResponseBody.create(bytes.toByteArray(),MediaType.get("image/jpeg"))).build();
        }).build();
        String uri=WebImageDownloader.download(ApplicationProvider.getApplicationContext(),"https://example.com/start",8000,client);
        try {assertEquals(java.util.Arrays.asList("https://example.com/start","https://example.com/second","https://cdn.example.org/image.jpg"),visited);}
        finally {new File(android.net.Uri.parse(uri).getPath()).delete();}
    }
    @Test public void redirectsRejectDowngradesPrivateTargetsAndLoopsBeforeConnecting() throws Exception {
        for(String target:java.util.Arrays.asList("http://example.com/image","https://127.0.0.1/x","https://10.0.0.1/x",
                "https://169.254.169.254/latest","https://[::1]/x","https://[fd00::1]/x","https://localhost/x",
                "https://user:pass@example.com/x")) {
            java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
            OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
                calls.incrementAndGet();return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(307).message("Fixture").header("Location",target).body(ResponseBody.create(new byte[0],null)).build();
            }).build();
            rejected("https://example.com/start",client);assertEquals(target,1,calls.get());
        }
        java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
        OkHttpClient loop=new OkHttpClient.Builder().addInterceptor(chain->{
            calls.incrementAndGet();return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(308).message("Fixture").header("Location","/loop").body(ResponseBody.create(new byte[0],null)).build();
        }).build();
        rejected("https://example.com/start",loop);assertEquals(6,calls.get());
    }
}
