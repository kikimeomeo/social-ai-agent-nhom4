package com.tuankiet.myapplication.util;

import com.google.gson.*;
import okhttp3.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Anonymous Openverse API fallback; no LLM key or WebView cookies are sent. */
public final class OpenverseImageSearch {
    private static final OkHttpClient CLIENT=new OkHttpClient.Builder()
            .callTimeout(8,TimeUnit.SECONDS).followRedirects(false).build();
    public static WebImageSearch.Result search(String query,int page,Set<String> excluded,long timeout)throws IOException {
        return search(query,page,excluded,timeout,CLIENT);
    }
    static WebImageSearch.Result search(String query,int page,Set<String> excluded,long timeout,OkHttpClient transport)throws IOException {
        HttpUrl url=HttpUrl.get("https://api.openverse.org/v1/images/").newBuilder()
                .addQueryParameter("q",query).addQueryParameter("page",String.valueOf(Math.max(0,page)+1))
                .addQueryParameter("page_size","10").addQueryParameter("mature","false").build();
        OkHttpClient client=transport.newBuilder().callTimeout(Math.max(1,Math.min(8000,timeout)),TimeUnit.MILLISECONDS).build();
        WebImageSearch.Result result=new WebImageSearch.Result();
        try(Response response=client.newCall(new Request.Builder().url(url)
                .header("User-Agent","SocialAI-Android/1.0 (https://github.com/kikimeomeo/social-ai-agent-nhom4)").build()).execute()) {
            if(!response.isSuccessful()||response.body()==null) {
                result.attempts.add("openverse:http_"+response.code());return result;
            }
            // API responses are bounded independently from image downloads.
            okio.Buffer buffer=new okio.Buffer();
            while(response.body().source().read(buffer,8192)!=-1)
                if(buffer.size()>1024*1024)throw new IOException("Openverse response too large");
            try {result.images.addAll(parse(JsonParser.parseString(buffer.readUtf8()).getAsJsonObject(),excluded));}
            catch(RuntimeException e){throw new IOException("Invalid Openverse response",e);}
            result.attempts.add("openverse:ok");return result;
        }
    }
    static List<WebImageSearch.Candidate> parse(JsonObject root,Set<String> excluded) {
        List<WebImageSearch.Candidate> images=new ArrayList<>();Set<String> seen=new HashSet<>(excluded);
        JsonArray results=root.getAsJsonArray("results");if(results==null)return images;
        for(JsonElement element:results) {
            if(!element.isJsonObject())continue;
            JsonObject item=element.getAsJsonObject();
            try {
                if(item.has("mature")&&item.get("mature").getAsBoolean())continue;
                String url=text(item,"url");HttpUrl parsed=HttpUrl.parse(url);
                if(parsed==null||!parsed.isHttps()||!seen.add(url))continue;
                WebImageSearch.Candidate image=new WebImageSearch.Candidate();
                image.imageUrl=url;image.sourceUrl=text(item,"foreign_landing_url");image.title=text(item,"title");
                image.provider="Openverse";image.creator=text(item,"creator");image.creatorUrl=text(item,"creator_url");
                image.license=text(item,"license");image.licenseVersion=text(item,"license_version");
                image.licenseUrl=text(item,"license_url");image.attribution=text(item,"attribution");
                images.add(image);if(images.size()==3)break;
            }catch(RuntimeException ignored) { }
        }
        return images;
    }
    private static String text(JsonObject object,String key) {
        JsonElement value=object.get(key);return value==null||value.isJsonNull()?"":value.getAsString();
    }
}
