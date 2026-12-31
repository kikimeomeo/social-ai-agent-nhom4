package com.tuankiet.myapplication.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Toast;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.model.AgentLog;
import com.tuankiet.myapplication.model.CommentItem;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.ApiProvider;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.FallbackImageTemplateGenerator;
import com.tuankiet.myapplication.util.LlmBudgetManager;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;
import com.tuankiet.myapplication.util.VisualImageService;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSource;

public class AIAgentOrchestrator {

    public interface AgentCallback {
        void onStepChanged(int stepIndex, String stepTitle, String agentName);
        default void onStepChanged(int stepIndex, int totalSteps, String stepTitle, String agentName) {
            onStepChanged(stepIndex, stepTitle, agentName);
        }
        void onStreamFacebookChunk(String fullCurrentText);
        void onStreamLinkedInChunk(String fullCurrentText);
        default void onStreamThreadsChunk(String fullCurrentText) {}
        void onCompleted(Post post);
        void onError(String message);
    }

    public interface ImageCallback {
        void onSuccess(String newImageUrl);
        void onError(String error);
    }

    public interface ValidationCallback {
        void onSuccess(String message);
        void onError(String error);
    }

    public interface RewriteCallback {
        void onSuccess(String rewrittenText);
        default void onSuccessWithMeta(String rewrittenText, boolean usedRealLlm, String providerName) {
            onSuccess(rewrittenText);
        }
        void onError(String error);
    }

    public interface HookOptionsCallback {
        void onSuccess(java.util.List<PostReviewPolicy.HookOption> options, boolean usedRealLlm, String providerName);
        void onError(String error);
    }

    public interface ImageGenerationCallback {
        void onSuccess(PostIllustrationGenerator.GeneratedIllustration illustration);
        void onError(String error);
    }

    public interface CommentAnalysisCallback {
        void onResult(CommentSafetyPolicy.CommentAnalysis analysis);
    }

    public interface StreamSink {
        void onAccumulatedText(String accumulatedText);
    }

    interface MainDispatcher {
        void dispatch(Runnable action);
    }

    interface LogRecorder {
        void record(AgentLog log);
    }

    interface ChannelRunner {
        ChannelGenerationResult generate(ChannelTaskInput input) throws Exception;
    }

    interface VisualRunner {
        PostIllustrationGenerator.GeneratedIllustration generate(
                String topic, String content, SocialPlatform platform, String previousPrompt, int variantIndex);
    }

    public static class SseMeta {
        public int inputTokens = 0;
        public int outputTokens = 0;
        public int totalTokens = 0;
    }

    public enum LlmTask {
        POST,
        COMMENT,
        IMAGE
    }

    private static final class BudgetExceededRuntimeException extends RuntimeException {
        BudgetExceededRuntimeException(LlmBudgetManager.ExceededException cause) {
            super(cause);
        }
    }

    private static class LlmResponse {
        final String text;
        final int inputTokens;
        final int outputTokens;
        final int totalTokens;
        final String modelUsed;
        final String providerUsed;

        LlmResponse(String text, int totalTokens) {
            this(text, 0, 0, totalTokens, "", "");
        }

        LlmResponse(String text, int inputTokens, int outputTokens, int totalTokens, String modelUsed) {
            this(text, inputTokens, outputTokens, totalTokens, modelUsed, "");
        }

        LlmResponse(String text, int inputTokens, int outputTokens, int totalTokens, String modelUsed, String providerUsed) {
            this.text = text;
            this.inputTokens = Math.max(0, inputTokens);
            this.outputTokens = Math.max(0, outputTokens);
            this.totalTokens = totalTokens > 0 ? totalTokens : Math.max(0, inputTokens) + Math.max(0, outputTokens);
            this.modelUsed = modelUsed != null ? modelUsed : "";
            this.providerUsed = providerUsed != null ? providerUsed : "";
        }
    }

    static class ChannelTaskInput {
        final String topic;
        final String tone;
        final String language;
        final String goal;
        final String targetAudience;
        final String outline;
        final SocialPlatform platform;
        final LLMConfig config;
        final boolean useRealApi;
        final StreamSink streamSink;

        ChannelTaskInput(String topic, String tone, String language, String goal, String targetAudience,
                         String outline, SocialPlatform platform, LLMConfig config, boolean useRealApi, StreamSink streamSink) {
            this.topic = topic;
            this.tone = tone;
            this.language = language;
            this.goal = goal;
            this.targetAudience = targetAudience;
            this.outline = outline;
            this.platform = platform;
            this.config = config;
            this.useRealApi = useRealApi;
            this.streamSink = streamSink;
        }
    }

    static class ChannelGenerationResult {
        final SocialPlatform platform;
        final String content;
        final String promptUsed;
        final int inputTokens;
        final int outputTokens;
        final int totalTokens;
        final double costUsd;
        final String modelUsed;
        final long durationMs;
        final boolean apiFailed;
        final String errorMessage;

        ChannelGenerationResult(SocialPlatform platform, String content, String promptUsed,
                                int inputTokens, int outputTokens, int totalTokens, double costUsd,
                                String modelUsed, long durationMs, boolean apiFailed, String errorMessage) {
            this.platform = platform;
            this.content = content != null ? content : "";
            this.promptUsed = promptUsed != null ? promptUsed : "";
            this.inputTokens = Math.max(0, inputTokens);
            this.outputTokens = Math.max(0, outputTokens);
            this.totalTokens = totalTokens > 0 ? totalTokens : (this.inputTokens + this.outputTokens);
            this.costUsd = Math.max(0.0, costUsd);
            this.modelUsed = modelUsed != null ? modelUsed : PRIMARY_GEMINI_MODEL;
            this.durationMs = Math.max(1L, durationMs);
            this.apiFailed = apiFailed;
            this.errorMessage = errorMessage;
        }
    }

    public static class PackagingResult {
        public final String facebookContent;
        public final String threadsContent;
        public final String linkedinContent;
        public final String auditReport;
        public final boolean threadsTrimmed;
        public final boolean hasSafetyWarning;

        public PackagingResult(String facebookContent, String threadsContent, String linkedinContent,
                               String auditReport, boolean threadsTrimmed, boolean hasSafetyWarning) {
            this.facebookContent = facebookContent;
            this.threadsContent = threadsContent;
            this.linkedinContent = linkedinContent;
            this.auditReport = auditReport;
            this.threadsTrimmed = threadsTrimmed;
            this.hasSafetyWarning = hasSafetyWarning;
        }
    }

    public static class SafetyCheckResult {
        public final boolean hasWarning;
        public final String warningMessage;

        public SafetyCheckResult(boolean hasWarning, String warningMessage) {
            this.hasWarning = hasWarning;
            this.warningMessage = warningMessage;
        }
    }

    private final Context context;
    private final Handler mainHandler;
    private final ExecutorService executorService;
    private final ExecutorService subAgentExecutor;
    private final OkHttpClient httpClient;
    private final Gson gson;
    private final MainDispatcher mainDispatcher;
    private final LogRecorder logRecorder;
    private final ChannelRunner customChannelRunner;
    private final VisualRunner customVisualRunner;
    private final LLMConfig overrideConfig;
    private final long demoStreamDelayMs;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicLong pipelineRunCounter = new AtomicLong(0L);
    private final AtomicLong cancelEpoch = new AtomicLong(0L);
    private final Set<Future<?>> activeFutures = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean isCancelled = false;

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    // Google Gemini API Endpoint & Model Constants (Issue #5)
    public static final String PRIMARY_GEMINI_MODEL = "gemini-3.1-flash-lite";
    private static final String GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String[] GEMINI_IMAGE_MODELS = {
            "gemini-2.5-flash-image",
            "gemini-2.0-flash-exp-image-generation"
    };

    private static final long BUDGET_WARNING_THROTTLE_MS = 60_000L;
    private static final AtomicLong lastBudgetWarningToastAtMs = new AtomicLong(0L);

    public static boolean tryAcquireBudgetWarningWindow(AtomicLong lastShownAtMs, long nowMs, long throttleMs) {
        if (lastShownAtMs == null) return true;
        while (true) {
            long prev = lastShownAtMs.get();
            if (prev > 0L && nowMs - prev < throttleMs) {
                return false;
            }
            if (lastShownAtMs.compareAndSet(prev, nowMs)) {
                return true;
            }
        }
    }

    public static IOException selectPreferredGeminiFailure(IOException lastEx, IOException lastFailoverEligibleEx) {
        if (lastFailoverEligibleEx != null) {
            return lastFailoverEligibleEx;
        }
        return lastEx;
    }

    public static final class HttpStatusIOException extends IOException {
        public final int statusCode;

        public HttpStatusIOException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }

    public static int extractHttpStatusCode(Throwable error) {
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            if (cur instanceof HttpStatusIOException) {
                return ((HttpStatusIOException) cur).statusCode;
            }
            cur = cur.getCause();
        }
        String msg = error != null ? error.getMessage() : null;
        if (msg != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("HTTP\\s+(429|5\\d\\d)\\b").matcher(msg);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {}
            }
        }
        return -1;
    }

    public static boolean isBudgetExceededThrowable(Throwable error) {
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            if (cur instanceof LlmBudgetManager.ExceededException || cur instanceof BudgetExceededRuntimeException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    public static String resolveFailoverModel(LLMConfig backupConfig, LlmTask task) {
        if (backupConfig == null) return "";
        if (task == LlmTask.COMMENT
                && backupConfig.getCommentClassificationModel() != null
                && !backupConfig.getCommentClassificationModel().trim().isEmpty()) {
            return backupConfig.getCommentClassificationModel().trim();
        }
        if (task == LlmTask.IMAGE
                && backupConfig.getImagePromptModel() != null
                && !backupConfig.getImagePromptModel().trim().isEmpty()) {
            return backupConfig.getImagePromptModel().trim();
        }
        if (backupConfig.getPostGenerationModel() != null && !backupConfig.getPostGenerationModel().trim().isEmpty()) {
            return backupConfig.getPostGenerationModel().trim();
        }
        java.util.List<String> defaults = ApiProvider.defaults(backupConfig.getProvider());
        return defaults.isEmpty() ? "" : defaults.get(0);
    }

    public static String resolveFailoverModel(LLMConfig backupConfig, LLMConfig primaryConfig, String preferredModel) {
        if (backupConfig == null) return "";
        if (primaryConfig != null && preferredModel != null && !preferredModel.trim().isEmpty()) {
            String pref = preferredModel.trim();
            if (pref.equals(primaryConfig.getPostGenerationModel())) {
                return resolveFailoverModel(backupConfig, LlmTask.POST);
            }
            if (pref.equals(primaryConfig.getCommentClassificationModel())) {
                return resolveFailoverModel(backupConfig, LlmTask.COMMENT);
            }
            if (pref.equals(primaryConfig.getImagePromptModel())) {
                return resolveFailoverModel(backupConfig, LlmTask.IMAGE);
            }
        }
        return resolveFailoverModel(backupConfig, LlmTask.POST);
    }

    public static LlmBudgetManager.Level evaluateBudgetGate(LlmBudgetManager.Status status) {
        return status != null ? status.level : LlmBudgetManager.Level.ALLOWED;
    }

    private void enforceBudgetBeforeLlmCall(LLMConfig config) throws IOException {
        if (config == null || config.isDemoMode() || context == null) {
            return;
        }
        LlmBudgetManager.Status status = LlmBudgetManager.current(context);
        LlmBudgetManager.Level level = evaluateBudgetGate(status);
        if (level == LlmBudgetManager.Level.BLOCKED) {
            throw new LlmBudgetManager.ExceededException();
        }
        if (level == LlmBudgetManager.Level.WARNING) {
            long now = System.currentTimeMillis();
            if (tryAcquireBudgetWarningWindow(lastBudgetWarningToastAtMs, now, BUDGET_WARNING_THROTTLE_MS)) {
                Context locCtx = resolveLocalizedContext(context);
                String warnMsg = locCtx != null
                        ? locCtx.getString(com.tuankiet.myapplication.R.string.f78_budget_warning)
                        : "AI usage reached 80% of your budget limit.";
                dispatchMain(() -> Toast.makeText(context, warnMsg, Toast.LENGTH_LONG).show());
            }
        }
    }

    private String budgetBlockedDisplayMessage() {
        Context locCtx = resolveLocalizedContext(context);
        return locCtx != null
                ? locCtx.getString(com.tuankiet.myapplication.R.string.f78_budget_blocked)
                : "Daily token or monthly cost limit reached. Increase the limit in Settings or switch to Demo mode.";
    }

    private java.util.List<LLMConfig> loadVerifiedFailoverCandidates() {
        if (context == null) return java.util.Collections.emptyList();
        return com.tuankiet.myapplication.util.LlmFailoverHelper.verifiedCandidates(
                SecurePreferenceManager.getInstance(context)
        );
    }

    public static final String SYSTEM_PROMPT_VISUAL_AGENT =
            "You are a Creative Visual Director AI for social media illustrations (Facebook Page 16:9 and Meta Threads 1:1). " +
            "Your job is to output ONE concise, vivid, aesthetic English image-generation prompt with zero text or watermarks inside the image.";

    // Specialized System Prompts for Multi-Agent Architecture (Issue #5)
    public static final String SYSTEM_PROMPT_ORCHESTRATOR =
            "Bạn là Master Orchestrator trong hệ thống Multi-Agent sáng tạo nội dung mạng xã hội. " +
            "Nhiệm vụ của bạn là phân tích chủ đề, xác định thông điệp cốt lõi, góc tiếp cận và cấu trúc lập luận phù hợp cho từng nền tảng (Facebook Page & Threads).";

    public static final String SYSTEM_PROMPT_FACEBOOK_AGENT =
            "Bạn là Facebook Content Sub-Agent chuyên nghiệp, chuyên quản trị các Fanpage cộng đồng có tương tác cao tại Việt Nam.\n" +
            "Nguyên tắc viết bài Facebook:\n" +
            "1. Mở đầu bằng một câu Hook thu hút sự chú ý ngay 2 dòng đầu tiên.\n" +
            "2. Chia đoạn ngắn (2-3 câu/đoạn), sử dụng emoji hợp lý để tạo nhịp điệu thị giác.\n" +
            "3. Trình bày 3 luận điểm hoặc giá trị thực tiễn rõ ràng, dễ đọc trên thiết bị di động.\n" +
            "4. Kết bài bằng câu hỏi mở kích thích bình luận (CTA) và 3-5 hashtags tiếng Việt liên quan.";

    public static final String SYSTEM_PROMPT_THREADS_AGENT =
            "Bạn là Threads Sub-Agent chuyên nghiệp trên nền tảng Threads (Meta).\n" +
            "Đặc trưng văn phong Threads:\n" +
            "1. Viết ngắn gọn, súc tích (dưới 500 ký tự), giọng điệu chân thật (authentic), trò chuyện trực tiếp (conversational).\n" +
            "2. Đi thẳng vào vấn đề hoặc đưa ra một quan điểm/insight cá nhân sắc bén (hot take/unpopular opinion) mà không dài dòng văn vở.\n" +
            "3. Ngắt dòng thoáng mắt, dùng tối đa 1-2 emoji tinh tế, tránh nhồi nhét quá nhiều emoji.\n" +
            "4. Mở ra một luồng thảo luận cởi mở bằng câu hỏi kích thích mọi người để lại suy nghĩ/trải nghiệm bên dưới.";

    // Giữ alias tương thích nếu code cũ còn gọi
    public static final String SYSTEM_PROMPT_LINKEDIN_AGENT = SYSTEM_PROMPT_THREADS_AGENT;

    public AIAgentOrchestrator(Context context) {
        this.context = context.getApplicationContext();
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.executorService = Executors.newFixedThreadPool(3);
        this.subAgentExecutor = Executors.newFixedThreadPool(4);
        this.httpClient = new OkHttpClient.Builder()
                .addInterceptor(new com.tuankiet.myapplication.util.LlmUsageInterceptor(
                    event -> DatabaseHelper.getInstance(this.context).insertUsage(event)))
                .retryOnConnectionFailure(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .build();
        this.gson = new Gson();
        this.mainDispatcher = mainHandler::post;
        this.logRecorder = log -> DatabaseHelper.getInstance(this.context).insertLog(log);
        this.customChannelRunner = null;
        this.customVisualRunner = null;
        this.overrideConfig = null;
        this.demoStreamDelayMs = 12L;
    }

    /**
     * Package-private constructor for deterministic JVM unit testing without Android Context/Handler.
     */
    AIAgentOrchestrator(ExecutorService executorService,
                        ExecutorService subAgentExecutor,
                        MainDispatcher mainDispatcher,
                        LogRecorder logRecorder,
                        ChannelRunner channelRunner,
                        VisualRunner visualRunner,
                        LLMConfig overrideConfig) {
        this.context = null;
        this.mainHandler = null;
        this.executorService = executorService;
        this.subAgentExecutor = subAgentExecutor;
        this.httpClient = null;
        this.gson = new Gson();
        this.mainDispatcher = mainDispatcher != null ? mainDispatcher : Runnable::run;
        this.logRecorder = logRecorder != null ? logRecorder : log -> {};
        this.customChannelRunner = channelRunner;
        this.customVisualRunner = visualRunner;
        this.overrideConfig = overrideConfig != null ? overrideConfig : new LLMConfig();
        this.demoStreamDelayMs = 0L;
    }

    public void cancel() {
        isCancelled = true;
        cancelled.set(true);
        pipelineRunCounter.incrementAndGet();
        cancelEpoch.incrementAndGet();
        synchronized (activeFutures) {
            for (Future<?> f : activeFutures) {
                try {
                    f.cancel(true);
                } catch (Exception ignored) {}
            }
            activeFutures.clear();
        }
        try {
            if (httpClient != null && httpClient.dispatcher() != null) {
                httpClient.dispatcher().cancelAll();
            }
        } catch (Exception ignored) {}
    }

    public void shutdown() {
        cancel();
        try {
            if (executorService != null) {
                executorService.shutdownNow();
            }
        } catch (Exception ignored) {}
        try {
            if (subAgentExecutor != null) {
                subAgentExecutor.shutdownNow();
            }
        } catch (Exception ignored) {}
        try {
            if (httpClient != null) {
                if (httpClient.dispatcher() != null) {
                    httpClient.dispatcher().executorService().shutdown();
                }
                if (httpClient.connectionPool() != null) {
                    httpClient.connectionPool().evictAll();
                }
            }
        } catch (Exception ignored) {}
    }

    public boolean isShutdown() {
        boolean mainDown = executorService == null || executorService.isShutdown();
        boolean subDown = subAgentExecutor == null || subAgentExecutor.isShutdown();
        return mainDown && subDown;
    }

    boolean isPipelineCancelled() {
        return isCancelled || cancelled.get();
    }

    public String buildFacebookUserPrompt(String topic, String tone) {
        return buildFacebookUserPrompt(topic, tone, "Tiếng Việt", "", "");
    }

    public String buildFacebookUserPrompt(String topic, String tone, String language) {
        return buildFacebookUserPrompt(topic, tone, language, "", "");
    }

    public String buildFacebookUserPrompt(String topic, String tone, String language, String goal, String targetAudience) {
        return formatFacebookUserPrompt(topic, tone, language, goal, targetAudience);
    }

    public static String formatOutlineUserPrompt(String brief, String topic) {
        return "Hãy lập khung dàn ý ngắn gọn (4-5 gạch đầu dòng) cho bài viết:\n" + brief
                + "\nCuối phản hồi thêm một dòng [IMAGE_SEARCH_EN: bản dịch tiếng Anh của nguyên văn chủ đề người dùng]. Không thay bằng mô tả ảnh, không tóm tắt, không thêm từ khóa hay suy diễn. Chủ đề cần dịch: " + topic;
    }

    public static String formatFacebookUserPrompt(String topic, String tone, String language, String goal, String targetAudience) {
        return formatFacebookUserPrompt(topic, tone, language, goal, targetAudience, "");
    }

    public static String formatFacebookUserPrompt(String topic, String tone, String language, String goal, String targetAudience, String outline) {
        String langLabel = (language != null && !language.trim().isEmpty()) ? language : "Tiếng Việt";
        String goalLabel = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String audienceLabel = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
        StringBuilder sb = new StringBuilder();
        sb.append("Hãy viết một bài đăng Facebook Page hoàn chỉnh bằng ngôn ngữ: ").append(langLabel).append(".\n")
                .append("- Chủ đề trọng tâm: ").append(topic).append("\n")
                .append("- Mục tiêu bài viết: ").append(goalLabel).append("\n")
                .append("- Đối tượng độc giả: ").append(audienceLabel).append("\n")
                .append("- Giọng văn (Tone of voice): ").append(tone).append("\n");
        if (outline != null && !outline.trim().isEmpty()) {
            sb.append("- Khung dàn ý cần bám sát:\n").append(outline.trim()).append("\n");
        }
        sb.append("- Yêu cầu: Có hook mở đầu bắt mắt, emoji sinh động, danh sách luận điểm ngắn gọn, câu hỏi thảo luận kêu gọi tương tác và hashtags phù hợp. Không dùng markdown phức tạp.");
        return sb.toString();
    }

    public String buildThreadsUserPrompt(String topic, String tone) {
        return buildThreadsUserPrompt(topic, tone, "Tiếng Việt", "", "");
    }

    public String buildThreadsUserPrompt(String topic, String tone, String language) {
        return buildThreadsUserPrompt(topic, tone, language, "", "");
    }

    public String buildThreadsUserPrompt(String topic, String tone, String language, String goal, String targetAudience) {
        return formatThreadsUserPrompt(topic, tone, language, goal, targetAudience);
    }

    public static String formatThreadsUserPrompt(String topic, String tone, String language, String goal, String targetAudience) {
        return formatThreadsUserPrompt(topic, tone, language, goal, targetAudience, "");
    }

    public static String formatThreadsUserPrompt(String topic, String tone, String language, String goal, String targetAudience, String outline) {
        String langLabel = (language != null && !language.trim().isEmpty()) ? language : "Tiếng Việt";
        String goalLabel = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String audienceLabel = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
        StringBuilder sb = new StringBuilder();
        sb.append("Hãy viết một bài đăng Threads (Meta) ngắn gọn, sắc bén bằng ngôn ngữ: ").append(langLabel).append(".\n")
                .append("- Chủ đề trọng tâm: ").append(topic).append("\n")
                .append("- Mục tiêu bài viết: ").append(goalLabel).append("\n")
                .append("- Đối tượng độc giả: ").append(audienceLabel).append("\n")
                .append("- Giọng văn: ").append(tone).append("\n");
        if (outline != null && !outline.trim().isEmpty()) {
            sb.append("- Trọng tâm ý chính từ dàn ý:\n").append(outline.trim()).append("\n");
        }
        sb.append("- Yêu cầu: Dưới 500 ký tự, đi thẳng vào góc nhìn thực tế, chân thật, tự nhiên như chia sẻ cá nhân, đặt câu hỏi thảo luận tự nhiên ở cuối bài. Không dùng bullet points cứng nhắc.");
        return sb.toString();
    }

    public String buildLinkedInUserPrompt(String topic, String tone) {
        return buildThreadsUserPrompt(topic, tone);
    }

    /**
     * Tổng hợp Brief chiến lược thực tế cho Orchestrator dựa trên đầu vào và quy chuẩn từng kênh.
     */
    public static String synthesizeStrategicBrief(String topic, String goal, String targetAudience,
                                                  String tone, String language,
                                                  boolean targetFb, boolean targetThreads, boolean targetLi) {
        String cleanTopic = (topic != null && !topic.trim().isEmpty()) ? topic.trim() : "Chủ đề công nghệ";
        String cleanGoal = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String cleanAudience = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
        String cleanTone = (tone != null && !tone.trim().isEmpty()) ? tone.trim() : "Chuyên gia";
        String cleanLang = (language != null && !language.trim().isEmpty()) ? language.trim() : "Tiếng Việt";

        StringBuilder channels = new StringBuilder();
        if (targetFb) channels.append("Facebook Page (Hook + 3 luận điểm + CTA, ảnh 16:9)");
        if (targetThreads) {
            if (channels.length() > 0) channels.append(" | ");
            channels.append("Threads (≤ 500 ký tự, insight sắc bén, ảnh 1:1)");
        }
        if (targetLi) {
            if (channels.length() > 0) channels.append(" | ");
            channels.append("LinkedIn (compat)");
        }
        if (channels.length() == 0) {
            channels.append("Không có kênh đích");
        }

        return "Brief chiến lược:\n" +
                "- Chủ đề: " + cleanTopic + "\n" +
                "- Mục tiêu: " + cleanGoal + " | Độc giả: " + cleanAudience + "\n" +
                "- Giọng văn: " + cleanTone + " | Ngôn ngữ: " + cleanLang + "\n" +
                "- Ràng buộc kênh: " + channels;
    }

    /**
     * Xây dựng khung dàn ý động bám sát mục tiêu, độc giả và kênh đích (thay cho text cứng).
     */
    static boolean isEnglishLanguage(String language) {
        return language != null && language.toLowerCase(Locale.ROOT).contains("english");
    }

    static boolean isHumorousTone(String tone) {
        if (tone == null) return false;
        String lower = tone.toLowerCase(Locale.ROOT);
        return lower.contains("hài hước") || lower.contains("humorous") || lower.contains("funny");
    }

    static boolean isFriendlyTone(String tone) {
        if (tone == null) return false;
        String lower = tone.toLowerCase(Locale.ROOT);
        return lower.contains("thân thiện") || lower.contains("friendly");
    }

    public static String buildStructuredOutline(String topic, String goal, String targetAudience,
                                                String tone, String language,
                                                boolean targetFb, boolean targetThreads) {
        String cleanTopic = (topic != null && !topic.trim().isEmpty()) ? topic.trim() : "Chủ đề trọng tâm";
        String cleanGoal = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String cleanAudience = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Độc giả mục tiêu";
        boolean isEn = isEnglishLanguage(language);

        String ctaFocus;
        String lowerGoal = cleanGoal.toLowerCase(Locale.ROOT);
        if (lowerGoal.contains("bán hàng") || lowerGoal.contains("sales") || lowerGoal.contains("cta")) {
            ctaFocus = isEn
                    ? "Value proof + clear action trigger for " + cleanAudience
                    : "Chứng minh giá trị thực tế + lời kêu gọi hành động rõ ràng cho " + cleanAudience;
        } else if (lowerGoal.contains("kiến thức") || lowerGoal.contains("knowledge")) {
            ctaFocus = isEn
                    ? "Step-by-step actionable takeaways + save/bookmark prompt"
                    : "Checklist/bài học rút ra từng bước dễ áp dụng + gợi ý lưu bài";
        } else {
            ctaFocus = isEn
                    ? "Open-ended debate question tailored to " + cleanAudience
                    : "Câu hỏi mở kích thích bình luận đúng tâm lý " + cleanAudience;
        }

        StringBuilder sb = new StringBuilder();
        if (isEn) {
            sb.append("1. Hook: Address a real pain point of ").append(cleanAudience).append(" on \"").append(cleanTopic).append("\"\n");
            sb.append("2. Core Angle (").append(tone).append("): Key insights aligned with goal \"").append(cleanGoal).append("\"\n");
            if (targetFb) {
                sb.append("3. Facebook Structure: Storytelling + 3 concise takeaways + hashtags\n");
            }
            if (targetThreads) {
                sb.append(targetFb ? "4. " : "3. ").append("Threads Structure: Sharp 1-idea take under 500 chars + natural question\n");
            }
            sb.append((targetFb && targetThreads ? "5. " : "4. ")).append("CTA: ").append(ctaFocus);
        } else {
            sb.append("1. Hook mở đầu: Đánh trúng vấn đề thực tế của ").append(cleanAudience).append(" về \"").append(cleanTopic).append("\"\n");
            sb.append("2. Luận điểm cốt lõi (").append(tone).append("): Triển khai theo mục tiêu \"").append(cleanGoal).append("\"\n");
            if (targetFb) {
                sb.append("3. Nhánh Facebook: Mở rộng 3 luận điểm thực tiễn + hashtags liên quan\n");
            }
            if (targetThreads) {
                sb.append(targetFb ? "4. " : "3. ").append("Nhánh Threads: Cô đọng 1 góc nhìn sắc bén <= 500 ký tự\n");
            }
            sb.append((targetFb && targetThreads ? "5. " : "4. ")).append("CTA & Thảo luận: ").append(ctaFocus);
        }
        return sb.toString();
    }

    /**
     * Rà soát quy tắc từng kênh trước khi đóng gói Post (F2 Packaging & Rule Check):
     * - Threads: bắt buộc <= 500 ký tự (code points), tự động rút gọn ở ranh giới an toàn nếu vượt.
     * - Facebook: bắt buộc <= 63,206 ký tự, chuẩn hóa khoảng trắng.
     * - Chạy PostReviewPolicy.checkPostSafety để ghi nhận cảnh báo an toàn vào Audit Report.
     */
    public static PackagingResult enforceChannelPackagingRules(String fbContent, String threadsContent, String liContent,
                                                               boolean targetFb, boolean targetThreads, boolean targetLi) {
        String safeFb = targetFb && fbContent != null ? fbContent.trim() : "";
        String safeThreads = targetThreads && threadsContent != null ? threadsContent.trim() : "";
        String safeLi = targetLi && liContent != null ? liContent.trim() : "";

        boolean trimmedThreads = false;
        if (targetFb && PostReviewPolicy.countCharacters(safeFb) > PostReviewPolicy.FACEBOOK_CHAR_LIMIT) {
            safeFb = PostReviewPolicy.trimToCodePointLimit(safeFb, PostReviewPolicy.FACEBOOK_CHAR_LIMIT);
        }
        if (targetThreads && PostReviewPolicy.countCharacters(safeThreads) > PostReviewPolicy.THREADS_CHAR_LIMIT) {
            safeThreads = trimToThreadsLimit(safeThreads);
            trimmedThreads = true;
        }
        if (targetLi && PostReviewPolicy.countCharacters(safeLi) > PostReviewPolicy.THREADS_CHAR_LIMIT) {
            safeLi = trimToThreadsLimit(safeLi);
        }

        boolean hasSafetyWarning = false;
        StringBuilder audit = new StringBuilder();
        if (targetFb) {
            int fbLen = PostReviewPolicy.countCharacters(safeFb);
            PostReviewPolicy.SafetyCheckResult fbSafety = PostReviewPolicy.checkPostSafety(safeFb);
            hasSafetyWarning |= fbSafety.hasWarning;
            audit.append("Facebook: ").append(fbLen).append("/").append(PostReviewPolicy.FACEBOOK_CHAR_LIMIT)
                    .append(" ký tự (").append(fbSafety.hasWarning ? "Cảnh báo: " + fbSafety.severity : "An toàn").append(")\n");
        }
        if (targetThreads) {
            int thLen = PostReviewPolicy.countCharacters(safeThreads);
            PostReviewPolicy.SafetyCheckResult thSafety = PostReviewPolicy.checkPostSafety(safeThreads);
            hasSafetyWarning |= thSafety.hasWarning;
            audit.append("Threads: ").append(thLen).append("/").append(PostReviewPolicy.THREADS_CHAR_LIMIT)
                    .append(" ký tự").append(trimmedThreads ? " [Đã tự rút gọn <= 500]" : "")
                    .append(" (").append(thSafety.hasWarning ? "Cảnh báo: " + thSafety.severity : "An toàn").append(")\n");
        }
        if (targetLi) {
            int liLen = PostReviewPolicy.countCharacters(safeLi);
            audit.append("LinkedIn (compat): ").append(liLen).append(" ký tự\n");
        }
        audit.append("Trạng thái đóng gói: DRAFT (userApproved = false)");

        return new PackagingResult(safeFb, safeThreads, safeLi, audit.toString().trim(), trimmedThreads, hasSafetyWarning);
    }

    public static String trimToThreadsLimit(String text) {
        if (text == null) return "";
        String trimmed = text.trim();
        if (PostReviewPolicy.countCharacters(trimmed) <= PostReviewPolicy.THREADS_CHAR_LIMIT) {
            return trimmed;
        }
        String candidate = PostReviewPolicy.trimToCodePointLimit(trimmed, PostReviewPolicy.THREADS_CHAR_LIMIT - 1);
        int lastSentence = Math.max(candidate.lastIndexOf('.'), Math.max(candidate.lastIndexOf('?'), candidate.lastIndexOf('!')));
        int lastNewline = candidate.lastIndexOf('\n');
        int lastSpace = candidate.lastIndexOf(' ');
        int cut = -1;
        if (lastSentence > candidate.length() / 2) {
            cut = lastSentence + 1;
        } else if (lastNewline > candidate.length() / 2) {
            cut = lastNewline;
        } else if (lastSpace > candidate.length() / 2) {
            cut = lastSpace;
        }
        String finalText = cut > 0 ? candidate.substring(0, cut).trim() : candidate.trim();
        if (cut <= 0 || lastSentence <= candidate.length() / 2) {
            if (!finalText.endsWith("…") && !finalText.endsWith("...") && PostReviewPolicy.countCharacters(finalText) < PostReviewPolicy.THREADS_CHAR_LIMIT) {
                finalText = finalText + "…";
            }
        }
        return PostReviewPolicy.countCharacters(finalText) <= PostReviewPolicy.THREADS_CHAR_LIMIT
                ? finalText
                : PostReviewPolicy.trimToCodePointLimit(finalText, PostReviewPolicy.THREADS_CHAR_LIMIT);
    }

    private static double estimateCostUsd(String provider,String model,int input,int output,int total) {
        com.tuankiet.myapplication.model.LlmUsageEvent event=new com.tuankiet.myapplication.model.LlmUsageEvent(provider,model);
        if(input>0||output>0){event.inputTokens=(long)Math.max(0,input);event.outputTokens=(long)Math.max(0,output);}
        if(total>0)event.totalTokens=(long)total;
        java.math.BigDecimal price=com.tuankiet.myapplication.util.LlmPricing.estimate(event);
        return price==null?-1:price.doubleValue();
    }

    /** Compatibility helper for existing Gemini callers; unknown/provider-ambiguous prices remain unavailable. */
    public static double estimateCostUsd(String model,int input,int output,int total) {
        if(input<=0&&output<=0&&total<=0)return 0;
        String provider=model!=null&&(model.startsWith("gemini-")||model.startsWith("gemma-"))?LLMConfig.PROVIDER_GEMINI:"";
        return estimateCostUsd(provider,model,input,output,total);
    }

    public void generatePost(String topic, String tone, boolean targetFb, boolean targetLi, AgentCallback callback) {
        generatePost(topic, tone, "Tiếng Việt", "", "", targetFb, false, targetLi, callback);
    }

    public void generatePost(String topic, String tone, String language, boolean targetFb, boolean targetThreads, boolean targetLi, AgentCallback callback) {
        generatePost(topic, tone, language, "", "", targetFb, targetThreads, targetLi, callback);
    }

    public void generatePost(String topic, String tone, String language, String goal, String targetAudience, boolean targetFb, boolean targetThreads, boolean targetLi, AgentCallback callback) {
        if (callback == null) return;
        isCancelled = false;
        cancelled.set(false);
        final long runId = pipelineRunCounter.incrementAndGet();

        Future<?> outerFuture = executorService.submit(() -> {
            try {
                SecurePreferenceManager prefManager = context != null ? SecurePreferenceManager.getInstance(context) : null;
                LLMConfig config = overrideConfig != null
                        ? overrideConfig
                        : (prefManager != null ? prefManager.getConfig() : new LLMConfig());
                boolean useRealApi = !config.isDemoMode() && config.getApiKey() != null && !config.getApiKey().trim().isEmpty();
                if (useRealApi && customChannelRunner == null) {
                    try {
                        enforceBudgetBeforeLlmCall(config);
                    } catch (LlmBudgetManager.ExceededException budgetEx) {
                        String msg = budgetBlockedDisplayMessage();
                        dispatchMain(() -> {
                            if (!isRunAborted(runId)) callback.onError(msg);
                        });
                        return;
                    }
                }
                String configuredModel = useRealApi && config.getPostGenerationModel() != null && !config.getPostGenerationModel().trim().isEmpty()
                        ? config.getPostGenerationModel()
                        : "demo-mock-engine";

                String briefGoal = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
                String briefAudience = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";

                // Step 1: Orchestrator Synthesizes Strategic Brief (real synthesis, zero Thread.sleep)
                long step1Start = System.currentTimeMillis();
                notifyStep(callback, 1, 6, "Orchestrator đang lập brief chiến lược...", "Master Orchestrator");
                if (isRunAborted(runId)) return;

                String brief = synthesizeStrategicBrief(topic, briefGoal, briefAudience, tone, language, targetFb, targetThreads, targetLi);
                logStepWithDuration(
                        "Orchestrator Synthesis",
                        "Master Orchestrator",
                        "Topic: " + topic + ", Goal: " + briefGoal + ", Audience: " + briefAudience + ", Tone: " + tone + ", Lang: " + language,
                        brief,
                        0,
                        0.0,
                        Math.max(1L, System.currentTimeMillis() - step1Start),
                        configuredModel
                );

                // Step 2: Outline Architect Builds Dynamic Structure (LLM if real API, structured generator otherwise; zero sleep)
                long step2Start = System.currentTimeMillis();
                notifyStep(callback, 2, 6, "Outline Architect đang xây dựng khung dàn ý đa kênh...", "Outline Architect");
                if (isRunAborted(runId)) return;

                final java.util.concurrent.atomic.AtomicReference<String> englishImageQuery = new java.util.concurrent.atomic.AtomicReference<>("");
                final SocialPlatform visualPlatform = targetFb ? SocialPlatform.FACEBOOK
                        : targetThreads ? SocialPlatform.THREADS : SocialPlatform.LINKEDIN;
                // A real Future supports interruption when generation is cancelled.
                Future<PostIllustrationGenerator.GeneratedIllustration> visualFuture = subAgentExecutor.submit(() -> {
                    if (isRunAborted(runId)) throw new CancellationException();
                    if (customVisualRunner != null)
                        return runVisualGeneration(topic, "", visualPlatform, null, 0, configuredModel);
                    return generateIllustrationSync(topic, "", visualPlatform, "", 0,
                            java.util.Collections.emptyList(), () -> {
                                String cached = englishImageQuery.get();
                                return cached.isEmpty() ? translateImageQuery(topic) : cached;
                            });
                });
                activeFutures.add(visualFuture);
                String outline = buildStructuredOutline(topic, briefGoal, briefAudience, tone, language, targetFb, targetThreads);
                int outlineTokens = 0;
                double outlineCost = 0.0;
                String outlineModel = configuredModel;
                if (useRealApi && customChannelRunner == null) {
                    String outlinePrompt = config.getImagePromptModel().equals(config.getPostGenerationModel())
                            ? formatOutlineUserPrompt(brief, topic)
                            : "Hãy lập khung dàn ý ngắn gọn (4-5 gạch đầu dòng) cho bài viết:\n" + brief;
                    try {
                        LlmResponse outlineResp = callLlmApiWithMeta(config, outlinePrompt, SYSTEM_PROMPT_ORCHESTRATOR, config.getPostGenerationModel(), LlmTask.POST);
                        if (outlineResp != null && outlineResp.text != null && !outlineResp.text.trim().isEmpty()) {
                            outline = outlineResp.text.trim();
                            englishImageQuery.set(com.tuankiet.myapplication.util.ImageSearchKeywords.fromOutline(outline, topic));
                            outline = com.tuankiet.myapplication.util.ImageSearchKeywords.stripMarker(outline);
                            outlineTokens = outlineResp.totalTokens;
                            outlineModel = !outlineResp.modelUsed.isEmpty() ? outlineResp.modelUsed : configuredModel;
                            String outlineProvider = !outlineResp.providerUsed.isEmpty() ? outlineResp.providerUsed : config.getProvider();
                            outlineCost = estimateCostUsd(outlineProvider, outlineModel, outlineResp.inputTokens, outlineResp.outputTokens, outlineTokens);
                        }
                    } catch (LlmBudgetManager.ExceededException budgetEx) {
                        throw budgetEx;
                    } catch (Exception ignored) {
                        // Fallback gracefully to structured local outline
                    }
                }
                if (isRunAborted(runId)) return;
                logStepWithDuration(
                        "Outline Architect",
                        "Outline Specialist",
                        "Dàn ý cho: " + topic + " (" + briefGoal + " • " + briefAudience + ")",
                        truncateForLog(outline),
                        outlineTokens,
                        outlineCost,
                        Math.max(1L, System.currentTimeMillis() - step2Start),
                        outlineModel
                );

                // Step 3 & 4: Parallel Multi-Agent Execution (Facebook || Threads || compat LinkedIn)
                notifyStep(callback, 3, 6, "Facebook & Threads Sub-agents đang viết song song (SSE Stream)...", "Multi-Agent Parallel");
                if (isRunAborted(runId)) return;

                final String finalOutline = outline;
                CompletableFuture<ChannelGenerationResult> fbFuture = null;
                CompletableFuture<ChannelGenerationResult> threadsFuture = null;
                CompletableFuture<ChannelGenerationResult> liFuture = null;
                java.util.List<CompletableFuture<ChannelGenerationResult>> activeChannelFutures = new java.util.ArrayList<>();

                if (targetFb) {
                    ChannelTaskInput fbInput = new ChannelTaskInput(
                            topic, tone, language, briefGoal, briefAudience, finalOutline,
                            SocialPlatform.FACEBOOK, config, useRealApi,
                            text -> dispatchMain(() -> {
                                if (!isRunAborted(runId)) callback.onStreamFacebookChunk(text);
                            })
                    );
                    fbFuture = CompletableFuture.supplyAsync(() -> runChannelSafely(fbInput, runId), subAgentExecutor);
                    activeFutures.add(fbFuture);
                    activeChannelFutures.add(fbFuture);
                }

                if (targetThreads) {
                    ChannelTaskInput threadsInput = new ChannelTaskInput(
                            topic, tone, language, briefGoal, briefAudience, finalOutline,
                            SocialPlatform.THREADS, config, useRealApi,
                            text -> dispatchMain(() -> {
                                if (!isRunAborted(runId)) callback.onStreamThreadsChunk(text);
                            })
                    );
                    threadsFuture = CompletableFuture.supplyAsync(() -> runChannelSafely(threadsInput, runId), subAgentExecutor);
                    activeFutures.add(threadsFuture);
                    activeChannelFutures.add(threadsFuture);
                }

                if (targetLi) {
                    ChannelTaskInput liInput = new ChannelTaskInput(
                            topic, tone, language, briefGoal, briefAudience, finalOutline,
                            SocialPlatform.LINKEDIN, config, useRealApi,
                            text -> dispatchMain(() -> {
                                if (!isRunAborted(runId)) callback.onStreamLinkedInChunk(text);
                            })
                    );
                    liFuture = CompletableFuture.supplyAsync(() -> runChannelSafely(liInput, runId), subAgentExecutor);
                    activeFutures.add(liFuture);
                    activeChannelFutures.add(liFuture);
                }

                if (!activeChannelFutures.isEmpty()) {
                    try {
                        CompletableFuture.allOf(activeChannelFutures.toArray(new CompletableFuture[0])).join();
                    } finally {
                        activeFutures.removeAll(activeChannelFutures);
                    }
                }
                if (isRunAborted(runId)) return;

                notifyStep(callback, 4, 6, "Sub-agents đã hoàn thành bản nháp đa kênh...", "Threads & Facebook Agents");

                ChannelGenerationResult fbRes = fbFuture != null ? fbFuture.get() : null;
                ChannelGenerationResult threadsRes = threadsFuture != null ? threadsFuture.get() : null;
                ChannelGenerationResult liRes = liFuture != null ? liFuture.get() : null;

                String fbFull = fbRes != null ? fbRes.content : "";
                String threadsFull = threadsRes != null ? threadsRes.content : "";
                String liFull = liRes != null ? liRes.content : "";

                // Log channel results cleanly with actual durationMs, tokens, cost & model
                logChannelResult(fbRes, "Facebook Sub-agent", "Facebook Specialist");
                logChannelResult(threadsRes, "Threads Sub-agent", "Threads Specialist");
                logChannelResult(liRes, "LinkedIn Sub-agent", "LinkedIn Strategist");

                if (isRunAborted(runId)) return;

                // Step 5: Visual Agent (Channel-specific size/style + offline template fallback)
                notifyStep(callback, 5, 6, "Đang tìm tối đa 3 ảnh minh họa trên web...", "Visual Agent");
                if (isRunAborted(runId)) return;

                PostIllustrationGenerator.GeneratedIllustration illustration;
                try {
                    illustration = visualFuture.get();
                } finally {
                    activeFutures.remove(visualFuture);
                }
                if (isRunAborted(runId)) return;

                // Step 6: Packaging & Self-Review Engine (real channel rules + safety pre-check, zero sleep)
                long step6Start = System.currentTimeMillis();
                notifyStep(callback, 6, 6, "Packaging Engine đang rà soát quy tắc kênh & đóng gói...", "Packaging Engine");
                if (isRunAborted(runId)) return;

                PackagingResult packaged = enforceChannelPackagingRules(
                        fbFull, threadsFull, liFull, targetFb, targetThreads, targetLi
                );
                logStepWithDuration(
                        "Packaging & Rule Check",
                        "Packaging Engine",
                        "Kiểm tra giới hạn ký tự & an toàn trước khi đóng gói DRAFT",
                        packaged.auditReport,
                        0,
                        0.0,
                        Math.max(1L, System.currentTimeMillis() - step6Start),
                        configuredModel
                );

                // CHỐT CHẶN AN TOÀN (F4): Agent LUÔN đóng gói ở trạng thái DRAFT & userApproved = false
                Post post = new Post();
                post.setTopic(topic);
                post.setTone(tone);
                post.setLanguage(language);
                post.setGoal(briefGoal);
                post.setTargetAudience(briefAudience);
                post.setContentFacebook(packaged.facebookContent);
                post.setContentThreads(packaged.threadsContent);
                post.setContentLinkedIn(packaged.linkedinContent);
                post.setTargetFacebook(targetFb);
                post.setTargetThreads(targetThreads);
                post.setTargetLinkedIn(targetLi);
                post.setStatus(Post.STATUS_DRAFT);
                post.setUserApproved(false);
                if (illustration != null) {
                    post.setImageUrl(illustration.imageUri);
                    post.setImagePrompt(illustration.imagePrompt);
                    post.setImageOptions(illustration.imageOptions);
                    post.setImageVariantIndex(illustration.variantIndex);
                }
                post.setCreatedAt(System.currentTimeMillis());

                if (!isRunAborted(runId)) {
                    dispatchMain(() -> callback.onCompleted(post));
                }

            } catch (InterruptedException | CancellationException e) {
                if (!isRunAborted(runId)) {
                    dispatchMain(() -> callback.onError(localizedError("Quá trình sinh bài viết đã bị hủy.")));
                }
            } catch (Exception e) {
                if (isBudgetExceededThrowable(e)) {
                    String msg = budgetBlockedDisplayMessage();
                    dispatchMain(() -> {
                        if (!isRunAborted(runId)) callback.onError(msg);
                    });
                    return;
                }
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (cause instanceof CancellationException || cause instanceof InterruptedException || isRunAborted(runId)) {
                    return;
                }
                dispatchMain(() -> callback.onError(localizedError("Lỗi AI Pipeline: " + cause.getMessage())));
            } finally {
                pruneCompletedFutures();
            }
        });
        activeFutures.add(outerFuture);
        pruneCompletedFutures();
    }

    private void pruneCompletedFutures() {
        synchronized (activeFutures) {
            activeFutures.removeIf(Future::isDone);
        }
    }

    private boolean isTaskAborted(long taskCancelEpoch) {
        return isCancelled || cancelled.get() || cancelEpoch.get() != taskCancelEpoch;
    }

    private void dispatchMainForTask(long taskCancelEpoch, Runnable action) {
        if (action == null || isTaskAborted(taskCancelEpoch)) return;
        dispatchMain(() -> {
            if (!isTaskAborted(taskCancelEpoch)) {
                action.run();
            }
        });
    }

    private boolean isRunAborted(long runId) {
        return isCancelled || cancelled.get() || pipelineRunCounter.get() != runId;
    }

    private ChannelGenerationResult runChannelSafely(ChannelTaskInput input, long runId) {
        long startMs = System.currentTimeMillis();
        if (isRunAborted(runId)) {
            throw new CancellationException("Pipeline cancelled");
        }
        try {
            if (customChannelRunner != null) {
                return customChannelRunner.generate(input);
            }
            return executeChannelGeneration(input, runId);
        } catch (LlmBudgetManager.ExceededException budgetEx) {
            throw new BudgetExceededRuntimeException(budgetEx);
        } catch (CancellationException | InterruptedException ex) {
            throw new CancellationException("Channel cancelled");
        } catch (Exception ex) {
            long duration = Math.max(1L, System.currentTimeMillis() - startMs);
            if (context != null) {
                String label = input.platform.getShortName();
                dispatchMain(() -> Toast.makeText(context, "Lỗi API " + label + ": " + ex.getMessage(), Toast.LENGTH_LONG).show());
            }
            String fallback = generateFallbackDraftForPlatform(input.platform, input.topic, input.tone, input.language);
            try {
                streamLocalDraft(fallback, input.streamSink, runId);
            } catch (InterruptedException ignored) {
                throw new CancellationException("Cancelled during fallback stream");
            }
            String prompt = buildPromptForPlatform(input);
            return new ChannelGenerationResult(
                    input.platform,
                    fallback,
                    prompt,
                    0,
                    0,
                    0,
                    0.0,
                    input.useRealApi ? input.config.getPostGenerationModel() : "demo-mock-engine",
                    duration,
                    true,
                    ex.getMessage()
            );
        }
    }

    private ChannelGenerationResult executeChannelGeneration(ChannelTaskInput input, long runId) throws Exception {
        long startMs = System.currentTimeMillis();
        String prompt = buildPromptForPlatform(input);
        String systemPrompt = input.platform == SocialPlatform.FACEBOOK
                ? SYSTEM_PROMPT_FACEBOOK_AGENT
                : SYSTEM_PROMPT_THREADS_AGENT;

        if (input.useRealApi) {
            LlmResponse response = callLlmApiStreaming(
                    input.config,
                    prompt,
                    systemPrompt,
                    input.config.getPostGenerationModel(),
                    LlmTask.POST,
                    accumulated -> {
                        if (!isRunAborted(runId) && input.streamSink != null) {
                            input.streamSink.onAccumulatedText(accumulated);
                        }
                    },
                    runId
            );
            long duration = Math.max(1L, System.currentTimeMillis() - startMs);
            String modelUsed = !response.modelUsed.isEmpty() ? response.modelUsed : input.config.getPostGenerationModel();
            String providerUsed = !response.providerUsed.isEmpty() ? response.providerUsed : input.config.getProvider();
            double cost = estimateCostUsd(providerUsed, modelUsed, response.inputTokens, response.outputTokens, response.totalTokens);
            return new ChannelGenerationResult(
                    input.platform,
                    response.text,
                    prompt,
                    response.inputTokens,
                    response.outputTokens,
                    response.totalTokens,
                    cost,
                    modelUsed,
                    duration,
                    false,
                    null
            );
        }

        String draft = generateFallbackDraftForPlatform(input.platform, input.topic, input.tone, input.language);
        streamLocalDraft(draft, input.streamSink, runId);
        long duration = Math.max(1L, System.currentTimeMillis() - startMs);
        return new ChannelGenerationResult(
                input.platform,
                draft,
                prompt,
                0,
                0,
                0,
                0.0,
                "demo-mock-engine",
                duration,
                false,
                null
        );
    }

    private String buildPromptForPlatform(ChannelTaskInput input) {
        if (input.platform == SocialPlatform.FACEBOOK) {
            return formatFacebookUserPrompt(input.topic, input.tone, input.language, input.goal, input.targetAudience, input.outline);
        }
        return formatThreadsUserPrompt(input.topic, input.tone, input.language, input.goal, input.targetAudience, input.outline);
    }

    private String generateFallbackDraftForPlatform(SocialPlatform platform, String topic, String tone, String language) {
        if (platform == SocialPlatform.FACEBOOK) {
            return generateFacebookDraft(topic, tone, language);
        }
        if (platform == SocialPlatform.THREADS) {
            return generateThreadsDraft(topic, tone, language);
        }
        return generateLinkedInDraft(topic, tone, language);
    }

    private void logChannelResult(ChannelGenerationResult res, String stepName, String agentRole) {
        if (res == null) return;
        if (res.apiFailed) {
            logStepWithDuration(
                    "❌ " + stepName + " (Lỗi API)",
                    agentRole,
                    res.promptUsed,
                    "[LỖI] " + res.errorMessage + "\n(Đã chuyển sang bản nháp dự phòng)",
                    0,
                    0.0,
                    res.durationMs,
                    res.modelUsed
            );
        } else {
            String promptWithTokens = (res.inputTokens > 0 || res.outputTokens > 0)
                    ? "[Token Input: " + res.inputTokens + " | Output: " + res.outputTokens + "]\n\n" + res.promptUsed
                    : res.promptUsed;
            logStepWithDuration(
                    stepName,
                    agentRole,
                    promptWithTokens,
                    truncateForLog(res.content),
                    res.totalTokens,
                    res.costUsd,
                    res.durationMs,
                    res.modelUsed
            );
        }
    }

    private PostIllustrationGenerator.GeneratedIllustration runVisualGeneration(
            String topic, String content, SocialPlatform platform, String previousPrompt, int variantIndex, String fallbackModel) {
        if (customVisualRunner != null) {
            long startMs = System.currentTimeMillis();
            PostIllustrationGenerator.GeneratedIllustration res = customVisualRunner.generate(topic, content, platform, previousPrompt, variantIndex);
            logStepWithDuration(
                    "Visual Agent",
                    "Visual Designer",
                    res != null && res.imagePrompt != null ? res.imagePrompt : "",
                    res != null && res.imageUri != null ? res.imageUri : "generated",
                    0,
                    0.0,
                    Math.max(1L, System.currentTimeMillis() - startMs),
                    fallbackModel
            );
            return res;
        }
        return generateIllustrationSync(topic, content, platform, previousPrompt, variantIndex);
    }

    public void retryChannel(Post currentPost, boolean isFacebook, AgentCallback callback) {
        retryChannel(currentPost, isFacebook ? 0 : 1, callback);
    }

    public void retryChannel(Post currentPost, int platformIndex, AgentCallback callback) {
        if (callback == null) return;
        if (currentPost == null) {
            dispatchMain(() -> callback.onError(localizedError("Không tìm thấy dữ liệu bài viết để chạy lại.")));
            return;
        }
        isCancelled = false;
        cancelled.set(false);
        final long runId = pipelineRunCounter.incrementAndGet();

        Future<?> retryFuture = executorService.submit(() -> {
            try {
                SecurePreferenceManager prefManager = context != null ? SecurePreferenceManager.getInstance(context) : null;
                LLMConfig config = overrideConfig != null
                        ? overrideConfig
                        : (prefManager != null ? prefManager.getConfig() : new LLMConfig());
                boolean useRealApi = !config.isDemoMode() && config.getApiKey() != null && !config.getApiKey().trim().isEmpty();
                if (useRealApi && customChannelRunner == null) {
                    try {
                        enforceBudgetBeforeLlmCall(config);
                    } catch (LlmBudgetManager.ExceededException budgetEx) {
                        String msg = budgetBlockedDisplayMessage();
                        dispatchMain(() -> {
                            if (!isRunAborted(runId)) callback.onError(msg);
                        });
                        return;
                    }
                }
                String configuredModel = useRealApi && config.getPostGenerationModel() != null && !config.getPostGenerationModel().trim().isEmpty()
                        ? config.getPostGenerationModel()
                        : "demo-mock-engine";

                SocialPlatform targetPlatform = platformIndex == 0
                        ? SocialPlatform.FACEBOOK
                        : (platformIndex == 1 ? SocialPlatform.THREADS : SocialPlatform.LINKEDIN);
                String stepTitle = platformIndex == 0
                        ? "Facebook Sub-agent đang viết lại bản mới..."
                        : (platformIndex == 1 ? "Threads Sub-agent đang viết lại bản ngắn mới..." : "LinkedIn Sub-agent đang tái cấu trúc bài viết...");
                String agentName = platformIndex == 0 ? "Facebook Agent" : (platformIndex == 1 ? "Threads Agent" : "LinkedIn Agent");
                int stepIdx = platformIndex == 0 ? 3 : (platformIndex == 1 ? 4 : 4);
                notifyStep(callback, stepIdx, 6, stepTitle, agentName);

                ChannelTaskInput retryInput = new ChannelTaskInput(
                        currentPost.getTopic(),
                        currentPost.getTone(),
                        currentPost.getLanguage(),
                        currentPost.getGoal(),
                        currentPost.getTargetAudience(),
                        "",
                        targetPlatform,
                        config,
                        useRealApi,
                        text -> dispatchMain(() -> {
                            if (isRunAborted(runId)) return;
                            if (targetPlatform == SocialPlatform.FACEBOOK) {
                                callback.onStreamFacebookChunk(text);
                            } else if (targetPlatform == SocialPlatform.THREADS) {
                                callback.onStreamThreadsChunk(text);
                            } else {
                                callback.onStreamLinkedInChunk(text);
                            }
                        })
                );

                ChannelGenerationResult res = runChannelSafely(retryInput, runId);
                if (isRunAborted(runId)) return;

                String enforcedContent = res.content;
                if (targetPlatform == SocialPlatform.THREADS) {
                    enforcedContent = enforceChannelPackagingRules("", res.content, "", false, true, false).threadsContent;
                    currentPost.setContentThreads(enforcedContent);
                } else if (targetPlatform == SocialPlatform.FACEBOOK) {
                    enforcedContent = enforceChannelPackagingRules(res.content, "", "", true, false, false).facebookContent;
                    currentPost.setContentFacebook(enforcedContent);
                } else {
                    enforcedContent = enforceChannelPackagingRules("", "", res.content, false, false, true).linkedinContent;
                    currentPost.setContentLinkedIn(enforcedContent);
                }

                logChannelResult(res, "Retry " + targetPlatform.getShortName() + " Sub-agent", agentName);


                currentPost.setStatus(Post.STATUS_DRAFT);
                currentPost.setUserApproved(false);
                if (!isRunAborted(runId)) {
                    dispatchMain(() -> callback.onCompleted(currentPost));
                }
            } catch (CancellationException e) {
                // Cancelled cleanly
            } catch (Exception e) {
                if (isBudgetExceededThrowable(e)) {
                    String msg = budgetBlockedDisplayMessage();
                    if (!isRunAborted(runId)) {
                        dispatchMain(() -> callback.onError(msg));
                    }
                    return;
                }
                if (!isRunAborted(runId)) {
                    dispatchMain(() -> callback.onError(localizedError("Không thể chạy lại: " + e.getMessage())));
                }
            } finally {
                pruneCompletedFutures();
            }
        });
        activeFutures.add(retryFuture);
        pruneCompletedFutures();
    }

    // --- REWRITE TOOLS ("Ngắn hơn", "Trang trọng hơn", "Đổi Hook mở đầu") ---
    public void rewriteSection(String currentText, String instructionType, RewriteCallback callback) {
        rewriteSection(currentText, null, instructionType, SocialPlatform.FACEBOOK, "Tiếng Việt", callback);
    }

    public void rewriteSection(String fullText,
                               String selectedSection,
                               String instructionType,
                               SocialPlatform platform,
                               String language,
                               RewriteCallback callback) {
        if (callback == null) return;
        String safeFull = fullText != null ? fullText.trim() : "";
        if (safeFull.isEmpty()) {
            mainHandler.post(() -> callback.onError(localizedError("Nội dung đang trống, vui lòng nhập nội dung trước khi yêu cầu AI viết lại!")));
            return;
        }

        final SocialPlatform targetPlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        final String safeSelection = (selectedSection != null && !selectedSection.trim().isEmpty())
                ? selectedSection.trim()
                : null;
        final String actionLabel = PostReviewPolicy.getInstructionDisplayName(instructionType);

        isCancelled = false;
        cancelled.set(false);
        final long taskCancelEpoch = cancelEpoch.get();
        Future<?> rewriteFuture = executorService.submit(() -> {
            long startMs = System.currentTimeMillis();
            try {
                if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                LLMConfig config = overrideConfig != null
                        ? overrideConfig
                        : SecurePreferenceManager.getInstance(context).getConfig();
                boolean isDemo = config.isDemoMode();
                String apiKey = config.getApiKey() != null ? config.getApiKey().trim() : "";

                if (!isDemo) {
                    if (apiKey.isEmpty()) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError(
                                "Missing LLM API key (" + config.getProvider() + ")"
                        )));
                        return;
                    }

                    String systemPrompt = PostReviewPolicy.buildRewriteSystemPrompt(targetPlatform);
                    String userPrompt = PostReviewPolicy.buildRewriteUserPrompt(
                            safeFull, safeSelection, instructionType, targetPlatform, language
                    );

                    LlmResponse response;
                    try {
                        response = callLlmApiWithMeta(config, userPrompt, systemPrompt);
                    } catch (LlmBudgetManager.ExceededException budgetEx) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(budgetBlockedDisplayMessage()));
                        return;
                    }
                    if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                    String rewritten = PostReviewPolicy.sanitizeLlmRewriteOutput(
                            response.text, targetPlatform, instructionType
                    );
                    if (rewritten.isEmpty()) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError("LLM returned empty content")));
                        return;
                    }

                    int tokens = Math.max(0, response.totalTokens);
                    String usedModel = !response.modelUsed.isEmpty() ? response.modelUsed : config.getPostGenerationModel();
                    String usedProvider = !response.providerUsed.isEmpty() ? response.providerUsed : config.getProvider();
                    double cost = estimateCostUsd(usedProvider, usedModel, response.inputTokens, response.outputTokens, tokens);
                    long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                    logStepWithDuration(
                            "AI Rewrite: " + actionLabel,
                            "Copy Editor Agent (" + usedProvider + ")",
                            userPrompt,
                            rewritten.substring(0, Math.min(120, rewritten.length())),
                            tokens,
                            cost,
                            durationMs,
                            usedModel
                    );

                    final String finalOutput = rewritten;
                    final String provider = usedProvider;
                    dispatchMainForTask(taskCancelEpoch, () -> callback.onSuccessWithMeta(finalOutput, true, provider));
                    return;
                }

                // Demo Mode: deterministic smart rewrite (respects Threads <= 500 chars)
                if (demoStreamDelayMs > 0L) {
                    Thread.sleep(450);
                }
                if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                String targetInput = (safeSelection != null && !PostReviewPolicy.REWRITE_HOOK.equalsIgnoreCase(instructionType))
                        ? safeSelection
                        : safeFull;
                String demoResult = PostReviewPolicy.rewriteLocallyForDemo(
                        targetInput, instructionType, targetPlatform, language
                );
                long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                logStepWithDuration(
                        "AI Rewrite (Demo): " + actionLabel,
                        "Demo Copy Editor",
                        "[" + targetPlatform.getShortName() + "] " + actionLabel,
                        demoResult.substring(0, Math.min(120, demoResult.length())),
                        0,
                        0.0,
                        durationMs,
                        "demo-mock-engine"
                );

                final String finalDemo = demoResult;
                dispatchMainForTask(taskCancelEpoch, () -> callback.onSuccessWithMeta(finalDemo, false, "Demo"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError(
                        "AI rewrite failed (" + actionLabel + "): " + e.getMessage()
                )));
            }
        });
        synchronized (activeFutures) {
            activeFutures.add(rewriteFuture);
        }
    }

    /**
     * Generates 3 distinct Hook options (Shocking, Question, Data-driven) for F4 Preview (#49).
     */
    public void generateHookOptions(String fullText,
                                    String topic,
                                    SocialPlatform platform,
                                    String language,
                                    HookOptionsCallback callback) {
        if (callback == null) return;
        final String safeFull = fullText != null ? fullText.trim() : "";
        if (safeFull.isEmpty()) {
            dispatchMain(() -> callback.onError(localizedError("Empty content for hook generation")));
            return;
        }

        final SocialPlatform targetPlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        isCancelled = false;
        cancelled.set(false);
        final long taskCancelEpoch = cancelEpoch.get();
        Future<?> hookFuture = executorService.submit(() -> {
            long startMs = System.currentTimeMillis();
            try {
                if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                LLMConfig config = overrideConfig != null
                        ? overrideConfig
                        : SecurePreferenceManager.getInstance(context).getConfig();
                boolean isDemo = config.isDemoMode();
                String apiKey = config.getApiKey() != null ? config.getApiKey().trim() : "";

                if (!isDemo) {
                    if (apiKey.isEmpty()) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError(
                                "Missing LLM API key (" + config.getProvider() + ")"
                        )));
                        return;
                    }

                    String systemPrompt = PostReviewPolicy.buildHookOptionsSystemPrompt(targetPlatform);
                    String userPrompt = PostReviewPolicy.buildHookOptionsUserPrompt(
                            topic, safeFull, targetPlatform, language
                    );

                    LlmResponse response;
                    try {
                        response = callLlmApiWithMeta(config, userPrompt, systemPrompt);
                    } catch (LlmBudgetManager.ExceededException budgetEx) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(budgetBlockedDisplayMessage()));
                        return;
                    }
                    if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                    java.util.List<PostReviewPolicy.HookOption> parsedOptions =
                            PostReviewPolicy.parseHookOptionsOutput(response.text, topic, safeFull, targetPlatform, language);
                    if (parsedOptions == null || parsedOptions.isEmpty()) {
                        dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError("Empty hook options returned by LLM")));
                        return;
                    }

                    int tokens = Math.max(0, response.totalTokens);
                    String usedModel = !response.modelUsed.isEmpty() ? response.modelUsed : config.getPostGenerationModel();
                    String usedProvider = !response.providerUsed.isEmpty() ? response.providerUsed : config.getProvider();
                    double cost = estimateCostUsd(usedProvider, usedModel, response.inputTokens, response.outputTokens, tokens);
                    long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                    String firstHook = parsedOptions.get(0) != null && parsedOptions.get(0).hookText != null
                            ? parsedOptions.get(0).hookText : "";
                    logStepWithDuration(
                            "AI Hook Generator (3 Styles)",
                            "Hook Specialist (" + usedProvider + ")",
                            userPrompt,
                            firstHook,
                            tokens,
                            cost,
                            durationMs,
                            usedModel
                    );

                    final String provider = usedProvider;
                    dispatchMainForTask(taskCancelEpoch, () -> callback.onSuccess(parsedOptions, true, provider));
                    return;
                }

                if (demoStreamDelayMs > 0L) {
                    Thread.sleep(380);
                }
                if (isTaskAborted(taskCancelEpoch) || Thread.currentThread().isInterrupted()) return;
                java.util.List<PostReviewPolicy.HookOption> demoOptions =
                        PostReviewPolicy.generateDemoHookOptions(topic, safeFull, targetPlatform, language);
                if (demoOptions == null || demoOptions.isEmpty()) {
                    dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError("Empty demo hook options")));
                    return;
                }
                long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                String firstDemoHook = demoOptions.get(0) != null && demoOptions.get(0).hookText != null
                        ? demoOptions.get(0).hookText : "";
                logStepWithDuration(
                        "AI Hook Generator (Demo 3 Styles)",
                        "Demo Hook Specialist",
                        "[" + targetPlatform.getShortName() + "] 3 Hook Options",
                        firstDemoHook,
                        0,
                        0.0,
                        durationMs,
                        "demo-mock-engine"
                );
                dispatchMainForTask(taskCancelEpoch, () -> callback.onSuccess(demoOptions, false, "Demo"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                dispatchMainForTask(taskCancelEpoch, () -> callback.onError(localizedError("Hook generation failed: " + e.getMessage())));
            }
        });
        synchronized (activeFutures) {
            activeFutures.add(hookFuture);
        }
    }

    // --- VISUAL AGENT: REGENERATE ILLUSTRATION FOR PREVIEW SCREEN (F4 / F2) ---
    public void regeneratePostImage(String topic,
                                    String postContent,
                                    SocialPlatform platform,
                                    String previousPrompt,
                                    int nextVariantIndex,
                                    ImageGenerationCallback callback) {
        regeneratePostImage(topic, postContent, platform, previousPrompt, nextVariantIndex,
                java.util.Collections.emptyList(), callback);
    }

    public void regeneratePostImage(String topic, String postContent, SocialPlatform platform,
            String previousPrompt, int nextVariantIndex,
            java.util.List<com.tuankiet.myapplication.model.WebImageOption> previousImages,
            ImageGenerationCallback callback) {
        if (callback == null) return;
        Future<?> imageFuture = executorService.submit(() -> {
            try {
                PostIllustrationGenerator.GeneratedIllustration result = generateIllustrationSync(
                        topic, postContent, platform, previousPrompt, nextVariantIndex, previousImages
                );
                mainHandler.post(() -> callback.onSuccess(result));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError(localizedError("Không thể sinh lại ảnh minh họa: " + e.getMessage())));
            }
        });
        activeFutures.removeIf(Future::isDone);
        activeFutures.add(imageFuture);
    }

    private PostIllustrationGenerator.GeneratedIllustration generateIllustrationSync(String topic,
                                                                                     String postContent,
                                                                                     SocialPlatform platform,
                                                                                     String previousPrompt,
                                                                                     int variantIndex) {
        return generateIllustrationSync(topic, postContent, platform, previousPrompt, variantIndex,
                java.util.Collections.emptyList());
    }

    private PostIllustrationGenerator.GeneratedIllustration generateIllustrationSync(String topic,
            String postContent, SocialPlatform platform, String previousQuery, int variantIndex,
            java.util.List<com.tuankiet.myapplication.model.WebImageOption> previousImages) {
        return generateIllustrationSync(topic, postContent, platform, previousQuery, variantIndex,
                previousImages, () -> translateImageQuery(topic));
    }

    private PostIllustrationGenerator.GeneratedIllustration generateIllustrationSync(String topic,
            String postContent, SocialPlatform platform, String previousQuery, int variantIndex,
            java.util.List<com.tuankiet.myapplication.model.WebImageOption> previousImages,
            com.tuankiet.myapplication.util.WebImageService.TranslationOperation translator) {
        long started = System.currentTimeMillis();
        String query = previousQuery != null && !previousQuery.trim().isEmpty()
                ? previousQuery.trim() : "";
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        try {
            PostIllustrationGenerator.GeneratedIllustration result =
                    com.tuankiet.myapplication.util.WebImageService.find(context, topic, postContent,
                            safePlatform, query, variantIndex, previousImages, translator);
            logStepWithDuration("Web Image Search", "Image Search", com.tuankiet.myapplication.util.ImageSearchKeywords.fromTopic(topic),
                    result.imageOptions.isEmpty() ? "Offline template" : "Images: " + result.imageOptions.size(),
                    0, 0.0, Math.max(1L, System.currentTimeMillis() - started), "web-search");
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Image search cancelled");
        } catch (RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            return PostIllustrationGenerator.renderTemplateIllustration(context, topic, postContent,
                    query, safePlatform, variantIndex);
        }
    }

    public static String formatImageTranslationPrompt(String topic) {
        return "Dịch nguyên văn nội dung sau sang tiếng Anh để tìm ảnh. Chỉ trả về một dòng "
                + "[IMAGE_SEARCH_EN: bản dịch]. Không mô tả cảnh, không thêm từ khóa, không tóm tắt, "
                + "không tự suy diễn tên phim/tác phẩm. Nội dung: " + topic;
    }

    private String translateImageQuery(String topic) throws InterruptedException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        LLMConfig config=SecurePreferenceManager.getInstance(context).getConfig();
        if(config.isDemoMode()||config.getApiKey().trim().isEmpty())return "";
        long started=System.currentTimeMillis();
        try {
            LlmResponse response=callLlmApiWithMeta(config,formatImageTranslationPrompt(topic),
                    "You translate user-provided text literally. Return only the requested marker.",config.getImagePromptModel(),LlmTask.IMAGE);
            String usedProvider=!response.providerUsed.isEmpty()?response.providerUsed:config.getProvider();
            double cost=estimateCostUsd(usedProvider,response.modelUsed,response.inputTokens,response.outputTokens,response.totalTokens);
            logStepWithDuration("Image Query Translation","Image text model",formatImageTranslationPrompt(topic),
                    response.text,response.totalTokens,cost,Math.max(1,System.currentTimeMillis()-started),response.modelUsed);
            return com.tuankiet.myapplication.util.ImageSearchKeywords.fromOutline(response.text,topic);
        } catch(IOException|RuntimeException e) {
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            return "";
        }
    }

    private static class ImageApiResult {
        final byte[] imageBytes;
        final String modelName;

        ImageApiResult(byte[] imageBytes, String modelName) {
            this.imageBytes = imageBytes;
            this.modelName = modelName;
        }
    }

    private ImageApiResult callGeminiImageApi(String apiKey, String imagePrompt, SocialPlatform platform) {
        String cleanKey = apiKey != null ? apiKey.trim().replace("\"", "").replace("'", "") : "";
        if (cleanKey.isEmpty()) return null;
        String ratioHint = (platform == SocialPlatform.THREADS)
                ? "square 1:1 composition"
                : "widescreen 16:9 horizontal cover composition";

        for (String model : GEMINI_IMAGE_MODELS) {
            try {
                String url = GEMINI_BASE_URL + model + ":generateContent";
                JsonObject root = new JsonObject();
                JsonArray contents = new JsonArray();
                JsonObject item = new JsonObject();
                item.addProperty("role", "user");
                JsonArray parts = new JsonArray();
                JsonObject textObj = new JsonObject();
                textObj.addProperty("text", "Generate a clean social media illustration (" + ratioHint + ") without text overlays: " + imagePrompt);
                parts.add(textObj);
                item.add("parts", parts);
                contents.add(item);
                root.add("contents", contents);

                JsonObject genConfig = new JsonObject();
                JsonArray modalities = new JsonArray();
                modalities.add("TEXT");
                modalities.add("IMAGE");
                genConfig.add("responseModalities", modalities);
                root.add("generationConfig", genConfig);

                Request req = new Request.Builder()
                        .url(url)
                        .header("x-goog-api-key", cleanKey)
                        .post(RequestBody.create(root.toString(), JSON_MEDIA))
                        .build();

                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        String json = resp.body().string();
                        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
                        if (parsed.has("candidates") && parsed.getAsJsonArray("candidates").size() > 0) {
                            JsonObject contentObj = parsed.getAsJsonArray("candidates")
                                    .get(0).getAsJsonObject()
                                    .getAsJsonObject("content");
                            if (contentObj != null && contentObj.has("parts")) {
                                JsonArray respParts = contentObj.getAsJsonArray("parts");
                                for (JsonElement el : respParts) {
                                    JsonObject partObj = el.getAsJsonObject();
                                    JsonObject inlineData = partObj.has("inlineData")
                                            ? partObj.getAsJsonObject("inlineData")
                                            : (partObj.has("inline_data") ? partObj.getAsJsonObject("inline_data") : null);
                                    if (inlineData != null && inlineData.has("data")) {
                                        String b64 = inlineData.get("data").getAsString();
                                        byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                                        if (bytes != null && bytes.length > 128) {
                                            return new ImageApiResult(bytes, model);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // Try next image model or fall back to template renderer
            }
        }
        return null;
    }

    private ImageApiResult callOpenAiImageApi(String apiKey, String imagePrompt, SocialPlatform platform) {
        String cleanKey = apiKey != null ? apiKey.trim().replace("\"", "").replace("'", "") : "";
        if (cleanKey.isEmpty()) return null;

        String[] models = {"gpt-image-1", "dall-e-3"};
        boolean isThreads = (platform == SocialPlatform.THREADS);

        for (String model : models) {
            try {
                JsonObject root = new JsonObject();
                root.addProperty("model", model);
                root.addProperty("prompt", imagePrompt);
                root.addProperty("n", 1);
                String targetSize = isThreads
                        ? "1024x1024"
                        : ("gpt-image-1".equals(model) ? "1536x1024" : "1792x1024");
                root.addProperty("size", targetSize);
                if (!"gpt-image-1".equals(model)) {
                    root.addProperty("response_format", "b64_json");
                }

                Request req = new Request.Builder()
                        .url("https://api.openai.com/v1/images/generations")
                        .header("Authorization", "Bearer " + cleanKey)
                        .post(RequestBody.create(root.toString(), JSON_MEDIA))
                        .build();

                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        JsonObject parsed = JsonParser.parseString(resp.body().string()).getAsJsonObject();
                        if (parsed.has("data") && parsed.getAsJsonArray("data").size() > 0) {
                            JsonObject first = parsed.getAsJsonArray("data").get(0).getAsJsonObject();
                            if (first.has("b64_json") && !first.get("b64_json").isJsonNull()) {
                                byte[] bytes = Base64.decode(first.get("b64_json").getAsString(), Base64.DEFAULT);
                                if (bytes != null && bytes.length > 128) {
                                    return new ImageApiResult(bytes, model);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // Try next model or fall back cleanly
            }
        }
        return null;
    }

    // --- AI COMMENT CLASSIFICATION (5 CATEGORIES) + CONTEXTUAL REPLY + SAFETY CHECK (F6) ---
    public static final String SYSTEM_PROMPT_COMMENT_AGENT =
            "Bạn là AI Community Analyst chuyên phân loại bình luận và soạn phản hồi an toàn cho Facebook Page và Meta Threads.\n" +
            "Nhiệm vụ:\n" +
            "1. Phân loại bình luận vào ĐÚNG 1 trong 5 nhóm:\n" +
            "   - QUESTION: Câu hỏi cần giải đáp hoặc hỏi thông tin.\n" +
            "   - PRAISE: Khen ngợi, ủng hộ, đồng tình hoặc tương tác tích cực.\n" +
            "   - SUGGESTION: Góp ý cải thiện, nhận xét nhẹ nhàng/không hợp gu (VD: 'không thích lắm', 'nên sửa...') hoặc bình luận tán gẫu xã giao vô hại (VD: rủ bạn bè vào bình luận).\n" +
            "   - NEGATIVE: CHỈ dùng khi có thái độ công kích, chửi bới, xúc phạm, tố lừa đảo/đạo nhái hoặc phàn nàn gay gắt gây rủi ro thương hiệu.\n" +
            "   - SPAM: CHỈ dùng khi thực sự là quảng cáo rác, tuyển CTV, cá độ/vay vốn, rải link lừa đảo hoặc nội dung bot lặp vô nghĩa. KHÔNG gắn SPAM cho bạn bè vào trò chuyện tự nhiên.\n" +
            "2. Xác định is_faq = true CHỈ KHI category là QUESTION và đó là câu hỏi thường gặp đơn giản có thể trả lời rõ ràng từ ngữ cảnh bài viết; đặt false nếu là câu hỏi chuyên sâu, pháp lý, hợp đồng, khiếu nại hoặc mơ hồ.\n" +
            "3. Xác định has_personal_info = true nếu bình luận chứa số điện thoại, email, CCCD/CMND, địa chỉ nhà, số tài khoản hoặc dữ liệu cá nhân nhạy cảm.\n" +
            "4. Đánh giá confidence (0.0 đến 1.0). Chỉ đặt confidence < 0.75 khi bình luận thực sự mơ hồ, mỉa mai hoặc quá thiếu ngữ cảnh để xác định ý định.\n" +
            "5. Soạn suggested_reply bằng tiếng Việt ngắn gọn (1-2 câu, đúng ngữ cảnh bài viết, thân thiện, với Threads < 300 ký tự). Nếu SPAM thì suggested_reply là null. Nếu has_personal_info là true thì gợi ý lịch sự mời khách nhắn tin riêng (DM/Inbox), không lặp lại thông tin cá nhân.\n" +
            "CHỈ trả về duy nhất 1 JSON object hợp lệ với cấu trúc:\n" +
            "{\"category\":\"QUESTION|PRAISE|SUGGESTION|NEGATIVE|SPAM\",\"is_faq\":false,\"has_personal_info\":false,\"confidence\":0.92,\"risk_warning\":null,\"suggested_reply\":\"...\"}";

    private static Context resolveLocalizedContext(Context base) {
        if (base == null) {
            return null;
        }
        try {
            androidx.core.os.LocaleListCompat appLocales =
                    androidx.appcompat.app.AppCompatDelegate.getApplicationLocales();
            if (!appLocales.isEmpty() && appLocales.get(0) != null) {
                android.content.res.Configuration config =
                        new android.content.res.Configuration(base.getResources().getConfiguration());
                config.setLocale(appLocales.get(0));
                return base.createConfigurationContext(config);
            }
        } catch (Throwable ignored) {
        }
        return base;
    }

    public CommentSafetyPolicy.CommentAnalysis analyzeCommentSync(SocialPlatform platform,
                                                                  String postTitle,
                                                                  String postContent,
                                                                  String authorName,
                                                                  String commentText) {
        String safeTitle = postTitle != null ? postTitle : "";
        String safePostContent = postContent != null ? postContent : "";
        Context localizedContext = resolveLocalizedContext(context);
        if (safePostContent.trim().isEmpty() && !safeTitle.trim().isEmpty() && context != null) {
            String fromDb = DatabaseHelper.getInstance(context).findPostContentByTitle(safeTitle, platform);
            if (fromDb != null) {
                safePostContent = fromDb;
            }
        }
        String clippedContext = safePostContent.length() > 600
                ? safePostContent.substring(0, 600) + "..."
                : safePostContent;
        long startMs = System.currentTimeMillis();
        try {
            SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
            LLMConfig config = prefManager.getConfig();
            boolean useRealApi = !config.isDemoMode()
                    && config.getApiKey() != null
                    && !config.getApiKey().trim().isEmpty();

            if (useRealApi) {
                String channelLabel = platform != null ? platform.getDisplayName() : "Social Media";
                String prompt = "Kênh: " + channelLabel + "\n" +
                        "Tiêu đề bài viết: \"" + safeTitle + "\"\n" +
                        (clippedContext.isEmpty() ? "" : "Nội dung bài viết (ngữ cảnh): \"" + clippedContext + "\"\n") +
                        "Người bình luận: " + (authorName != null ? authorName : "Độc giả") + "\n" +
                        "Nội dung bình luận: \"" + (commentText != null ? commentText : "") + "\"\n" +
                        "Hãy phân loại vào 5 nhóm và soạn gợi ý trả lời theo đúng định dạng JSON:";

                LlmResponse response = callLlmApiWithMeta(
                        config, prompt, SYSTEM_PROMPT_COMMENT_AGENT, config.getCommentClassificationModel(), LlmTask.COMMENT
                );
                int tokens = Math.max(0, response.totalTokens);
                String modelUsed = !response.modelUsed.isEmpty() ? response.modelUsed : config.getCommentClassificationModel();
                String usedProvider = !response.providerUsed.isEmpty() ? response.providerUsed : config.getProvider();
                double cost = estimateCostUsd(usedProvider, modelUsed, response.inputTokens, response.outputTokens, tokens);
                CommentSafetyPolicy.CommentAnalysis parsed = CommentSafetyPolicy.parseLlmAnalysisJson(
                        localizedContext, response.text, platform, safeTitle, clippedContext, authorName, commentText
                );
                logStepWithDuration(
                        "Comment AI Classifier & Reply",
                        "Community AI Agent",
                        "[" + channelLabel + "] " + commentText,
                        "Category=" + parsed.category + ", FAQ=" + parsed.isFaq
                                + ", PII=" + parsed.hasPersonalInfo
                                + ", Conf=" + String.format(Locale.US, "%.2f", parsed.confidence),
                        tokens,
                        cost,
                        Math.max(1L, System.currentTimeMillis() - startMs),
                        modelUsed
                );
                return parsed;
            }
        } catch (Exception ex) {
            logStepWithDuration(
                    "Comment AI Classifier (Fallback)",
                    "Community AI Agent",
                    commentText != null ? commentText : "",
                    "[Fallback cục bộ] " + ex.getMessage(),
                    0,
                    0.0,
                    Math.max(1L, System.currentTimeMillis() - startMs),
                    "local-heuristic"
            );
        }

        return CommentSafetyPolicy.analyzeCommentLocally(
                localizedContext, platform, safeTitle, clippedContext, authorName, commentText
        );
    }

    public void analyzeCommentAsync(CommentItem item, CommentAnalysisCallback callback) {
        if (item == null || callback == null) return;
        executorService.execute(() -> {
            CommentSafetyPolicy.CommentAnalysis analysis = analyzeCommentSync(
                    item.getPlatform(),
                    item.getPostTitle(),
                    item.getPostContent(),
                    item.getAuthorName(),
                    item.getContent()
            );
            mainHandler.post(() -> callback.onResult(analysis));
        });
    }

    // --- AI AGENT AUTO-REPLY TO SOCIAL COMMENTS (F6 - Backward-compatible helper) ---
    public String generateSmartCommentReplySync(String postText, String commenterUsername, String commentText) {
        CommentSafetyPolicy.CommentAnalysis analysis = analyzeCommentSync(
                SocialPlatform.THREADS,
                postText,
                postText,
                commenterUsername,
                commentText
        );
        if (analysis.suggestedReply != null && !analysis.suggestedReply.trim().isEmpty()) {
            return analysis.suggestedReply;
        }
        return "Cảm ơn @" + commenterUsername + " rất nhiều vì đã quan tâm và để lại bình luận tương tác trên kênh nhé! 🙌✨";
    }

    // --- CONTENT SAFETY & SENSITIVE WORD CHECKER ---
    public SafetyCheckResult checkContentSafety(String content) {
        PostReviewPolicy.SafetyCheckResult check = PostReviewPolicy.checkPostSafety(content);
        return new SafetyCheckResult(check.hasWarning, check.warningMessage);
    }

    // --- VALIDATE API KEY METHOD ---
    public void validateApiKey(String provider, String apiKey, ValidationCallback callback) {
        executorService.execute(() -> {
            try {
                LLMConfig config = SecurePreferenceManager.getInstance(context).getConfig(provider);
                config.setApiKey(apiKey.trim());
                new com.tuankiet.myapplication.util.ApiConnectionService(context).validate(config);
                mainHandler.post(() -> callback.onSuccess(context.getString(com.tuankiet.myapplication.R.string.api_key_checked)));
            } catch (Exception e) {
                // Never expose provider response bodies or credentials through error messages.
                mainHandler.post(() -> callback.onError(localizedError("Connection failed; check provider, key, model and quota")));
            }
        });
    }

    // --- REAL API CALL VIA OKHTTP (Google Gemini / OpenAI / OpenRouter) ---
    private String callLlmApi(LLMConfig config, String prompt, String systemPrompt) throws IOException {
        return callLlmApi(config, prompt, systemPrompt, config.getPostGenerationModel());
    }

    private String callLlmApi(LLMConfig config, String prompt, String systemPrompt, String preferredModel) throws IOException {
        return callLlmApiWithMeta(config, prompt, systemPrompt, preferredModel, LlmTask.POST).text;
    }

    private String callLlmApi(LLMConfig config, String prompt, String systemPrompt, String preferredModel, LlmTask task) throws IOException {
        return callLlmApiWithMeta(config, prompt, systemPrompt, preferredModel, task).text;
    }

    private LlmResponse callLlmApiWithMeta(LLMConfig config, String prompt, String systemPrompt) throws IOException {
        return callLlmApiWithMeta(config, prompt, systemPrompt, config.getPostGenerationModel(), LlmTask.POST);
    }

    static String[] resolveGeminiModelsToTry(String preferredModel) {
        Set<String> ordered = new LinkedHashSet<>();
        if (preferredModel != null && !preferredModel.trim().isEmpty()) {
            ordered.add(preferredModel.trim());
        }
        ordered.addAll(ApiProvider.defaults(LLMConfig.PROVIDER_GEMINI));
        return ordered.toArray(new String[0]);
    }

    static String[] resolveFreeGeminiModels(String preferredModel, List<String> available) {
        Set<String> ordered = new LinkedHashSet<>();
        if (ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, preferredModel)) ordered.add(preferredModel);
        for (String model : available)
            if (ApiProvider.allowed(LLMConfig.PROVIDER_GEMINI, model)) ordered.add(model);
        return ordered.toArray(new String[0]);
    }

    private String[] geminiModelsToTry(LLMConfig config, String preferredModel) {
        if (!config.isFreeOnly()) return resolveGeminiModelsToTry(preferredModel);
        List<String> available = context == null ? ApiProvider.defaults(LLMConfig.PROVIDER_GEMINI)
                : SecurePreferenceManager.getInstance(context).getCachedModels(LLMConfig.PROVIDER_GEMINI);
        return resolveFreeGeminiModels(preferredModel, available);
    }

    private static final class NonRetryableModelException extends IOException {
        NonRetryableModelException(IOException cause) { super(cause.getMessage(), cause); }
    }

    private static boolean modelFallbackAllowed(int status) {
        return status == 404 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private JsonObject buildGeminiRequestBody(String prompt, String systemPrompt) {
        JsonObject root = new JsonObject();
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            JsonObject sysInst = new JsonObject();
            JsonArray sysParts = new JsonArray();
            JsonObject sysText = new JsonObject();
            sysText.addProperty("text", systemPrompt);
            sysParts.add(sysText);
            sysInst.add("parts", sysParts);
            root.add("system_instruction", sysInst);
        }

        JsonArray contents = new JsonArray();
        JsonObject item = new JsonObject();
        item.addProperty("role", "user");
        JsonArray parts = new JsonArray();
        JsonObject textObj = new JsonObject();
        textObj.addProperty("text", prompt);
        parts.add(textObj);
        item.add("parts", parts);
        contents.add(item);
        root.add("contents", contents);

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", 0.7);
        genConfig.addProperty("maxOutputTokens", 1024);
        root.add("generationConfig", genConfig);
        return root;
    }

    private JsonObject buildOpenAiRequestBody(String prompt, String systemPrompt, String modelToUse, boolean stream, String provider) {
        JsonObject root = new JsonObject();
        root.addProperty("model", modelToUse);
        JsonArray msgs = new JsonArray();

        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", systemPrompt);
            msgs.add(sys);
        }

        JsonObject usr = new JsonObject();
        usr.addProperty("role", "user");
        usr.addProperty("content", prompt);
        msgs.add(usr);

        root.add("messages", msgs);
        if (stream) {
            root.addProperty("stream", true);
            if (!LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(provider)) {
                JsonObject streamOpts = new JsonObject();
                streamOpts.addProperty("include_usage", true);
                root.add("stream_options", streamOpts);
            }
        }
        com.tuankiet.myapplication.util.ApiConnectionService.applyFreeRouting(root, provider);
        return root;
    }

    private String extractApiErrorDetail(Response resp) {
        String errDetail = "HTTP " + resp.code();
        if (resp.body() != null) {
            try {
                String bodyStr = resp.body().string();
                JsonObject errJson = JsonParser.parseString(bodyStr).getAsJsonObject();
                if (errJson.has("error") && errJson.getAsJsonObject("error").has("message")) {
                    errDetail = errJson.getAsJsonObject("error").get("message").getAsString();
                }
            } catch (Exception ignored) {}
        }
        return errDetail;
    }

    private LlmResponse callLlmApiWithMeta(LLMConfig config, String prompt, String systemPrompt, String preferredModel) throws IOException {
        return callLlmApiWithMeta(config, prompt, systemPrompt, preferredModel, LlmTask.POST);
    }

    private LlmResponse callLlmApiWithMeta(LLMConfig config, String prompt, String systemPrompt, String preferredModel, LlmTask task) throws IOException {
        enforceBudgetBeforeLlmCall(config);
        java.util.Set<String> attempted = new java.util.HashSet<>();
        LLMConfig activeConfig = config;
        String activeModel = preferredModel;
        attempted.add(activeConfig.getProvider());

        while (true) {
            try {
                return executeSingleProviderWithMeta(activeConfig, prompt, systemPrompt, activeModel);
            } catch (LlmBudgetManager.ExceededException budgetEx) {
                throw budgetEx;
            } catch (IOException ex) {
                int statusCode = extractHttpStatusCode(ex);
                LLMConfig backup = com.tuankiet.myapplication.util.LlmFailoverHelper.select(
                        statusCode,
                        activeConfig.getProvider(),
                        loadVerifiedFailoverCandidates(),
                        attempted
                );
                if (backup == null) {
                    throw ex;
                }
                String backupModel = resolveFailoverModel(backup, task);
                logStepWithDuration(
                        "LLM Failover",
                        "Failover Router",
                        "Primary " + activeConfig.getProvider() + " failed (HTTP " + statusCode + ")",
                        "Switched to backup provider: " + backup.getProvider() + " (" + backupModel + ")",
                        0,
                        0.0,
                        0L,
                        backupModel
                );
                attempted.add(backup.getProvider());
                activeConfig = backup;
                activeModel = backupModel;
            }
        }
    }

    private LlmResponse executeSingleProviderWithMeta(LLMConfig config, String prompt, String systemPrompt, String preferredModel) throws IOException {
        if (config.isFreeOnly() && !ApiProvider.allowed(config.getProvider(), preferredModel))
            throw new IOException("Select a supported free model in Settings");
        String cleanApiKey = config.getApiKey() != null ? config.getApiKey().trim().replace("\"", "").replace("'", "") : "";
        if (LLMConfig.PROVIDER_GEMINI.equalsIgnoreCase(config.getProvider())) {
            IOException lastEx = null;
            IOException lastFailoverEligibleEx = null;
            String[] modelsToTry = geminiModelsToTry(config, preferredModel);
            JsonObject root = buildGeminiRequestBody(prompt, systemPrompt);

            for (String model : modelsToTry) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Request cancelled");
                String url = GEMINI_BASE_URL + model + ":generateContent";
                Request req = new Request.Builder()
                        .url(url)
                        .header("x-goog-api-key", cleanApiKey)
                        .post(RequestBody.create(root.toString(), JSON_MEDIA))
                        .build();

                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        String json = resp.body().string();
                        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
                        int inTok = 0;
                        int outTok = 0;
                        int totalTok = 0;
                        if (parsed.has("usageMetadata") && parsed.get("usageMetadata").isJsonObject()) {
                            JsonObject usage = parsed.getAsJsonObject("usageMetadata");
                            if (usage.has("promptTokenCount") && !usage.get("promptTokenCount").isJsonNull()) {
                                inTok = usage.get("promptTokenCount").getAsInt();
                            }
                            if (usage.has("candidatesTokenCount") && !usage.get("candidatesTokenCount").isJsonNull()) {
                                outTok = usage.get("candidatesTokenCount").getAsInt();
                            }
                            if (usage.has("totalTokenCount") && !usage.get("totalTokenCount").isJsonNull()) {
                                totalTok = usage.get("totalTokenCount").getAsInt();
                            }
                        }
                        if (parsed.has("candidates") && parsed.getAsJsonArray("candidates").size() > 0) {
                            JsonObject candidate = parsed.getAsJsonArray("candidates").get(0).getAsJsonObject();
                            if (candidate.has("content") && candidate.getAsJsonObject("content").has("parts")) {
                                JsonArray respParts = candidate.getAsJsonObject("content").getAsJsonArray("parts");
                                StringBuilder textBuilder = new StringBuilder();
                                for (JsonElement partEl : respParts) {
                                    JsonObject pObj = partEl.getAsJsonObject();
                                    if (pObj.has("thought") && pObj.get("thought").getAsBoolean()) continue;
                                    if (pObj.has("text") && !pObj.get("text").isJsonNull()) {
                                        textBuilder.append(pObj.get("text").getAsString());
                                    }
                                }
                                if (textBuilder.length() > 0) {
                                    return new LlmResponse(textBuilder.toString(), inTok, outTok, totalTok, model, config.getProvider());
                                }
                            }
                        }
                        lastEx = new IOException("Model " + model + " returned empty response.");
                    } else {
                        HttpStatusIOException statusEx = new HttpStatusIOException(resp.code(), "Gemini (" + model + "): " + extractApiErrorDetail(resp));
                        lastEx = statusEx;
                        if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(resp.code())) {
                            lastFailoverEligibleEx = statusEx;
                        }
                        if (!modelFallbackAllowed(resp.code())) throw new NonRetryableModelException(statusEx);
                    }
                } catch (NonRetryableModelException e) {
                    throw e;
                } catch (IOException e) {
                    lastEx = e;
                    if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(extractHttpStatusCode(e))) {
                        lastFailoverEligibleEx = e;
                    }
                }
            }

            IOException preferredFailure = selectPreferredGeminiFailure(lastEx, lastFailoverEligibleEx);
            if (preferredFailure != null) throw preferredFailure;
            throw new IOException("Unable to reach available Gemini models.");
        } else { // OpenAI or OpenRouter
            String url = ApiProvider.chatEndpoint(config.getProvider());

            String defaultModel = ApiProvider.defaults(config.getProvider()).get(0);
            String modelToUse = (preferredModel != null && !preferredModel.trim().isEmpty())
                    ? preferredModel.trim()
                    : defaultModel;
            JsonObject root = buildOpenAiRequestBody(prompt, systemPrompt, modelToUse, false, config.getProvider());

            Request req = new Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer " + cleanApiKey)
                    .post(RequestBody.create(root.toString(), JSON_MEDIA))
                    .build();

            try (Response resp = httpClient.newCall(req).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    String json = resp.body().string();
                    JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
                    int inTok = 0;
                    int outTok = 0;
                    int totalTok = 0;
                    if (parsed.has("usage") && parsed.get("usage").isJsonObject()) {
                        JsonObject usage = parsed.getAsJsonObject("usage");
                        if (usage.has("prompt_tokens") && !usage.get("prompt_tokens").isJsonNull()) {
                            inTok = usage.get("prompt_tokens").getAsInt();
                        }
                        if (usage.has("completion_tokens") && !usage.get("completion_tokens").isJsonNull()) {
                            outTok = usage.get("completion_tokens").getAsInt();
                        }
                        if (usage.has("total_tokens") && !usage.get("total_tokens").isJsonNull()) {
                            totalTok = usage.get("total_tokens").getAsInt();
                        }
                    }
                    int tokens = totalTok > 0 ? totalTok : (inTok + outTok);
                    String text = extractOpenAiChoiceContent(parsed);
                    if (text == null || text.trim().isEmpty()) {
                        throw new IOException(config.getProvider() + " returned empty choices.");
                    }
                    return new LlmResponse(text, inTok, outTok, tokens, modelToUse, config.getProvider());
                } else {
                    throw new HttpStatusIOException(resp.code(), config.getProvider() + " API error: " + extractApiErrorDetail(resp));
                }
            }
        }
    }

    private LlmResponse callLlmApiStreaming(LLMConfig config,
                                            String prompt,
                                            String systemPrompt,
                                            String preferredModel,
                                            StreamSink sink,
                                            long runId) throws IOException {
        return callLlmApiStreaming(config, prompt, systemPrompt, preferredModel, LlmTask.POST, sink, runId);
    }

    private LlmResponse callLlmApiStreaming(LLMConfig config,
                                            String prompt,
                                            String systemPrompt,
                                            String preferredModel,
                                            LlmTask task,
                                            StreamSink sink,
                                            long runId) throws IOException {
        enforceBudgetBeforeLlmCall(config);
        java.util.Set<String> attempted = new java.util.HashSet<>();
        LLMConfig activeConfig = config;
        String activeModel = preferredModel;
        attempted.add(activeConfig.getProvider());

        while (true) {
            try {
                return executeSingleProviderStreaming(activeConfig, prompt, systemPrompt, activeModel, sink, runId);
            } catch (LlmBudgetManager.ExceededException budgetEx) {
                throw budgetEx;
            } catch (IOException ex) {
                if (isRunAborted(runId)) {
                    throw ex;
                }
                int statusCode = extractHttpStatusCode(ex);
                LLMConfig backup = com.tuankiet.myapplication.util.LlmFailoverHelper.select(
                        statusCode,
                        activeConfig.getProvider(),
                        loadVerifiedFailoverCandidates(),
                        attempted
                );
                if (backup == null) {
                    throw ex;
                }
                String backupModel = resolveFailoverModel(backup, task);
                logStepWithDuration(
                        "LLM Failover (SSE)",
                        "Failover Router",
                        "Primary " + activeConfig.getProvider() + " SSE failed (HTTP " + statusCode + ")",
                        "Switched to backup provider: " + backup.getProvider() + " (" + backupModel + ")",
                        0,
                        0.0,
                        0L,
                        backupModel
                );
                attempted.add(backup.getProvider());
                activeConfig = backup;
                activeModel = backupModel;
            }
        }
    }

    private LlmResponse executeSingleProviderStreaming(LLMConfig config,
                                                       String prompt,
                                                       String systemPrompt,
                                                       String preferredModel,
                                                       StreamSink sink,
                                                       long runId) throws IOException {
        if (config.isFreeOnly() && !ApiProvider.allowed(config.getProvider(), preferredModel))
            throw new IOException("Select a supported free model in Settings");
        String cleanApiKey = config.getApiKey() != null ? config.getApiKey().trim().replace("\"", "").replace("'", "") : "";
        if (LLMConfig.PROVIDER_GEMINI.equalsIgnoreCase(config.getProvider())) {
            IOException lastEx = null;
            IOException lastFailoverEligibleEx = null;
            String[] modelsToTry = geminiModelsToTry(config, preferredModel);
            JsonObject root = buildGeminiRequestBody(prompt, systemPrompt);

            for (String model : modelsToTry) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Request cancelled");
                if (isRunAborted(runId)) {
                    throw new CancellationException("Pipeline cancelled during Gemini SSE stream");
                }
                String url = GEMINI_BASE_URL + model + ":streamGenerateContent?alt=sse";
                Request req = new Request.Builder()
                        .url(url)
                        .header("x-goog-api-key", cleanApiKey)
                        .header("Accept", "text/event-stream")
                        .post(RequestBody.create(root.toString(), JSON_MEDIA))
                        .build();

                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        StringBuilder accumulated = new StringBuilder();
                        SseMeta meta = new SseMeta();
                        BufferedSource source = resp.body().source();
                        while (true) {
                            if (isRunAborted(runId) || Thread.currentThread().isInterrupted()) {
                                throw new CancellationException("Pipeline cancelled during Gemini SSE read");
                            }
                            String line = source.readUtf8Line();
                            if (line == null) break;
                            if (parseGeminiSseLine(line, accumulated, meta) && sink != null && !isRunAborted(runId)) {
                                sink.onAccumulatedText(accumulated.toString());
                            }
                        }
                        if (accumulated.length() > 0) {
                            return new LlmResponse(accumulated.toString(), meta.inputTokens, meta.outputTokens, meta.totalTokens, model, config.getProvider());
                        }
                        lastEx = new IOException("Gemini SSE (" + model + ") returned empty data.");
                    } else {
                        HttpStatusIOException statusEx = new HttpStatusIOException(resp.code(), "Gemini SSE (" + model + "): " + extractApiErrorDetail(resp));
                        lastEx = statusEx;
                        if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(resp.code())) {
                            lastFailoverEligibleEx = statusEx;
                        }
                        if (!modelFallbackAllowed(resp.code())) throw new NonRetryableModelException(statusEx);
                    }
                } catch (NonRetryableModelException e) {
                    throw e;
                } catch (IOException e) {
                    lastEx = e;
                    if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(extractHttpStatusCode(e))) {
                        lastFailoverEligibleEx = e;
                    }
                }
            }

            if (isRunAborted(runId)) {
                throw new CancellationException("Pipeline cancelled");
            }
            IOException preferredFailure = selectPreferredGeminiFailure(lastEx, lastFailoverEligibleEx);
            if (preferredFailure != null && com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(extractHttpStatusCode(preferredFailure))) {
                throw preferredFailure;
            }
            // Fallback once to standard generateContent endpoint before failing
            try {
                LlmResponse nonStreamResp = executeSingleProviderWithMeta(config, prompt, systemPrompt, preferredModel);
                if (sink != null && nonStreamResp.text != null && !isRunAborted(runId)) {
                    sink.onAccumulatedText(nonStreamResp.text);
                }
                return nonStreamResp;
            } catch (IOException fallbackEx) {
                if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(extractHttpStatusCode(fallbackEx))) {
                    throw fallbackEx;
                }
                if (preferredFailure != null) throw preferredFailure;
                throw fallbackEx;
            }
        } else { // OpenAI or OpenRouter SSE stream
            String url = ApiProvider.chatEndpoint(config.getProvider());

            String defaultModel = ApiProvider.defaults(config.getProvider()).get(0);
            String modelToUse = (preferredModel != null && !preferredModel.trim().isEmpty())
                    ? preferredModel.trim()
                    : defaultModel;
            JsonObject root = buildOpenAiRequestBody(prompt, systemPrompt, modelToUse, true, config.getProvider());

            Request req = new Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer " + cleanApiKey)
                    .header("Accept", "text/event-stream")
                    .post(RequestBody.create(root.toString(), JSON_MEDIA))
                    .build();

            try (Response resp = httpClient.newCall(req).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    StringBuilder accumulated = new StringBuilder();
                    SseMeta meta = new SseMeta();
                    BufferedSource source = resp.body().source();
                    while (true) {
                        if (isRunAborted(runId) || Thread.currentThread().isInterrupted()) {
                            throw new CancellationException("Pipeline cancelled during OpenAI SSE read");
                        }
                        String line = source.readUtf8Line();
                        if (line == null) break;
                        if (parseOpenAiSseLine(line, accumulated, meta) && sink != null && !isRunAborted(runId)) {
                            sink.onAccumulatedText(accumulated.toString());
                        }
                    }
                    if (accumulated.length() > 0) {
                        return new LlmResponse(accumulated.toString(), meta.inputTokens, meta.outputTokens, meta.totalTokens, modelToUse, config.getProvider());
                    }
                } else {
                    int code = resp.code();
                    String err = extractApiErrorDetail(resp);
                    if (com.tuankiet.myapplication.util.LlmFailoverHelper.eligibleStatus(code)) {
                        throw new HttpStatusIOException(code, config.getProvider() + " SSE error (HTTP " + code + "): " + err);
                    }
                    // Fallback to non-streaming request in case provider/proxy blocks SSE
                    LlmResponse nonStreamResp = executeSingleProviderWithMeta(config, prompt, systemPrompt, preferredModel);
                    if (sink != null && nonStreamResp.text != null && !isRunAborted(runId)) {
                        sink.onAccumulatedText(nonStreamResp.text);
                    }
                    if (nonStreamResp.text != null && !nonStreamResp.text.isEmpty()) {
                        return nonStreamResp;
                    }
                    throw new HttpStatusIOException(code, config.getProvider() + " SSE error: " + err);
                }
            }

            if (isRunAborted(runId)) {
                throw new CancellationException("Pipeline cancelled");
            }
            LlmResponse nonStreamResp = executeSingleProviderWithMeta(config, prompt, systemPrompt, preferredModel);
            if (sink != null && nonStreamResp.text != null && !isRunAborted(runId)) {
                sink.onAccumulatedText(nonStreamResp.text);
            }
            return nonStreamResp;
        }
    }

    static boolean parseGeminiSseLine(String line, StringBuilder accumulated, SseMeta meta) {
        if (line == null || accumulated == null) return false;
        String trimmed = line.trim();
        if (!trimmed.startsWith("data:")) return false;
        String payload = trimmed.substring(5).trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)) return false;

        try {
            JsonObject parsed = JsonParser.parseString(payload).getAsJsonObject();
            if (meta != null && parsed.has("usageMetadata") && parsed.get("usageMetadata").isJsonObject()) {
                JsonObject usage = parsed.getAsJsonObject("usageMetadata");
                if (usage.has("promptTokenCount") && !usage.get("promptTokenCount").isJsonNull()) {
                    meta.inputTokens = usage.get("promptTokenCount").getAsInt();
                }
                if (usage.has("candidatesTokenCount") && !usage.get("candidatesTokenCount").isJsonNull()) {
                    meta.outputTokens = usage.get("candidatesTokenCount").getAsInt();
                }
                if (usage.has("totalTokenCount") && !usage.get("totalTokenCount").isJsonNull()) {
                    meta.totalTokens = usage.get("totalTokenCount").getAsInt();
                }
            }
            boolean appended = false;
            if (parsed.has("candidates") && parsed.get("candidates").isJsonArray()) {
                JsonArray candidates = parsed.getAsJsonArray("candidates");
                if (candidates.size() > 0 && candidates.get(0).isJsonObject()) {
                    JsonObject candidate = candidates.get(0).getAsJsonObject();
                    if (candidate.has("content") && candidate.get("content").isJsonObject()) {
                        JsonObject content = candidate.getAsJsonObject("content");
                        if (content.has("parts") && content.get("parts").isJsonArray()) {
                            for (JsonElement partEl : content.getAsJsonArray("parts")) {
                                if (!partEl.isJsonObject()) continue;
                                JsonObject pObj = partEl.getAsJsonObject();
                                if (pObj.has("thought") && pObj.get("thought").getAsBoolean()) continue;
                                if (pObj.has("text") && !pObj.get("text").isJsonNull()) {
                                    String chunk = pObj.get("text").getAsString();
                                    if (!chunk.isEmpty()) {
                                        accumulated.append(chunk);
                                        appended = true;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return appended;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean parseOpenAiSseLine(String line, StringBuilder accumulated, SseMeta meta) {
        if (line == null || accumulated == null) return false;
        String trimmed = line.trim();
        if (!trimmed.startsWith("data:")) return false;
        String payload = trimmed.substring(5).trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)) return false;

        try {
            JsonObject parsed = JsonParser.parseString(payload).getAsJsonObject();
            if (meta != null && parsed.has("usage") && parsed.get("usage").isJsonObject()) {
                JsonObject usage = parsed.getAsJsonObject("usage");
                if (usage.has("prompt_tokens") && !usage.get("prompt_tokens").isJsonNull()) {
                    meta.inputTokens = usage.get("prompt_tokens").getAsInt();
                }
                if (usage.has("completion_tokens") && !usage.get("completion_tokens").isJsonNull()) {
                    meta.outputTokens = usage.get("completion_tokens").getAsInt();
                }
                if (usage.has("total_tokens") && !usage.get("total_tokens").isJsonNull()) {
                    meta.totalTokens = usage.get("total_tokens").getAsInt();
                }
            }
            if (parsed.has("choices") && parsed.get("choices").isJsonArray()) {
                JsonArray choices = parsed.getAsJsonArray("choices");
                if (choices.size() > 0 && choices.get(0).isJsonObject()) {
                    JsonObject choice = choices.get(0).getAsJsonObject();
                    if (choice.has("delta") && choice.get("delta").isJsonObject()) {
                        JsonObject delta = choice.getAsJsonObject("delta");
                        if (delta.has("content") && !delta.get("content").isJsonNull()) {
                            String chunk = delta.get("content").getAsString();
                            if (!chunk.isEmpty()) {
                                accumulated.append(chunk);
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private void streamLocalDraft(String fullText, StreamSink sink, long runId) throws InterruptedException {
        if (sink == null || fullText == null) return;
        String[] words = fullText.split(" ");
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (isRunAborted(runId) || Thread.currentThread().isInterrupted()) return;
            if (i > 0) current.append(' ');
            current.append(words[i]);
            sink.onAccumulatedText(current.toString());
            if (demoStreamDelayMs > 0L) {
                Thread.sleep(demoStreamDelayMs);
            }
        }
    }

    private void dispatchMain(Runnable action) {
        if (action == null) return;
        if (mainDispatcher != null) {
            mainDispatcher.dispatch(action);
        } else if (mainHandler != null) {
            mainHandler.post(action);
        } else {
            action.run();
        }
    }

    static String extractOpenAiChoiceContent(JsonObject parsed) {
        if (parsed == null || !parsed.has("choices") || !parsed.get("choices").isJsonArray()) {
            return null;
        }
        JsonArray choices = parsed.getAsJsonArray("choices");
        if (choices.size() == 0 || !choices.get(0).isJsonObject()) {
            return null;
        }
        JsonObject firstChoice = choices.get(0).getAsJsonObject();
        if (!firstChoice.has("message") || !firstChoice.get("message").isJsonObject()) {
            return null;
        }
        JsonObject message = firstChoice.getAsJsonObject("message");
        if (!message.has("content") || message.get("content").isJsonNull()) {
            return null;
        }
        return message.get("content").getAsString();
    }

    private String localizedError(String detail) {
        if (context == null) return detail;
        String lower = detail != null ? detail.toLowerCase(Locale.ROOT) : "";
        int key = (lower.contains("trống") || lower.contains("empty")) ? com.tuankiet.myapplication.R.string.ai_empty_content :
                (lower.contains("hủy") || lower.contains("cancel")) ? com.tuankiet.myapplication.R.string.ai_cancelled :
                        com.tuankiet.myapplication.R.string.ai_request_error;
        return context.getString(key);
    }

    private void notifyStep(AgentCallback callback, int stepIndex, String title, String agent) {
        notifyStep(callback, stepIndex, 6, title, agent);
    }

    private void notifyStep(AgentCallback callback, int stepIndex, int totalSteps, String title, String agent) {
        String translated=title;
        if(context!=null) {
            final int[] titles={com.tuankiet.myapplication.R.string.ai_step_brief,com.tuankiet.myapplication.R.string.ai_step_outline,
                com.tuankiet.myapplication.R.string.ai_step_writing,com.tuankiet.myapplication.R.string.ai_step_written,
                com.tuankiet.myapplication.R.string.ai_step_images,com.tuankiet.myapplication.R.string.ai_step_packaging};
            if(stepIndex>=1&&stepIndex<=titles.length)translated=context.getString(titles[stepIndex-1]);
        }
        final String displayTitle=translated;
        if (callback == null) return;
        dispatchMain(() -> callback.onStepChanged(stepIndex, totalSteps, displayTitle, agent));
    }

    public void regenerateImage(Context ctx, String topic, String platform, int styleIndex, ImageCallback callback) {
        executorService.execute(() -> {
            try {
                LLMConfig config = SecurePreferenceManager.getInstance(ctx).getConfig();
                boolean useRealApi = !config.isDemoMode() && config.getApiKey() != null && !config.getApiKey().trim().isEmpty();
                VisualImageService.VisualSpec visualSpec = buildVisualSpec(config, useRealApi, topic);
                VisualImageService.ImageResult result = VisualImageService.generateOrFetchImage(
                        ctx, httpClient, visualSpec, topic, platform, styleIndex);
                String newUri = result.localUri;
                if (newUri != null && !newUri.isEmpty()) {
                    mainHandler.post(() -> callback.onSuccess(newUri));
                } else {
                    mainHandler.post(() -> callback.onError(localizedError("Không thể tạo ảnh minh họa mới.")));
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError(localizedError("Lỗi sinh ảnh: " + e.getMessage())));
            }
        });
    }

    private VisualImageService.VisualSpec buildVisualSpec(LLMConfig config, boolean useRealApi, String topic) {
        if (useRealApi && topic != null && !topic.trim().isEmpty()) {
            try {
                String systemPrompt = "You are a visual art director. Return ONLY raw JSON with 2 keys: \"prompt\" and \"keywords\".";
                String userPrompt = "Topic: \"" + topic + "\"\n"
                        + "1. \"prompt\": Write a 15-word concrete English scene description for an editorial cover photo directly matching the context and subject of this topic. Include 'no text, no watermark'.\n"
                        + "2. \"keywords\": 2 to 3 simple English nouns for photo search.\n"
                        + "Return ONLY JSON: {\"prompt\":\"...\",\"keywords\":\"...\"}";
                String reply = callLlmApi(config, userPrompt, systemPrompt, config.getImagePromptModel(), LlmTask.IMAGE);
                if (reply != null) {
                    int start = reply.indexOf('{');
                    int end = reply.lastIndexOf('}');
                    if (start >= 0 && end > start) {
                        JsonObject json = JsonParser.parseString(reply.substring(start, end + 1)).getAsJsonObject();
                        String aiPrompt = json.has("prompt") ? json.get("prompt").getAsString().trim() : "";
                        String keywords = json.has("keywords") ? json.get("keywords").getAsString().trim() : "";
                        if (!aiPrompt.isEmpty() && !keywords.isEmpty()) {
                            return new VisualImageService.VisualSpec(aiPrompt, keywords);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fallback gracefully to local spec builder
            }
        }
        return VisualImageService.buildLocalVisualSpec(topic);
    }

    private String truncateForLog(String text) {
        if (text == null) return "";
        if (text.length() <= 2000) return text;
        String suffix = context != null ? context.getString(com.tuankiet.myapplication.R.string.ai_log_truncated) : "...(truncated)";
        return text.substring(0, 2000) + "\n" + suffix;
    }

    private void logStepWithDuration(String step, String agent, String prompt, String output, int tokens, double cost, long durationMs) {
        logStepWithDuration(step, agent, prompt, output, tokens, cost, durationMs, "demo-mock-engine");
    }

    private void logStepWithDuration(String step, String agent, String prompt, String output, int tokens, double cost, long durationMs, String modelName) {
        String safeModel = (modelName != null && !modelName.trim().isEmpty()) ? modelName.trim() : PRIMARY_GEMINI_MODEL;
        AgentLog log = new AgentLog(0, System.currentTimeMillis(), step, agent, prompt, output, tokens, cost, durationMs, safeModel);
        if (logRecorder != null) {
            logRecorder.record(log);
        } else if (context != null) {
            DatabaseHelper.getInstance(context).insertLog(log);
        }
    }

    private String generateThreadsDraft(String topic, String tone, String language) {
        if (isEnglishLanguage(language)) {
            return "Quick thoughts on " + topic + " 🧵👇\n\n" +
                    "AI Agents are completely changing how we create and distribute content.\n" +
                    "Key insight: On-device execution + human review is the winning formula.\n\n" +
                    "What's your take on this? Let's discuss below! ✨\n#SocialAI #Threads #Tech";
        }
        if (isHumorousTone(tone)) {
            return "Vừa phát hiện ra một sự thật chấn động về " + topic + " 🧵😂\n\n" +
                    "Tưởng phức tạp lắm nhưng hóa ra áp dụng AI vào cái nhàn hẳn luôn anh em ạ!\n" +
                    "Ai chưa thử thì nên thử ngay nhé.\n\n" +
                    "Anh em thấy đúng không? Thả nhẹ một reply bên dưới nhé 👇\n#ThreadsVN #SocialAI";
        } else if (isFriendlyTone(tone)) {
            return "Góc chia sẻ nhanh về " + topic + " hôm nay 🌿🧵\n\n" +
                    "Tự động hóa không phải để thay thế con người, mà để chúng ta có thêm thời gian cho những điều ý nghĩa hơn.\n\n" +
                    "Cả nhà nghĩ sao về xu hướng này? Chúc mọi người ngày mới vui vẻ! ✨\n#ThreadsLife #SocialAI";
        } else {
            return "Góc nhìn công nghệ về " + topic + " 🚀🧵\n\n" +
                    "1. Multi-Agent đang định hình lại cách sáng tạo nội dung.\n" +
                    "2. Kiểm soát Human-in-the-loop là yếu tố sống còn cho thương hiệu.\n\n" +
                    "Bạn đã sẵn sàng tích hợp AI Agent vào kênh của mình chưa? 👇\n#SocialAI #MetaThreads #Tech2026";
        }
    }

    private String generateFacebookDraft(String topic, String tone, String language) {
        if (isEnglishLanguage(language)) {
            return "🚀 Quick Insights on: " + topic + "\n\n" +
                    "Technology moves fast, but consistency and smart automation will always win.\n" +
                    "• 80% repetitive tasks automated with AI\n" +
                    "• 100% human-verified quality\n\n" +
                    "Share your thoughts in the comments below! 👍\n#SocialAI #AI2026";
        }
        return generateFacebookDraft(topic, tone);
    }

    private String generateLinkedInDraft(String topic, String tone, String language) {
        return generateLinkedInDraft(topic, tone);
    }

    private String generateFacebookDraft(String topic, String tone) {
        if (isHumorousTone(tone)) {
            return "🔥 Tin chuẩn chưa anh em ơi?! Về chủ đề: " + topic + " 🚀\n\n" +
                    "Nhiều người bảo làm cái này khó lắm, nhưng thực ra khó thật chứ không đùa! 😂\n\n" +
                    "📌 3 điểm mấu chốt bạn cần nhớ:\n" +
                    "1. Bắt đầu từ những bước nhỏ nhất nhưng duy trì đều đặn.\n" +
                    "2. Tận dụng AI để tự động hóa 80% công việc lặp lại.\n" +
                    "3. Đừng quên dành thời gian tương tác với cộng đồng!\n\n" +
                    "👉 Anh em thấy chuẩn thì thả 1 tim và comment ý kiến bên dưới nhé!\n#SocialAI #AI2026 #TechHumor #Viral";
        } else if (isFriendlyTone(tone)) {
            return "Chào cả nhà! 👋 Hôm nay mình muốn chia sẻ một góc nhìn rất thú vị về: " + topic + " ✨\n\n" +
                    "Thời gian qua khi nghiên cứu về mảng này, mình nhận ra một bài học rất quý giá:\n" +
                    "💡 Sự đơn giản và tính nhất quán luôn mang lại kết quả bền vững nhất.\n" +
                    "💡 Công nghệ sinh ra là để giải phóng con người khỏi những thao tác thủ công rườm rà.\n\n" +
                    "Bạn nghĩ sao về điều này? Hãy cùng để lại bình luận để chúng mình cùng trò chuyện nhé! Chúc mọi người một ngày làm việc tràn đầy năng lượng! 🌿\n#ChiaSe #SocialAI #TechCommunity";
        } else { // Chuyên gia
            return "🚀 PHÂN TÍCH CHUYÊN SÂU: " + topic.toUpperCase() + "\n\n" +
                    "Trong bối cảnh công nghệ chuyển dịch mạnh mẽ sang tự động hóa và on-device intelligence, đây là những luận điểm chiến lược cần lưu ý:\n\n" +
                    "1️⃣ Định vị cốt lõi: Tối ưu hóa chuỗi giá trị và cắt giảm độ trễ vận hành.\n" +
                    "2️⃣ Cơ chế thực thi: Kết hợp sức mạnh của Multi-Agent System để chuyên môn hóa từng khâu.\n" +
                    "3️⃣ Quản trị rủi ro: Luôn có chốt chặn an toàn (Human-in-the-loop) trước khi công bố nội dung.\n\n" +
                    "👉 Bạn đã áp dụng mô hình này vào thực tế chưa? Thảo luận cùng chúng tôi bên dưới.\n#ChuyenGiaAI #KienTrucHeThong #TechInsights2026 #SocialAI";
        }
    }

    private String generateThreadsDraft(String topic, String tone) {
        if (isHumorousTone(tone)) {
            return "Nghĩ cũng buồn cười, cả tuần ngồi mò " + topic + " tưởng cao siêu lắm ai ngờ do thiếu mỗi dấu chấm phẩy 😂\n\n" +
                    "Bài học rút ra: Công nghệ xịn đến đâu thì AI cũng chỉ gánh 80%, 20% còn lại là độ kiên nhẫn của anh em. Ai chung cảnh ngộ không? 👀";
        } else if (isFriendlyTone(tone)) {
            return "Dạo này mình thử đổi cách tiếp cận với " + topic + " và thấy nhẹ đầu hẳn ✨\n\n" +
                    "Đôi khi không cần giải pháp quá phức tạp, cứ giữ mọi thứ đơn giản và duy trì đều đặn mỗi ngày là tự khắc thấy kết quả.\n\n" +
                    "Mọi người hôm nay thế nào rồi? Cùng chia sẻ bên dưới nhé!";
        } else { // Chuyên gia / Góc nhìn sâu
            return "Một góc nhìn nhanh về " + topic + " mà mình đúc kết được:\n\n" +
                    "Hầu hết mọi người tập trung vào công cụ, nhưng sự khác biệt thực sự nằm ở kiến trúc luồng dữ liệu và tư duy tối ưu hóa vận hành.\n\n" +
                    "Anh em đang làm mảng này thấy nhận định này thế nào? Cùng thảo luận nhé 🧵";
        }
    }

    private String generateLinkedInDraft(String topic, String tone) {
        return generateThreadsDraft(topic, tone);
    }
}
