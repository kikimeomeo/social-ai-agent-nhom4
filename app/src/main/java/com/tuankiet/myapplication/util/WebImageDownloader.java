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
    private static final int MAX_REDIRECTS=5;
    private static final Dns PUBLIC_DNS=host -> {
                java.util.List<java.net.InetAddress> addresses=Dns.SYSTEM.lookup(host);
                for(java.net.InetAddress address:addresses)
                    if(!publicAddress(address))
                        throw new java.net.UnknownHostException("Public image host required");
                return addresses;
            };
    // Follow explicitly so every Location is checked before making another request.
    private static final OkHttpClient CLIENT=new OkHttpClient.Builder()
            .callTimeout(8,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .dns(PUBLIC_DNS).build();

    private static boolean publicAddress(java.net.InetAddress address) {
        byte[] bytes=address.getAddress();
        return !address.isAnyLocalAddress()&&!address.isLoopbackAddress()&&!address.isLinkLocalAddress()
                &&!address.isSiteLocalAddress()&&!address.isMulticastAddress()
                &&!(bytes.length==16&&(bytes[0]&0xfe)==0xfc);
    }

    static HttpUrl checkedUrl(HttpUrl url) throws IOException {
        if(url==null||!url.isHttps()||!url.username().isEmpty()||!url.password().isEmpty())
            throw new IOException("Public HTTPS image required");
        String host=url.host();
        if(host.equals("localhost")||host.endsWith(".localhost")||host.endsWith(".local"))
            throw new IOException("Public image host required");
        if((host.contains(":")||host.matches("[0-9.]+"))
                &&!publicAddress(java.net.InetAddress.getByName(host)))
            throw new IOException("Public image host required");
        return url;
    }

    private static Response executeWithRedirects(OkHttpClient transport,HttpUrl initial,long timeoutMillis) throws IOException {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.max(1,Math.min(8000,timeoutMillis)));
        HttpUrl url=checkedUrl(initial);
        for(int redirects=0;;redirects++) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Search cancelled");
            long remaining=deadline-System.nanoTime();
            if(remaining<=0)throw new java.net.SocketTimeoutException("Image timeout");
            OkHttpClient client=transport.newBuilder().followRedirects(false).followSslRedirects(false)
                    .dns(PUBLIC_DNS).callTimeout(Math.max(1,TimeUnit.NANOSECONDS.toMillis(remaining)),TimeUnit.MILLISECONDS).build();
            Response response=client.newCall(new Request.Builder().url(url).build()).execute();
            int code=response.code();
            if(code!=301&&code!=302&&code!=303&&code!=307&&code!=308)return response;
            try {
                if(redirects>=MAX_REDIRECTS)throw new IOException("Too many image redirects");
                String location=response.header("Location");
                url=checkedUrl(location==null?null:url.resolve(location));
            } finally {response.close();}
        }
    }
    public static String download(Context context, String imageUrl) throws IOException {
        return download(context,imageUrl,8000);
    }
    static String download(Context context, String imageUrl, long timeoutMillis) throws IOException {
        return download(context,imageUrl,timeoutMillis,CLIENT);
    }
    static String download(Context context,String imageUrl,long timeoutMillis,OkHttpClient transport) throws IOException {
        HttpUrl url=checkedUrl(HttpUrl.parse(imageUrl));
        try(Response response=executeWithRedirects(transport,url,timeoutMillis)) {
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
