package com.tuankiet.myapplication.agent;

import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class PostReviewPolicyTest {

    private static String repeatChar(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    // --- 1. Accurate Character Counting (Threads 500 & Facebook 63,206) ---

    @Test
    public void charCounter_enforcesExactThreads500Boundary() {
        PostReviewPolicy.CharCountResult empty = PostReviewPolicy.evaluateCharCount("", SocialPlatform.THREADS);
        assertEquals(0, empty.count);
        assertEquals(500, empty.limit);
        assertTrue(empty.isEmpty);
        assertFalse(empty.isOverLimit);

        String exact500 = repeatChar('a', 500);
        PostReviewPolicy.CharCountResult atLimit = PostReviewPolicy.evaluateCharCount(exact500, SocialPlatform.THREADS);
        assertEquals(500, atLimit.count);
        assertEquals(0, atLimit.remaining);
        assertEquals(0, atLimit.overflow);
        assertFalse(atLimit.isOverLimit);
        assertTrue(atLimit.isNearLimit);

        String over501 = repeatChar('a', 501);
        PostReviewPolicy.CharCountResult over = PostReviewPolicy.evaluateCharCount(over501, SocialPlatform.THREADS);
        assertEquals(501, over.count);
        assertEquals(1, over.overflow);
        assertTrue(over.isOverLimit);
        assertTrue(over.formattedCounter.contains("501 / 500"));
        assertTrue(over.formattedCounter.contains("Vượt Threads 1"));
    }

    @Test
    public void charCounter_enforcesExactFacebook63206Boundary() {
        String exactFb = repeatChar('b', PostReviewPolicy.FACEBOOK_CHAR_LIMIT);
        PostReviewPolicy.CharCountResult atLimit = PostReviewPolicy.evaluateCharCount(exactFb, SocialPlatform.FACEBOOK);
        assertEquals(63206, atLimit.count);
        assertEquals(63206, atLimit.limit);
        assertFalse(atLimit.isOverLimit);
        assertTrue(atLimit.formattedCounter.contains("63,206"));

        String overFb = repeatChar('b', PostReviewPolicy.FACEBOOK_CHAR_LIMIT + 5);
        PostReviewPolicy.CharCountResult over = PostReviewPolicy.evaluateCharCount(overFb, SocialPlatform.FACEBOOK);
        assertTrue(over.isOverLimit);
        assertEquals(5, over.overflow);
        assertTrue(over.formattedCounter.contains("Facebook"));
    }

    @Test
    public void charCounter_countsUnicodeEmojisVietnameseAndCrlfAccurately() {
        // 🚀 and 🧵 are surrogate pairs in UTF-16 (length() == 2 each) but 1 Unicode character each
        String withEmojis = "Xin chào 🚀🧵";
        assertEquals(11, PostReviewPolicy.countCharacters(withEmojis));

        // CRLF should be counted as a single newline character, not 2
        String withCrlf = "Dòng 1\r\nDòng 2";
        assertEquals(13, PostReviewPolicy.countCharacters(withCrlf));
    }

    // --- 2. Human-in-the-loop Safety Gate (Agent MUST NEVER auto-publish) ---

    @Test
    public void safetyGate_strictlyBlocksPublishingWithoutExplicitHumanApproval() {
        Post draft = new Post();
        draft.setTargetFacebook(true);
        draft.setTargetThreads(true);
        draft.setContentFacebook("Bài viết Facebook hợp lệ cho cộng đồng AI.");
        draft.setContentThreads("Bài viết Threads ngắn gọn hợp lệ.");
        draft.setStatus(Post.STATUS_DRAFT);
        // Default post.isUserApproved() MUST be false
        assertFalse(draft.isUserApproved());

        // Even if someone passes explicitHumanApproval=false, gate MUST block
        PostReviewPolicy.PublishGateResult agentAttempt = PostReviewPolicy.evaluatePublishGate(draft, false);
        assertFalse(agentAttempt.allowed);
        assertEquals(PostReviewPolicy.CODE_MISSING_HUMAN_APPROVAL, agentAttempt.code);

        // Even if explicitHumanApproval=true, if post.isUserApproved() is still false, gate MUST block
        PostReviewPolicy.PublishGateResult unapprovedPostAttempt = PostReviewPolicy.evaluatePublishGate(draft, true);
        assertFalse(unapprovedPostAttempt.allowed);
        assertEquals(PostReviewPolicy.CODE_MISSING_HUMAN_APPROVAL, unapprovedPostAttempt.code);

        // Single-channel gate also blocks without explicit human approval
        PostReviewPolicy.PublishGateResult singleAgentAttempt =
                PostReviewPolicy.evaluateSingleChannelPublishGate("Bài viết", SocialPlatform.THREADS, false);
        assertFalse(singleAgentAttempt.allowed);
        assertEquals(PostReviewPolicy.CODE_MISSING_HUMAN_APPROVAL, singleAgentAttempt.code);
    }

    @Test
    public void safetyGate_blocksThreadsOver500EvenWhenUserApproved() {
        Post post = new Post();
        post.setTargetFacebook(true);
        post.setTargetThreads(true);
        post.setContentFacebook("Nội dung Facebook hợp lệ.");
        post.setContentThreads(repeatChar('x', 520));
        post.setUserApproved(true);

        PostReviewPolicy.PublishGateResult result = PostReviewPolicy.evaluatePublishGate(post, true);
        assertFalse(result.allowed);
        assertEquals(PostReviewPolicy.CODE_THREADS_LIMIT_EXCEEDED, result.code);
        assertTrue(result.blockReason.contains("520"));
        assertTrue(result.blockReason.contains("500"));
    }

    @Test
    public void safetyGate_allowsApprovedValidMultiChannelPostAndSurfacesSafetyWarnings() {
        Post post = new Post();
        post.setTargetFacebook(true);
        post.setTargetThreads(true);
        post.setContentFacebook("Theo thống kê năm 2026, AI Agent tăng 300% năng suất làm việc.");
        post.setContentThreads("AI Agent giúp tiết kiệm thời gian mỗi ngày. Bạn nghĩ sao? 👇");
        post.setUserApproved(true);

        PostReviewPolicy.PublishGateResult result = PostReviewPolicy.evaluatePublishGate(post, true);
        assertTrue(result.allowed);
        assertEquals(PostReviewPolicy.CODE_APPROVED_READY, result.code);
        assertTrue("Unsourced statistics should surface a human review warning", result.hasSafetyWarning);
        assertNotNull(result.safetyWarningMessage);
    }

    @Test
    public void safetyChecker_detectsPiiAndRiskyClaims() {
        PostReviewPolicy.SafetyCheckResult piiCheck = PostReviewPolicy.checkPostSafety(
                "Liên hệ ngay số 0912345678 hoặc email admin@company.vn để nhận tài liệu."
        );
        assertTrue(piiCheck.hasWarning);
        assertTrue(piiCheck.isHighRisk());
        assertEquals(PostReviewPolicy.SEVERITY_DANGER, piiCheck.severity);
        assertTrue(piiCheck.warningMessage.contains("PII"));

        PostReviewPolicy.SafetyCheckResult scamCheck = PostReviewPolicy.checkPostSafety(
                "Tham gia ngay khóa học làm giàu cấp tốc cam kết 100% lợi nhuận!"
        );
        assertTrue(scamCheck.hasWarning);
        assertTrue(scamCheck.isHighRisk());
        assertEquals(PostReviewPolicy.SEVERITY_DANGER, scamCheck.severity);
    }

    @Test
    public void safetyPreCheck_distinguishesYellowWarningFromRedDangerAndCleanText() {
        // 1. Unsourced statistics -> Yellow warning (SEVERITY_WARNING)
        PostReviewPolicy.SafetyCheckResult unsourcedStats = PostReviewPolicy.checkPostSafety(
                "87% doanh nghiệp áp dụng AI tăng 250% hiệu suất trong năm nay."
        );
        assertTrue(unsourcedStats.hasWarning);
        assertFalse(unsourcedStats.isHighRisk());
        assertEquals(PostReviewPolicy.SEVERITY_WARNING, unsourcedStats.severity);

        // 2. Properly cited statistics -> No warning (SEVERITY_NONE)
        PostReviewPolicy.SafetyCheckResult citedStats = PostReviewPolicy.checkPostSafety(
                "Theo báo cáo năm 2026 (nguồn: McKinsey Digital), 87% doanh nghiệp đã thử nghiệm AI."
        );
        assertFalse(citedStats.hasWarning);
        assertEquals(PostReviewPolicy.SEVERITY_NONE, citedStats.severity);

        // 3. Profanity / offensive language -> Red danger (SEVERITY_DANGER)
        PostReviewPolicy.SafetyCheckResult profanityCheck = PostReviewPolicy.checkPostSafety(
                "Nội dung rác rưởi và ngu xuẩn không thể chấp nhận."
        );
        assertTrue(profanityCheck.hasWarning);
        assertTrue(profanityCheck.isHighRisk());
        assertEquals(PostReviewPolicy.SEVERITY_DANGER, profanityCheck.severity);
    }

    @Test
    public void charCounter_enforcesNearLimitThresholdsAndNullSafetyAcrossPlatforms() {
        PostReviewPolicy.CharCountResult nullFb = PostReviewPolicy.evaluateCharCount(null, SocialPlatform.FACEBOOK);
        assertEquals(0, nullFb.count);
        assertTrue(nullFb.isEmpty);
        assertFalse(nullFb.isNearLimit);
        assertFalse(nullFb.isOverLimit);

        // Threads near-limit starts at 90% of 500 = 450 chars
        PostReviewPolicy.CharCountResult threads449 = PostReviewPolicy.evaluateCharCount(repeatChar('t', 449), SocialPlatform.THREADS);
        assertFalse(threads449.isNearLimit);
        assertFalse(threads449.isOverLimit);

        PostReviewPolicy.CharCountResult threads450 = PostReviewPolicy.evaluateCharCount(repeatChar('t', 450), SocialPlatform.THREADS);
        assertTrue(threads450.isNearLimit);
        assertFalse(threads450.isOverLimit);
        assertEquals(50, threads450.remaining);

        // Facebook near-limit starts at floor(63206 * 0.90) = 56885 chars
        PostReviewPolicy.CharCountResult fbNear = PostReviewPolicy.evaluateCharCount(repeatChar('f', 56885), SocialPlatform.FACEBOOK);
        assertTrue(fbNear.isNearLimit);
        assertFalse(fbNear.isOverLimit);
    }

    @Test
    public void hookOptions_generatesParsesThreeDistinctStylesAndReplacesOpeningHookSafely() {
        java.util.List<PostReviewPolicy.HookOption> demoHooks = PostReviewPolicy.generateDemoHookOptions(
                "On-Device AI trên Android",
                "Mở đầu cũ đơn điệu.\n\nThân bài phân tích 3 lợi ích cốt lõi.\n#Android #AI",
                SocialPlatform.THREADS,
                "Tiếng Việt"
        );
        assertEquals(3, demoHooks.size());
        assertEquals(PostReviewPolicy.HOOK_STYLE_SHOCK, demoHooks.get(0).styleCode);
        assertEquals(PostReviewPolicy.HOOK_STYLE_QUESTION, demoHooks.get(1).styleCode);
        assertEquals(PostReviewPolicy.HOOK_STYLE_DATA, demoHooks.get(2).styleCode);

        String llmJson = "```json\n" +
                "{\n" +
                "  \"shock\": \"⚡ Đừng viết thêm 1 dòng code AI nào trước khi biết điều này!\",\n" +
                "  \"question\": \"❓ Vì sao ứng dụng AI của bạn ngốn pin gấp 3 lần bình thường?\",\n" +
                "  \"data\": \"📊 Theo Google I/O (nguồn: Android Dev), chạy model cục bộ giảm 60% độ trễ.\"\n" +
                "}\n" +
                "```";
        java.util.List<PostReviewPolicy.HookOption> parsed = PostReviewPolicy.parseHookOptionsOutput(
                llmJson, "On-Device AI", "Nội dung gốc", SocialPlatform.FACEBOOK, "Tiếng Việt"
        );
        assertEquals(3, parsed.size());
        assertTrue(parsed.get(0).hookText.contains("Đừng viết thêm"));
        assertTrue(parsed.get(1).hookText.contains("Vì sao"));
        assertTrue(parsed.get(2).hookText.contains("60%"));

        String originalPost = "Mở đầu cũ đơn điệu.\n\nThân bài phân tích 3 lợi ích cốt lõi.\n#Android #AI";
        String replaced = PostReviewPolicy.applyHookToPost(
                originalPost, parsed.get(1).hookText, SocialPlatform.THREADS
        );
        assertTrue(replaced.startsWith(parsed.get(1).hookText));
        assertFalse(replaced.contains("Mở đầu cũ đơn điệu."));
        assertTrue(replaced.contains("Thân bài phân tích 3 lợi ích cốt lõi."));
        assertTrue(PostReviewPolicy.countCharacters(replaced) <= PostReviewPolicy.THREADS_CHAR_LIMIT);
    }

    // --- 3. Real LLM Rewrite Prompting, Output Sanitization & Partial-Section Replacement ---

    @Test
    public void rewritePrompts_includeInstructionPlatformConstraintsAndSelectedSection() {
        String shorterThreadsPrompt = PostReviewPolicy.buildRewriteUserPrompt(
                "Đoạn 1 dài.\n\nĐoạn 2 rất dài cần rút gọn lại.",
                "Đoạn 2 rất dài cần rút gọn lại.",
                PostReviewPolicy.REWRITE_SHORTER,
                SocialPlatform.THREADS,
                "Tiếng Việt"
        );
        assertTrue(shorterThreadsPrompt.contains("500 ký tự"));
        assertTrue(shorterThreadsPrompt.contains("ĐOẠN CẦN VIẾT LẠI"));
        assertTrue(shorterThreadsPrompt.contains("Đoạn 2 rất dài"));

        String formalFbPrompt = PostReviewPolicy.buildRewriteUserPrompt(
                "Anh em ơi tool này ngon lắm!",
                null,
                PostReviewPolicy.REWRITE_FORMAL,
                SocialPlatform.FACEBOOK,
                "Tiếng Việt"
        );
        assertTrue(formalFbPrompt.contains("trang trọng"));
        assertTrue(formalFbPrompt.contains("Facebook Page"));

        String hookPrompt = PostReviewPolicy.buildRewriteUserPrompt(
                "Hôm nay nói về AI.\n\nAI đang thay đổi mọi thứ.",
                null,
                PostReviewPolicy.REWRITE_HOOK,
                SocialPlatform.THREADS,
                "Tiếng Việt"
        );
        assertTrue(hookPrompt.contains("Hook"));
    }

    @Test
    public void sanitizeLlmRewriteOutput_cleansCodeFencesPreambleQuotesAndEnforcesThreadsShorterLimit() {
        String messy = "```text\nDưới đây là bản viết lại:\n\"Nội dung sạch sẽ và súc tích hơn.\"\n```";
        String cleaned = PostReviewPolicy.sanitizeLlmRewriteOutput(
                messy, SocialPlatform.FACEBOOK, PostReviewPolicy.REWRITE_FORMAL
        );
        assertEquals("Nội dung sạch sẽ và súc tích hơn.", cleaned);

        String tooLongThreads = repeatChar('a', 600);
        String capped = PostReviewPolicy.sanitizeLlmRewriteOutput(
                tooLongThreads, SocialPlatform.THREADS, PostReviewPolicy.REWRITE_SHORTER
        );
        assertTrue(PostReviewPolicy.countCharacters(capped) <= PostReviewPolicy.THREADS_CHAR_LIMIT);
    }

    @Test
    public void applySectionReplacement_splicesSelectedParagraphWithoutCorruptingSurroundingText() {
        String original = "Mở đầu hay.\n\nĐoạn giữa hơi dài dòng.\n\nKết bài CTA.";
        int start = original.indexOf("Đoạn giữa");
        int end = start + "Đoạn giữa hơi dài dòng.".length();
        String updated = PostReviewPolicy.applySectionReplacement(original, start, end, "Đoạn giữa súc tích.");
        assertEquals("Mở đầu hay.\n\nĐoạn giữa súc tích.\n\nKết bài CTA.", updated);
    }

    @Test
    public void demoRewrite_handlesShorterFormalAndHookWithinThreadsLimit() {
        String longThreads = repeatChar('a', 260) + "\n\n" + repeatChar('b', 280);
        String shorter = PostReviewPolicy.rewriteLocallyForDemo(
                longThreads, PostReviewPolicy.REWRITE_SHORTER, SocialPlatform.THREADS, "Tiếng Việt"
        );
        assertTrue(PostReviewPolicy.countCharacters(shorter) <= PostReviewPolicy.THREADS_CHAR_LIMIT);
        assertTrue(PostReviewPolicy.countCharacters(shorter) < PostReviewPolicy.countCharacters(longThreads));

        String formal = PostReviewPolicy.rewriteLocallyForDemo(
                "Anh em ơi AI năm nay đỉnh quá 🔥", PostReviewPolicy.REWRITE_FORMAL, SocialPlatform.FACEBOOK, "Tiếng Việt"
        );
        assertTrue(formal.contains("quý độc giả") || formal.contains("Kính gửi"));
        assertFalse(formal.contains("🔥"));

        String hook = PostReviewPolicy.rewriteLocallyForDemo(
                "Mở đầu cũ.\n\nThân bài quan trọng giữ nguyên.", PostReviewPolicy.REWRITE_HOOK, SocialPlatform.FACEBOOK, "Tiếng Việt"
        );
        assertTrue(hook.contains("Thân bài quan trọng giữ nguyên."));
        assertFalse(hook.startsWith("Mở đầu cũ."));
    }

    // --- 4. Image Regeneration Prompt Diversity ---

    @Test
    public void imagePromptGenerator_producesDistinctConceptsAcrossVariantsAndPlatforms() {
        String v0 = PostReviewPolicy.buildFallbackImagePrompt("AI 2026", "Nội dung bài viết", SocialPlatform.FACEBOOK, 0);
        String v1 = PostReviewPolicy.buildFallbackImagePrompt("AI 2026", "Nội dung bài viết", SocialPlatform.FACEBOOK, 1);
        String threadsV1 = PostReviewPolicy.buildFallbackImagePrompt("AI 2026", "Nội dung bài viết", SocialPlatform.THREADS, 1);

        assertNotEquals(v0, v1);
        assertTrue(v0.contains("16:9"));
        assertTrue(threadsV1.contains("1:1"));

        String llmPrompt = PostReviewPolicy.buildImagePromptUserPrompt("AI 2026", "Nội dung", SocialPlatform.THREADS, v0, 1);
        assertTrue(llmPrompt.contains("DIFFERENT"));
        assertTrue(llmPrompt.contains("1:1 square"));
    }

    @Test
    public void partialChannelFailure_unlocksFailedTabWhileKeepingPublishedTabReadOnly() {
        Post partialFailed = new Post();
        partialFailed.setId(42L);
        partialFailed.setTargetFacebook(true);
        partialFailed.setTargetThreads(true);
        partialFailed.setContentFacebook("Bài đăng Facebook đã xuất bản thành công.");
        partialFailed.setContentThreads(repeatChar('t', 530));
        partialFailed.setPublishedFacebook(true);
        partialFailed.setFbChannelStatus(Post.STATUS_PUBLISHED);
        partialFailed.setPublishedThreads(false);
        partialFailed.setThreadsChannelStatus(Post.STATUS_FAILED);
        partialFailed.setStatus(Post.STATUS_FAILED);

        assertFalse(PostReviewPolicy.areAllTargetChannelsPublished(partialFailed));
        assertFalse("Whole post must NOT be locked when Threads failed", PostReviewPolicy.isPostReadOnly(partialFailed));
        assertTrue("Published Facebook tab must stay Read-Only", PostReviewPolicy.isChannelReadOnly(partialFailed, SocialPlatform.FACEBOOK));
        assertFalse("Failed Threads tab must be unlocked for editing & retry", PostReviewPolicy.isChannelReadOnly(partialFailed, SocialPlatform.THREADS));

        // Publish gate blocks retry while failed Threads content still exceeds 500 chars
        partialFailed.setUserApproved(true);
        PostReviewPolicy.PublishGateResult blockedRetry = PostReviewPolicy.evaluatePublishGate(partialFailed, true);
        assertFalse(blockedRetry.allowed);
        assertEquals(PostReviewPolicy.CODE_THREADS_LIMIT_EXCEEDED, blockedRetry.code);

        // Once user shortens Threads content <= 500 chars, publish gate allows retrying Threads
        partialFailed.setContentThreads("Bản Threads đã rút gọn gọn gàng dưới 500 ký tự để đăng lại.");
        PostReviewPolicy.PublishGateResult allowedRetry = PostReviewPolicy.evaluatePublishGate(partialFailed, true);
        assertTrue(allowedRetry.allowed);
        assertEquals(PostReviewPolicy.CODE_APPROVED_READY, allowedRetry.code);

        // Once Threads also publishes, the entire post becomes Read-Only
        partialFailed.setPublishedThreads(true);
        partialFailed.setThreadsChannelStatus(Post.STATUS_PUBLISHED);
        partialFailed.setStatus(Post.STATUS_PUBLISHED);
        assertTrue(PostReviewPolicy.areAllTargetChannelsPublished(partialFailed));
        assertTrue(PostReviewPolicy.isPostReadOnly(partialFailed));
        assertTrue(PostReviewPolicy.isChannelReadOnly(partialFailed, SocialPlatform.THREADS));
    }

    @Test
    public void canDeletePost_allowsOnlySavedDraftAndFailedPosts() {
        Post unsavedDraft = new Post();
        unsavedDraft.setId(0L);
        unsavedDraft.setStatus(Post.STATUS_DRAFT);
        assertFalse(PostReviewPolicy.canDeletePost(unsavedDraft));

        Post savedDraft = new Post();
        savedDraft.setId(10L);
        savedDraft.setStatus(Post.STATUS_DRAFT);
        savedDraft.setTargetFacebook(true);
        assertTrue(PostReviewPolicy.canDeletePost(savedDraft));

        Post savedFailedUnpublished = new Post();
        savedFailedUnpublished.setId(11L);
        savedFailedUnpublished.setStatus(Post.STATUS_FAILED);
        savedFailedUnpublished.setTargetFacebook(true);
        savedFailedUnpublished.setTargetThreads(true);
        savedFailedUnpublished.setPublishedFacebook(false);
        savedFailedUnpublished.setPublishedThreads(false);
        assertTrue(PostReviewPolicy.canDeletePost(savedFailedUnpublished));

        Post partialPublishedFailed = new Post();
        partialPublishedFailed.setId(14L);
        partialPublishedFailed.setStatus(Post.STATUS_FAILED);
        partialPublishedFailed.setTargetFacebook(true);
        partialPublishedFailed.setTargetThreads(true);
        partialPublishedFailed.setPublishedFacebook(true);
        partialPublishedFailed.setPublishedThreads(false);
        assertFalse(PostReviewPolicy.canDeletePost(partialPublishedFailed));

        Post fullyPublished = new Post();
        fullyPublished.setId(12L);
        fullyPublished.setStatus(Post.STATUS_PUBLISHED);
        fullyPublished.setTargetFacebook(true);
        fullyPublished.setPublishedFacebook(true);
        assertFalse(PostReviewPolicy.canDeletePost(fullyPublished));

        Post pendingQueue = new Post();
        pendingQueue.setId(13L);
        pendingQueue.setStatus(Post.STATUS_PENDING);
        pendingQueue.setTargetThreads(true);
        assertFalse(PostReviewPolicy.canDeletePost(pendingQueue));
    }

    @Test
    public void asyncRewriteTabGuard_preventsMutatingReadOnlyChannelAfterTabSwitch() {
        Post partialFailed = new Post();
        partialFailed.setId(55L);
        partialFailed.setTargetFacebook(true);
        partialFailed.setTargetThreads(true);
        partialFailed.setPublishedFacebook(true);
        partialFailed.setFbChannelStatus(Post.STATUS_PUBLISHED);
        partialFailed.setPublishedThreads(false);
        partialFailed.setThreadsChannelStatus(Post.STATUS_FAILED);
        partialFailed.setStatus(Post.STATUS_FAILED);

        // Threads is editable; Facebook is read-only
        assertTrue(PostReviewPolicy.canApplyAsyncRewriteToChannel(partialFailed, SocialPlatform.THREADS));
        assertFalse(PostReviewPolicy.canApplyAsyncRewriteToChannel(partialFailed, SocialPlatform.FACEBOOK));

        // While user stays on Threads tab, editor UI should bind the Threads rewrite result
        assertTrue(PostReviewPolicy.shouldBindAsyncRewriteToEditor(
                partialFailed, SocialPlatform.THREADS, SocialPlatform.THREADS
        ));

        // If user switched to Read-Only Facebook tab while Threads AI request was in flight,
        // result can still save to Threads model but MUST NOT bind to Facebook editor / show Hook/Undo on Facebook tab
        assertFalse(PostReviewPolicy.shouldBindAsyncRewriteToEditor(
                partialFailed, SocialPlatform.THREADS, SocialPlatform.FACEBOOK
        ));
        assertFalse(PostReviewPolicy.shouldBindAsyncRewriteToEditor(
                partialFailed, SocialPlatform.FACEBOOK, SocialPlatform.FACEBOOK
        ));
    }
}
