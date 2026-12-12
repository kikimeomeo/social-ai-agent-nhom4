package com.tuankiet.myapplication;

import com.tuankiet.myapplication.model.AgentLog;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.ui.create.CreatePostFragment;
import com.tuankiet.myapplication.ui.logs.AgentLogsBottomSheet;
import com.tuankiet.myapplication.util.NetworkUtils;
import com.tuankiet.myapplication.util.PostIllustrationGenerator;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class UxNavigationAndSafetyUnitTest {

    @Test
    public void agentLogsTotalCost_ignoresUnknownNegativeSentinels() {
        AgentLog openRouterUnknown = new AgentLog(1, 100L, "Outline", "Agent", "p", "o", 300, -1.0, 50L, "openrouter/free");
        AgentLog zeroDemo = new AgentLog(2, 200L, "Draft", "Demo", "p", "o", 0, 0.0, 20L, "demo");
        AgentLog pricedGemini = new AgentLog(3, 300L, "Draft", "Gemini", "p", "o", 500, 0.0025, 80L, "gemini-3.1-flash-lite");

        double total = AgentLogsBottomSheet.calculateTotalCostUsd(Arrays.asList(openRouterUnknown, zeroDemo, pricedGemini));
        assertEquals(0.0025, total, 0.000001);

        double allUnknown = AgentLogsBottomSheet.calculateTotalCostUsd(Collections.singletonList(openRouterUnknown));
        assertEquals(0.0, allUnknown, 0.000001);

        assertEquals(800, AgentLogsBottomSheet.calculateTotalTokens(Arrays.asList(openRouterUnknown, zeroDemo, pricedGemini)));
    }

    @Test
    public void resolveLocalFilePath_decodesPercentEncodedSpaces() {
        String encodedUri = "file:///data/user/0/com.tuankiet.myapplication/cache/ai_templates/template_facebook%20page_12345.jpg";
        String resolved = PostIllustrationGenerator.resolveLocalFilePath(encodedUri);
        assertEquals("/data/user/0/com.tuankiet.myapplication/cache/ai_templates/template_facebook page_12345.jpg", resolved);

        assertEquals("/storage/emulated/0/img.png", PostIllustrationGenerator.resolveLocalFilePath("/storage/emulated/0/img.png"));
        assertNull(PostIllustrationGenerator.resolveLocalFilePath(null));
        assertNull(PostIllustrationGenerator.resolveLocalFilePath("   "));
    }

    @Test
    public void readBoundedBytes_rejectsStreamsOverLimit() throws Exception {
        byte[] small = new byte[]{1, 2, 3, 4, 5};
        assertArrayEquals(small, PostIllustrationGenerator.readBoundedBytes(new ByteArrayInputStream(small), 10));

        byte[] oversized = new byte[128];
        assertNull(PostIllustrationGenerator.readBoundedBytes(new ByteArrayInputStream(oversized), 64));
    }

    @Test
    public void networkCapabilities_supportsVpnAndRequiresInternetCapability() {
        assertTrue(NetworkUtils.isNetworkCapabilitiesOnline(true, false, false, false, true));
        assertTrue(NetworkUtils.isNetworkCapabilitiesOnline(true, true, false, false, false));
        assertFalse("Captive portal without NET_CAPABILITY_INTERNET must be offline",
                NetworkUtils.isNetworkCapabilitiesOnline(false, true, false, false, false));
        assertFalse(NetworkUtils.isNetworkCapabilitiesOnline(true, false, false, false, false));
    }

    @Test
    public void createPostChannelContent_neverFallsBackAcrossChannels() {
        Post fbOnly = new Post();
        fbOnly.setTargetFacebook(true);
        fbOnly.setTargetThreads(false);
        fbOnly.setContentFacebook("Facebook body");
        fbOnly.setContentThreads("");

        assertEquals("Facebook body", CreatePostFragment.resolveChannelPublishContent(fbOnly, SocialPlatform.FACEBOOK));
        assertEquals("", CreatePostFragment.resolveChannelPublishContent(fbOnly, SocialPlatform.THREADS));
        assertTrue(CreatePostFragment.shouldShowChannelTab(fbOnly, 0));
        assertFalse(CreatePostFragment.shouldShowChannelTab(fbOnly, 1));

        Post threadsOnly = new Post();
        threadsOnly.setTargetFacebook(false);
        threadsOnly.setTargetThreads(true);
        threadsOnly.setContentThreads("Threads body");

        assertEquals("", CreatePostFragment.resolveChannelPublishContent(threadsOnly, SocialPlatform.FACEBOOK));
        assertEquals("Threads body", CreatePostFragment.resolveChannelPublishContent(threadsOnly, SocialPlatform.THREADS));
        assertFalse(CreatePostFragment.shouldShowChannelTab(threadsOnly, 0));
        assertTrue(CreatePostFragment.shouldShowChannelTab(threadsOnly, 1));
    }

    @Test
    public void createPostRestoredStep_returnsToStep1AfterStep2Rotation() {
        assertEquals(1, CreatePostFragment.resolveRestoredStep(2, true));
        assertEquals(1, CreatePostFragment.resolveRestoredStep(1, true));
        assertEquals(1, CreatePostFragment.resolveRestoredStep(3, false));
        assertEquals(3, CreatePostFragment.resolveRestoredStep(3, true));
    }

    @Test
    public void mainActivityBackAction_routesByTabAndCreateStep() {
        assertEquals(MainActivity.BackAction.EXIT_APP, MainActivity.resolveBackAction(MainActivity.TAG_HOME, 1));
        assertEquals(MainActivity.BackAction.NAVIGATE_HOME, MainActivity.resolveBackAction(MainActivity.TAG_INBOX, 1));
        assertEquals(MainActivity.BackAction.NAVIGATE_HOME, MainActivity.resolveBackAction(MainActivity.TAG_ANALYTICS, 1));
        assertEquals(MainActivity.BackAction.NAVIGATE_HOME, MainActivity.resolveBackAction(MainActivity.TAG_SETTINGS, 1));
        assertEquals(MainActivity.BackAction.NAVIGATE_HOME, MainActivity.resolveBackAction(MainActivity.TAG_CREATE, 1));
        assertEquals(MainActivity.BackAction.CONFIRM_CANCEL_AI, MainActivity.resolveBackAction(MainActivity.TAG_CREATE, 2));
        assertEquals(MainActivity.BackAction.CONFIRM_LEAVE_REVIEW, MainActivity.resolveBackAction(MainActivity.TAG_CREATE, 3));
    }

    @Test
    public void allTargetChannelsPublished_respectsDualChannelPosts() {
        Post dual = new Post();
        dual.setTargetFacebook(true);
        dual.setTargetThreads(true);
        dual.setPublishedFacebook(true);
        dual.setPublishedThreads(false);
        assertFalse(CreatePostFragment.allTargetChannelsPublished(dual));

        dual.setPublishedThreads(true);
        assertTrue(CreatePostFragment.allTargetChannelsPublished(dual));

        Post fbOnly = new Post();
        fbOnly.setTargetFacebook(true);
        fbOnly.setTargetThreads(false);
        fbOnly.setPublishedFacebook(true);
        assertTrue(CreatePostFragment.allTargetChannelsPublished(fbOnly));
    }

    @Test
    public void facebookDisplayState_dedicatedPageTokenOverridesExpiredOAuth() {
        // Expired OAuth token + separate dedicated Page token -> CONNECTED
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.CONNECTED,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "expired_oauth_token", "valid_page_token", false, true, false));

        // Expired OAuth token + page token fell back to same OAuth token -> EXPIRED
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.EXPIRED,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "expired_oauth_token", "expired_oauth_token", false, true, false));

        // Only dedicated Page token (no OAuth token) -> CONNECTED
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.CONNECTED,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "", "valid_page_token", false, true, false));

        // Valid OAuth token -> CONNECTED
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.CONNECTED,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "valid_oauth_token", "valid_oauth_token", true, false, false));

        // No tokens -> DEMO or DISCONNECTED
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.DEMO,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "", "", false, false, true));
        assertEquals(
                com.tuankiet.myapplication.ui.home.HomeFragment.ChannelDisplayState.DISCONNECTED,
                com.tuankiet.myapplication.ui.home.HomeFragment.resolveFacebookDisplayState(
                        "", "", false, false, false));
    }
}
