package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.*;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import okhttp3.*;
import okio.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LlmUsageInterceptorTest {
    private Request request(String url) {return new Request.Builder().url(url).post(RequestBody.create("{\"model\":\"openrouter/free\"}",MediaType.get("application/json"))).build();}
    private Response fixture(Request request,String text,String type) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(ResponseBody.create(text,MediaType.get(type))).build();
    }
    @Test public void geminiReportsActualModelAndDoesNotInventFreeBilling() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add))
            .addInterceptor(chain->fixture(chain.request(),"{\"modelVersion\":\"gemini-3.5-flash-lite\",\"usageMetadata\":{\"promptTokenCount\":20,\"candidatesTokenCount\":12,\"thoughtsTokenCount\":8,\"totalTokenCount\":40}}","application/json")).build();
        try(Response response=client.newCall(request("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite:generateContent")).execute()){response.body().string();}
        assertEquals(1,events.size());LlmUsageEvent event=events.get(0);
        assertEquals("gemini-3.5-flash-lite",event.actualModel);assertEquals(Long.valueOf(40),event.totalTokens);
        assertNull(event.reportedCost);assertEquals(new BigDecimal("0.00005600"),LlmPricing.estimate(event));
    }
    @Test public void repeatedSseUsageIsACumulativeSnapshotAndRecordsOnce() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        String json="data: {\"model\":\"actual/text:free\",\"usage\":{\"prompt_tokens\":9,\"completion_tokens\":3,\"total_tokens\":12,\"cost\":0}}\n\n";
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add))
            .addInterceptor(chain->fixture(chain.request(),json+json+"data: [DONE]\n\n","text/event-stream")).build();
        try(Response response=client.newCall(request("https://openrouter.ai/api/v1/chat/completions")).execute()){response.body().string();}
        assertEquals(1,events.size());assertEquals(Long.valueOf(12),events.get(0).totalTokens);
        assertEquals("actual/text:free",events.get(0).actualModel);assertEquals(BigDecimal.ZERO,events.get(0).reportedCost);
        assertNull("Never estimate OpenRouter with another provider's prices",LlmPricing.estimate(events.get(0)));
    }
    @Test public void interruptedStreamPreservesAlreadyReportedUsage() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add)).addInterceptor(chain->{
            Source wire=new Source(){boolean sent;
                @Override public long read(Buffer sink,long count) throws IOException {
                    if(sent)throw new InterruptedIOException("fixture");sent=true;
                    String data="data: {\"usage\":{\"total_tokens\":7}}\n\n";sink.writeUtf8(data);return data.length();
                }
                @Override public Timeout timeout(){return Timeout.NONE;}
                @Override public void close(){}
            };
            ResponseBody body=new ResponseBody(){final BufferedSource source=Okio.buffer(wire);
                @Override public MediaType contentType(){return MediaType.get("text/event-stream");}
                @Override public long contentLength(){return -1;}
                @Override public BufferedSource source(){return source;}
            };
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build();
        }).build();
        try(Response response=client.newCall(request("https://openrouter.ai/api/v1/chat/completions")).execute()) {
            try{response.body().string();fail("stream must fail");}catch(InterruptedIOException expected){}
        }
        assertEquals(1,events.size());assertEquals(Long.valueOf(7),events.get(0).totalTokens);assertEquals("interrupted",events.get(0).outcome);
    }
    @Test public void closedBeforeUsageAndNetworkFailureAreUnknownNotZero() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add))
            .addInterceptor(chain->fixture(chain.request(),"data: {\"choices\":[]}\n\n","text/event-stream")).build();
        client.newCall(request("https://openrouter.ai/api/v1/chat/completions")).execute().close();
        assertEquals(1,events.size());assertNull(events.get(0).totalTokens);assertNull(events.get(0).reportedCost);
        client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add)).addInterceptor(chain->{throw new IOException("fixture");}).build();
        try{client.newCall(request("https://api.groq.com/openai/v1/chat/completions")).execute();fail();}catch(IOException expected){}
        assertEquals(2,events.size());assertNull(events.get(1).totalTokens);assertEquals("network_error",events.get(1).outcome);
    }
    @Test public void modelListingDoesNotCreateTokenEventsAndUnsupportedPricesStayUnknown() throws Exception {
        List<LlmUsageEvent> events=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(new LlmUsageInterceptor(events::add))
            .addInterceptor(chain->fixture(chain.request(),"{}","application/json")).build();
        client.newCall(new Request.Builder().url("https://api.groq.com/openai/v1/models").build()).execute().close();assertTrue(events.isEmpty());
        LlmUsageEvent event=new LlmUsageEvent(LLMConfig.PROVIDER_GROQ,"openai/gpt-oss-20b");
        event.inputTokens=1000000L;event.outputTokens=1000000L;
        assertEquals(new BigDecimal("0.53000000"),LlmPricing.estimate(event));
        event.provider=LLMConfig.PROVIDER_OPENROUTER;assertNull(LlmPricing.estimate(event));
        event.provider=LLMConfig.PROVIDER_GROQ;event.actualModel="unknown/model";assertNull(LlmPricing.estimate(event));
    }
}
