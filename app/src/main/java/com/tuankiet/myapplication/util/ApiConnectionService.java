package com.tuankiet.myapplication.util;

import com.google.gson.*;
import com.tuankiet.myapplication.model.ApiProvider;
import com.tuankiet.myapplication.model.LLMConfig;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Blocking calls; owned by the settings background executor, never the main thread. */
public final class ApiConnectionService {
    private final OkHttpClient client;
    public ApiConnectionService() {
        this(new OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS).build());
    }
    public ApiConnectionService(android.content.Context context) {
        this(new OkHttpClient.Builder().callTimeout(40,TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .addInterceptor(new LlmUsageInterceptor(event ->
                com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context.getApplicationContext()).insertUsage(event))).build());
    }
    ApiConnectionService(OkHttpClient client) { this.client = client; }
    /** Uses the same usage-recording client as key validation. Call from a background executor. */
    public String generateWeeklyText(android.content.Context context, LLMConfig primary, String prompt) throws IOException {
        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(context);
        List<LLMConfig> candidates = LlmFailoverHelper.verifiedCandidates(prefs);
        Set<String> attempted = new LinkedHashSet<>();
        LLMConfig selected = primary;
        while (selected != null) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Canceled");
            LlmBudgetManager.requireAvailable(context);
            attempted.add(selected.getProvider());
            try {
                return requestWeeklyText(selected, prompt);
            } catch (Failure failure) {
                LLMConfig next = LlmFailoverHelper.select(failure.status, selected.getProvider(), candidates, attempted);
                if (next == null) throw failure;
                com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context).insertLog(
                        new com.tuankiet.myapplication.model.AgentLog(0, System.currentTimeMillis(), "Failover",
                                "Weekly Insights", "", selected.getProvider() + " (" + failure.status + ") -> " + next.getProvider(),
                                0, -1, 0, next.getPostGenerationModel()));
                selected = next;
            }
        }
        throw new IOException("No provider available");
    }

    private String requestWeeklyText(LLMConfig config, String prompt) throws IOException {
        JsonObject body = new JsonObject();
        Request.Builder request = new Request.Builder();
        if (LLMConfig.PROVIDER_GEMINI.equals(config.getProvider())) {
            JsonObject part = new JsonObject(); part.addProperty("text", prompt);
            JsonArray parts = new JsonArray(); parts.add(part);
            JsonObject content = new JsonObject(); content.add("parts", parts);
            JsonArray contents = new JsonArray(); contents.add(content); body.add("contents", contents);
            JsonObject generation = new JsonObject(); generation.addProperty("maxOutputTokens", 1200);
            body.add("generationConfig", generation);
            request.url("https://generativelanguage.googleapis.com/v1beta/models/" +
                    config.getPostGenerationModel() + ":generateContent").header("x-goog-api-key", config.getApiKey());
        } else {
            body.addProperty("model", config.getPostGenerationModel());
            body.addProperty(LLMConfig.PROVIDER_GROQ.equals(config.getProvider()) ? "max_completion_tokens" : "max_tokens", 1200);
            if (ApiProvider.supportsLowReasoning(config.getProvider(), config.getPostGenerationModel()))
                body.addProperty("reasoning_effort", "low");
            JsonObject message = new JsonObject(); message.addProperty("role", "user"); message.addProperty("content", prompt);
            JsonArray messages = new JsonArray(); messages.add(message); body.add("messages", messages);
            request.url(ApiProvider.chatEndpoint(config.getProvider())).header("Authorization", "Bearer " + config.getApiKey());
        }
        applyFreeRouting(body, config.getProvider());
        try (Response response = client.newCall(request.post(RequestBody.create(body.toString(), JSON)).build()).execute()) {
            if (!response.isSuccessful()) throw new Failure(response.code());
            if (response.body() == null) throw new Failure(-2);
            try {
                JsonObject parsed = JsonParser.parseString(response.body().string()).getAsJsonObject();
                if (LLMConfig.PROVIDER_GEMINI.equals(config.getProvider())) {
                    JsonArray parts = parsed.getAsJsonArray("candidates").get(0).getAsJsonObject()
                            .getAsJsonObject("content").getAsJsonArray("parts");
                    StringBuilder text = new StringBuilder();
                    for (JsonElement element : parts) {
                        JsonObject part = element.getAsJsonObject();
                        if (part.has("thought") && part.get("thought").getAsBoolean()) continue;
                        if (part.has("text")) text.append(part.get("text").getAsString());
                    }
                    if (text.length() == 0) throw new Failure(-2);
                    return text.toString();
                }
                return parsed.getAsJsonArray("choices").get(0).getAsJsonObject()
                        .getAsJsonObject("message").get("content").getAsString();
            } catch (RuntimeException malformed) { throw new Failure(-2); }
        }
    }

    public void cancel() { client.dispatcher().cancelAll(); }
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    public static final class Failure extends IOException {
        public final int status;
        public long retryAfterSeconds = -1;
        public Failure(int status) { super("API connection failure (" + status + ")"); this.status = status; }
    }

    public static final class Usage {
        public final String model;
        public final Integer tokens;
        public final String reportedCost;
        Usage(String model, Integer tokens, String cost) { this.model = model; this.tokens = tokens; this.reportedCost = cost; }
    }

    public static void applyFreeRouting(JsonObject body, String provider) {
        if (!LLMConfig.PROVIDER_OPENROUTER.equals(provider)) return;
        JsonObject maximum = new JsonObject();
        maximum.addProperty("prompt", 0); maximum.addProperty("completion", 0); maximum.addProperty("request", 0);
        JsonObject routing = new JsonObject(); routing.add("max_price", maximum);
        body.add("provider", routing);
        JsonObject accounting=new JsonObject();accounting.addProperty("include",true);body.add("usage",accounting);
    }

    private JsonObject execute(Request request) throws IOException {
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                int status = response.code();
                if (status == 400 && response.body() != null) {
                    String detail = response.body().string().toLowerCase(Locale.ROOT);
                    if (detail.contains("api_key_invalid") || detail.contains("api key not valid")
                            || detail.contains("api_key_expired") || detail.contains("api key expired")) status = 401;
                }
                Failure failure = new Failure(status);
                try { failure.retryAfterSeconds = Long.parseLong(response.header("Retry-After", "-1")); }
                catch (NumberFormatException ignored) { }
                throw failure;
            }
            if (response.body() == null) throw new Failure(-2);
            try { return JsonParser.parseString(response.body().string()).getAsJsonObject(); }
            catch (RuntimeException e) { throw new Failure(-2); }
        }
    }

    public List<String> fetchModels(String provider, String key) throws IOException {
        boolean gemini = LLMConfig.PROVIDER_GEMINI.equals(provider);
        if (LLMConfig.PROVIDER_OPENROUTER.equals(provider)) {
            execute(new Request.Builder().url("https://openrouter.ai/api/v1/key")
                    .header("Authorization", "Bearer " + key).build());
        }
        String url = gemini ? "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000"
                : LLMConfig.PROVIDER_GROQ.equals(provider) ? "https://api.groq.com/openai/v1/models"
                : "https://openrouter.ai/api/v1/models";
        Request.Builder request = new Request.Builder().url(url);
        if (gemini) request.header("x-goog-api-key", key); else request.header("Authorization", "Bearer " + key);
        JsonObject response = execute(request.build());
        LinkedHashSet<String> models = new LinkedHashSet<>();
        JsonArray data = response.getAsJsonArray(gemini ? "models" : "data");
        if (data == null) throw new Failure(-2);
        for (JsonElement element : data) {
            JsonObject item = element.getAsJsonObject();
            String id = item.get(gemini ? "name" : "id").getAsString().replaceFirst("^models/", "");
            if (!ApiProvider.allowed(provider, id)) continue;
            if (gemini && (!item.has("supportedGenerationMethods")
                    || !item.getAsJsonArray("supportedGenerationMethods").contains(new JsonPrimitive("generateContent")))) continue;
            if (LLMConfig.PROVIDER_OPENROUTER.equals(provider) && !freeTextModel(item)) continue;
            models.add(id);
        }
        if (models.isEmpty()) throw new Failure(-3);
        List<String> result = new ArrayList<>(models);
        Collections.sort(result);
        return result;
    }

    public static boolean freeTextModel(JsonObject item) {
        try {
            JsonObject price = item.getAsJsonObject("pricing");
            // Non-token fees also disqualify a model from the free-only catalog.
            for (Map.Entry<String, JsonElement> fee : price.entrySet()) {
                if (new BigDecimal(fee.getValue().getAsString()).compareTo(BigDecimal.ZERO) != 0) return false;
            }
            if (!price.has("prompt") || !price.has("completion")) return false;
            JsonArray output = item.getAsJsonObject("architecture").getAsJsonArray("output_modalities");
            return output != null && output.contains(new JsonPrimitive("text"));
        } catch (RuntimeException e) { return false; }
    }

    public List<Usage> validate(LLMConfig config) throws IOException {
        return validate(config, usage -> {});
    }

    public List<Usage> validate(LLMConfig config, java.util.function.Consumer<Usage> onUsage) throws IOException {
        List<String> available = fetchModels(config.getProvider(), config.getApiKey());
        Set<String> selected = new LinkedHashSet<>(Arrays.asList(config.getPostGenerationModel(),
                config.getCommentClassificationModel(), config.getImagePromptModel()));
        List<Usage> results = new ArrayList<>();
        for (String model : selected) {
            if (!available.contains(model) || !ApiProvider.allowed(config.getProvider(), model)) throw new Failure(-3);
            results.add(probe(config.getProvider(), config.getApiKey(), model, onUsage));
        }
        return results;
    }

    private Usage probe(String provider, String key, String model, java.util.function.Consumer<Usage> onUsage) throws IOException {
        boolean gemini = LLMConfig.PROVIDER_GEMINI.equals(provider);
        String prompt = "Return only this JSON object: {\"ok\":true}";
        JsonObject body = new JsonObject();
        String url;
        if (gemini) {
            url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
            JsonObject part = new JsonObject(); part.addProperty("text", prompt);
            JsonArray parts = new JsonArray(); parts.add(part);
            JsonObject content = new JsonObject(); content.add("parts", parts);
            JsonArray contents = new JsonArray(); contents.add(content); body.add("contents", contents);
            JsonObject generation = new JsonObject();
            generation.addProperty("maxOutputTokens", 1024); body.add("generationConfig", generation);
        } else {
            url = ApiProvider.chatEndpoint(provider); body.addProperty("model", model);
            JsonObject message = new JsonObject(); message.addProperty("role", "user"); message.addProperty("content", prompt);
            JsonArray messages = new JsonArray(); messages.add(message); body.add("messages", messages);
            body.addProperty(LLMConfig.PROVIDER_GROQ.equals(provider) ? "max_completion_tokens" : "max_tokens", 1024);
            if (ApiProvider.supportsLowReasoning(provider, model)) body.addProperty("reasoning_effort", "low");
        }
        applyFreeRouting(body, provider);
        Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(body.toString(), JSON));
        if (gemini) request.header("x-goog-api-key", key); else request.header("Authorization", "Bearer " + key);
        JsonObject response = execute(request.build());
        try {
            JsonObject usage = response.getAsJsonObject(gemini ? "usageMetadata" : "usage");
            String countKey = gemini ? "totalTokenCount" : "total_tokens";
            Integer count = usage != null && usage.has(countKey) && !usage.get(countKey).isJsonNull() ? usage.get(countKey).getAsInt() : null;
            String cost = usage != null && usage.has("cost") && !usage.get("cost").isJsonNull() ? usage.get("cost").getAsString() : null;
            String used = response.has(gemini ? "modelVersion" : "model") && !response.get(gemini ? "modelVersion" : "model").isJsonNull()
                    ? response.get(gemini ? "modelVersion" : "model").getAsString() : model;
            Usage record = new Usage(used, count, cost);
            onUsage.accept(record); // Preserve reported usage even if the JSON probe is not usable.
            if (LLMConfig.PROVIDER_OPENROUTER.equals(provider) && cost != null
                    && new BigDecimal(cost).compareTo(BigDecimal.ZERO) > 0) throw new Failure(-4);
            String text;
            if (gemini) {
                StringBuilder output = new StringBuilder();
                for (JsonElement part : response.getAsJsonArray("candidates").get(0).getAsJsonObject()
                        .getAsJsonObject("content").getAsJsonArray("parts")) {
                    JsonObject item = part.getAsJsonObject();
                    if (item.has("thought") && item.get("thought").getAsBoolean()) continue;
                    if (item.has("text")) output.append(item.get("text").getAsString());
                }
                text = output.toString();
            } else text = response.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").get("content").getAsString();
            if (!validProbeResponse(text)) throw new Failure(-2);
            return record;
        } catch (RuntimeException e) { throw new Failure(-2); }
    }

    static boolean validProbeResponse(String text) {
        if (text == null) return false;
        String clean = text.trim();
        if (clean.startsWith("```")) {
            int line = clean.indexOf('\n');
            if (line < 0 || !clean.endsWith("```")) return false;
            String tag = clean.substring(3, line).trim();
            if (!tag.isEmpty() && !tag.equalsIgnoreCase("json")) return false;
            clean = clean.substring(line + 1, clean.length() - 3).trim();
        }
        try {
            JsonElement result = JsonParser.parseString(clean);
            if (!result.isJsonObject()) return false;
            JsonElement ok = result.getAsJsonObject().get("ok");
            return ok != null && ok.isJsonPrimitive() && ok.getAsJsonPrimitive().isBoolean() && ok.getAsBoolean();
        } catch (RuntimeException e) { return false; }
    }
}
