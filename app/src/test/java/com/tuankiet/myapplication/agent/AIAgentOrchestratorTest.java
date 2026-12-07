package com.tuankiet.myapplication.agent;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.tuankiet.myapplication.model.AgentLog;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.util.FallbackImageTemplateGenerator;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;
import com.tuankiet.myapplication.util.VisualImageService;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Unit tests cho hệ thống Multi-Agent AI (Epic F2 - Issue #22 & Issue #45).
 */
public class AIAgentOrchestratorTest {

    @Test
    public void testBuildFacebookUserPrompt_containsRequiredElements() {
        String topic = "5 Xu hướng AI trong năm 2026";
        String tone = "Chuyên gia";
        String language = "Tiếng Việt";
        String goal = "Chia sẻ kiến thức";
        String audience = "Sinh viên";

        String prompt = AIAgentOrchestrator.formatFacebookUserPrompt(topic, tone, language, goal, audience);

        assertTrue(prompt.contains(topic));
        assertTrue(prompt.contains(tone));
        assertTrue(prompt.contains(language));
        assertTrue(prompt.contains(goal));
        assertTrue(prompt.contains(audience));
    }

    @Test
    public void testBuildThreadsUserPrompt_enforcesUnder500CharsDirective() {
        String topic = "On-Device AI trên Android";
        String tone = "Hài hước";
        String language = "Tiếng Việt";
        String goal = "Tăng tương tác";
        String audience = "Dân IT / Tech";

        String prompt = AIAgentOrchestrator.formatThreadsUserPrompt(topic, tone, language, goal, audience);

        assertTrue(prompt.contains(topic));
        assertTrue(prompt.contains(goal));
        assertTrue(prompt.contains(audience));
        assertTrue(prompt.contains("Dưới 500 ký tự"));
    }

    @Test
    public void testFormatPrompts_fallbackDefaultsWhenGoalOrAudienceBlank() {
        String fbPrompt = AIAgentOrchestrator.formatFacebookUserPrompt("AI 2026", "Chuyên gia", "", null, "   ");
        String threadsPrompt = AIAgentOrchestrator.formatThreadsUserPrompt("AI 2026", "Hài hước", null, "  ", null);

        assertTrue(fbPrompt.contains("Tiếng Việt"));
        assertTrue(fbPrompt.contains("Tăng tương tác"));
        assertTrue(fbPrompt.contains("Cộng đồng quan tâm chủ đề"));

        assertTrue(threadsPrompt.contains("Tiếng Việt"));
        assertTrue(threadsPrompt.contains("Tăng tương tác"));
        assertTrue(threadsPrompt.contains("Cộng đồng quan tâm chủ đề"));
    }

    @Test
    public void testFallbackImagePalettes_lengthAndStyles() {
        // Kiểm tra 3 bảng màu chuyển sắc chuẩn của FallbackImageTemplateGenerator
        assertNotNull(FallbackImageTemplateGenerator.COLOR_PALETTES);
        assertEquals(3, FallbackImageTemplateGenerator.COLOR_PALETTES.length);
        assertEquals(2, FallbackImageTemplateGenerator.COLOR_PALETTES[0].length); // 2 màu gradient
    }

    @Test
    public void testSafetyCheckRules_detectsWarnings() {
        String cleanText = "Hôm nay mình chia sẻ về giải pháp tối ưu ứng dụng di động.";
        boolean hasSensitive = cleanText.toLowerCase().contains("tự tử") || cleanText.toLowerCase().contains("lừa đảo");
        assertFalse(hasSensitive);

        String warningText = "Bật mí cách kiếm tiền tỷ lừa đảo nhanh nhất!";
        boolean detected = warningText.toLowerCase().contains("lừa đảo");
        assertTrue(detected);
    }

    @Test
    public void testVisualImageService_buildSearchKeywords() {
        VisualImageService.VisualSpec aiSpec = VisualImageService.buildLocalVisualSpec("5 Xu hướng Trí tuệ Nhân tạo định hình 2026");
        assertTrue(aiSpec.searchKeywords.contains("microchip"));
        assertTrue(aiSpec.aiPrompt.contains("no text"));

        String mobileKeywords = VisualImageService.buildSearchKeywords("Tối ưu hiệu năng app Android và Mobile");
        assertTrue(mobileKeywords.contains("smartphone"));

        String emptyKeywords = VisualImageService.buildSearchKeywords("");
        assertFalse(emptyKeywords.isEmpty());
    }

    @Test
    public void testGeneratePost_parallelSubAgentsRunConcurrentlyAndLogRealMetrics() throws Exception {
        ExecutorService outer = Executors.newSingleThreadExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<AgentLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch bothStartedLatch = new CountDownLatch(2);
        CountDownLatch completedLatch = new CountDownLatch(1);
        AtomicBoolean ranConcurrently = new AtomicBoolean(false);
        AtomicReference<Post> completedPost = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();
        List<String> fbChunks = new CopyOnWriteArrayList<>();
        List<String> threadsChunks = new CopyOnWriteArrayList<>();

        LLMConfig realConfig = new LLMConfig(
                LLMConfig.PROVIDER_GEMINI, "fake-key-for-runner", false, 0, 0.0,
                "gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-2.0-flash"
        );

        try {
            AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                    outer,
                    pool,
                    Runnable::run,
                    logs::add,
                    input -> {
                        bothStartedLatch.countDown();
                        // Chỉ khi cả Facebook & Threads cùng chạy song song mới qua được barrier này!
                        boolean paired = bothStartedLatch.await(1500, TimeUnit.MILLISECONDS);
                        ranConcurrently.set(paired);
                        assertTrue("Outline phải được truyền vào sub-agent", input.outline != null && !input.outline.trim().isEmpty());
                        assertEquals("Bán hàng / CTA", input.goal);
                        assertEquals("Dân IT / Tech", input.targetAudience);

                        if (input.streamSink != null) {
                            input.streamSink.onAccumulatedText(input.platform == SocialPlatform.FACEBOOK ? "FB đang stream..." : "Threads đang stream...");
                        }
                        Thread.sleep(35);
                        if (input.platform == SocialPlatform.FACEBOOK) {
                            return new AIAgentOrchestrator.ChannelGenerationResult(
                                    SocialPlatform.FACEBOOK,
                                    "Hook AI thực chiến!\nNội dung Facebook chi tiết cho Dân IT / Tech. #AI #Dev",
                                    "fb-prompt",
                                    120, 80, 200,
                                    AIAgentOrchestrator.estimateCostUsd("gemini-3.1-flash-lite", 120, 80, 200),
                                    "gemini-3.1-flash-lite",
                                    35L, false, null
                            );
                        }
                        return new AIAgentOrchestrator.ChannelGenerationResult(
                                SocialPlatform.THREADS,
                                "Quan điểm AI 2026: Nhanh hơn chưa chắc đúng hơn. Bạn nghĩ sao?",
                                "threads-prompt",
                                90, 40, 130,
                                AIAgentOrchestrator.estimateCostUsd("gemini-3.1-flash-lite", 90, 40, 130),
                                "gemini-3.1-flash-lite",
                                35L, false, null
                        );
                    },
                    (topic, content, platform, previousPrompt, variantIndex) ->
                            new PostIllustrationGenerator.GeneratedIllustration(
                                    "file:///tmp/fb_cover.png",
                                    "Editorial tech desk scene, no text",
                                    "Test Visual",
                                    true,
                                    variantIndex
                            ),
                    realConfig
            );

            orchestrator.generatePost(
                    "AI Coding Workflow",
                    "Chuyên gia",
                    "Tiếng Việt",
                    "Bán hàng / CTA",
                    "Dân IT / Tech",
                    true,
                    true,
                    false,
                    new AIAgentOrchestrator.AgentCallback() {
                        @Override public void onStepChanged(int stepIndex, String stepTitle, String agentName) {}
                        @Override public void onStreamFacebookChunk(String fullCurrentText) { fbChunks.add(fullCurrentText); }
                        @Override public void onStreamLinkedInChunk(String fullCurrentText) {}
                        @Override public void onStreamThreadsChunk(String fullCurrentText) { threadsChunks.add(fullCurrentText); }
                        @Override public void onCompleted(Post post) {
                            completedPost.set(post);
                            completedLatch.countDown();
                        }
                        @Override public void onError(String message) {
                            errorRef.set(message);
                            completedLatch.countDown();
                        }
                    }
            );

            assertTrue("Pipeline phải hoàn thành trong thời gian chờ", completedLatch.await(4, TimeUnit.SECONDS));
            assertEquals(null, errorRef.get());
            assertTrue("Facebook và Threads Sub-agents phải chạy song song", ranConcurrently.get());

            Post post = completedPost.get();
            assertNotNull(post);
            assertEquals(Post.STATUS_DRAFT, post.getStatus());
            assertFalse(post.isUserApproved());
            assertTrue(post.getContentFacebook().contains("Hook AI thực chiến"));
            assertTrue(post.getContentThreads().contains("Quan điểm AI 2026"));
            assertEquals("file:///tmp/fb_cover.png", post.getImageUrl());
            assertFalse(fbChunks.isEmpty());
            assertFalse(threadsChunks.isEmpty());

            assertTrue("Phải ghi đủ Agent Logs (>= 6 bước)", logs.size() >= 6);
            boolean hasSynthesis = false;
            boolean hasOutline = false;
            boolean hasFbLog = false;
            boolean hasThreadsLog = false;
            boolean hasPackaging = false;
            for (AgentLog log : logs) {
                assertTrue("durationMs phải >= 1ms", log.getDurationMs() >= 1L);
                if ("Orchestrator Synthesis".equals(log.getStepName())) hasSynthesis = true;
                if ("Outline Architect".equals(log.getStepName())) hasOutline = true;
                if ("Facebook Sub-agent".equals(log.getStepName())) {
                    hasFbLog = true;
                    assertEquals(200, log.getTokensUsed());
                    assertTrue(log.getCostEstimate() > 0.0);
                    assertEquals("gemini-3.1-flash-lite", log.getModelName());
                }
                if ("Threads Sub-agent".equals(log.getStepName())) {
                    hasThreadsLog = true;
                    assertEquals(130, log.getTokensUsed());
                }
                if ("Packaging & Rule Check".equals(log.getStepName())) hasPackaging = true;
            }
            assertTrue(hasSynthesis && hasOutline && hasFbLog && hasThreadsLog && hasPackaging);
        } finally {
            outer.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    public void testGeneratePost_channelErrorIsolationFallsBackIndependently() throws Exception {
        ExecutorService outer = Executors.newSingleThreadExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<AgentLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch completedLatch = new CountDownLatch(1);
        AtomicReference<Post> postRef = new AtomicReference<>();

        try {
            AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                    outer,
                    pool,
                    Runnable::run,
                    logs::add,
                    input -> {
                        if (input.platform == SocialPlatform.FACEBOOK) {
                            throw new RuntimeException("HTTP 429 Rate limit exceeded");
                        }
                        return new AIAgentOrchestrator.ChannelGenerationResult(
                                SocialPlatform.THREADS,
                                "Threads vẫn chạy mượt dù Facebook lỗi!",
                                "prompt-threads",
                                40, 20, 60, 0.000012,
                                "gemini-3.1-flash-lite",
                                25L, false, null
                        );
                    },
                    (topic, content, platform, previousPrompt, variantIndex) ->
                            new PostIllustrationGenerator.GeneratedIllustration("file:///tmp/fallback.png", "scene", "Mock", false, 0),
                    new LLMConfig()
            );

            orchestrator.generatePost(
                    "Edge AI", "Thân thiện", "Tiếng Việt", "Tăng tương tác", "Sinh viên",
                    true, true, false,
                    new AIAgentOrchestrator.AgentCallback() {
                        @Override public void onStepChanged(int stepIndex, String stepTitle, String agentName) {}
                        @Override public void onStreamFacebookChunk(String fullCurrentText) {}
                        @Override public void onStreamLinkedInChunk(String fullCurrentText) {}
                        @Override public void onCompleted(Post post) {
                            postRef.set(post);
                            completedLatch.countDown();
                        }
                        @Override public void onError(String message) {
                            completedLatch.countDown();
                        }
                    }
            );

            assertTrue(completedLatch.await(4, TimeUnit.SECONDS));
            Post post = postRef.get();
            assertNotNull("Pipeline không được sập khi 1 kênh lỗi", post);
            assertEquals("Threads vẫn chạy mượt dù Facebook lỗi!", post.getContentThreads());
            assertFalse("Facebook phải có bản nháp dự phòng", post.getContentFacebook().trim().isEmpty());

            boolean foundFbErrorLog = false;
            for (AgentLog log : logs) {
                if (log.getStepName().contains("Facebook Sub-agent") && log.getStepName().contains("Lỗi API")) {
                    foundFbErrorLog = true;
                    assertEquals(0, log.getTokensUsed());
                    assertEquals(0.0, log.getCostEstimate(), 0.000001);
                    assertTrue(log.getOutputSnippet().contains("429 Rate limit"));
                }
            }
            assertTrue("Phải ghi log lỗi riêng cho Facebook", foundFbErrorLog);
        } finally {
            outer.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    public void testGeneratePost_cancelAbortsMidPipelineWithoutCompletedCallback() throws Exception {
        ExecutorService outer = Executors.newSingleThreadExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startedLatch = new CountDownLatch(1);
        CountDownLatch finishedLatch = new CountDownLatch(1);
        AtomicBoolean completedCalled = new AtomicBoolean(false);

        try {
            AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                    outer,
                    pool,
                    Runnable::run,
                    log -> {},
                    input -> {
                        startedLatch.countDown();
                        Thread.sleep(2000);
                        return new AIAgentOrchestrator.ChannelGenerationResult(
                                input.platform, "Should not complete", "", 0, 0, 0, 0.0, "demo-mock-engine", 10L, false, null
                        );
                    },
                    (topic, content, platform, previousPrompt, variantIndex) ->
                            new PostIllustrationGenerator.GeneratedIllustration("", "", "", false, 0),
                    new LLMConfig()
            );

            orchestrator.generatePost(
                    "Cancel Test", "Chuyên gia", "Tiếng Việt", "", "",
                    true, true, false,
                    new AIAgentOrchestrator.AgentCallback() {
                        @Override public void onStepChanged(int stepIndex, String stepTitle, String agentName) {}
                        @Override public void onStreamFacebookChunk(String fullCurrentText) {}
                        @Override public void onStreamLinkedInChunk(String fullCurrentText) {}
                        @Override public void onCompleted(Post post) {
                            completedCalled.set(true);
                            finishedLatch.countDown();
                        }
                        @Override public void onError(String message) {
                            finishedLatch.countDown();
                        }
                    }
            );

            assertTrue("Sub-agent phải kịp bắt đầu trước khi hủy", startedLatch.await(2, TimeUnit.SECONDS));
            orchestrator.cancel();
            assertTrue(orchestrator.isPipelineCancelled());
            finishedLatch.await(1, TimeUnit.SECONDS);
            assertFalse("Sau khi cancel() không được gọi onCompleted", completedCalled.get());
        } finally {
            outer.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    public void testRetryChannel_isFacebookFalseRetriesThreadsAndPreservesFacebook() throws Exception {
        ExecutorService outer = Executors.newSingleThreadExecutor();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        List<AgentLog> logs = new CopyOnWriteArrayList<>();
        CountDownLatch retryLatch = new CountDownLatch(1);
        AtomicReference<SocialPlatform> retriedPlatform = new AtomicReference<>();
        AtomicReference<Post> resultPost = new AtomicReference<>();

        try {
            AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                    outer,
                    pool,
                    Runnable::run,
                    logs::add,
                    input -> {
                        retriedPlatform.set(input.platform);
                        return new AIAgentOrchestrator.ChannelGenerationResult(
                                input.platform,
                                "Bản Threads mới sắc bén dưới 500 ký tự!",
                                "retry-prompt",
                                30, 15, 45, 0.000009,
                                "gemini-3.1-flash-lite",
                                20L, false, null
                        );
                    },
                    null,
                    new LLMConfig()
            );

            Post existing = new Post();
            existing.setTopic("Mobile AI");
            existing.setTone("Chuyên gia");
            existing.setLanguage("Tiếng Việt");
            existing.setContentFacebook("Nội dung Facebook giữ nguyên hoàn toàn.");
            existing.setContentThreads("Nội dung Threads cũ");

            orchestrator.retryChannel(existing, false, new AIAgentOrchestrator.AgentCallback() {
                @Override public void onStepChanged(int stepIndex, String stepTitle, String agentName) {}
                @Override public void onStreamFacebookChunk(String fullCurrentText) {}
                @Override public void onStreamLinkedInChunk(String fullCurrentText) {}
                @Override public void onCompleted(Post post) {
                    resultPost.set(post);
                    retryLatch.countDown();
                }
                @Override public void onError(String message) {
                    retryLatch.countDown();
                }
            });

            assertTrue(retryLatch.await(3, TimeUnit.SECONDS));
            assertEquals("retryChannel(..., isFacebook=false) phải retry đúng Threads chứ không phải LinkedIn",
                    SocialPlatform.THREADS, retriedPlatform.get());
            assertNotNull(resultPost.get());
            assertEquals("Nội dung Facebook giữ nguyên hoàn toàn.", resultPost.get().getContentFacebook());
            assertEquals("Bản Threads mới sắc bén dưới 500 ký tự!", resultPost.get().getContentThreads());
            assertEquals(Post.STATUS_DRAFT, resultPost.get().getStatus());
            assertFalse(resultPost.get().isUserApproved());

            boolean hasRetryLog = false;
            for (AgentLog log : logs) {
                if (log.getStepName().contains("Retry") && log.getStepName().contains("Threads")) {
                    hasRetryLog = true;
                }
            }
            assertTrue("Phải ghi AgentLog bước Retry Threads", hasRetryLog);
        } finally {
            outer.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    public void testParseGeminiSseLine_extractsDeltasAndUsageMetadata() {
        StringBuilder acc = new StringBuilder();
        AIAgentOrchestrator.SseMeta meta = new AIAgentOrchestrator.SseMeta();

        assertFalse(AIAgentOrchestrator.parseGeminiSseLine("", acc, meta));
        assertFalse(AIAgentOrchestrator.parseGeminiSseLine("event: message", acc, meta));
        assertFalse(AIAgentOrchestrator.parseGeminiSseLine("data: {malformed_json", acc, meta));

        String chunk1 = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Xin chào \"}]}}]}";
        String chunk2 = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"cộng đồng AI!\"}]}}],\"usageMetadata\":{\"promptTokenCount\":42,\"candidatesTokenCount\":18,\"totalTokenCount\":60}}";
        String done = "data: [DONE]";

        assertTrue(AIAgentOrchestrator.parseGeminiSseLine(chunk1, acc, meta));
        assertTrue(AIAgentOrchestrator.parseGeminiSseLine(chunk2, acc, meta));
        assertFalse(AIAgentOrchestrator.parseGeminiSseLine(done, acc, meta));

        assertEquals("Xin chào cộng đồng AI!", acc.toString());
        assertEquals(42, meta.inputTokens);
        assertEquals(18, meta.outputTokens);
        assertEquals(60, meta.totalTokens);
    }

    @Test
    public void testParseOpenAiSseLine_extractsDeltasAndFinalUsageChunk() {
        StringBuilder acc = new StringBuilder();
        AIAgentOrchestrator.SseMeta meta = new AIAgentOrchestrator.SseMeta();

        assertFalse(AIAgentOrchestrator.parseOpenAiSseLine(": keep-alive", acc, meta));
        assertTrue(AIAgentOrchestrator.parseOpenAiSseLine(
                "data: {\"choices\":[{\"delta\":{\"content\":\"Mobile \"}}]}", acc, meta));
        assertTrue(AIAgentOrchestrator.parseOpenAiSseLine(
                "data: {\"choices\":[{\"delta\":{\"content\":\"Multi-Agent\"}}]}", acc, meta));
        // Chunk usage cuối cùng thường có choices: [] và usage object
        assertFalse(AIAgentOrchestrator.parseOpenAiSseLine(
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":25,\"total_tokens\":125}}", acc, meta));
        assertFalse(AIAgentOrchestrator.parseOpenAiSseLine("data: [DONE]", acc, meta));

        assertEquals("Mobile Multi-Agent", acc.toString());
        assertEquals(100, meta.inputTokens);
        assertEquals(25, meta.outputTokens);
        assertEquals(125, meta.totalTokens);
    }

    @Test
    public void testPackagingRulesAndTrimming_enforcesThreads500CharLimitAndSafety() {
        StringBuilder longThreads = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            longThreads.append("Đây là một câu chia sẻ kiến thức AI rất dài. ");
        }
        assertTrue(PostReviewPolicy.countCharacters(longThreads.toString()) > 500);

        AIAgentOrchestrator.PackagingResult result = AIAgentOrchestrator.enforceChannelPackagingRules(
                "Bài Facebook bình thường về công nghệ.",
                longThreads.toString(),
                "",
                true,
                true,
                false
        );

        assertTrue(result.threadsTrimmed);
        assertTrue("Threads sau packaging phải <= 500 code points",
                PostReviewPolicy.countCharacters(result.threadsContent) <= PostReviewPolicy.THREADS_CHAR_LIMIT);
        assertFalse(result.hasSafetyWarning);
        assertTrue(result.auditReport.contains("Đã tự rút gọn <= 500"));
        assertTrue(result.auditReport.contains("DRAFT (userApproved = false)"));

        AIAgentOrchestrator.PackagingResult unsafe = AIAgentOrchestrator.enforceChannelPackagingRules(
                "Quảng cáo làm giàu cấp tốc cam kết 100% lợi nhuận!",
                "Ngắn gọn thôi.",
                "",
                true,
                true,
                false
        );
        assertTrue(unsafe.hasSafetyWarning);
    }

    @Test
    public void testBriefSynthesisOutlineCostAndChannelImageDimensions() {
        String brief = AIAgentOrchestrator.synthesizeStrategicBrief(
                "Agentic Workflow", "Chia sẻ kiến thức", "Sinh viên", "Chuyên gia", "Tiếng Việt", true, true, false
        );
        assertTrue(brief.contains("Agentic Workflow"));
        assertTrue(brief.contains("Chia sẻ kiến thức"));
        assertTrue(brief.contains("Sinh viên"));
        assertTrue(brief.contains("16:9"));
        assertTrue(brief.contains("1:1"));

        String outlineVi = AIAgentOrchestrator.buildStructuredOutline(
                "AI Agents", "Bán hàng / CTA", "Doanh nghiệp", "Chuyên gia", "Tiếng Việt", true, true
        );
        String outlineEn = AIAgentOrchestrator.buildStructuredOutline(
                "AI Agents", "Sharing insights", "Developers", "Concise", "English", true, false
        );
        assertTrue(outlineVi.contains("Doanh nghiệp"));
        assertTrue(outlineEn.contains("Developers"));

        assertEquals(0.0, AIAgentOrchestrator.estimateCostUsd("gemini-3.1-flash-lite", 0, 0, 0), 0.000001);
        double geminiCost = AIAgentOrchestrator.estimateCostUsd("gemini-3.1-flash-lite", 1000, 500, 1500);
        double claudeCost = AIAgentOrchestrator.estimateCostUsd("anthropic/claude-3.5-sonnet", 1000, 500, 1500);
        assertTrue(geminiCost > 0.0);
        assertEquals("Unsupported provider/model pricing must remain unknown",-1.0,claudeCost,0.0);
        assertEquals(0.001,geminiCost,0.000000001);

        assertArrayEquals(new int[]{1024, 1024}, VisualImageService.resolveImageDimensions("Threads"));
        assertArrayEquals(new int[]{1200, 675}, VisualImageService.resolveImageDimensions("Facebook"));

        String[] defaultChain = AIAgentOrchestrator.resolveGeminiModelsToTry(AIAgentOrchestrator.PRIMARY_GEMINI_MODEL);
        assertEquals(4, defaultChain.length);
        assertEquals(AIAgentOrchestrator.PRIMARY_GEMINI_MODEL, defaultChain[0]);
        assertEquals("gemini-3.5-flash-lite", defaultChain[1]);

        String[] customChain = AIAgentOrchestrator.resolveGeminiModelsToTry("gemini-2.5-pro");
        assertEquals(5, customChain.length);
        assertEquals("gemini-2.5-pro", customChain[0]);
    }
}
