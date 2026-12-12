package com.tuankiet.myapplication.data;

import com.tuankiet.myapplication.model.SocialPlatform;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OAuthManagerTokenLogicTest {

    @Test
    public void testIsTokenAuthExpiredError_TrueOn401And190() {
        assertTrue(OAuthManager.isTokenAuthExpiredError(401, ""));
        assertTrue(OAuthManager.isTokenAuthExpiredError(400, "{\"error\":{\"code\":190,\"message\":\"Invalid OAuth access token\"}}"));
        assertTrue(OAuthManager.isTokenAuthExpiredError(400, "{\"error\":{\"code\": 190,\"message\":\"Session has expired\"}}"));
        assertTrue(OAuthManager.isTokenAuthExpiredError(400, "Error validating access token: Session has expired"));
    }

    @Test
    public void testIsTokenAuthExpiredError_FalseOnNonAuthErrors() {
        assertFalse(OAuthManager.isTokenAuthExpiredError(400, "{\"error\":{\"code\":10,\"message\":\"Token cannot be refreshed within 24 hours\"}}"));
        assertFalse(OAuthManager.isTokenAuthExpiredError(500, "Internal Server Error"));
        assertFalse(OAuthManager.isTokenAuthExpiredError(400, null));
    }

    @Test
    public void testClassifyTokenCheckResponse_AllCases() {
        assertEquals(
                OAuthManager.TokenVerificationStatus.VERIFIED,
                OAuthManager.classifyTokenCheckResponse(200, "{\"id\":\"123\"}")
        );
        // Refresh 400 (non-auth, e.g. token < 24h) -> UNVERIFIED_TRANSIENT
        assertEquals(
                OAuthManager.TokenVerificationStatus.UNVERIFIED_TRANSIENT,
                OAuthManager.classifyTokenCheckResponse(400, "{\"error\":{\"code\":10,\"message\":\"Cannot refresh yet\"}}")
        );
        // API 500 -> UNVERIFIED_TRANSIENT
        assertEquals(
                OAuthManager.TokenVerificationStatus.UNVERIFIED_TRANSIENT,
                OAuthManager.classifyTokenCheckResponse(500, "Internal Server Error")
        );
        // Real expired token -> EXPIRED_AUTH
        assertEquals(
                OAuthManager.TokenVerificationStatus.EXPIRED_AUTH,
                OAuthManager.classifyTokenCheckResponse(401, "Unauthorized")
        );
        assertEquals(
                OAuthManager.TokenVerificationStatus.EXPIRED_AUTH,
                OAuthManager.classifyTokenCheckResponse(400, "{\"error\":{\"code\":190,\"message\":\"Session has expired\"}}")
        );
    }

    @Test
    public void testShortLivedVsLongLivedExpiresInResolution() {
        assertEquals(3600L, OAuthManager.resolveShortLivedExpiresIn(0L));
        assertEquals(3600L, OAuthManager.resolveShortLivedExpiresIn(-1L));
        assertEquals(1800L, OAuthManager.resolveShortLivedExpiresIn(1800L));

        assertEquals(60L * 86400L, OAuthManager.resolveLongLivedExpiresIn(0L));
        assertEquals(5184000L, OAuthManager.resolveLongLivedExpiresIn(5184000L));
    }

    @Test
    public void testUnverifiedCallbackDoesNotTriggerOnSuccess() {
        AtomicBoolean successCalled = new AtomicBoolean(false);
        AtomicBoolean errorCalled = new AtomicBoolean(false);
        OAuthManager.OAuthCallback cb = new OAuthManager.OAuthCallback() {
            @Override
            public void onSuccess(SocialPlatform platform, String message) {
                successCalled.set(true);
            }

            @Override
            public void onError(String errorMessage) {
                errorCalled.set(true);
            }
        };

        cb.onUnverified(SocialPlatform.THREADS, "Network error");
        assertFalse("Unverified network/API failure must not trigger onSuccess", successCalled.get());
        assertTrue("Default onUnverified delegates to onError so caller knows it is unverified", errorCalled.get());
    }

    @Test
    public void testExpiryTimestampAndChannelConnectionHelpers() {
        long now = 1_700_000_000_000L;
        assertFalse(SecurePreferenceManager.isExpiryTimestampExpired(0L, now));
        assertFalse(SecurePreferenceManager.isExpiryTimestampExpired(now + 60_000L, now));
        assertTrue(SecurePreferenceManager.isExpiryTimestampExpired(now, now));
        assertTrue(SecurePreferenceManager.isExpiryTimestampExpired(1L, now));

        assertFalse(SecurePreferenceManager.isChannelConnectedState(false, "valid_token", false));
        assertFalse(SecurePreferenceManager.isChannelConnectedState(true, "", false));
        assertFalse(SecurePreferenceManager.isChannelConnectedState(true, null, false));
        assertFalse(SecurePreferenceManager.isChannelConnectedState(true, "valid_token", true));
        assertTrue(SecurePreferenceManager.isChannelConnectedState(true, "valid_token", false));
    }

    @Test
    public void testDedicatedFacebookPageTokenIsolationFromExpiredOAuth() {
        long now = 1_700_000_000_000L;

        // Same token (no dedicated page token)
        assertFalse(SecurePreferenceManager.hasDedicatedFacebookPageToken("oauth_tok", "oauth_tok"));
        assertFalse(SecurePreferenceManager.hasDedicatedFacebookPageToken("", ""));

        // Dedicated page token differs from primary OAuth token (or primary is empty)
        assertTrue(SecurePreferenceManager.hasDedicatedFacebookPageToken("", "page_tok"));
        assertTrue(SecurePreferenceManager.hasDedicatedFacebookPageToken("expired_oauth_tok", "page_tok"));

        // Expired OAuth + dbConnected=false must NOT invalidate dedicated Page Token
        assertFalse(SecurePreferenceManager.isFacebookTokenExpiredState(
                "expired_oauth_tok", "page_tok", 1L, 0L, now
        ));
        assertTrue(SecurePreferenceManager.isFacebookChannelConnectedState(
                false, "expired_oauth_tok", "page_tok", 1L, 0L, now
        ));

        // Dedicated Page Token marked expired on its own expiry slot IS expired/disconnected
        assertTrue(SecurePreferenceManager.isFacebookTokenExpiredState(
                "expired_oauth_tok", "page_tok", 1L, 1L, now
        ));
        assertFalse(SecurePreferenceManager.isFacebookChannelConnectedState(
                true, "expired_oauth_tok", "page_tok", 1L, 1L, now
        ));

        // Without dedicated Page Token, dbConnected=false or expired OAuth still disconnects channel
        assertTrue(SecurePreferenceManager.isFacebookTokenExpiredState(
                "expired_oauth_tok", "expired_oauth_tok", 1L, 0L, now
        ));
        assertFalse(SecurePreferenceManager.isFacebookChannelConnectedState(
                false, "valid_oauth_tok", "valid_oauth_tok", now + 60_000L, 0L, now
        ));
    }
}
