package com.tuankiet.myapplication.model;

import com.google.gson.*;
import java.math.BigDecimal;
import java.util.UUID;

/** One HTTP attempt, including unsuccessful or interrupted attempts. Never contains credentials or prompts. */
public final class LlmUsageEvent {
    public String id=UUID.randomUUID().toString(), provider, requestedModel, actualModel;
    public long timestamp=System.currentTimeMillis();
    public int httpStatus;
    public String outcome="unknown";
    public Long inputTokens, outputTokens, totalTokens, reasoningTokens;
    public BigDecimal reportedCost;
    public BigDecimal estimatedCost;

    public LlmUsageEvent(String provider,String model) {this.provider=provider;requestedModel=model;actualModel=model;}
    private static Long count(JsonObject object,String key) {
        try {long value=object.get(key).getAsBigDecimal().longValueExact();return value>=0?value:null;}
        catch(RuntimeException e){return null;}
    }
    public void accept(JsonObject response) {
        try {
            String modelKey=LLMConfig.PROVIDER_GEMINI.equals(provider)?"modelVersion":"model";
            if(response.has(modelKey)&&!response.get(modelKey).isJsonNull())actualModel=response.get(modelKey).getAsString();
            boolean gemini=LLMConfig.PROVIDER_GEMINI.equals(provider);
            JsonObject usage=response.getAsJsonObject(gemini?"usageMetadata":"usage");
            if(usage==null)return;
            Long input=count(usage,gemini?"promptTokenCount":"prompt_tokens");
            Long output=count(usage,gemini?"candidatesTokenCount":"completion_tokens");
            Long total=count(usage,gemini?"totalTokenCount":"total_tokens");
            Long reasoning=gemini?count(usage,"thoughtsTokenCount"):null;
            if(input!=null)inputTokens=input;
            if(output!=null)outputTokens=output;
            if(reasoning!=null)reasoningTokens=reasoning;
            if(total!=null)totalTokens=total; // SSE metadata is cumulative, never add repeated snapshots.
            if(usage.has("cost")&&!usage.get("cost").isJsonNull()) {
                BigDecimal cost=usage.get("cost").getAsBigDecimal();
                if(cost.signum()>=0)reportedCost=cost;
            }
        } catch(RuntimeException ignored) { /* Unknown metadata stays unknown, not fabricated as zero. */ }
    }
}
