package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.*;
import java.math.BigDecimal;

/** Standard uncached text list prices per million tokens, checked 2026-12-07. Not an account invoice. */
public final class LlmPricing {
    private LlmPricing() {}
    public static BigDecimal estimate(LlmUsageEvent event) {
        if(event.inputTokens==null||event.outputTokens==null)return null;
        String model=event.actualModel;
        String in=null,out=null;
        if(LLMConfig.PROVIDER_GEMINI.equals(event.provider)) {
            if(matches(model,"gemini-3.5-flash-lite")){in="0.30";out="2.50";}
            else if(matches(model,"gemini-3.1-flash-lite")){in="0.25";out="1.50";}
            else if("gemma-4-26b-a4b-it".equals(model)||"gemma-4-31b-it".equals(model)){in="0";out="0";}
        } else if(LLMConfig.PROVIDER_GROQ.equals(event.provider)) {
            if("openai/gpt-oss-20b".equals(model)){in="0.17";out="0.36";}
            else if("openai/gpt-oss-120b".equals(model)){in="0.33";out="0.71";}
            else if("qwen/qwen3.8-27b".equals(model)){in="0.80";out="4.00";}
        }
        if(in==null)return null;
        long billedOutput=event.outputTokens;
        if(LLMConfig.PROVIDER_GEMINI.equals(event.provider)) {
            if(event.totalTokens!=null&&event.totalTokens>=event.inputTokens)
                billedOutput=Math.max(billedOutput,event.totalTokens-event.inputTokens);
            else if(event.reasoningTokens!=null)billedOutput=Math.addExact(billedOutput,event.reasoningTokens);
        }
        return new BigDecimal(in).multiply(BigDecimal.valueOf(event.inputTokens))
            .add(new BigDecimal(out).multiply(BigDecimal.valueOf(billedOutput))).movePointLeft(6);
    }
    private static boolean matches(String model,String id){return id.equals(model)||(model!=null&&model.startsWith(id+"-20"));}
}
