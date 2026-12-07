package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.LLMConfig;
import com.google.gson.JsonParser;
import okhttp3.*;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ApiConnectionServiceTest {
    @Test public void validatesAllThreeTaskSelectionsAndProbesSharedModelsOnlyOnce() throws Exception {
        List<String> probed = new ArrayList<>();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            String json;
            if (request.method().equals("GET")) {
                json = "{\"data\":[{\"id\":\"openai/gpt-oss-20b\"},{\"id\":\"openai/gpt-oss-120b\"}]}";
            } else {
                okio.Buffer buffer = new okio.Buffer();
                request.body().writeTo(buffer);
                String model = JsonParser.parseString(buffer.readUtf8()).getAsJsonObject().get("model").getAsString();
                probed.add(model);
                json = "{\"choices\":[{\"message\":{\"content\":\"{\\\"ok\\\":true}\"}}],\"usage\":{\"total_tokens\":7}}";
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(ResponseBody.create(json, MediaType.get("application/json"))).build();
        }).build();
        ApiConnectionService service = new ApiConnectionService(client);
        LLMConfig config = new LLMConfig(LLMConfig.PROVIDER_GROQ, "test-only", false, 0, 0,
                "openai/gpt-oss-20b", "openai/gpt-oss-120b", "openai/gpt-oss-120b");
        List<ApiConnectionService.Usage> usages = service.validate(config);
        assertEquals(Arrays.asList("openai/gpt-oss-20b", "openai/gpt-oss-120b"), probed);
        assertEquals(2, usages.size());
        assertEquals(Integer.valueOf(7), usages.get(0).tokens);
        probed.clear();
        config.setCommentClassificationModel(config.getPostGenerationModel());
        config.setImagePromptModel(config.getPostGenerationModel());
        service.validate(config);
        assertEquals("Shared task model must only consume one probe", 1, probed.size());
        config.setImagePromptModel("retired-image-model");
        try {service.validate(config);fail("Unavailable visible image model must be rejected");}
        catch(ApiConnectionService.Failure expected){assertEquals(-3,expected.status);}
    }

    @Test public void fencedProbeAcceptsOnlyBooleanSuccess() {
        assertTrue(ApiConnectionService.validProbeResponse("```json\n{\"ok\":true}\n```"));
        assertTrue(ApiConnectionService.validProbeResponse("```\r\n{\"ok\":true}\r\n```"));
        for(String invalid:Arrays.asList("{\"ok\":false}","{\"ok\":\"true\"}","[]","not json","```json\n{\"ok\":true}"))
            assertFalse(invalid,ApiConnectionService.validProbeResponse(invalid));
    }

    @Test public void freeRouterAndQwenProbeWithoutOptionalJsonOrReasoningParameters() throws Exception {
        for(String provider:Arrays.asList(LLMConfig.PROVIDER_OPENROUTER,LLMConfig.PROVIDER_GROQ)) {
            String model=provider.equals(LLMConfig.PROVIDER_GROQ)?"qwen/qwen3.8-27b":"openrouter/free";
            OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
                Request request=chain.request();String json;
                if(request.method().equals("GET")) {
                    json=request.url().encodedPath().endsWith("/key")?"{}":
                        "{\"data\":[{\"id\":\""+model+"\",\"pricing\":{\"prompt\":\"0\",\"completion\":\"0\"},\"architecture\":{\"output_modalities\":[\"text\"]}}]}";
                } else {
                    okio.Buffer buffer=new okio.Buffer();request.body().writeTo(buffer);
                    com.google.gson.JsonObject body=JsonParser.parseString(buffer.readUtf8()).getAsJsonObject();
                    assertFalse(body.has("response_format"));assertFalse(body.has("reasoning_effort"));
                    if(provider.equals(LLMConfig.PROVIDER_OPENROUTER))
                        assertEquals(0,body.getAsJsonObject("provider").getAsJsonObject("max_price").get("prompt").getAsInt());
                    com.google.gson.JsonObject message=new com.google.gson.JsonObject();
                    message.addProperty("content","```json\n{\"ok\":true}\n```");
                    json="{\"choices\":[{\"message\":"+message+"}],\"usage\":{\"total_tokens\":9}}";
                }
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(json,MediaType.get("application/json"))).build();
            }).build();
            LLMConfig config=new LLMConfig(provider,"fixture",false,0,0,model,model,model);
            assertEquals(Integer.valueOf(9),new ApiConnectionService(client).validate(config).get(0).tokens);
        }
    }

    @Test public void expandedGeminiCatalogKeepsSupportedTextModels() throws Exception {
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->new Response.Builder()
            .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(ResponseBody.create("{\"models\":[{\"name\":\"models/gemini-3.5-flash-lite\",\"supportedGenerationMethods\":[\"generateContent\"]},{\"name\":\"models/gemma-4-31b-it\",\"supportedGenerationMethods\":[\"generateContent\"]},{\"name\":\"models/paid-model\",\"supportedGenerationMethods\":[\"generateContent\"]}]}",MediaType.get("application/json"))).build()).build();
        assertEquals(Arrays.asList("gemini-3.5-flash-lite","gemma-4-31b-it"),new ApiConnectionService(client).fetchModels(LLMConfig.PROVIDER_GEMINI,"fixture"));
    }
}
