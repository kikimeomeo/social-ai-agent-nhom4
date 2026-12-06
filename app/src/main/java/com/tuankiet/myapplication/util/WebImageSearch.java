package com.tuankiet.myapplication.util;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.*;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;

/** Runs public image search on-device. Never handles login or CAPTCHA challenges. */
public final class WebImageSearch {
    public static final class Candidate extends com.tuankiet.myapplication.model.WebImageOption { }
    public static final class Result {
        public final List<Candidate> images = new ArrayList<>();
        public final List<String> attempts = new ArrayList<>();
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Read the rendered search result DOM only; no native JavaScript bridge is exposed.
    static final String EXTRACT = "(function(){"
            + "var blocked=/\\/(sorry|challenge)(\\/|\\?)/.test(location.pathname)"
            + "||/^(accounts|consent)\\.google\\./.test(location.hostname)"
            + "||/^(login\\.live\\.com|login\\.microsoftonline\\.com)$/.test(location.hostname)"
            + "||!!document.querySelector('iframe[src*=recaptcha],#captcha-form,input[name=captcha],#b_captcha,#challenge-running');"
            + "var state=window.__socialImageSearch||(window.__socialImageSearch={out:[],index:0,tick:0});"
            + "var out=state.out,seen=new Set(out.map(x=>x.imageUrl));"
            + "function add(u,s,t){if(!u||!u.startsWith('https://')||seen.has(u))return;"
            + "if((window.__socialImageExcluded||[]).includes(u))return;"
            + "if(/\\.(gstatic|google)\\.com$/.test(new URL(u).hostname))return;"
            + "seen.add(u);out.push({imageUrl:u,sourceUrl:s||'',title:(t||'').slice(0,200)});}"
            + "if(!blocked){document.querySelectorAll('a.iusc').forEach(function(a){try{var m=JSON.parse(a.getAttribute('m'));add(m.murl,m.purl,m.t);}catch(e){}});"
            + "document.querySelectorAll('a[href]').forEach(function(a){try{var u=new URL(a.href);"
            + "if(u.searchParams.get('imgurl'))add(u.searchParams.get('imgurl'),u.searchParams.get('imgrefurl'),a.innerText);}catch(e){}});"
            + "document.querySelectorAll('img').forEach(function(i){"
            + "if(i.naturalWidth<300||i.naturalHeight<200||i.closest('[data-img-wrapper]')||i.id==='mdlogo')return;"
            + "var a=i.closest('a'),s=a?a.href:'';add(i.currentSrc||i.src,s,i.alt);});"
            + "if(out.length<3&&/google\\./.test(location.hostname)&&state.tick++%3===0){"
            + "var cards=Array.from(document.querySelectorAll('[data-img-wrapper] [role=button]'));"
            + "if(state.index<Math.min(cards.length,6))cards[state.index++].click();}}"
            + "return JSON.stringify({blocked:blocked,host:location.hostname,images:out.slice(0,12)});})()";

    /** Must be called on a worker thread; WebView work is dispatched to the UI thread. */
    public static Result search(Context context, String query) throws InterruptedException {
        return search(context, query, 0, java.util.Collections.emptySet());
    }

    public static Result search(Context context, String query, int page, Set<String> excluded) throws InterruptedException {
        return search(context,query,page,excluded,0,32000);
    }
    static Result search(Context context,String query,int page,Set<String> excluded,int firstProvider,long timeoutMillis) throws InterruptedException {
        return search(context,query,page,excluded,firstProvider,timeoutMillis,true);
    }
    static Result search(Context context,String query,int page,Set<String> excluded,int firstProvider,long timeoutMillis,boolean allowProviderFallback) throws InterruptedException {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Worker thread required");
        Result result = new Result();
        CountDownLatch done = new CountDownLatch(1);
        Session session = new Session(context.getApplicationContext(), query, page, excluded, result, done);
        session.provider=firstProvider;
        session.allowProviderFallback=allowProviderFallback;
        MAIN.post(session::start);
        try { if (!done.await(timeoutMillis, TimeUnit.MILLISECONDS)) session.record("search_timeout"); }
        finally { MAIN.post(session::finish); }
        synchronized (result) {
            Result snapshot = new Result();
            snapshot.images.addAll(result.images); snapshot.attempts.addAll(result.attempts);
            return snapshot;
        }
    }

    static final class Session {
        final Context context;
        final String query;
        final int page;
        final Set<String> excluded;
        final Result result;
        final CountDownLatch done;
        WebView web;
        int provider, polls, generation, stablePolls, previousImageCount;
        boolean closed;
        boolean allowProviderFallback=true;
        Session(Context c, String q, int p, Set<String> x, Result r, CountDownLatch d) {
            context=c; query=q; page=Math.max(0,p); excluded=new HashSet<>(x); result=r; done=d;
        }
        @SuppressLint("SetJavaScriptEnabled") void start() {
            if (closed) return;
            try {
                web = new WebView(context);
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setDomStorageEnabled(true);
                web.getSettings().setAllowFileAccess(false);
                web.getSettings().setAllowContentAccess(false);
                web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                        return !"https".equals(r.getUrl().getScheme());
                    }
                });
                load();
            } catch (RuntimeException e) { record("webview_unavailable"); finish(); }
        }
        void record(String status) { synchronized (result) { result.attempts.add(status); } }
        void load() {
            polls=0; stablePolls=0; previousImageCount=0;
            int token=++generation;
            String url=provider==0 ? "https://www.google.com/search?udm=2&q=" : "https://www.bing.com/images/search?q=";
            web.loadUrl(url+Uri.encode(query)+(provider==0?"&start="+(page*10):"&first="+(page*10+1)));
            MAIN.postDelayed(() -> poll(token), 700);
        }
        void poll(int token) {
            if (closed || token!=generation) return;
            if (++polls>14) { next("timeout_or_no_images"); return; }
            web.evaluateJavascript("window.__socialImageExcluded="+new Gson().toJson(excluded)+";"+EXTRACT, raw -> {
                if (closed || token!=generation) return;
                try {
                    JsonElement encoded=JsonParser.parseString(raw);
                    if (!encoded.isJsonNull()) {
                        JsonObject data=JsonParser.parseString(encoded.getAsString()).getAsJsonObject();
                        if(data.get("blocked").getAsBoolean()) { next("login_or_captcha"); return; }
                        // A new navigation may still expose the previous document briefly.
                        String expected=provider==0?"google.com":"bing.com";
                        if(data.has("host") && !data.get("host").getAsString().endsWith(expected)) {
                            MAIN.postDelayed(() -> poll(token),800); return;
                        }
                        JsonArray images=data.getAsJsonArray("images");
                        // Preserve partial results on every poll, including when the outer
                        // caller times out before this document yields three images.
                        if(images.size()>0) {
                            synchronized (result) {
                                for(JsonElement item:images) {
                                    Candidate image=new Gson().fromJson(item,Candidate.class);
                                    image.provider=provider==0?"Google Images":"Bing Images";
                                    boolean duplicate=false;
                                    for(Candidate old:result.images) if(old.imageUrl.equals(image.imageUrl))duplicate=true;
                                    if(!duplicate && !excluded.contains(image.imageUrl))result.images.add(image);
                                    if(result.images.size()==3)break;
                                }
                            }
                            stablePolls=images.size()==previousImageCount?stablePolls+1:0;
                            previousImageCount=images.size();
                            if(result.images.size()==3 || stablePolls>=3 || polls>=14) {
                                if(result.images.size()<3 && provider==0 && allowProviderFallback) { next("partial"); return; }
                                record((provider==0?"google":"bing")+":ok"); finish(); return;
                            }
                        }
                    }
                } catch(RuntimeException ignored) { }
                MAIN.postDelayed(() -> poll(token), 800);
            });
        }
        void next(String reason) {
            record((provider==0?"google:":"bing:")+reason);
            if(allowProviderFallback && ++provider<2) { web.stopLoading(); load(); } else finish();
        }
        void finish() {
            if(closed)return;
            closed=true; generation++;
            if(web!=null) { web.stopLoading(); web.destroy(); web=null; }
            done.countDown();
        }
    }
}
