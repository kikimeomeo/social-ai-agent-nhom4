package com.tuankiet.myapplication;

import com.tuankiet.myapplication.agent.AIAgentOrchestrator;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.ui.create.CreatePostFragment;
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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

    @Test
    public void geminiModelFallback_preservesFailoverEligibleErrorOverLater404OrEmpty() {
        IOException rateLimited = new AIAgentOrchestrator.HttpStatusIOException(429, "Gemini (primary): quota exceeded");
        IOException later404 = new AIAgentOrchestrator.HttpStatusIOException(404, "Gemini (fallback): model not found");
        IOException laterEmpty = new IOException("Model fallback returned empty response.");

        IOException chosenOver404 = AIAgentOrchestrator.selectPreferredGeminiFailure(later404, rateLimited);
        assertEquals(429, AIAgentOrchestrator.extractHttpStatusCode(chosenOver404));
        assertTrue(LlmFailoverHelper.eligibleStatus(AIAgentOrchestrator.extractHttpStatusCode(chosenOver404)));

        IOException chosenOverEmpty = AIAgentOrchestrator.selectPreferredGeminiFailure(laterEmpty, rateLimited);
        assertEquals(429, AIAgentOrchestrator.extractHttpStatusCode(chosenOverEmpty));

        IOException chosenWhenNoFailover = AIAgentOrchestrator.selectPreferredGeminiFailure(later404, null);
        assertEquals(404, AIAgentOrchestrator.extractHttpStatusCode(chosenWhenNoFailover));
        assertFalse(LlmFailoverHelper.eligibleStatus(AIAgentOrchestrator.extractHttpStatusCode(chosenWhenNoFailover)));
    }

    @Test
    public void budgetWarningThrottle_atomicWindowAllowsExactlyOneWinnerAcrossConcurrentCallers() throws Exception {
        AtomicLong sharedWindow = new AtomicLong(0L);
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        if (AIAgentOrchestrator.tryAcquireBudgetWarningWindow(sharedWindow, 10_000L, 60_000L)) {
                            winners.incrementAndGet();
                        }
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, winners.get());
        assertFalse(AIAgentOrchestrator.tryAcquireBudgetWarningWindow(sharedWindow, 69_999L, 60_000L));
        assertTrue(AIAgentOrchestrator.tryAcquireBudgetWarningWindow(sharedWindow, 70_000L, 60_000L));
    }

    @Test
    public void publishWorkSelection_ignoresStaleFailedWorkAndTracksScheduledOrInFlightWork() {
        UUID staleFailedId = UUID.randomUUID();
        UUID scheduledId = UUID.randomUUID();
        UUID[] tracked = {null};

        // 1. Stale terminal FAILED work emitted before new work commits -> must be ignored
        assertEquals(-1, CreatePostFragment.selectActivePublishWorkIndex(
                Collections.singletonList(staleFailedId),
                Collections.singletonList(true),
                scheduledId,
                tracked
        ));
        assertNull(tracked[0]);

        // 2. Once scheduled work appears alongside stale work -> matches scheduledId and locks trackedId
        assertEquals(1, CreatePostFragment.selectActivePublishWorkIndex(
                Arrays.asList(staleFailedId, scheduledId),
                Arrays.asList(true, false),
                scheduledId,
                tracked
        ));
        assertEquals(scheduledId, tracked[0]);

        // 3. Even when scheduled work finishes immediately -> still matched by locked trackedId
        assertEquals(0, CreatePostFragment.selectActivePublishWorkIndex(
                Collections.singletonList(scheduledId),
                Collections.singletonList(true),
                scheduledId,
                tracked
        ));

        // 4. If ExistingWorkPolicy.KEEP kept an already-running in-flight work -> adopts it
        UUID inFlightId = UUID.randomUUID();
        UUID newDroppedId = UUID.randomUUID();
        UUID[] trackedInFlight = {null};
        assertEquals(0, CreatePostFragment.selectActivePublishWorkIndex(
                Collections.singletonList(inFlightId),
                Collections.singletonList(false),
                newDroppedId,
                trackedInFlight
        ));
        assertEquals(inFlightId, trackedInFlight[0]);
        assertEquals(0, CreatePostFragment.selectActivePublishWorkIndex(
                Collections.singletonList(inFlightId),
                Collections.singletonList(true),
                newDroppedId,
                trackedInFlight
        ));
    }

    @Test
    public void resolveFailoverModel_usesExplicitTaskEvenWhenPrimarySharesDefaultModel() {
        LLMConfig sameDefaultGemini = new LLMConfig(LLMConfig.PROVIDER_GEMINI, "gem-key", false, 0, 0.0,
                "gemini-2.5-flash-lite", "gemini-2.5-flash-lite", "gemini-2.5-flash-lite");
        LLMConfig groqDistinct = new LLMConfig(LLMConfig.PROVIDER_GROQ, "gsk-key", false, 0, 0.0,
                "openai/gpt-oss-120b", "openai/gpt-oss-20b", "llama-3.1-8b-instant");

        // Explicit task routing always picks the right task model on backup
        assertEquals("openai/gpt-oss-120b",
                AIAgentOrchestrator.resolveFailoverModel(groqDistinct, AIAgentOrchestrator.LlmTask.POST));
        assertEquals("openai/gpt-oss-20b",
                AIAgentOrchestrator.resolveFailoverModel(groqDistinct, AIAgentOrchestrator.LlmTask.COMMENT));
        assertEquals("llama-3.1-8b-instant",
                AIAgentOrchestrator.resolveFailoverModel(groqDistinct, AIAgentOrchestrator.LlmTask.IMAGE));

        // Legacy 3-arg overload also prefers POST model when primary shares one default across tasks
        assertEquals("openai/gpt-oss-120b",
                AIAgentOrchestrator.resolveFailoverModel(groqDistinct, sameDefaultGemini, "gemini-2.5-flash-lite"));
    }

    @Test
    public void budgetExceededThrowable_unwrapsNestedExecutionExceptions() {
        LlmBudgetManager.ExceededException direct = new LlmBudgetManager.ExceededException();
        assertTrue(AIAgentOrchestrator.isBudgetExceededThrowable(direct));
        assertTrue(AIAgentOrchestrator.isBudgetExceededThrowable(
                new java.util.concurrent.ExecutionException(new RuntimeException(direct))
        ));
        assertFalse(AIAgentOrchestrator.isBudgetExceededThrowable(new IOException("network timeout")));
    }

    @Test
    public void previewCloseGuard_skipsDeletedPersistedPostButAllowsNewUnsavedPost() {
        Post existingDeleted = new Post();
        existingDeleted.setId(99L);
        existingDeleted.setStatus(Post.STATUS_DRAFT);
        assertTrue(PreviewDialogFragment.shouldSkipPersistOnClose(existingDeleted, null));

        Post brandNewUnsaved = new Post();
        brandNewUnsaved.setId(0L);
        brandNewUnsaved.setStatus(Post.STATUS_DRAFT);
        assertFalse(PreviewDialogFragment.shouldSkipPersistOnClose(brandNewUnsaved, null));
    }

    @Test
    public void canDeletePost_blocksPartialPublishOnAnyChannelWhileAllowingUnpublishedDraftAndFailed() {
        // 1. Facebook published, Threads failed -> overall STATUS_FAILED -> must NOT be deletable
        Post fbPublishedThreadsFailed = new Post();
        fbPublishedThreadsFailed.setId(101L);
        fbPublishedThreadsFailed.setTargetFacebook(true);
        fbPublishedThreadsFailed.setTargetThreads(true);
        fbPublishedThreadsFailed.setPublishedFacebook(true);
        fbPublishedThreadsFailed.setFbChannelStatus(Post.STATUS_PUBLISHED);
        fbPublishedThreadsFailed.setPublishedThreads(false);
        fbPublishedThreadsFailed.setThreadsChannelStatus(Post.STATUS_FAILED);
        fbPublishedThreadsFailed.setStatus(Post.STATUS_FAILED);
        assertFalse(com.tuankiet.myapplication.agent.PostReviewPolicy.isPostReadOnly(fbPublishedThreadsFailed));
        assertFalse(com.tuankiet.myapplication.agent.PostReviewPolicy.canDeletePost(fbPublishedThreadsFailed));

        // 2. Threads published, Facebook failed -> overall STATUS_FAILED -> must NOT be deletable
        Post threadsPublishedFbFailed = new Post();
        threadsPublishedFbFailed.setId(102L);
        threadsPublishedFbFailed.setTargetFacebook(true);
        threadsPublishedFbFailed.setTargetThreads(true);
        threadsPublishedFbFailed.setPublishedFacebook(false);
        threadsPublishedFbFailed.setFbChannelStatus(Post.STATUS_FAILED);
        threadsPublishedFbFailed.setPublishedThreads(true);
        threadsPublishedFbFailed.setThreadsChannelStatus(Post.STATUS_PUBLISHED);
        threadsPublishedFbFailed.setStatus(Post.STATUS_FAILED);
        assertFalse(com.tuankiet.myapplication.agent.PostReviewPolicy.canDeletePost(threadsPublishedFbFailed));

        // 3. LinkedIn already published while another channel failed -> must NOT be deletable
        Post linkedInPublished = new Post();
        linkedInPublished.setId(103L);
        linkedInPublished.setTargetFacebook(true);
        linkedInPublished.setTargetLinkedIn(true);
        linkedInPublished.setPublishedFacebook(false);
        linkedInPublished.setPublishedLinkedIn(true);
        linkedInPublished.setStatus(Post.STATUS_FAILED);
        assertFalse(com.tuankiet.myapplication.agent.PostReviewPolicy.canDeletePost(linkedInPublished));

        // 4. All channels failed (nothing published live) -> deletable
        Post allFailed = new Post();
        allFailed.setId(104L);
        allFailed.setTargetFacebook(true);
        allFailed.setTargetThreads(true);
        allFailed.setFbChannelStatus(Post.STATUS_FAILED);
        allFailed.setThreadsChannelStatus(Post.STATUS_FAILED);
        allFailed.setStatus(Post.STATUS_FAILED);
        assertTrue(com.tuankiet.myapplication.agent.PostReviewPolicy.canDeletePost(allFailed));

        // 5. Unpublished draft -> deletable
        Post draft = new Post();
        draft.setId(105L);
        draft.setTargetFacebook(true);
        draft.setStatus(Post.STATUS_DRAFT);
        assertTrue(com.tuankiet.myapplication.agent.PostReviewPolicy.canDeletePost(draft));
    }
}
