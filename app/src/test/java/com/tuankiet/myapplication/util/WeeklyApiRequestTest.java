package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.LLMConfig;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.MediaType;
import org.junit.Test;
import static org.junit.Assert.*;

public class WeeklyApiRequestTest {
    private String request(String provider, int status, String payload) throws Exception {
        return request(provider, com.tuankiet.myapplication.model.ApiProvider.defaults(provider).get(0), status, payload, body -> {});
    }
    private String request(String provider, String model, int status, String payload,
                           java.util.function.Consumer<com.google.gson.JsonObject> inspect) throws Exception {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            okio.Buffer buffer = new okio.Buffer();
            chain.request().body().writeTo(buffer);
            inspect.accept(com.google.gson.JsonParser.parseString(buffer.readUtf8()).getAsJsonObject());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture")
                    .body(ResponseBody.create(payload, MediaType.get("application/json"))).build();
        }).build();
        LLMConfig config = new LLMConfig(provider, "test-key", false, 0, 0, model, model, model);
        Method request = ApiConnectionService.class.getDeclaredMethod("requestWeeklyText", LLMConfig.class, String.class);
        request.setAccessible(true);
        return (String) request.invoke(new ApiConnectionService(client), config, "Fixture report request");
    }
    @Test public void openRouterRequiresFreeRoutingAndUsageAccounting() throws Exception {
        request(LLMConfig.PROVIDER_OPENROUTER, "openrouter/free", 200,
                "{\"choices\":[{\"message\":{\"content\":\"report\"}}]}", body -> {
            assertTrue(body.getAsJsonObject("usage").get("include").getAsBoolean());
            com.google.gson.JsonObject prices = body.getAsJsonObject("provider").getAsJsonObject("max_price");
            for (String field : new String[]{"prompt", "completion", "request"}) assertEquals(0, prices.get(field).getAsInt());
            assertFalse(body.has("reasoning_effort"));
        });
    }
    @Test public void groqReasoningHasLowEffortAndCompletionBudget() throws Exception {
        request(LLMConfig.PROVIDER_GROQ, "openai/gpt-oss-20b", 200,
                "{\"choices\":[{\"message\":{\"content\":\"report\"}}]}", body -> {
            assertEquals("low", body.get("reasoning_effort").getAsString());
            assertEquals(1200, body.get("max_completion_tokens").getAsInt());
            assertFalse(body.has("max_tokens"));
        });
    }
    @Test public void nonReasoningGroqDoesNotReceiveReasoningParameter() throws Exception {
        request(LLMConfig.PROVIDER_GROQ, "llama-3.3-70b-versatile", 200,
                "{\"choices\":[{\"message\":{\"content\":\"report\"}}]}", body -> assertFalse(body.has("reasoning_effort")));
    }
    @Test public void geminiOmitsThoughtParts() throws Exception {
        assertEquals("report", request(LLMConfig.PROVIDER_GEMINI, 200,
                "{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"private\"},{\"text\":\"report\"}]}}]}"));
    }
    @Test public void groqReadsOpenAiCompatibleContent() throws Exception {
        assertEquals("report", request(LLMConfig.PROVIDER_GROQ, 200,
                "{\"choices\":[{\"message\":{\"content\":\"report\"}}]}"));
    }
    @Test public void statusIsPreservedForFailoverDecision() throws Exception {
        try {
            request(LLMConfig.PROVIDER_GROQ, 503, "{}");
            fail("Expected provider failure");
        } catch (InvocationTargetException error) {
            assertEquals(503, ((ApiConnectionService.Failure) error.getCause()).status);
        }
    }
    @Test public void malformedResponseHasDistinctStatus() throws Exception {
        try {
            request(LLMConfig.PROVIDER_GROQ, 200, "{}");
            fail("Expected response failure");
        } catch (InvocationTargetException error) {
            assertEquals(-2, ((ApiConnectionService.Failure) error.getCause()).status);
        }
    }
}
