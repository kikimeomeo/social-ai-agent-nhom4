package com.tuankiet.myapplication.model;

import com.google.gson.JsonParser;
import com.tuankiet.myapplication.util.ApiConnectionService;
import org.junit.Test;
import static org.junit.Assert.*;

public class ApiProviderTest {
    @Test public void gemini35RemainsSelectableAlongside31() {
        assertEquals("gemini-3.5-flash-lite", ApiProvider.defaults(LLMConfig.PROVIDER_GEMINI).get(0));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-3.5-flash-lite"));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-3.1-flash-lite"));
    }
    @Test public void retiredAndRestrictedLegacyModelsAreExcluded() {
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-2.5-flash"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-2.0-flash"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-3.1-flash-lite-preview"));
        assertFalse(ApiProvider.defaults(LLMConfig.PROVIDER_GEMINI).contains("gemini-2.5-flash-lite"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "gemini-2.5-flash-lite"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "llama-3.1-8b-instant"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "llama-3.3-70b-versatile"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "qwen/qwen3.6-27b"));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "qwen/qwen3.8-27b"));
    }
    @Test public void groqUsesItsOwnEndpointAndModels() {
        assertEquals("https://api.groq.com/openai/v1/chat/completions", ApiProvider.chatEndpoint(LLMConfig.PROVIDER_GROQ));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "openai/gpt-oss-20b"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GROQ, "gpt-4o-mini"));
    }
    @Test public void routerCannotFallBackToPaidOrAuto() {
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_OPENROUTER, "openrouter/auto"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_OPENROUTER, "openai/gpt-4o-mini"));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_OPENROUTER, "example/text-model:free"));
        assertTrue(ApiProvider.allowed(LLMConfig.PROVIDER_OPENROUTER, "openrouter/free"));
    }
    @Test public void providerBoundariesAndInvalidIdsAreRejected() {
        assertFalse(ApiProvider.supported(LLMConfig.PROVIDER_OPENAI));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, "openai/gpt-oss-20b"));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, null));
        assertFalse(ApiProvider.allowed(LLMConfig.PROVIDER_OPENROUTER, "x/y:free?paid=1"));
    }
    @Test public void defaultsAreEligibleTextModels() {
        for (String provider : new String[]{LLMConfig.PROVIDER_GEMINI, LLMConfig.PROVIDER_GROQ, LLMConfig.PROVIDER_OPENROUTER})
            for (String model : ApiProvider.defaults(provider)) assertTrue(ApiProvider.allowed(provider, model));
    }
    @Test public void defaultConfigHasNoFabricatedUsage() {
        assertEquals(0, new LLMConfig().getTotalTokensUsed());
        assertEquals(0, new LLMConfig().getTotalCostUsd(), 0);
        assertTrue(new LLMConfig().isFreeOnly());
    }
    @Test public void freeCatalogRequiresZeroPricesAndTextOutput() {
        assertTrue(free("{\"prompt\":\"0\",\"completion\":\"0\"}", "[\"text\"]"));
        assertFalse(free("{\"prompt\":\"0\",\"completion\":\"0.001\"}", "[\"text\"]"));
        assertFalse(free("{\"prompt\":\"0\",\"completion\":\"0\",\"request\":\"0.01\"}", "[\"text\"]"));
        assertFalse(free("{\"prompt\":\"0\",\"completion\":\"0\"}", "[\"image\"]"));
        assertFalse(free("{}", "[\"text\"]"));
    }
    @Test public void routerHasZeroPriceCeilingsWhileGroqKeepsNativeBody() {
        com.google.gson.JsonObject body = new com.google.gson.JsonObject();
        ApiConnectionService.applyFreeRouting(body, LLMConfig.PROVIDER_GROQ);
        assertFalse(body.has("provider"));
        ApiConnectionService.applyFreeRouting(body, LLMConfig.PROVIDER_OPENROUTER);
        com.google.gson.JsonObject cap = body.getAsJsonObject("provider").getAsJsonObject("max_price");
        assertEquals(0, cap.get("prompt").getAsInt());
        assertEquals(0, cap.get("completion").getAsInt());
        assertEquals(0, cap.get("request").getAsInt());
        assertTrue(body.getAsJsonObject("usage").get("include").getAsBoolean());
    }
    private boolean free(String price, String output) {
        return ApiConnectionService.freeTextModel(JsonParser.parseString("{\"pricing\":" + price
                + ",\"architecture\":{\"output_modalities\":" + output + "}}").getAsJsonObject());
    }
}
