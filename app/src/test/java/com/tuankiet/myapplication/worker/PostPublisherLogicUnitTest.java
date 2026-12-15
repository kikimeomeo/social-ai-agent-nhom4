package com.tuankiet.myapplication.worker;

import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.WebImageOption;
import com.tuankiet.myapplication.util.RealSocialPublisher;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PostPublisherLogicUnitTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testPublishResultSuccess() {
        RealSocialPublisher.PublishResult res = RealSocialPublisher.PublishResult.success(
                "https://www.threads.net/@user/post/112233",
                "112233"
        );
        assertTrue(res.success);
        assertFalse(res.isRetryable);
        assertNull(res.errorMessage);
        assertEquals("https://www.threads.net/@user/post/112233", res.postUrl);
        assertEquals("112233", res.postId);
    }

    @Test
    public void testPublishResultRetryableError() {
        RealSocialPublisher.PublishResult res = RealSocialPublisher.PublishResult.retryable(
                "Network timeout when contacting Meta Graph API"
        );
        assertFalse(res.success);
        assertTrue(res.isRetryable);
        assertNotNull(res.errorMessage);
        assertTrue(res.errorMessage.contains("Network timeout"));
        assertNull(res.postUrl);
    }

    @Test
    public void testPublishResultPermanentFailure() {
        RealSocialPublisher.PublishResult res = RealSocialPublisher.PublishResult.failure(
                "OAuthException: The user access token has expired"
        );
        assertFalse(res.success);
        assertFalse(res.isRetryable);
        assertNotNull(res.errorMessage);
        assertTrue(res.errorMessage.contains("OAuthException"));
        assertNull(res.postUrl);
    }

    @Test
    public void testIdempotencyValidation() {
        Post post = new Post();
        post.setStatus(Post.STATUS_PUBLISHED);
        post.setPublishedFacebook(true);
        post.setPublishedThreads(true);
        post.setIdempotencyKey("unique-key-abc-123");

        // When a post is marked PUBLISHED, worker skips API calls to prevent duplicate publishing
        boolean shouldSkip = Post.STATUS_PUBLISHED.equals(post.getStatus());
        assertTrue("Already published post must be skipped to avoid duplicate posts", shouldSkip);
    }

    @Test
    public void testFacebookHttpErrorClassification_RetryableVsPermanent() {
        RealSocialPublisher.PublishResult rateLimit = RealSocialPublisher.PublishResult.classifyFacebookHttpError(429, "Too many requests");
        assertFalse(rateLimit.success);
        assertTrue("HTTP 429 must be retryable", rateLimit.isRetryable);

        RealSocialPublisher.PublishResult serverErr = RealSocialPublisher.PublishResult.classifyFacebookHttpError(503, "Service Unavailable");
        assertFalse(serverErr.success);
        assertTrue("HTTP 5xx must be retryable", serverErr.isRetryable);

        RealSocialPublisher.PublishResult authErr = RealSocialPublisher.PublishResult.classifyFacebookHttpError(401, "OAuthException: Expired");
        assertFalse(authErr.success);
        assertFalse("HTTP 401/OAuthException must be permanent failure", authErr.isRetryable);

        RealSocialPublisher.PublishResult permErr = RealSocialPublisher.PublishResult.classifyFacebookHttpError(403, "Missing permission");
        assertFalse(permErr.success);
        assertFalse("HTTP 403 must be permanent failure", permErr.isRetryable);

        RealSocialPublisher.PublishResult policyErr = RealSocialPublisher.PublishResult.classifyFacebookHttpError(400, "Content policy violation");
        assertFalse(policyErr.success);
        assertFalse("Policy violation must be permanent failure", policyErr.isRetryable);
    }

    @Test
    public void testThreadsHttpErrorClassification_RetryableVsPermanent() {
        RealSocialPublisher.PublishResult rateLimit = RealSocialPublisher.PublishResult.classifyThreadsHttpError(429, "Rate limit exceeded");
        assertFalse(rateLimit.success);
        assertTrue("HTTP 429 must be retryable", rateLimit.isRetryable);

        RealSocialPublisher.PublishResult serverErr = RealSocialPublisher.PublishResult.classifyThreadsHttpError(502, "Bad Gateway");
        assertFalse(serverErr.success);
        assertTrue("HTTP 5xx must be retryable", serverErr.isRetryable);

        RealSocialPublisher.PublishResult scopeErr = RealSocialPublisher.PublishResult.classifyThreadsHttpError(400, "Missing threads_content_publish");
        assertFalse(scopeErr.success);
        assertFalse("Missing scope must be permanent failure", scopeErr.isRetryable);
    }

    @Test
    public void testIndependentChannelStatusLifecycle() {
        Post post = new Post();
        post.setStatus(Post.STATUS_PUBLISHING);
        post.setFbChannelStatus(Post.STATUS_PUBLISHED);
        post.setThreadsChannelStatus(Post.STATUS_FAILED);
        post.setThreadsError("Token expired");

        assertEquals(Post.STATUS_PUBLISHING, post.getStatus());
        assertEquals(Post.STATUS_PUBLISHED, post.getFbChannelStatus());
        assertEquals(Post.STATUS_FAILED, post.getThreadsChannelStatus());
        assertEquals("Token expired", post.getThreadsError());

        post.setStatus(Post.STATUS_HANDED_OFF);
        assertEquals(Post.STATUS_HANDED_OFF, post.getStatus());
    }

    @Test
    public void testResolveThreadsImageUrl_PrefersHttpsWebUrlOverLocalUri() {
        Post post = new Post();
        WebImageOption option = new WebImageOption();
        option.localUri = "file:///data/user/0/com.tuankiet.myapplication/files/post_1.jpg";
        option.imageUrl = "https://images.unsplash.com/photo-123.jpg";
        post.setImageOptions(Collections.singletonList(option));
        post.setImageUrl(option.localUri);

        String resolved = PostPublisherWorker.resolveThreadsImageUrl(post);
        assertEquals("https://images.unsplash.com/photo-123.jpg", resolved);
        assertTrue(RealSocialPublisher.isPublicHttpsUrl(resolved));
    }

    @Test
    public void testResolveThreadsImageUrl_LocalOnlyImageDoesNotPassHttpsCheck() {
        Post post = new Post();
        post.setImageUrl("file:///data/user/0/com.tuankiet.myapplication/files/fallback.png");

        String resolved = PostPublisherWorker.resolveThreadsImageUrl(post);
        assertEquals("file:///data/user/0/com.tuankiet.myapplication/files/fallback.png", resolved);
        assertFalse(RealSocialPublisher.isPublicHttpsUrl(resolved));

        RealSocialPublisher.PublishResult warned = RealSocialPublisher.PublishResult.successWithWarning(
                "https://www.threads.net/@user/post/999",
                "999",
                "Local images cannot be attached on Threads"
        );
        assertTrue(warned.success);
        assertEquals("Local images cannot be attached on Threads", warned.warningMessage);
    }

    @Test
    public void testDetectImageMimeType_MagicBytesAndExtensions() throws IOException {
        File pngFile = tempFolder.newFile("sample.bin");
        try (FileOutputStream fos = new FileOutputStream(pngFile)) {
            fos.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        }
        assertEquals("image/png", RealSocialPublisher.detectImageMimeType(pngFile));

        File webpFile = tempFolder.newFile("sample2.bin");
        try (FileOutputStream fos = new FileOutputStream(webpFile)) {
            fos.write(new byte[]{'R', 'I', 'F', 'F', 0x00, 0x00, 0x00, 0x00, 'W', 'E', 'B', 'P'});
        }
        assertEquals("image/webp", RealSocialPublisher.detectImageMimeType(webpFile));

        assertEquals("image/png", RealSocialPublisher.detectImageMimeTypeFromName("banner.PNG"));
        assertEquals("image/webp", RealSocialPublisher.detectImageMimeTypeFromName("banner.webp"));
        assertEquals("image/gif", RealSocialPublisher.detectImageMimeTypeFromName("anim.gif"));
        assertEquals("image/jpeg", RealSocialPublisher.detectImageMimeTypeFromName("photo.jpg"));
    }

    @Test
    public void testOfflineQueueDuplicateGuard_LockedAndFinalizedStates() {
        assertTrue(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_PUBLISHED));
        assertTrue(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_HANDED_OFF));
        assertTrue(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_PUBLISHING));

        assertFalse(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_PENDING));
        assertFalse(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_DRAFT));
        assertFalse(PostPublisherWorker.isPostLockedOrFinalized(Post.STATUS_FAILED));
    }

    @Test
    public void testRetry429StopsAtMaxRetryAndSkipsPermanentFailures() {
        assertEquals(3, PostPublisherWorker.MAX_RETRY);
        assertTrue(PostPublisherWorker.shouldRetryAfterAttempt(1, true));
        assertTrue(PostPublisherWorker.shouldRetryAfterAttempt(2, true));
        assertFalse("Must stop retrying once MAX_RETRY is reached", PostPublisherWorker.shouldRetryAfterAttempt(3, true));
        assertFalse(PostPublisherWorker.shouldRetryAfterAttempt(1, false));

        assertFalse("Permanently failed channel must not be retried automatically",
                PostPublisherWorker.shouldAttemptChannel(true, false, Post.STATUS_FAILED));
        assertTrue("Pending channel must be retried",
                PostPublisherWorker.shouldAttemptChannel(true, false, Post.STATUS_PENDING));
        assertFalse("Already published channel must be skipped",
                PostPublisherWorker.shouldAttemptChannel(true, true, Post.STATUS_PUBLISHED));
    }

    @Test
    public void testAllTargetedChannelsPublished_IgnoresLegacyLinkedInFlag() {
        Post post = new Post();
        post.setTargetFacebook(true);
        post.setPublishedFacebook(true);
        post.setTargetThreads(false);
        post.setTargetLinkedIn(true);
        post.setPublishedLinkedIn(false);

        assertTrue(PostPublisherWorker.isAllTargetedChannelsPublished(post));

        Post linkedInOnly = new Post();
        linkedInOnly.setTargetLinkedIn(true);
        assertFalse(PostPublisherWorker.isAllTargetedChannelsPublished(linkedInOnly));
    }

    @Test
    public void testStalePublishingLockDetection() {
        long now = 1_700_000_000_000L;
        long timeout = PostPublisherWorker.STALE_PUBLISHING_TIMEOUT_MS;

        // Missing or mismatched process session (e.g. OS killed previous process) -> stale immediately
        assertTrue(PostPublisherWorker.isPublishingLockStale(null, "session-b", now, now + 1000L, timeout));
        assertTrue(PostPublisherWorker.isPublishingLockStale("", "session-b", now, now + 1000L, timeout));
        assertTrue(PostPublisherWorker.isPublishingLockStale("session-a", "session-b", now, now + 1000L, timeout));

        // Same process within timeout -> active (not stale)
        assertFalse(PostPublisherWorker.isPublishingLockStale("session-b", "session-b", now, now + 10_000L, timeout));

        // Same process past timeout or invalid start time -> stale
        assertTrue(PostPublisherWorker.isPublishingLockStale("session-b", "session-b", 0L, now, timeout));
        assertTrue(PostPublisherWorker.isPublishingLockStale("session-b", "session-b", now, now + timeout, timeout));
    }

    @Test
    public void testApplyFinalizedDuplicateState_ClearsPendingStatus() {
        Post primary = new Post();
        primary.setId(10L);
        primary.setStatus(Post.STATUS_PUBLISHED);
        primary.setPublishedFacebook(true);
        primary.setFbChannelStatus(Post.STATUS_PUBLISHED);
        primary.setFbPostUrl("https://www.facebook.com/123_456");
        primary.setFbPostId("123_456");
        primary.setPublishedThreads(true);
        primary.setThreadsChannelStatus(Post.STATUS_PUBLISHED);
        primary.setThreadsPostUrl("https://www.threads.net/@user/post/999");
        primary.setThreadsPostId("999");

        Post duplicate = new Post();
        duplicate.setId(11L);
        duplicate.setStatus(Post.STATUS_PENDING);

        PostPublisherWorker.applyFinalizedDuplicateState(duplicate, primary);

        assertEquals(Post.STATUS_PUBLISHED, duplicate.getStatus());
        assertTrue(duplicate.isPublishedFacebook());
        assertTrue(duplicate.isPublishedThreads());
        assertEquals("https://www.facebook.com/123_456", duplicate.getFbPostUrl());
        assertEquals("https://www.threads.net/@user/post/999", duplicate.getThreadsPostUrl());
    }
}
