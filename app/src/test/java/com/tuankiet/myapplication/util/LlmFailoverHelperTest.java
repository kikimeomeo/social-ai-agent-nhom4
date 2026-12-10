package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.LLMConfig;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import static org.junit.Assert.*;

public class LlmFailoverHelperTest {
    private LLMConfig config(String provider, String key) {
        return new LLMConfig(provider, key, false, 0, 0,
                com.tuankiet.myapplication.model.ApiProvider.defaults(provider).get(0),
                com.tuankiet.myapplication.model.ApiProvider.defaults(provider).get(0),
                com.tuankiet.myapplication.model.ApiProvider.defaults(provider).get(0));
    }
    @Test public void rateLimitAndServerFailuresChooseAnotherProvider() {
        LLMConfig groq = config(LLMConfig.PROVIDER_GROQ, "test");
        for (int status : new int[]{429, 500, 503, 599}) {
            assertSame(groq, LlmFailoverHelper.select(status, LLMConfig.PROVIDER_GEMINI,
                    Arrays.asList(config(LLMConfig.PROVIDER_GEMINI, "primary"), groq), Collections.emptySet()));
        }
    }
    @Test public void authRequestAndNetworkErrorsDoNotFailover() {
        for (int status : new int[]{0, 400, 401, 403, 404, 499, 600}) {
            assertNull(LlmFailoverHelper.select(status, LLMConfig.PROVIDER_GEMINI,
                    Arrays.asList(config(LLMConfig.PROVIDER_GROQ, "test")), Collections.emptySet()));
        }
    }
    @Test public void skipsEmptyAndAlreadyAttemptedCandidates() {
        LLMConfig router = config(LLMConfig.PROVIDER_OPENROUTER, "test");
        assertSame(router, LlmFailoverHelper.select(429, LLMConfig.PROVIDER_GEMINI,
                Arrays.asList(config(LLMConfig.PROVIDER_GROQ, ""), router), Collections.emptySet()));
        assertNull(LlmFailoverHelper.select(503, LLMConfig.PROVIDER_GEMINI,
                Arrays.asList(router), new HashSet<>(Arrays.asList(LLMConfig.PROVIDER_OPENROUTER))));
    }
    @Test public void emptyListStopsCleanly() {
        assertNull(LlmFailoverHelper.select(429, LLMConfig.PROVIDER_GEMINI, Collections.emptyList(), Collections.emptySet()));
    }
}
