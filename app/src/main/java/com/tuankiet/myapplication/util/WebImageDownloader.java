package com.tuankiet.myapplication.util;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.net.Uri;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Downloads bounded, decodable search images into persistent app storage. */
public final class WebImageDownloader {
    private static final int MAX_BYTES=8*1024*1024;
    private static final OkHttpClient CLIENT=new OkHttpClient.Builder()
            .callTimeout(8,TimeUnit.SECONDS).followRedirects(false)
            .dns(host -> {
                java.util.List<java.net.InetAddress> addresses=Dns.SYSTEM.lookup(host);
                for(java.net.InetAddress address:addresses)
                    if(address.isAnyLocalAddress()||address.isLoopbackAddress()||address.isLinkLocalAddress()
                            ||address.isSiteLocalAddress()||address.isMulticastAddress())
                        throw new java.net.UnknownHostException("Public image host required");
                return addresses;
            }).build();
    public static String download(Context context, String imageUrl) throws IOException {
        return download(context,imageUrl,8000);
    }
    static String download(Context context, String imageUrl, long timeoutMillis) throws IOException {
        return download(context,imageUrl,timeoutMillis,CLIENT);
    }
    static String download(Context context,String imageUrl,long timeoutMillis,OkHttpClient transport) throws IOException {
        HttpUrl url=HttpUrl.parse(imageUrl);
        if(url==null||!url.isHttps())throw new IOException("HTTPS image required");
        OkHttpClient client=timeoutMillis>=8000?transport:transport.newBuilder()
                .callTimeout(Math.max(1,timeoutMillis),TimeUnit.MILLISECONDS).build();
        try(Response response=client.newCall(new Request.Builder().url(url).build()).execute()) {
            if(!response.isSuccessful()||response.body()==null)throw new IOException("Image HTTP "+response.code());
            ResponseBody body=response.body();
            if(body.contentLength()>MAX_BYTES)throw new IOException("Image too large");
            ByteArrayOutputStream buffer=new ByteArrayOutputStream();
            InputStream input=body.byteStream();byte[] chunk=new byte[8192];int count;
            while((count=input.read(chunk))!=-1) {
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Search cancelled");
                if(buffer.size()+count>MAX_BYTES)throw new IOException("Image too large");
                buffer.write(chunk,0,count);
            }
            byte[] bytes=buffer.toByteArray();
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            if(bounds.outWidth<300||bounds.outHeight<200||(long)bounds.outWidth*bounds.outHeight>20000000)
                throw new IOException("Image dimensions rejected");
            if(!"image/jpeg".equals(bounds.outMimeType)&&!"image/png".equals(bounds.outMimeType)
                    &&!"image/webp".equals(bounds.outMimeType))throw new IOException("Unsupported image");
            BitmapFactory.Options sample=new BitmapFactory.Options();sample.inSampleSize=1;
            while(bounds.outWidth/sample.inSampleSize>1600||bounds.outHeight/sample.inSampleSize>1600)
                sample.inSampleSize*=2;
            android.graphics.Bitmap decoded=BitmapFactory.decodeByteArray(bytes,0,bytes.length,sample);
            if(decoded==null)throw new IOException("Invalid image data");
            decoded.recycle();
            File directory=new File(context.getFilesDir(),"web_images");
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create image storage");
            String ext="image/png".equals(bounds.outMimeType)?".png":"image/webp".equals(bounds.outMimeType)?".webp":".jpg";
            File target=new File(directory,UUID.randomUUID()+ext);
            try(FileOutputStream output=new FileOutputStream(target)){output.write(bytes);}
            catch(IOException e){target.delete();throw e;}
            return Uri.fromFile(target).toString();
        }
    }
}
