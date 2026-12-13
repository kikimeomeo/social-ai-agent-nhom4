package com.tuankiet.myapplication.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.model.SocialPlatform;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AIAgentOrchestratorLifecycleTest {

    @Test
    public void shutdown_stopsBothExecutors() {
        ExecutorService mainExec = Executors.newFixedThreadPool(2);
        ExecutorService subExec = Executors.newFixedThreadPool(2);
        AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                mainExec, subExec, Runnable::run, log -> {}, null, null, new LLMConfig());

        assertFalse(orchestrator.isShutdown());
        orchestrator.shutdown();
        assertTrue(orchestrator.isShutdown());
        assertTrue(mainExec.isShutdown());
        assertTrue(subExec.isShutdown());
    }

    @Test
    public void cancel_abortsRewriteAndHookGeneration() throws Exception {
        ExecutorService mainExec = Executors.newSingleThreadExecutor();
        ExecutorService subExec = Executors.newSingleThreadExecutor();
        LLMConfig demoConfig = new LLMConfig();
        demoConfig.setDemoMode(true);
        AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                mainExec, subExec, Runnable::run, log -> {}, null, null, demoConfig);

        try {
            CountDownLatch gate = new CountDownLatch(1);
            CountDownLatch started = new CountDownLatch(1);
            AtomicBoolean rewriteCalled = new AtomicBoolean(false);
            AtomicBoolean hookCalled = new AtomicBoolean(false);

            // Block the single executor thread briefly so queued tasks can be cancelled deterministically.
            mainExec.submit(() -> {
                started.countDown();
                try {
                    gate.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(1, TimeUnit.SECONDS));

            orchestrator.rewriteSection(
                    "Sample post content for testing rewrite cancellation",
                    null,
                    PostReviewPolicy.REWRITE_SHORTER,
                    SocialPlatform.FACEBOOK,
                    "English",
                    new AIAgentOrchestrator.RewriteCallback() {
                        @Override
                        public void onSuccess(String rewrittenText) {
                            rewriteCalled.set(true);
                        }

                        @Override
                        public void onError(String error) {
                            rewriteCalled.set(true);
                        }
                    }
            );

            orchestrator.generateHookOptions(
                    "Sample post content for testing hook cancellation",
                    "AI Agents",
                    SocialPlatform.THREADS,
                    "English",
                    new AIAgentOrchestrator.HookOptionsCallback() {
                        @Override
                        public void onSuccess(List<PostReviewPolicy.HookOption> options, boolean usedRealLlm, String providerName) {
                            hookCalled.set(true);
                        }

                        @Override
                        public void onError(String error) {
                            hookCalled.set(true);
                        }
                    }
            );

            orchestrator.cancel();
            gate.countDown();
            Thread.sleep(150);

            assertFalse("Cancelled rewriteSection must not deliver callback", rewriteCalled.get());
            assertFalse("Cancelled generateHookOptions must not deliver callback", hookCalled.get());
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    public void extractOpenAiChoiceContent_handlesEmptyAndMalformedSafely() {
        assertNull(AIAgentOrchestrator.extractOpenAiChoiceContent(null));
        assertNull(AIAgentOrchestrator.extractOpenAiChoiceContent(new JsonObject()));

        JsonObject emptyChoices = JsonParser.parseString("{\"choices\":[]}").getAsJsonObject();
        assertNull(AIAgentOrchestrator.extractOpenAiChoiceContent(emptyChoices));

        JsonObject nullContent = JsonParser.parseString("{\"choices\":[{\"message\":{\"content\":null}}]}").getAsJsonObject();
        assertNull(AIAgentOrchestrator.extractOpenAiChoiceContent(nullContent));

        JsonObject valid = JsonParser.parseString("{\"choices\":[{\"message\":{\"content\":\"Hello SocialAI\"}}]}").getAsJsonObject();
        assertEquals("Hello SocialAI", AIAgentOrchestrator.extractOpenAiChoiceContent(valid));
    }

    @Test
    public void localizedLanguageToneAndGoal_areRecognizedInOutlineAndHelpers() {
        assertTrue(AIAgentOrchestrator.isEnglishLanguage("English"));
        assertTrue(AIAgentOrchestrator.isEnglishLanguage("English (EN)"));
        assertFalse(AIAgentOrchestrator.isEnglishLanguage("Tiếng Việt"));

        assertTrue(AIAgentOrchestrator.isHumorousTone("Hài hước"));
        assertTrue(AIAgentOrchestrator.isHumorousTone("Humorous"));
        assertTrue(AIAgentOrchestrator.isFriendlyTone("Thân thiện"));
        assertTrue(AIAgentOrchestrator.isFriendlyTone("Friendly"));

        String enOutline = AIAgentOrchestrator.buildStructuredOutline(
                "AI Agents", "Share Knowledge", "IT / Tech", "Expert", "English (EN)", true, true);
        assertTrue(enOutline.contains("Step-by-step actionable takeaways"));
        assertTrue(enOutline.contains("1. Hook:"));
    }

    @Test
    public void cancel_blocksAlreadyQueuedUiCallbacksEvenAfterNewTaskStarts() throws Exception {
        ExecutorService mainExec = Executors.newSingleThreadExecutor();
        ExecutorService subExec = Executors.newSingleThreadExecutor();
        LLMConfig demoConfig = new LLMConfig();
        demoConfig.setDemoMode(true);

        java.util.List<Runnable> queuedUiRunnables = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        CountDownLatch twoQueued = new CountDownLatch(2);
        AIAgentOrchestrator orchestrator = new AIAgentOrchestrator(
                mainExec,
                subExec,
                r -> {
                    queuedUiRunnables.add(r);
                    twoQueued.countDown();
                },
                log -> {},
                null,
                null,
                demoConfig
        );

        try {
            AtomicBoolean staleRewriteCalled = new AtomicBoolean(false);
            AtomicBoolean staleHookCalled = new AtomicBoolean(false);

            orchestrator.rewriteSection(
                    "First rewrite content",
                    null,
                    PostReviewPolicy.REWRITE_SHORTER,
                    SocialPlatform.FACEBOOK,
                    "English",
                    new AIAgentOrchestrator.RewriteCallback() {
                        @Override
                        public void onSuccess(String rewrittenText) {
                            staleRewriteCalled.set(true);
                        }

                        @Override
                        public void onError(String error) {
                            staleRewriteCalled.set(true);
                        }
                    }
            );
            orchestrator.generateHookOptions(
                    "First hook content",
                    "AI Agents",
                    SocialPlatform.THREADS,
                    "English",
                    new AIAgentOrchestrator.HookOptionsCallback() {
                        @Override
                        public void onSuccess(List<PostReviewPolicy.HookOption> options, boolean usedRealLlm, String providerName) {
                            staleHookCalled.set(true);
                        }

                        @Override
                        public void onError(String error) {
                            staleHookCalled.set(true);
                        }
                    }
            );

            assertTrue("Both workers should enqueue UI callbacks", twoQueued.await(2, TimeUnit.SECONDS));

            // Cancel AFTER workers already enqueued Runnables on the UI queue
            orchestrator.cancel();

            // Even if a newer task starts (resetting isCancelled=false), stale queued Runnables must stay blocked
            AtomicBoolean freshRewriteCalled = new AtomicBoolean(false);
            CountDownLatch thirdQueued = new CountDownLatch(1);
            java.util.List<Runnable> staleSnapshot = new java.util.ArrayList<>(queuedUiRunnables);
            queuedUiRunnables.clear();

            orchestrator.rewriteSection(
                    "Fresh rewrite content",
                    null,
                    PostReviewPolicy.REWRITE_SHORTER,
                    SocialPlatform.FACEBOOK,
                    "English",
                    new AIAgentOrchestrator.RewriteCallback() {
                        @Override
                        public void onSuccess(String rewrittenText) {
                            freshRewriteCalled.set(true);
                        }

                        @Override
                        public void onError(String error) {
                            freshRewriteCalled.set(true);
                        }
                    }
            );
            // Wait briefly for the fresh task to enqueue
            long deadline = System.currentTimeMillis() + 2000;
            while (queuedUiRunnables.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            thirdQueued.countDown();

            // Drain stale Runnables from before cancel()
            for (Runnable r : staleSnapshot) {
                r.run();
            }
            assertFalse("Stale queued rewrite callback must not fire after cancel()", staleRewriteCalled.get());
            assertFalse("Stale queued hook callback must not fire after cancel()", staleHookCalled.get());

            // Drain fresh Runnable from after cancel()
            for (Runnable r : new java.util.ArrayList<>(queuedUiRunnables)) {
                r.run();
            }
            assertTrue("Fresh task started after cancel() must still deliver callback", freshRewriteCalled.get());
        } finally {
            orchestrator.shutdown();
        }
    }
}
