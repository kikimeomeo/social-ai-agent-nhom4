package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.*;
import java.util.*;
import okhttp3.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ApiUsageProbeTest {
    @Test public void unusableProbeStillRecordsTokensAndNeverCountsCatalogGet() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add)).addInterceptor(chain->{
            String json=chain.request().method().equals("GET")?"{\"data\":[{\"id\":\"openai/gpt-oss-20b\"}]}":
                "{\"choices\":[{\"message\":{\"content\":\"not JSON\"}}],\"usage\":{\"prompt_tokens\":4,\"completion_tokens\":3,\"total_tokens\":7}}";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(ResponseBody.create(json,MediaType.get("application/json"))).build();
        }).build();
        try{new ApiConnectionService(client).validate(new LLMConfig(LLMConfig.PROVIDER_GROQ,"fixture",false,0,0));fail();}
        catch(ApiConnectionService.Failure expected){assertEquals(-2,expected.status);}
        assertEquals(1,events.size());assertEquals(Long.valueOf(7),events.get(0).totalTokens);
    }
}
