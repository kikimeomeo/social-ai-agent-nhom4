package com.tuankiet.myapplication.data;

import org.junit.Test;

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
}
