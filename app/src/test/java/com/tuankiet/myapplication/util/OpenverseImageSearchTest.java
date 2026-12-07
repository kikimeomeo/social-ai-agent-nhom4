package com.tuankiet.myapplication.util;

import com.google.gson.*;
import okhttp3.*;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class OpenverseImageSearchTest {
    private String item(String url) {
        return "{\"url\":\""+url+"\",\"foreign_landing_url\":\"https://example.com/source\","
                +"\"creator\":\"Author\",\"creator_url\":\"https://example.com/author\","
                +"\"license\":\"by\",\"license_version\":\"4.0\",\"license_url\":\"https://creativecommons.org/licenses/by/4.0/\","
                +"\"attribution\":\"Photo by Author, CC BY 4.0\",\"title\":\"Coffee\"}";
    }
    @Test public void preservesCreditsAndFiltersDuplicatesExcludedAndUnsafeUrls() {
        String json="{\"results\":["+item("https://example.com/a.jpg")+","+item("https://example.com/a.jpg")+","
                +item("http://example.com/b.jpg")+","+item("https://example.com/excluded.jpg")+"]}";
        List<WebImageSearch.Candidate> images=OpenverseImageSearch.parse(JsonParser.parseString(json).getAsJsonObject(),
                Collections.singleton("https://example.com/excluded.jpg"));
        assertEquals(1,images.size());assertEquals("Author",images.get(0).creator);
        assertEquals("by",images.get(0).license);assertEquals("4.0",images.get(0).licenseVersion);
        assertEquals("Openverse",images.get(0).provider);assertEquals("https://example.com/source",images.get(0).sourceUrl);
        assertEquals("Photo by Author, CC BY 4.0",images.get(0).attribution);
    }
    @Test public void encodesVietnameseQueryAndHandlesQuotaWithoutRetryLoop()throws Exception {
        List<Request> requests=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
            requests.add(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Too many")
                    .body(ResponseBody.create("{}",MediaType.get("application/json"))).build();
        }).build();
        WebImageSearch.Result result=OpenverseImageSearch.search("Nhà giam hạnh phúc",1,Collections.emptySet(),1000,client);
        assertTrue(result.images.isEmpty());assertEquals(Collections.singletonList("openverse:http_429"),result.attempts);
        assertEquals(1,requests.size());assertEquals("Nhà giam hạnh phúc",requests.get(0).url().queryParameter("q"));
        assertEquals("2",requests.get(0).url().queryParameter("page"));assertNull(requests.get(0).header("Authorization"));
    }
}
