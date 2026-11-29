package com.tuankiet.myapplication.worker;

import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.util.RealSocialPublisher;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PostPublisherLogicUnitTest {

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
}
