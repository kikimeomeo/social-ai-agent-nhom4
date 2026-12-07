package com.tuankiet.myapplication.util;

import android.content.Context;
import com.tuankiet.myapplication.model.*;
import java.io.IOException;
import java.util.*;

/** Coordinates search and bounded downloads. No additional LLM request is made. */
public final class WebImageService {
    interface SearchOperation {
        WebImageSearch.Result search(Context context,String query,int page,Set<String> excluded,int provider,long timeout)
                throws InterruptedException;
    }
    interface DownloadOperation {
        String download(Context context,String url,long timeout) throws IOException;
    }
    public interface TranslationOperation {
        String translate() throws InterruptedException;
    }
    public static PostIllustrationGenerator.GeneratedIllustration find(Context context, String topic,
            String content, SocialPlatform platform, String query, int variant, List<WebImageOption> previous)
            throws InterruptedException {
        return find(context,topic,content,platform,query,variant,previous,() -> "");
    }
    public static PostIllustrationGenerator.GeneratedIllustration find(Context context,String topic,String content,
            SocialPlatform platform,String english,int variant,List<WebImageOption> previous,TranslationOperation translator)
            throws InterruptedException {
        return find(context,topic,content,platform,english,variant,previous,
                (c,q,p,x,provider,time) -> {
                    if(provider==2) {
                        try {return OpenverseImageSearch.search(q,p,x,time);}
                        catch(IOException e){return new WebImageSearch.Result();}
                    }
                    return WebImageSearch.search(c,q,p,x,provider,time,false);
                },WebImageDownloader::download,translator);
    }
    static PostIllustrationGenerator.GeneratedIllustration find(Context context,String topic,
            String content,SocialPlatform platform,String english,int variant,List<WebImageOption> previous,
            SearchOperation searcher,DownloadOperation downloader) throws InterruptedException {
        return find(context,topic,content,platform,english,variant,previous,searcher,downloader,() -> "");
    }
    static PostIllustrationGenerator.GeneratedIllustration find(Context context,String topic,
            String content,SocialPlatform platform,String english,int variant,List<WebImageOption> previous,
            SearchOperation searcher,DownloadOperation downloader,TranslationOperation translator)throws InterruptedException {
        List<String> queries=ImageSearchKeywords.queries(topic,english);
        boolean translationChecked=!ImageSearchKeywords.fromTopic(english).isEmpty();
        Set<String> excluded=new HashSet<>();
        if(previous!=null)for(WebImageOption image:previous)if(image!=null)excluded.add(image.imageUrl);
        pruneUnused(context);
        List<WebImageOption> images=new ArrayList<>();
        long deadline=android.os.SystemClock.elapsedRealtime()+35000;
        try {
            for(int provider=0;provider<3 && images.size()<3;provider++) {
                for(int language=0;language<queries.size();language++) {
                    String searchQuery=queries.get(language);
                    // Keep time for Openverse even if WebViews stall on both providers.
                    long stageDeadline=provider<2?deadline-10000:deadline;
                    long remaining=stageDeadline-android.os.SystemClock.elapsedRealtime();
                    if(remaining<=0||images.size()==3)break;
                    WebImageSearch.Result search=searcher.search(context,searchQuery,variant,excluded,
                            provider,Math.min(7000,remaining));
                    for(WebImageOption candidate:search.images) {
                        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                        remaining=stageDeadline-android.os.SystemClock.elapsedRealtime();
                        if(remaining<=0||images.size()==3)break;
                        if(!excluded.add(candidate.imageUrl))continue;
                        try {
                            candidate.localUri=downloader.download(context,candidate.imageUrl,Math.min(4000,remaining));
                            images.add(candidate);
                        } catch(IOException ignored) { }
                    }
                    // Changing language cannot resolve a provider's login/CAPTCHA challenge.
                    if(search.attempts.stream().anyMatch(attempt -> attempt.contains("login_or_captcha")))break;
                    if(images.size()<3&&!translationChecked) {
                        translationChecked=true;
                        english=ImageSearchKeywords.fromTopic(translator.translate());
                        if(!english.isEmpty()&&!english.equalsIgnoreCase(queries.get(0)))queries.add(english);
                    }
                }
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        } catch(InterruptedException e) {
            for(WebImageOption image:images) {
                java.io.File file=new java.io.File(android.net.Uri.parse(image.localUri).getPath());
                file.delete();
            }
            throw e;
        }
        if(images.isEmpty()) {
            PostIllustrationGenerator.GeneratedIllustration template=PostIllustrationGenerator.renderTemplateIllustration(
                    context,topic,content,english,platform,variant);
            return new PostIllustrationGenerator.GeneratedIllustration(template.imageUri,english,
                    context.getString(com.tuankiet.myapplication.R.string.web_image_template),false,variant);
        }
        WebImageOption first=images.get(0);
        PostIllustrationGenerator.GeneratedIllustration result=new PostIllustrationGenerator.GeneratedIllustration(
                first.localUri,english,first.provider,false,variant);
        result.imageOptions=images;
        return result;
    }

    /** Only old unreferenced files in our own image directory can be removed. */
    static void pruneUnused(Context context) {
        java.io.File directory=new java.io.File(context.getFilesDir(),"web_images");
        java.io.File[] files=directory.listFiles();
        if(files==null)return;
        Set<String> referenced=new HashSet<>();
        try {
            for(Post post:com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context).getAllPosts()) {
                referenced.add(post.getImageUrl());
                for(WebImageOption image:post.getImageOptions())if(image!=null)referenced.add(image.localUri);
            }
        } catch(RuntimeException e) { return; }
        long cutoff=System.currentTimeMillis()-java.util.concurrent.TimeUnit.DAYS.toMillis(7);
        for(java.io.File file:files) {
            if(file.isFile()&&file.lastModified()<cutoff
                    &&!referenced.contains(android.net.Uri.fromFile(file).toString()))file.delete();
        }
    }
}
