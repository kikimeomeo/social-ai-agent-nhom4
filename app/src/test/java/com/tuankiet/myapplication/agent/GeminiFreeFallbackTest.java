package com.tuankiet.myapplication.agent;

import com.tuankiet.myapplication.model.LLMConfig;
import java.util.*;
import java.lang.reflect.*;
import okhttp3.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class GeminiFreeFallbackTest {
    @Test public void fallbackUsesOnlyAvailableFreeModelsInOrder() {
        assertArrayEquals(new String[]{"gemini-3.5-flash-lite","gemma-4-31b-it","gemini-2.5-flash-lite"},
            AIAgentOrchestrator.resolveFreeGeminiModels("gemini-3.5-flash-lite",Arrays.asList(
                "paid-model","gemma-4-31b-it","gemini-2.5-flash","gemini-3.5-flash-lite","gemini-2.5-flash-lite","openrouter/free")));
    }

    private List<String> invoke(boolean stream,int... codes) throws Exception {
        List<String> requests=new ArrayList<>();
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
            requests.add(chain.request().url().encodedPath());
            int index=requests.size()-1;
            int status=index<codes.length?codes[index]:200;
            String json=stream?"data: {\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"internal reasoning\"},{\"text\":\"hello\"}]}}]}\n\n":
                "{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"internal reasoning\"},{\"text\":\"hello\"}]}}]}";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
                .body(ResponseBody.create(status==200?json:"{}",MediaType.get(stream?"text/event-stream":"application/json"))).build();
        }).build();
        AIAgentOrchestrator agent=new AIAgentOrchestrator(null,null,Runnable::run,null,null,null,new LLMConfig());
        Field http=AIAgentOrchestrator.class.getDeclaredField("httpClient");http.setAccessible(true);http.set(agent,client);
        LLMConfig config=new LLMConfig(LLMConfig.PROVIDER_GEMINI,"fixture",false,0,0);
        Class<?>[] params=stream?new Class<?>[]{LLMConfig.class,String.class,String.class,String.class,AIAgentOrchestrator.StreamSink.class,long.class}:
                new Class<?>[]{LLMConfig.class,String.class,String.class,String.class};
        Method method=AIAgentOrchestrator.class.getDeclaredMethod(stream?"callLlmApiStreaming":"callLlmApiWithMeta",params);
        method.setAccessible(true);
        try {
            Object result=stream?method.invoke(agent,config,"prompt","system","gemini-3.5-flash-lite",null,0L):
                method.invoke(agent,config,"prompt","system","gemini-3.5-flash-lite");
            if(codes.length>0&&(codes[0]==401||codes[0]==400))fail("Authentication/invalid request accepted");
            Field model=result.getClass().getDeclaredField("modelUsed");model.setAccessible(true);
            assertEquals("gemma-4-26b-a4b-it",model.get(result));
            Field text=result.getClass().getDeclaredField("text");text.setAccessible(true);
            assertEquals("hello",text.get(result));
        } catch(InvocationTargetException e) {
            if(codes.length==0||(codes[0]!=401&&codes[0]!=400))throw e;
            assertTrue(e.getCause() instanceof java.io.IOException);
        }
        return requests;
    }

    @Test public void standard429Then503FallsBackToAnotherFreeModel() throws Exception {
        assertEquals(3,invoke(false,429,503).size());
    }
    @Test public void streaming429Then503FallsBackToAnotherFreeModel() throws Exception {
        assertEquals(3,invoke(true,429,503).size());
    }
    @Test public void invalidCredentialsDoNotRetryAcrossModelsOrEndpoints() throws Exception {
        assertEquals(1,invoke(false,401).size());
        assertEquals(1,invoke(true,401).size());
        assertEquals(1,invoke(false,400).size());
        assertEquals(1,invoke(true,400).size());
    }
}
