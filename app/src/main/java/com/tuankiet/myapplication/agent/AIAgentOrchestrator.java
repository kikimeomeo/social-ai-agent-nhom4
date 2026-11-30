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
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.FallbackImageTemplateGenerator;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;
import com.tuankiet.myapplication.util.VisualImageService;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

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

    private static class LlmResponse {
        final String text;
        final int totalTokens;

        LlmResponse(String text, int totalTokens) {
            this.text = text;
            this.totalTokens = totalTokens;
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
    private final OkHttpClient httpClient;
    private final Gson gson;
    private volatile boolean isCancelled = false;
    private int lastCallTokens = 0;
    private int lastInputTokens = 0;
    private int lastOutputTokens = 0;
    private String lastUsedModel = "gemini-3.1-flash-lite";

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    // Google Gemini API Endpoint & Model Constants (Issue #5)
    public static final String PRIMARY_GEMINI_MODEL = "gemini-3.1-flash-lite";
    private static final String GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String[] GEMINI_FALLBACK_MODELS = {
            PRIMARY_GEMINI_MODEL,
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
            "gemini-1.5-flash"
    };
    private static final String[] GEMINI_IMAGE_MODELS = {
            "gemini-2.5-flash-image",
            "gemini-2.0-flash-exp-image-generation"
    };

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
        this.executorService = Executors.newFixedThreadPool(2);
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build();
        this.gson = new Gson();
    }

    public void cancel() {
        isCancelled = true;
        try {
            if (httpClient != null && httpClient.dispatcher() != null) {
                httpClient.dispatcher().cancelAll();
            }
        } catch (Exception ignored) {}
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

    public static String formatFacebookUserPrompt(String topic, String tone, String language, String goal, String targetAudience) {
        String langLabel = (language != null && !language.trim().isEmpty()) ? language : "Tiếng Việt";
        String goalLabel = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String audienceLabel = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
        return "Hãy viết một bài đăng Facebook Page hoàn chỉnh bằng ngôn ngữ: " + langLabel + ".\n" +
                "- Chủ đề trọng tâm: " + topic + "\n" +
                "- Mục tiêu bài viết: " + goalLabel + "\n" +
                "- Đối tượng độc giả: " + audienceLabel + "\n" +
                "- Giọng văn (Tone of voice): " + tone + "\n" +
                "- Yêu cầu: Có hook mở đầu bắt mắt, emoji sinh động, danh sách luận điểm ngắn gọn, câu hỏi thảo luận kêu gọi tương tác và hashtags phù hợp. Không dùng markdown phức tạp.";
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
        String langLabel = (language != null && !language.trim().isEmpty()) ? language : "Tiếng Việt";
        String goalLabel = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
        String audienceLabel = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
        return "Hãy viết một bài đăng Threads (Meta) ngắn gọn, sắc bén bằng ngôn ngữ: " + langLabel + ".\n" +
                "- Chủ đề trọng tâm: " + topic + "\n" +
                "- Mục tiêu bài viết: " + goalLabel + "\n" +
                "- Đối tượng độc giả: " + audienceLabel + "\n" +
                "- Giọng văn: " + tone + "\n" +
                "- Yêu cầu: Dưới 500 ký tự, đi thẳng vào góc nhìn thực tế, chân thật, tự nhiên như chia sẻ cá nhân, đặt câu hỏi thảo luận tự nhiên ở cuối bài. Không dùng bullet points cứng nhắc.";
    }

    public String buildLinkedInUserPrompt(String topic, String tone) {
        return buildThreadsUserPrompt(topic, tone);
    }

    public void generatePost(String topic, String tone, boolean targetFb, boolean targetLi, AgentCallback callback) {
        generatePost(topic, tone, "Tiếng Việt", "", "", targetFb, false, targetLi, callback);
    }

    public void generatePost(String topic, String tone, String language, boolean targetFb, boolean targetThreads, boolean targetLi, AgentCallback callback) {
        generatePost(topic, tone, language, "", "", targetFb, targetThreads, targetLi, callback);
    }

    public void generatePost(String topic, String tone, String language, String goal, String targetAudience, boolean targetFb, boolean targetThreads, boolean targetLi, AgentCallback callback) {
        isCancelled = false;
        executorService.execute(() -> {
            try {
                SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
                LLMConfig config = prefManager.getConfig();
                boolean useRealApi = !config.isDemoMode() && config.getApiKey() != null && !config.getApiKey().trim().isEmpty();
                if (!useRealApi) {
                    lastUsedModel = "demo-mock-engine";
                } else {
                    lastUsedModel = config.getPostGenerationModel();
                }

                // Step 1: Orchestrator Synthesizes Brief
                notifyStep(callback, 1, 6, "Orchestrator đang lập brief chiến lược...", "Master Orchestrator");
                Thread.sleep(400);
                if (isCancelled) return;

                String briefGoal = (goal != null && !goal.trim().isEmpty()) ? goal.trim() : "Tăng tương tác";
                String briefAudience = (targetAudience != null && !targetAudience.trim().isEmpty()) ? targetAudience.trim() : "Cộng đồng quan tâm chủ đề";
                String brief = "Brief: Topic '" + topic + "', Mục tiêu: '" + briefGoal + "', Độc giả: '" + briefAudience + "', Phong cách: '" + tone + "', Ngôn ngữ: '" + language + "'. Kênh: " +
                        (targetFb ? "Facebook " : "") + (targetThreads ? "Threads " : "") + (targetLi ? "LinkedIn" : "");
                logStep("Orchestrator Synthesis", "Master Orchestrator",
                        "Topic: " + topic + ", Goal: " + briefGoal + ", Audience: " + briefAudience + ", Tone: " + tone + ", Lang: " + language,
                        brief, 0, 0.0);

                // Step 2: Outline Architect Builds Structure
                notifyStep(callback, 2, 6, "Outline Architect đang xây dựng khung dàn ý đa kênh...", "Outline Architect");
                Thread.sleep(400);
                if (isCancelled) return;

                logStep("Outline Architect", "Outline Specialist", "Dàn ý cho: " + topic,
                        "1. Hook mở đầu thu hút\n2. Luận điểm thực tiễn\n3. Giá trị cốt lõi\n4. Kêu gọi tương tác (CTA)", 0, 0.0);

                String fbFull = "";
                String threadsFull = "";
                String liFull = "";
                int fbTokens = 0;
                int threadsTokens = 0;
                int liTokens = 0;

                // Step 3: Facebook Sub-agent Stream
                if (targetFb) {
                    notifyStep(callback, 3, 6, "Facebook Sub-agent đang viết bài & tạo hook...", "Facebook Agent");
                    String fbPrompt = buildFacebookUserPrompt(topic, tone, language, briefGoal, briefAudience);
                    boolean fbApiFailed = false;
                    if (useRealApi) {
                        try {
                            fbFull = callLlmApi(config, fbPrompt, SYSTEM_PROMPT_FACEBOOK_AGENT, config.getPostGenerationModel());
                            fbTokens = Math.max(0, lastCallTokens);
                        } catch (Exception ex) {
                            fbApiFailed = true;
                            logStep("❌ Facebook Sub-agent (Lỗi API)", "Facebook Specialist", fbPrompt,
                                    "[LỖI] " + ex.getMessage() + "\n(Đã chuyển sang bản nháp dự phòng)", 0, 0.0);
                            notifyStep(callback, 3, 6, "⚠️ Lỗi gọi API (" + ex.getMessage() + "), dùng bản nháp dự phòng...", "Facebook Agent");
                            mainHandler.post(() -> Toast.makeText(context, "Lỗi API Facebook: " + ex.getMessage(), Toast.LENGTH_LONG).show());
                            fbFull = generateFacebookDraft(topic, tone, language);
                            fbTokens = 0;
                        }
                    } else {
                        fbFull = generateFacebookDraft(topic, tone, language);
                        fbTokens = 0;
                    }

                    streamText(fbFull, callback, true);
                    if (isCancelled) return;
                    if (!fbApiFailed) {
                        logStep("Facebook Sub-agent", "Facebook Specialist",
                                formatPromptWithTokens(fbPrompt), truncateForLog(fbFull), fbTokens, fbTokens * 0.000004);
                    }
                }

                // Step 4: Threads Sub-agent Stream
                if (targetThreads) {
                    notifyStep(callback, 4, 6, "Threads Sub-agent đang tối ưu bài ngắn (≤ 500 ký tự)...", "Threads Agent");
                    String threadsPrompt = buildThreadsUserPrompt(topic, tone, language, briefGoal, briefAudience);
                    boolean threadsApiFailed = false;
                    if (useRealApi) {
                        try {
                            threadsFull = callLlmApi(config, threadsPrompt, SYSTEM_PROMPT_THREADS_AGENT, config.getPostGenerationModel());
                            threadsTokens = Math.max(0, lastCallTokens);
                        } catch (Exception ex) {
                            threadsApiFailed = true;
                            logStep("❌ Threads Sub-agent (Lỗi API)", "Threads Specialist", threadsPrompt,
                                    "[LỖI] " + ex.getMessage() + "\n(Đã chuyển sang bản nháp dự phòng)", 0, 0.0);
                            notifyStep(callback, 4, 6, "⚠️ Lỗi gọi API (" + ex.getMessage() + "), dùng bản nháp dự phòng...", "Threads Agent");
                            mainHandler.post(() -> Toast.makeText(context, "Lỗi API Threads: " + ex.getMessage(), Toast.LENGTH_LONG).show());
                            threadsFull = generateThreadsDraft(topic, tone, language);
                            threadsTokens = 0;
                        }
                    } else {
                        threadsFull = generateThreadsDraft(topic, tone, language);
                        threadsTokens = 0;
                    }

                    streamThreadsChunk(threadsFull, callback);
                    if (isCancelled) return;
                    if (!threadsApiFailed) {
                        logStep("Threads Sub-agent", "Threads Specialist",
                                formatPromptWithTokens(threadsPrompt), truncateForLog(threadsFull), threadsTokens, threadsTokens * 0.000004);
                    }
                }

                // Step 4b: LinkedIn Sub-agent Stream (compat)
                if (targetLi) {
                    String liPrompt = buildLinkedInUserPrompt(topic, tone);
                    boolean liApiFailed = false;
                    if (useRealApi) {
                        try {
                            liFull = callLlmApi(config, liPrompt, SYSTEM_PROMPT_LINKEDIN_AGENT, config.getPostGenerationModel());
                            liTokens = Math.max(0, lastCallTokens);
                        } catch (Exception ex) {
                            liApiFailed = true;
                            logStep("❌ LinkedIn Sub-agent (Lỗi API)", "LinkedIn Strategist", liPrompt,
                                    "[LỖI] " + ex.getMessage(), 0, 0.0);
                            liFull = generateLinkedInDraft(topic, tone, language);
                            liTokens = 0;
                        }
                    } else {
                        liFull = generateLinkedInDraft(topic, tone, language);
                        liTokens = 0;
                    }

                    streamText(liFull, callback, false);
                    if (isCancelled) return;
                    if (!liApiFailed) {
                        logStep("LinkedIn Sub-agent", "LinkedIn Strategist",
                                formatPromptWithTokens(liPrompt), truncateForLog(liFull), liTokens, liTokens * 0.000004);
                    }
                }

                // Step 5: Visual Agent & Packaging
                notifyStep(callback, 5, 6, "Visual Agent đang tạo prompt & dựng ảnh minh họa...", "Visual Agent");
                if (isCancelled) return;

                SocialPlatform primaryVisualPlatform = targetFb
                        ? SocialPlatform.FACEBOOK
                        : (targetThreads ? SocialPlatform.THREADS : SocialPlatform.LINKEDIN);
                String primaryVisualContent = targetFb ? fbFull : (targetThreads ? threadsFull : liFull);
                PostIllustrationGenerator.GeneratedIllustration illustration = generateIllustrationSync(
                        topic, primaryVisualContent, primaryVisualPlatform, null, 0
                );
                logStep("Visual Agent", "Visual Designer", illustration.imagePrompt,
                        "Generated visual illustration.", 0, 0.0);

                // Step 6: Packaging Engine Checks Rules & Packages Post
                notifyStep(callback, 6, 6, "Packaging Engine đang kiểm tra quy tắc kênh & đóng gói...", "Packaging Engine");
                Thread.sleep(300);
                if (isCancelled) return;

                // Record token metrics in SecurePreferenceManager only when real API is used
                if (useRealApi) {
                    int totalNewTokens = fbTokens + threadsTokens + liTokens;
                    if (totalNewTokens > 0) {
                        double ratePerToken = 0.00000015; // ~$0.15 per 1M tokens
                        String currentModel = config.getPostGenerationModel();
                        if (currentModel != null && (currentModel.contains("gpt-4o") && !currentModel.contains("mini") || currentModel.contains("sonnet"))) {
                            ratePerToken = 0.000003;
                        }
                        double totalNewCost = totalNewTokens * ratePerToken;
                        prefManager.addTokens(totalNewTokens, totalNewCost);
                    }
                }

                // Build Final Post & dispatch to Main Thread
                // CHỐT CHẶN AN TOÀN (F4): Agent LUÔN đóng gói ở trạng thái DRAFT & userApproved = false,
                // tuyệt đối KHÔNG tự ý đăng bài khi người dùng chưa bấm xác nhận duyệt!
                Post post = new Post();
                post.setTopic(topic);
                post.setTone(tone);
                post.setLanguage(language);
                post.setGoal(briefGoal);
                post.setTargetAudience(briefAudience);
                post.setContentFacebook(targetFb ? fbFull : "");
                post.setContentThreads(targetThreads ? threadsFull : "");
                post.setContentLinkedIn(targetLi ? liFull : "");
                post.setTargetFacebook(targetFb);
                post.setTargetThreads(targetThreads);
                post.setTargetLinkedIn(targetLi);
                post.setStatus(Post.STATUS_DRAFT);
                post.setUserApproved(false);
                post.setImageUrl(illustration.imageUri);
                post.setImagePrompt(illustration.imagePrompt);
                post.setImageVariantIndex(illustration.variantIndex);
                post.setCreatedAt(System.currentTimeMillis());

                mainHandler.post(() -> callback.onCompleted(post));

            } catch (InterruptedException e) {
                mainHandler.post(() -> callback.onError("Quá trình sinh bài viết đã bị hủy."));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Lỗi AI Pipeline: " + e.getMessage()));
            }
        });
    }

    public void retryChannel(Post currentPost, boolean isFacebook, AgentCallback callback) {
        retryChannel(currentPost, isFacebook ? 0 : 2, callback);
    }

    public void retryChannel(Post currentPost, int platformIndex, AgentCallback callback) {
        isCancelled = false;
        executorService.execute(() -> {
            try {
                SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
                LLMConfig config = prefManager.getConfig();
                boolean useRealApi = !config.isDemoMode() && config.getApiKey() != null && !config.getApiKey().trim().isEmpty();
                if (!useRealApi) {
                    lastUsedModel = "demo-mock-engine";
                } else {
                    lastUsedModel = config.getPostGenerationModel();
                }

                if (platformIndex == 0) {
                    notifyStep(callback, 2, "Facebook Sub-agent đang viết lại bản mới...", "Facebook Agent");
                    String newFb;
                    if (useRealApi) {
                        try {
                            newFb = callLlmApi(config, buildFacebookUserPrompt(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage(), currentPost.getGoal(), currentPost.getTargetAudience()), SYSTEM_PROMPT_FACEBOOK_AGENT, config.getPostGenerationModel());
                        } catch (Exception ex) {
                            newFb = generateFacebookDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                        }
                    } else {
                        newFb = generateFacebookDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                    }
                    streamText(newFb, callback, true);
                    currentPost.setContentFacebook(newFb);
                } else if (platformIndex == 1) {
                    notifyStep(callback, 3, "Threads Sub-agent đang viết lại bản ngắn mới...", "Threads Agent");
                    String newThreads;
                    if (useRealApi) {
                        try {
                            newThreads = callLlmApi(config, buildThreadsUserPrompt(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage(), currentPost.getGoal(), currentPost.getTargetAudience()), SYSTEM_PROMPT_THREADS_AGENT, config.getPostGenerationModel());
                        } catch (Exception ex) {
                            newThreads = generateThreadsDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                        }
                    } else {
                        newThreads = generateThreadsDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                    }
                    streamThreadsChunk(newThreads, callback);
                    currentPost.setContentThreads(newThreads);
                } else {
                    notifyStep(callback, 4, "LinkedIn Sub-agent đang tái cấu trúc bài viết...", "LinkedIn Agent");
                    String newLi;
                    if (useRealApi) {
                        try {
                            newLi = callLlmApi(config, buildLinkedInUserPrompt(currentPost.getTopic(), currentPost.getTone()), SYSTEM_PROMPT_LINKEDIN_AGENT, config.getPostGenerationModel());
                        } catch (Exception ex) {
                            newLi = generateLinkedInDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                        }
                    } else {
                        newLi = generateLinkedInDraft(currentPost.getTopic(), currentPost.getTone(), currentPost.getLanguage());
                    }
                    streamText(newLi, callback, false);
                    currentPost.setContentLinkedIn(newLi);
                }
                currentPost.setStatus(Post.STATUS_DRAFT);
                currentPost.setUserApproved(false);
                mainHandler.post(() -> callback.onCompleted(currentPost));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Không thể chạy lại: " + e.getMessage()));
            }
        });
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
            mainHandler.post(() -> callback.onError("Nội dung đang trống, vui lòng nhập nội dung trước khi yêu cầu AI viết lại!"));
            return;
        }

        final SocialPlatform targetPlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        final String safeSelection = (selectedSection != null && !selectedSection.trim().isEmpty())
                ? selectedSection.trim()
                : null;
        final String actionLabel = PostReviewPolicy.getInstructionDisplayName(instructionType);

        executorService.execute(() -> {
            long startMs = System.currentTimeMillis();
            try {
                SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
                LLMConfig config = prefManager.getConfig();
                boolean isDemo = config.isDemoMode();
                String apiKey = config.getApiKey() != null ? config.getApiKey().trim() : "";

                if (!isDemo) {
                    if (apiKey.isEmpty()) {
                        mainHandler.post(() -> callback.onError(
                                "Chưa cấu hình API Key LLM! Vui lòng vào Cài đặt để nhập API Key (" + config.getProvider() + ") hoặc bật Chế độ Demo."
                        ));
                        return;
                    }

                    String systemPrompt = PostReviewPolicy.buildRewriteSystemPrompt(targetPlatform);
                    String userPrompt = PostReviewPolicy.buildRewriteUserPrompt(
                            safeFull, safeSelection, instructionType, targetPlatform, language
                    );

                    LlmResponse response = callLlmApiWithMeta(config, userPrompt, systemPrompt);
                    String rewritten = PostReviewPolicy.sanitizeLlmRewriteOutput(
                            response.text, targetPlatform, instructionType
                    );
                    if (rewritten.isEmpty()) {
                        mainHandler.post(() -> callback.onError("LLM không trả về nội dung hợp lệ. Vui lòng thử lại!"));
                        return;
                    }

                    int tokens = Math.max(0, response.totalTokens);
                    double cost = tokens * 0.000004;
                    long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                    logStepWithDuration(
                            "AI Rewrite: " + actionLabel,
                            "Copy Editor Agent (" + config.getProvider() + ")",
                            userPrompt,
                            rewritten.substring(0, Math.min(120, rewritten.length())),
                            tokens,
                            cost,
                            durationMs
                    );
                    prefManager.addTokens(tokens, cost);

                    final String finalOutput = rewritten;
                    final String provider = config.getProvider();
                    mainHandler.post(() -> callback.onSuccessWithMeta(finalOutput, true, provider));
                    return;
                }

                // Demo Mode: deterministic smart rewrite (respects Threads <= 500 chars)
                Thread.sleep(450);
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
                        durationMs
                );

                final String finalDemo = demoResult;
                mainHandler.post(() -> callback.onSuccessWithMeta(finalDemo, false, "Chế độ Demo"));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError(
                        "Lỗi gọi AI viết lại (" + actionLabel + "): " + e.getMessage()
                ));
            }
        });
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
            mainHandler.post(() -> callback.onError("Nội dung đang trống, vui lòng nhập nội dung trước khi tạo gợi ý Hook!"));
            return;
        }

        final SocialPlatform targetPlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        executorService.execute(() -> {
            long startMs = System.currentTimeMillis();
            try {
                SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
                LLMConfig config = prefManager.getConfig();
                boolean isDemo = config.isDemoMode();
                String apiKey = config.getApiKey() != null ? config.getApiKey().trim() : "";

                if (!isDemo) {
                    if (apiKey.isEmpty()) {
                        mainHandler.post(() -> callback.onError(
                                "Chưa cấu hình API Key LLM! Vui lòng vào Cài đặt để nhập API Key (" + config.getProvider() + ") hoặc bật Chế độ Demo."
                        ));
                        return;
                    }

                    String systemPrompt = PostReviewPolicy.buildHookOptionsSystemPrompt(targetPlatform);
                    String userPrompt = PostReviewPolicy.buildHookOptionsUserPrompt(
                            topic, safeFull, targetPlatform, language
                    );

                    LlmResponse response = callLlmApiWithMeta(config, userPrompt, systemPrompt);
                    java.util.List<PostReviewPolicy.HookOption> parsedOptions =
                            PostReviewPolicy.parseHookOptionsOutput(response.text, topic, safeFull, targetPlatform, language);

                    int tokens = response.totalTokens > 0 ? response.totalTokens : 260;
                    double cost = tokens * 0.000004;
                    long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                    logStepWithDuration(
                            "AI Hook Generator (3 Styles)",
                            "Hook Specialist (" + config.getProvider() + ")",
                            userPrompt,
                            parsedOptions.get(0).hookText,
                            tokens,
                            cost,
                            durationMs
                    );
                    prefManager.addTokens(tokens, cost);

                    final String provider = config.getProvider();
                    mainHandler.post(() -> callback.onSuccess(parsedOptions, true, provider));
                    return;
                }

                Thread.sleep(380);
                java.util.List<PostReviewPolicy.HookOption> demoOptions =
                        PostReviewPolicy.generateDemoHookOptions(topic, safeFull, targetPlatform, language);
                long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                logStepWithDuration(
                        "AI Hook Generator (Demo 3 Styles)",
                        "Demo Hook Specialist",
                        "[" + targetPlatform.getShortName() + "] 3 Hook Options",
                        demoOptions.get(0).hookText,
                        0,
                        0.0,
                        durationMs
                );
                mainHandler.post(() -> callback.onSuccess(demoOptions, false, "Chế độ Demo"));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Lỗi gọi AI tạo 3 phương án Hook: " + e.getMessage()));
            }
        });
    }

    // --- VISUAL AGENT: REGENERATE ILLUSTRATION FOR PREVIEW SCREEN (F4 / F2) ---
    public void regeneratePostImage(String topic,
                                    String postContent,
                                    SocialPlatform platform,
                                    String previousPrompt,
                                    int nextVariantIndex,
                                    ImageGenerationCallback callback) {
        if (callback == null) return;
        executorService.execute(() -> {
            try {
                PostIllustrationGenerator.GeneratedIllustration result = generateIllustrationSync(
                        topic, postContent, platform, previousPrompt, nextVariantIndex
                );
                mainHandler.post(() -> callback.onSuccess(result));
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Không thể sinh lại ảnh minh họa: " + e.getMessage()));
            }
        });
    }

    private PostIllustrationGenerator.GeneratedIllustration generateIllustrationSync(String topic,
                                                                                     String postContent,
                                                                                     SocialPlatform platform,
                                                                                     String previousPrompt,
                                                                                     int variantIndex) {
        long startMs = System.currentTimeMillis();
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        SecurePreferenceManager prefManager = SecurePreferenceManager.getInstance(context);
        LLMConfig config = prefManager.getConfig();
        boolean useRealApi = !config.isDemoMode()
                && config.getApiKey() != null
                && !config.getApiKey().trim().isEmpty();

        // 1. Craft a fresh, distinct visual prompt (real LLM if BYOK configured, fallback otherwise)
        String fallbackPrompt = PostReviewPolicy.buildFallbackImagePrompt(topic, postContent, safePlatform, variantIndex);
        String finalImagePrompt = fallbackPrompt;
        int promptTokens = 0;

        if (useRealApi) {
            try {
                String promptReq = PostReviewPolicy.buildImagePromptUserPrompt(
                        topic, postContent, safePlatform, previousPrompt, variantIndex
                );
                LlmResponse promptResp = callLlmApiWithMeta(config, promptReq, SYSTEM_PROMPT_VISUAL_AGENT, config.getImagePromptModel());
                finalImagePrompt = PostReviewPolicy.sanitizeImagePromptOutput(promptResp.text, fallbackPrompt);
                promptTokens = Math.max(0, promptResp.totalTokens);
            } catch (Exception ignored) {
                finalImagePrompt = fallbackPrompt;
            }
        }

        // 2. Attempt real BYOK AI Image Generation API (Gemini native image / OpenAI Images API)
        if (useRealApi) {
            byte[] generatedBytes = null;
            String imageModelUsed = null;
            try {
                if (LLMConfig.PROVIDER_GEMINI.equalsIgnoreCase(config.getProvider())) {
                    ImageApiResult geminiImg = callGeminiImageApi(config.getApiKey(), finalImagePrompt);
                    if (geminiImg != null) {
                        generatedBytes = geminiImg.imageBytes;
                        imageModelUsed = geminiImg.modelName;
                    }
                } else if (LLMConfig.PROVIDER_OPENAI.equalsIgnoreCase(config.getProvider())) {
                    ImageApiResult openaiImg = callOpenAiImageApi(config.getApiKey(), finalImagePrompt, safePlatform);
                    if (openaiImg != null) {
                        generatedBytes = openaiImg.imageBytes;
                        imageModelUsed = openaiImg.modelName;
                    }
                }
            } catch (Exception ignored) {
                generatedBytes = null;
            }

            if (generatedBytes != null && generatedBytes.length > 128) {
                String prefix = safePlatform == SocialPlatform.THREADS ? "threads_ai_" : "fb_ai_";
                String savedUri = PostIllustrationGenerator.saveImageBytes(context, generatedBytes, prefix);
                if (savedUri != null) {
                    int totalTokens = promptTokens;
                    double cost = totalTokens * 0.000004;
                    long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                    logStepWithDuration(
                            "Visual Agent (AI Image)",
                            "Visual Designer (" + imageModelUsed + ")",
                            finalImagePrompt,
                            "Generated real AI illustration: " + savedUri,
                            totalTokens,
                            cost,
                            durationMs
                    );
                    prefManager.addTokens(totalTokens, cost);
                    return new PostIllustrationGenerator.GeneratedIllustration(
                            savedUri,
                            finalImagePrompt,
                            "AI Image • " + imageModelUsed,
                            true,
                            variantIndex
                    );
                }
            }
        }

        // 2b. Free Online Visual Layer (Pollinations AI / Wikimedia real photo) when paid image API is unavailable
        String searchKeywords = VisualImageService.buildSearchKeywords(topic);
        VisualImageService.VisualSpec onlineSpec = new VisualImageService.VisualSpec(finalImagePrompt, searchKeywords);
        VisualImageService.ImageResult onlineResult = VisualImageService.generateOrFetchImage(
                context, httpClient, onlineSpec, topic, safePlatform.getShortName(), variantIndex
        );
        if (onlineResult != null && !onlineResult.isFallback
                && onlineResult.localUri != null && !onlineResult.localUri.trim().isEmpty()) {
            long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
            double cost = promptTokens * 0.000004;
            if (promptTokens > 0) {
                prefManager.addTokens(promptTokens, cost);
            }
            logStepWithDuration(
                    "Visual Agent (Online Visual)",
                    "Visual Designer (AI/Stock)",
                    finalImagePrompt,
                    onlineResult.promptUsed + " -> " + onlineResult.localUri,
                    promptTokens,
                    cost,
                    durationMs
            );
            return new PostIllustrationGenerator.GeneratedIllustration(
                    onlineResult.localUri,
                    finalImagePrompt,
                    "Visual AI • Online",
                    true,
                    variantIndex
            );
        }

        // 3. Fallback: Render high-resolution channel-sized illustration template directly on-device
        PostIllustrationGenerator.GeneratedIllustration templateImg =
                PostIllustrationGenerator.renderTemplateIllustration(
                        context, topic, postContent, finalImagePrompt, safePlatform, variantIndex
                );

        long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
        double cost = promptTokens * 0.000004;
        if (promptTokens > 0) {
            prefManager.addTokens(promptTokens, cost);
        }
        logStepWithDuration(
                "Visual Agent (Regenerate Illustration)",
                useRealApi ? "Visual Agent (LLM Prompt + Template)" : "Visual Agent (Demo Template)",
                finalImagePrompt,
                templateImg.sourceLabel + " -> " + (templateImg.imageUri != null ? templateImg.imageUri : "placeholder"),
                promptTokens,
                cost,
                durationMs
        );
        return templateImg;
    }

    private static class ImageApiResult {
        final byte[] imageBytes;
        final String modelName;

        ImageApiResult(byte[] imageBytes, String modelName) {
            this.imageBytes = imageBytes;
            this.modelName = modelName;
        }
    }

    private ImageApiResult callGeminiImageApi(String apiKey, String imagePrompt) {
        String cleanKey = apiKey != null ? apiKey.trim().replace("\"", "").replace("'", "") : "";
        if (cleanKey.isEmpty()) return null;

        for (String model : GEMINI_IMAGE_MODELS) {
            try {
                String url = GEMINI_BASE_URL + model + ":generateContent?key=" + cleanKey;
                JsonObject root = new JsonObject();
                JsonArray contents = new JsonArray();
                JsonObject item = new JsonObject();
                item.addProperty("role", "user");
                JsonArray parts = new JsonArray();
                JsonObject textObj = new JsonObject();
                textObj.addProperty("text", "Generate a clean social media illustration without text overlays: " + imagePrompt);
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
        String size = (platform == SocialPlatform.THREADS) ? "1024x1024" : "1792x1024";

        for (String model : models) {
            try {
                JsonObject root = new JsonObject();
                root.addProperty("model", model);
                root.addProperty("prompt", imagePrompt);
                root.addProperty("n", 1);
                root.addProperty("size", "gpt-image-1".equals(model) ? "1024x1024" : size);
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

    public CommentSafetyPolicy.CommentAnalysis analyzeCommentSync(SocialPlatform platform,
                                                                  String postTitle,
                                                                  String postContent,
                                                                  String authorName,
                                                                  String commentText) {
        String safeTitle = postTitle != null ? postTitle : "";
        String safePostContent = postContent != null ? postContent : "";
        if (safePostContent.trim().isEmpty() && !safeTitle.trim().isEmpty()) {
            String fromDb = DatabaseHelper.getInstance(context).findPostContentByTitle(safeTitle);
            if (fromDb != null) {
                safePostContent = fromDb;
            }
        }
        String clippedContext = safePostContent.length() > 600
                ? safePostContent.substring(0, 600) + "..."
                : safePostContent;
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

                String rawJson = callLlmApi(config, prompt, SYSTEM_PROMPT_COMMENT_AGENT, config.getCommentClassificationModel());
                int tokens = Math.max(0, lastCallTokens);
                CommentSafetyPolicy.CommentAnalysis parsed = CommentSafetyPolicy.parseLlmAnalysisJson(
                        rawJson, platform, safeTitle, clippedContext, authorName, commentText
                );
                logStep(
                        "Comment AI Classifier & Reply",
                        "Community AI Agent",
                        "[" + channelLabel + "] " + commentText,
                        "Category=" + parsed.category + ", FAQ=" + parsed.isFaq
                                + ", PII=" + parsed.hasPersonalInfo
                                + ", Conf=" + String.format("%.2f", parsed.confidence),
                        tokens,
                        tokens * 0.000004
                );
                prefManager.addTokens(tokens, tokens * 0.000004);
                return parsed;
            }
        } catch (Exception ex) {
            logStep(
                    "Comment AI Classifier (Fallback)",
                    "Community AI Agent",
                    commentText != null ? commentText : "",
                    "[Fallback cục bộ] " + ex.getMessage(),
                    0,
                    0.0
            );
        }

        return CommentSafetyPolicy.analyzeCommentLocally(
                platform, safeTitle, clippedContext, authorName, commentText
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
        if (apiKey == null || apiKey.trim().isEmpty()) {
            mainHandler.post(() -> callback.onError("Vui lòng nhập API Key trước khi kiểm tra!"));
            return;
        }

        final String cleanKey = apiKey.trim().replace("\"", "").replace("'", "").replace("\n", "").replace("\r", "");

        executorService.execute(() -> {
            try {
                if (LLMConfig.PROVIDER_GEMINI.equalsIgnoreCase(provider)) {
                    String[] modelsToTry = {"gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash", "gemini-1.5-flash"};
                    boolean validated = false;
                    String lastError = "Không thể kết nối đến Google Gemini";

                    for (String model : modelsToTry) {
                        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + cleanKey;
                        JsonObject root = new JsonObject();
                        JsonArray contents = new JsonArray();
                        JsonObject item = new JsonObject();
                        JsonArray parts = new JsonArray();
                        JsonObject textObj = new JsonObject();
                        textObj.addProperty("text", "Hi");
                        parts.add(textObj);
                        item.add("parts", parts);
                        contents.add(item);
                        root.add("contents", contents);

                        Request req = new Request.Builder()
                                .url(url)
                                .post(RequestBody.create(root.toString(), JSON_MEDIA))
                                .build();

                        try (Response resp = httpClient.newCall(req).execute()) {
                            if (resp.isSuccessful()) {
                                validated = true;
                                String modelDisplayName = "gemini-3.1-flash-lite".equals(model) ? "Gemini 3.1 Flash Lite (500 lượt/ngày)" : model;
                                mainHandler.post(() -> callback.onSuccess("Google Gemini API Key hoàn toàn hợp lệ!\n(Đã kết nối: " + modelDisplayName + ")"));
                                break;
                            } else {
                                if (resp.body() != null) {
                                    try {
                                        String bodyStr = resp.body().string();
                                        JsonObject errJson = JsonParser.parseString(bodyStr).getAsJsonObject();
                                        if (errJson.has("error") && errJson.getAsJsonObject("error").has("message")) {
                                            lastError = errJson.getAsJsonObject("error").get("message").getAsString();
                                        }
                                    } catch (Exception ignored) {}
                                }
                            }
                        } catch (Exception ignored) {}
                    }

                    if (!validated) {
                        final String finalErr = lastError;
                        mainHandler.post(() -> callback.onError("Google từ chối key: " + finalErr));
                    }
                } else { // OpenAI or OpenRouter
                    String url = LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(provider) ?
                            "https://openrouter.ai/api/v1/chat/completions" :
                            "https://api.openai.com/v1/chat/completions";

                    JsonObject root = new JsonObject();
                    String validationModel = LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(provider) ?
                            "openai/gpt-4o-mini" : "gpt-4o-mini";
                    root.addProperty("model", validationModel);
                    JsonArray msgs = new JsonArray();
                    JsonObject m = new JsonObject();
                    m.addProperty("role", "user");
                    m.addProperty("content", "ping");
                    msgs.add(m);
                    root.add("messages", msgs);

                    Request req = new Request.Builder()
                            .url(url)
                            .header("Authorization", "Bearer " + cleanKey)
                            .post(RequestBody.create(root.toString(), JSON_MEDIA))
                            .build();

                    try (Response resp = httpClient.newCall(req).execute()) {
                        if (resp.isSuccessful()) {
                            mainHandler.post(() -> callback.onSuccess(provider + " API Key hợp lệ!"));
                        } else {
                            mainHandler.post(() -> callback.onError("Key không hợp lệ (HTTP " + resp.code() + "). Vui lòng kiểm tra lại!"));
                        }
                    }
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Lỗi kết nối kiểm tra: " + e.getMessage()));
            }
        });
    }

    // --- REAL API CALL VIA OKHTTP (Google Gemini / OpenAI / OpenRouter) ---
    private String callLlmApi(LLMConfig config, String prompt, String systemPrompt) throws IOException {
        return callLlmApi(config, prompt, systemPrompt, config.getPostGenerationModel());
    }

    private String callLlmApi(LLMConfig config, String prompt, String systemPrompt, String preferredModel) throws IOException {
        LlmResponse response = callLlmApiWithMeta(config, prompt, systemPrompt, preferredModel);
        lastCallTokens = response.totalTokens;
        return response.text;
    }

    private LlmResponse callLlmApiWithMeta(LLMConfig config, String prompt, String systemPrompt) throws IOException {
        return callLlmApiWithMeta(config, prompt, systemPrompt, config.getPostGenerationModel());
    }

    private LlmResponse callLlmApiWithMeta(LLMConfig config, String prompt, String systemPrompt, String preferredModel) throws IOException {
        lastCallTokens = 0;
        lastInputTokens = 0;
        lastOutputTokens = 0;
        String cleanApiKey = config.getApiKey() != null ? config.getApiKey().trim().replace("\"", "").replace("'", "") : "";
        if (LLMConfig.PROVIDER_GEMINI.equalsIgnoreCase(config.getProvider())) {
            IOException lastEx = null;

            String[] modelsToTry;
            if (preferredModel != null && !preferredModel.trim().isEmpty()) {
                modelsToTry = new String[] {
                    preferredModel,
                    PRIMARY_GEMINI_MODEL,
                    "gemini-2.5-flash-lite",
                    "gemini-2.0-flash",
                    "gemini-1.5-flash"
                };
            } else {
                modelsToTry = GEMINI_FALLBACK_MODELS;
            }

            for (String model : modelsToTry) {
                String url = GEMINI_BASE_URL + model + ":generateContent?key=" + cleanApiKey;

                JsonObject root = new JsonObject();

                // Native Gemini system_instruction
                if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                    JsonObject sysInst = new JsonObject();
                    JsonArray sysParts = new JsonArray();
                    JsonObject sysText = new JsonObject();
                    sysText.addProperty("text", systemPrompt);
                    sysParts.add(sysText);
                    sysInst.add("parts", sysParts);
                    root.add("system_instruction", sysInst);
                }

                // User prompt contents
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

                // Generation configuration
                JsonObject genConfig = new JsonObject();
                genConfig.addProperty("temperature", 0.7);
                genConfig.addProperty("maxOutputTokens", 1024);
                root.add("generationConfig", genConfig);

                Request req = new Request.Builder()
                        .url(url)
                        .post(RequestBody.create(root.toString(), JSON_MEDIA))
                        .build();

                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        String json = resp.body().string();
                        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
                        int tokens = 0;
                        if (parsed.has("usageMetadata")) {
                            JsonObject usage = parsed.getAsJsonObject("usageMetadata");
                            if (usage.has("promptTokenCount")) {
                                lastInputTokens = usage.get("promptTokenCount").getAsInt();
                            }
                            if (usage.has("candidatesTokenCount")) {
                                lastOutputTokens = usage.get("candidatesTokenCount").getAsInt();
                            }
                            if (usage.has("totalTokenCount")) {
                                tokens = usage.get("totalTokenCount").getAsInt();
                            }
                        }
                        lastUsedModel = model;
                        if (parsed.has("candidates") && parsed.getAsJsonArray("candidates").size() > 0) {
                            JsonObject candidate = parsed.getAsJsonArray("candidates").get(0).getAsJsonObject();
                            if (candidate.has("content") && candidate.getAsJsonObject("content").has("parts")) {
                                JsonArray respParts = candidate.getAsJsonObject("content").getAsJsonArray("parts");
                                StringBuilder textBuilder = new StringBuilder();
                                for (JsonElement partEl : respParts) {
                                    JsonObject pObj = partEl.getAsJsonObject();
                                    if (pObj.has("text") && !pObj.get("text").isJsonNull()) {
                                        textBuilder.append(pObj.get("text").getAsString());
                                    }
                                }
                                if (textBuilder.length() > 0) {
                                    return new LlmResponse(textBuilder.toString(), tokens);
                                }
                            }
                        }
                        lastEx = new IOException("Model " + model + " trả về kết quả trống.");
                    } else {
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
                        lastEx = new IOException("Gemini (" + model + "): " + errDetail);
                    }
                } catch (IOException e) {
                    lastEx = e;
                }
            }

            if (lastEx != null) throw lastEx;
            throw new IOException("Không thể kết nối đến các model Gemini khả dụng.");
        } else { // OpenAI or OpenRouter
            String url = LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(config.getProvider()) ?
                    "https://openrouter.ai/api/v1/chat/completions" :
                    "https://api.openai.com/v1/chat/completions";

            JsonObject root = new JsonObject();
            String modelToUse = (preferredModel != null && !preferredModel.trim().isEmpty()) ? preferredModel : "gpt-4o-mini";
            root.addProperty("model", modelToUse);
            JsonArray msgs = new JsonArray();

            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", systemPrompt);
            msgs.add(sys);

            JsonObject usr = new JsonObject();
            usr.addProperty("role", "user");
            usr.addProperty("content", prompt);
            msgs.add(usr);

            root.add("messages", msgs);

            Request req = new Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer " + cleanApiKey)
                    .post(RequestBody.create(root.toString(), JSON_MEDIA))
                    .build();

            try (Response resp = httpClient.newCall(req).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    String json = resp.body().string();
                    JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
                    if (parsed.has("usage")) {
                        JsonObject usage = parsed.getAsJsonObject("usage");
                        if (usage.has("prompt_tokens")) {
                            lastInputTokens = usage.get("prompt_tokens").getAsInt();
                        }
                        if (usage.has("completion_tokens")) {
                            lastOutputTokens = usage.get("completion_tokens").getAsInt();
                        }
                        if (usage.has("total_tokens")) {
                            lastCallTokens = usage.get("total_tokens").getAsInt();
                        }
                    }
                    int tokens = lastCallTokens > 0 ? lastCallTokens : (lastInputTokens + lastOutputTokens);
                    lastUsedModel = LLMConfig.PROVIDER_OPENROUTER.equalsIgnoreCase(config.getProvider()) ?
                            "openrouter/auto" : "gpt-4o-mini";
                    String text = parsed.getAsJsonArray("choices")
                            .get(0).getAsJsonObject()
                            .getAsJsonObject("message")
                            .get("content").getAsString();
                    return new LlmResponse(text, tokens);
                } else {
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
                    throw new IOException(config.getProvider() + " API lỗi: " + errDetail);
                }
            }
        }
    }

    private void streamText(String fullText, AgentCallback callback, boolean isFacebook) throws InterruptedException {
        String[] words = fullText.split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (isCancelled) return;
            current.append(word).append(" ");
            final String textToEmit = current.toString();
            mainHandler.post(() -> {
                if (isFacebook) {
                    callback.onStreamFacebookChunk(textToEmit);
                } else {
                    callback.onStreamLinkedInChunk(textToEmit);
                }
            });
            Thread.sleep(30);
        }
    }

    private void streamThreadsChunk(String fullText, AgentCallback callback) throws InterruptedException {
        String[] words = fullText.split(" ");
        StringBuilder current = new StringBuilder();
        for (String word : words) {
            if (isCancelled) return;
            current.append(word).append(" ");
            final String textToEmit = current.toString();
            mainHandler.post(() -> callback.onStreamThreadsChunk(textToEmit));
            Thread.sleep(25);
        }
    }

    private void notifyStep(AgentCallback callback, int stepIndex, String title, String agent) {
        notifyStep(callback, stepIndex, 6, title, agent);
    }

    private void notifyStep(AgentCallback callback, int stepIndex, int totalSteps, String title, String agent) {
        mainHandler.post(() -> callback.onStepChanged(stepIndex, totalSteps, title, agent));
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
                    mainHandler.post(() -> callback.onError("Không thể tạo ảnh minh họa mới."));
                }
            } catch (Exception e) {
                mainHandler.post(() -> callback.onError("Lỗi sinh ảnh: " + e.getMessage()));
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
                String reply = callLlmApi(config, userPrompt, systemPrompt, config.getImagePromptModel());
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

    private String formatPromptWithTokens(String prompt) {
        if (lastInputTokens > 0 || lastOutputTokens > 0) {
            return "[Token Input: " + lastInputTokens + " | Output: " + lastOutputTokens + "]\n\n" + prompt;
        }
        return prompt;
    }

    private String truncateForLog(String text) {
        if (text == null) return "";
        if (text.length() <= 2000) return text;
        return text.substring(0, 2000) + "\n...(đã rút gọn)";
    }

    private void logStep(String step, String agent, String prompt, String output, int tokens, double cost) {
        logStepWithDuration(step, agent, prompt, output, tokens, cost, 600);
    }

    private void logStepWithDuration(String step, String agent, String prompt, String output, int tokens, double cost, long durationMs) {
        AgentLog log = new AgentLog(0, System.currentTimeMillis(), step, agent, prompt, output, tokens, cost, durationMs,
                lastUsedModel != null ? lastUsedModel : "gemini-3.1-flash-lite");
        DatabaseHelper.getInstance(context).insertLog(log);
    }

    private String generateThreadsDraft(String topic, String tone, String language) {
        if ("English".equalsIgnoreCase(language)) {
            return "Quick thoughts on " + topic + " 🧵👇\n\n" +
                    "AI Agents are completely changing how we create and distribute content.\n" +
                    "Key insight: On-device execution + human review is the winning formula.\n\n" +
                    "What's your take on this? Let's discuss below! ✨\n#SocialAI #Threads #Tech";
        }
        if ("Hài hước".equalsIgnoreCase(tone)) {
            return "Vừa phát hiện ra một sự thật chấn động về " + topic + " 🧵😂\n\n" +
                    "Tưởng phức tạp lắm nhưng hóa ra áp dụng AI vào cái nhàn hẳn luôn anh em ạ!\n" +
                    "Ai chưa thử thì nên thử ngay nhé.\n\n" +
                    "Anh em thấy đúng không? Thả nhẹ một reply bên dưới nhé 👇\n#ThreadsVN #SocialAI";
        } else if ("Thân thiện".equalsIgnoreCase(tone)) {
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
        if ("English".equalsIgnoreCase(language)) {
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
        if ("Hài hước".equalsIgnoreCase(tone)) {
            return "🔥 Tin chuẩn chưa anh em ơi?! Về chủ đề: " + topic + " 🚀\n\n" +
                    "Nhiều người bảo làm cái này khó lắm, nhưng thực ra khó thật chứ không đùa! 😂\n\n" +
                    "📌 3 điểm mấu chốt bạn cần nhớ:\n" +
                    "1. Bắt đầu từ những bước nhỏ nhất nhưng duy trì đều đặn.\n" +
                    "2. Tận dụng AI để tự động hóa 80% công việc lặp lại.\n" +
                    "3. Đừng quên dành thời gian tương tác với cộng đồng!\n\n" +
                    "👉 Anh em thấy chuẩn thì thả 1 tim và comment ý kiến bên dưới nhé!\n#SocialAI #AI2026 #TechHumor #Viral";
        } else if ("Thân thiện".equalsIgnoreCase(tone)) {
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
        if ("Hài hước".equalsIgnoreCase(tone)) {
            return "Nghĩ cũng buồn cười, cả tuần ngồi mò " + topic + " tưởng cao siêu lắm ai ngờ do thiếu mỗi dấu chấm phẩy 😂\n\n" +
                    "Bài học rút ra: Công nghệ xịn đến đâu thì AI cũng chỉ gánh 80%, 20% còn lại là độ kiên nhẫn của anh em. Ai chung cảnh ngộ không? 👀";
        } else if ("Thân thiện".equalsIgnoreCase(tone)) {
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
