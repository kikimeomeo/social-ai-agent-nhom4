package com.tuankiet.myapplication.model;

import java.io.Serializable;

public class LLMConfig implements Serializable {
    public static final String PROVIDER_DEMO = "DEMO";
    public static final String PROVIDER_GEMINI = "Google Gemini";
    public static final String PROVIDER_OPENAI = "OpenAI (GPT-4o)";
    public static final String PROVIDER_GROQ = "Groq";
    public static final String PROVIDER_OPENROUTER = "OpenRouter";

    private boolean freeOnly = true;
    public boolean isFreeOnly() { return freeOnly; }
    public void setFreeOnly(boolean value) { freeOnly = value; }

    private String provider;
    private String apiKey;
    private boolean isDemoMode;
    private int totalTokensUsed;
    private double totalCostUsd;
    private String postGenerationModel;
    private String commentClassificationModel;
    private String imagePromptModel;

    public LLMConfig() {
        this.provider = PROVIDER_GEMINI;
        this.apiKey = "";
        this.isDemoMode = true; // Default to demo mode for instantaneous test
        this.totalTokensUsed = 0;
        this.totalCostUsd = 0;
        this.postGenerationModel = "gemini-3.5-flash-lite";
        this.commentClassificationModel = "gemini-3.5-flash-lite";
        this.imagePromptModel = "gemini-3.5-flash-lite";
    }

    public LLMConfig(String provider, String apiKey, boolean isDemoMode, int totalTokensUsed, double totalCostUsd) {
        this(provider, apiKey, isDemoMode, totalTokensUsed, totalCostUsd, defaultFor(provider), defaultFor(provider), defaultFor(provider));
    }

    public LLMConfig(String provider, String apiKey, boolean isDemoMode, int totalTokensUsed, double totalCostUsd,
                     String postGenerationModel, String commentClassificationModel, String imagePromptModel) {
        this.provider = provider;
        this.apiKey = apiKey;
        this.isDemoMode = isDemoMode;
        this.totalTokensUsed = totalTokensUsed;
        this.totalCostUsd = totalCostUsd;
        this.postGenerationModel = postGenerationModel;
        this.commentClassificationModel = commentClassificationModel;
        this.imagePromptModel = imagePromptModel;
    }

    private static String defaultFor(String provider) {
        return ApiProvider.supported(provider) ? ApiProvider.defaults(provider).get(0) : "gemini-3.1-flash-lite";
    }

    public String getProvider() {
        return provider != null ? provider : PROVIDER_GEMINI;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getApiKey() {
        return apiKey != null ? apiKey : "";
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public boolean isDemoMode() {
        return isDemoMode;
    }

    public void setDemoMode(boolean demoMode) {
        isDemoMode = demoMode;
    }

    public int getTotalTokensUsed() {
        return totalTokensUsed;
    }

    public void setTotalTokensUsed(int totalTokensUsed) {
        this.totalTokensUsed = totalTokensUsed;
    }

    public double getTotalCostUsd() {
        return totalCostUsd;
    }

    public void setTotalCostUsd(double totalCostUsd) {
        this.totalCostUsd = totalCostUsd;
    }

    public void addTokens(int tokens, double cost) {
        this.totalTokensUsed += tokens;
        this.totalCostUsd += cost;
    }

    public String getPostGenerationModel() {
        return postGenerationModel != null ? postGenerationModel : defaultFor(getProvider());
    }

    public void setPostGenerationModel(String postGenerationModel) {
        this.postGenerationModel = postGenerationModel;
    }

    public String getCommentClassificationModel() {
        return commentClassificationModel != null ? commentClassificationModel : defaultFor(getProvider());
    }

    public void setCommentClassificationModel(String commentClassificationModel) {
        this.commentClassificationModel = commentClassificationModel;
    }

    public String getImagePromptModel() {
        return imagePromptModel != null ? imagePromptModel : defaultFor(getProvider());
    }

    public void setImagePromptModel(String imagePromptModel) {
        this.imagePromptModel = imagePromptModel;
    }
}

