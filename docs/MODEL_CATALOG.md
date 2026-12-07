# Text model audit — 2026-12-07

The app needs text generation, comment classification/replies and literal Vietnamese-to-English image-search translation. It does not need image/audio generation, embedding or tool-enabled reasoning models for these tasks. This audit checks official model IDs, lifecycle, free-tier availability and compatibility with the app endpoints. It is not a generation-quality benchmark; live catalog acceptance is recorded separately below.

## Retained catalog

| Provider | Model ID | Role in this app |
| --- | --- | --- |
| Gemini | `gemini-3.5-flash-lite` | Default for all three tasks; stable, designed for high-volume text/translation |
| Gemini | `gemini-3.1-flash-lite` | Stable fallback and existing saved selections |
| Gemini | `gemma-4-26b-a4b-it` | Additional free text alternative through the Gemini API |
| Gemini | `gemma-4-31b-it` | Additional free text alternative through the Gemini API |
| Groq | `openai/gpt-oss-20b` | Default for all three tasks; smaller general-purpose option |
| Groq | `openai/gpt-oss-120b` | Larger alternative; no per-task quality claim without a benchmark |
| Groq | `qwen/qwen3.8-27b` | Current alternative listed in Free Plan limits |
| OpenRouter | `openrouter/free` | Default free router; actual selected model can vary |
| OpenRouter | API-listed `owner/model:free` | Only if all catalog fee fields are zero and text output is supported |

All task selectors support the same text catalog. Keep one shared model initially; separate task models are optional. Sharing a model also avoids duplicate connection probes and can reuse outline translation.

## Removed models

- `gemini-2.5-flash`: retired on **2026-12-01**; requests now route to 3.5 Flash-Lite. Removed from eligibility, cached selections and fallback defaults.
- `gemini-2.5-flash-lite`: restricted to legacy accounts. Excluded entirely from this app catalog, even if present in a saved cache or API response, to keep current options consistent. This is a product choice; it is not a claim that Google has shut down every legacy endpoint.
- Gemini 1.5/2.0 and retired previews: excluded from the active text fallback defaults.
- Groq Llama 3.1 8B / 3.3 70B: retired for free/developer accounts on **2026-08-16**; not advertised.
- Groq Qwen 3.6 27B: replaced by Qwen 3.8 on **2026-09-14**.
- Paid-only, image/audio/embedding models are not added. Newer general-purpose models are not added merely because they are newer.

## Account filtering and compatibility

Before the first refresh, Settings shows the curated initial catalog. After refresh, it uses only supported IDs returned by that provider account API. It does not append defaults or saved IDs missing from that list. Old cached lists are filtered, deduplicated and rewritten without excluded IDs. Saved task selections for excluded IDs normalize to the provider default in the configuration draft and require revalidation; no key is deleted. Dynamic OpenRouter catalogs are valid for 24 hours and only when written by the current cache format. Older catalogs show only `openrouter/free` until **Check key** refreshes the current routes.

Gemini/Gemma use `generateContent`, optional system instructions and normal/SSE text responses. Thought-marked response parts are excluded from the post text. Groq uses its OpenAI-compatible endpoint; probes send low reasoning effort only for GPT-OSS. OpenRouter uses zero-price routing ceilings. None of these checks establishes the account billing plan; use an appropriate free-tier account.

## Official sources

- [Google model availability and restricted 2.5 access](https://aistudio.google.com/docs/models)
- [Google retirement dates](https://aistudio.google.com/docs/deprecations)
- [Gemini/Gemma free-tier pricing](https://aistudio.google.com/docs/pricing)
- [Gemini 3.5 Flash-Lite](https://aistudio.google.com/docs/models/gemini-3.5-flash-lite)
- [Gemini 3.1 Flash-Lite](https://aistudio.google.com/docs/models/gemini-3.1-flash-lite)
- [Gemma via Gemini API and system instructions](https://gemma.ai/deployment/gemini-api/)
- [Groq supported models](https://console.groq.com/docs/models)
- [Groq Free Plan limits](https://console.groq.com/docs/rate-limits)
- [Groq retirement dates](https://console.groq.com/docs/deprecations)
- [OpenRouter free variants](https://openrouter.ai/docs/guides/routing/model-variants/free)

## Acceptance for the first catalog update

- Debug and Android-test APK builds succeeded.
- JVM: **83/83 tests passed** (including retired-ID exclusion and normal/SSE fallback with thought filtering).
- Android: **10/10 tests passed** (six configuration-storage tests, four settings tests). The isolated UI fixture verifies a one-model account catalog stays one model after Settings loads; missing defaults and retired saved IDs are not appended.
- `git diff --check` passed.
- Real account-specific model access must be refreshed with **Check key** in the app; this audit did not extract or submit saved credentials.

## Settings acceptance follow-up

The image task is explicitly labelled **Image search translation model** in Vietnamese and English. The three task selectors remain independent, with a hint explaining that a shared model is allowed. Tests inject old preferences containing 2.5 Flash/Flash-Lite in both cached lists and saved task selections; all three spinners must show only current eligible options. Additional storage cases cover deduplication, preserving credentials and invalidating old OpenRouter free routes.

Follow-up results: **83/83 JVM tests, 12/12 Android tests passed**. Debug APK build succeeded. Android Lint succeeded with **0 errors, 469 warnings**. The updated APK was installed over the existing app without clearing data. All three Gemini dropdowns were inspected directly: each displayed only 3.1 Flash-Lite, 3.5 Flash-Lite, Gemma 4 26B A4B and Gemma 4 31B. **Check key** successfully refreshed the real Gemini account catalog through the app; opening the dropdown again confirmed no 2.5 models returned. No credential was extracted, no generation probe was sent, and no post was published. Groq/OpenRouter live account catalogs were not checked in this pass.

The user accepts web search/download as the image workflow. The image-task selector controls fallback translation, not image-pixel generation.

![Current model options after account refresh](images/pr68-model-options.png)
