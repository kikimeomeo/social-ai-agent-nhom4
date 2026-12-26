package com.tuankiet.myapplication;

import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.ui.home.HomeFragment;
import com.tuankiet.myapplication.ui.preview.PreviewDialogFragment;
import com.tuankiet.myapplication.util.LlmBudgetManager;
import com.tuankiet.myapplication.util.LlmFailoverHelper;

import org.junit.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class Issue77IntegrationPolishTest {

    @Test
    public void orchestratorBudgetGate_distinguishesAllowedWarningAndBlocked() {
        LlmBudgetManager.Status allowed = LlmBudgetManager.evaluate(
                500, 1000, new BigDecimal("0.50"), new BigDecimal("5.00"));
        assertEquals(LlmBudgetManager.Level.ALLOWED, AIAgentOrchestrator.evaluateBudgetGate(allowed));

        LlmBudgetManager.Status warning = LlmBudgetManager.evaluate(
                800, 1000, new BigDecimal("0.50"), new BigDecimal("5.00"));
        assertEquals(LlmBudgetManager.Level.WARNING, AIAgentOrchestrator.evaluateBudgetGate(warning));

        LlmBudgetManager.Status blocked = LlmBudgetManager.evaluate(
                1000, 1000, new BigDecimal("0.50"), new BigDecimal("5.00"));
        assertEquals(LlmBudgetManager.Level.BLOCKED, AIAgentOrchestrator.evaluateBudgetGate(blocked));
    }

    @Test
    public void orchestratorFailover_extractsHttpStatusAndSelectsBackupModel() {
        IOException rateLimited = new AIAgentOrchestrator.HttpStatusIOException(429, "Gemini: quota exceeded");
        assertEquals(429, AIAgentOrchestrator.extractHttpStatusCode(rateLimited));
        assertTrue(LlmFailoverHelper.eligibleStatus(AIAgentOrchestrator.extractHttpStatusCode(rateLimited)));

        IOException wrapped503 = new IOException("Wrapper", new AIAgentOrchestrator.HttpStatusIOException(503, "Service unavailable"));
        assertEquals(503, AIAgentOrchestrator.extractHttpStatusCode(wrapped503));

        IOException parsedMsg = new IOException("Upstream error HTTP 502 Bad Gateway");
        assertEquals(502, AIAgentOrchestrator.extractHttpStatusCode(parsedMsg));

        IOException badReq = new AIAgentOrchestrator.HttpStatusIOException(400, "Invalid arg");
        assertEquals(400, AIAgentOrchestrator.extractHttpStatusCode(badReq));
        assertFalse(LlmFailoverHelper.eligibleStatus(400));

        LLMConfig gemini = new LLMConfig(LLMConfig.PROVIDER_GEMINI, "gem-key", false, 0, 0.0,
                "gemini-2.5-flash-lite", "gemini-comment", "gemini-image");
        LLMConfig groq = new LLMConfig(LLMConfig.PROVIDER_GROQ, "gsk-key", false, 0, 0.0,
                "llama-3.3-70b-versatile", "llama-comment", "llama-image");
        LLMConfig openRouter = new LLMConfig(LLMConfig.PROVIDER_OPENROUTER, "or-key", false, 0, 0.0,
                "openrouter/free", "openrouter/free", "openrouter/free");

        Set<String> attempted = new HashSet<>(Collections.singletonList(LLMConfig.PROVIDER_GEMINI));
        LLMConfig backup1 = LlmFailoverHelper.select(429, LLMConfig.PROVIDER_GEMINI, Arrays.asList(gemini, groq, openRouter), attempted);
        assertNotNull(backup1);
        assertEquals(LLMConfig.PROVIDER_GROQ, backup1.getProvider());
        assertEquals("llama-3.3-70b-versatile", AIAgentOrchestrator.resolveFailoverModel(backup1, gemini, "gemini-2.5-flash-lite"));
        assertEquals("llama-comment", AIAgentOrchestrator.resolveFailoverModel(backup1, gemini, "gemini-comment"));
        assertEquals("llama-image", AIAgentOrchestrator.resolveFailoverModel(backup1, gemini, "gemini-image"));

        attempted.add(LLMConfig.PROVIDER_GROQ);
        LLMConfig backup2 = LlmFailoverHelper.select(503, LLMConfig.PROVIDER_GROQ, Arrays.asList(gemini, groq, openRouter), attempted);
        assertNotNull(backup2);
        assertEquals(LLMConfig.PROVIDER_OPENROUTER, backup2.getProvider());

        attempted.add(LLMConfig.PROVIDER_OPENROUTER);
        assertNull(LlmFailoverHelper.select(503, LLMConfig.PROVIDER_OPENROUTER, Arrays.asList(gemini, groq, openRouter), attempted));
    }

    @Test
    public void manualRetry_resetsFailedChannelAndRetryCountWhileKeepingPublishedChannel() {
        Post partialFailed = new Post();
        partialFailed.setTargetFacebook(true);
        partialFailed.setTargetThreads(true);
        partialFailed.setPublishedFacebook(true);
        partialFailed.setFbChannelStatus(Post.STATUS_PUBLISHED);
        partialFailed.setPublishedThreads(false);
        partialFailed.setThreadsChannelStatus(Post.STATUS_FAILED);
        partialFailed.setThreadsError("HTTP 429 rate limited");
        partialFailed.setStatus(Post.STATUS_FAILED);
        partialFailed.setRetryCount(3);
        partialFailed.setPublishError("Threads failed");

        HomeFragment.preparePostForManualRetry(partialFailed);

        assertTrue(partialFailed.isUserApproved());
        assertEquals(Post.STATUS_PENDING, partialFailed.getStatus());
        assertEquals(0, partialFailed.getRetryCount());
        assertNull(partialFailed.getPublishError());
        assertEquals(Post.STATUS_PUBLISHED, partialFailed.getFbChannelStatus());
        assertEquals(Post.STATUS_PENDING, partialFailed.getThreadsChannelStatus());
        assertNull(partialFailed.getThreadsError());
    }

    @Test
    public void homeThreadsHandle_neverShowsBareAtSignWhenDisconnected() {
        assertEquals("Threads", HomeFragment.resolveThreadsDisplayHandle(false, "", ""));
        assertEquals("Threads", HomeFragment.resolveThreadsDisplayHandle(false, null, "   "));
        assertEquals("Threads", HomeFragment.resolveThreadsDisplayHandle(false, null, "@"));
        assertEquals("@my_brand", HomeFragment.resolveThreadsDisplayHandle(true, "my_brand", ""));
        assertEquals("@my_brand", HomeFragment.resolveThreadsDisplayHandle(true, "@my_brand", ""));
        assertEquals("@stored_handle", HomeFragment.resolveThreadsDisplayHandle(false, "", "stored_handle"));
    }

    @Test
    public void homeFacebookDisplayState_honorsDedicatedPageExpiry() {
        assertEquals(
                HomeFragment.ChannelDisplayState.CONNECTED,
                HomeFragment.resolveFacebookDisplayState("oauth_tok", "dedicated_page_tok", false, true, false, false)
        );
        assertEquals(
                HomeFragment.ChannelDisplayState.EXPIRED,
                HomeFragment.resolveFacebookDisplayState("oauth_tok", "dedicated_page_tok", true, false, true, false)
        );
    }

    @Test
    public void previewCloseGuard_neverOverwritesBackgroundPublishedPost() {
        Post workingPending = new Post();
        workingPending.setId(42L);
        workingPending.setTargetFacebook(true);
        workingPending.setPublishedFacebook(false);
        workingPending.setStatus(Post.STATUS_PENDING);

        Post dbPublished = new Post();
        dbPublished.setId(42L);
        dbPublished.setTargetFacebook(true);
        dbPublished.setPublishedFacebook(true);
        dbPublished.setFbChannelStatus(Post.STATUS_PUBLISHED);
        dbPublished.setStatus(Post.STATUS_PUBLISHED);

        assertTrue(PreviewDialogFragment.shouldSkipPersistOnClose(workingPending, dbPublished));

        Post dbPublishing = new Post();
        dbPublishing.setId(42L);
        dbPublishing.setStatus(Post.STATUS_PUBLISHING);
        assertTrue(PreviewDialogFragment.shouldSkipPersistOnClose(workingPending, dbPublishing));

        Post dbStillDraft = new Post();
        dbStillDraft.setId(42L);
        dbStillDraft.setTargetFacebook(true);
        dbStillDraft.setStatus(Post.STATUS_DRAFT);
        assertFalse(PreviewDialogFragment.shouldSkipPersistOnClose(workingPending, dbStillDraft));
    }
}
