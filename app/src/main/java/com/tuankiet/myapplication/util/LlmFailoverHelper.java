package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.LLMConfig;
import java.util.List;
import java.util.Set;

/** Deterministic provider selection. The request owner controls retries and cancellation. */
public final class LlmFailoverHelper {
    private LlmFailoverHelper() {}

    public static boolean eligibleStatus(int status) {
        return status == 429 || status >= 500 && status <= 599;
    }

    public static LLMConfig select(int status, String primary, List<LLMConfig> verifiedCandidates, Set<String> attempted) {
        if (!eligibleStatus(status)) return null;
        for (LLMConfig candidate : verifiedCandidates) {
            if (com.tuankiet.myapplication.model.ApiProvider.supported(candidate.getProvider()) &&
                    !candidate.getProvider().equals(primary) && !attempted.contains(candidate.getProvider()) &&
                    candidate.getApiKey() != null && !candidate.getApiKey().trim().isEmpty()) return candidate;
        }
        return null;
    }

    public static List<LLMConfig> verifiedCandidates(com.tuankiet.myapplication.data.SecurePreferenceManager prefs) {
        java.util.ArrayList<LLMConfig> candidates = new java.util.ArrayList<>();
        for (String provider : new String[]{LLMConfig.PROVIDER_GEMINI, LLMConfig.PROVIDER_GROQ, LLMConfig.PROVIDER_OPENROUTER}) {
            LLMConfig config = prefs.getConfig(provider);
            if (prefs.isConnectionVerified(config) && prefs.isFreeCatalogChecked(provider)) candidates.add(config);
        }
        return candidates;
    }
}
