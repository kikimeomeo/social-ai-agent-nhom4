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
}
