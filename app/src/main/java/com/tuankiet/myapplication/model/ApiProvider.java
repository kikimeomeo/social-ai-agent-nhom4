package com.tuankiet.myapplication.model;

import java.util.Arrays;
import java.util.List;

/** Conservative text-only catalog. Availability is checked with the account before activation. */
public final class ApiProvider {
    private ApiProvider() {}

    public static boolean supported(String provider) {
        return LLMConfig.PROVIDER_GEMINI.equals(provider) || LLMConfig.PROVIDER_GROQ.equals(provider)
                || LLMConfig.PROVIDER_OPENROUTER.equals(provider);
    }

    public static List<String> defaults(String provider) {
        if (LLMConfig.PROVIDER_GEMINI.equals(provider)) return Arrays.asList("gemini-3.5-flash-lite", "gemini-3.1-flash-lite",
                "gemma-4-26b-a4b-it", "gemma-4-31b-it");
        if (LLMConfig.PROVIDER_GROQ.equals(provider)) return Arrays.asList("openai/gpt-oss-20b", "openai/gpt-oss-120b",
                "qwen/qwen3.8-27b");
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider)) return Arrays.asList("openrouter/free");
        throw new IllegalArgumentException("Unsupported provider");
    }

    public static boolean allowed(String provider, String model) {
        if (!supported(provider) || model == null) return false;
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider))
            return model.equals("openrouter/free") || model.matches("[a-zA-Z0-9._-]+/[a-zA-Z0-9._:-]+:free");
        // Legacy-only access: never advertise to new accounts, but accept if their API still lists it.
        return defaults(provider).contains(model)
                || (LLMConfig.PROVIDER_GEMINI.equals(provider) && "gemini-2.5-flash-lite".equals(model));
    }

    public static String chatEndpoint(String provider) {
        if (LLMConfig.PROVIDER_GROQ.equals(provider)) return "https://api.groq.com/openai/v1/chat/completions";
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider)) return "https://openrouter.ai/api/v1/chat/completions";
        throw new IllegalArgumentException("Unsupported chat provider");
    }

    public static boolean supportsLowReasoning(String provider, String model) {
        return LLMConfig.PROVIDER_GROQ.equals(provider)
                && ("openai/gpt-oss-20b".equals(model) || "openai/gpt-oss-120b".equals(model));
    }

    public static String keyUrl(String provider) {
        if (LLMConfig.PROVIDER_GROQ.equals(provider)) return "https://console.groq.com/keys";
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider)) return "https://openrouter.ai/keys";
        return "https://aistudio.google.com/app/apikey";
    }
}
