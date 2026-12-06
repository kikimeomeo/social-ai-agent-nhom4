# AI provider configuration

Supported providers: Google Gemini, Groq, and OpenRouter Free.

## Setup

1. Open Settings, choose a provider, enter the key and select the main model. Each provider keeps its own key and models.
2. **Check key** authenticates the key and refreshes the supported model list without generating content. OpenRouter uses its authenticated `/key` endpoint because `/models` is public. This check does not attest the billing plan.
3. **Connect & save** sends a small JSON probe to each distinct selected post, comment, and image-text model. Shared model IDs are probed once. All three visible selections must be available before activation. Available usage is recorded; saving only occurs on success and switches off Demo. A successful key check reports an active connection only for the exact selected configuration outside Demo.
4. The primary model handles posts. **Advanced settings** exposes separate comment and image-description/search-translation models plus legacy usage totals. Changing the primary model updates tasks still sharing it, while explicit task overrides are preserved. The image-text model translates the user's exact input into English when image search needs a fallback; it does not generate image pixels. If it shares the post model, the translation can be reused from the outline response. Otherwise, it is called lazily after the primary-language search is insufficient. Translation token usage is recorded. Demo does not call the LLM.
5. Illustrations use Google Images, Bing Images and then the anonymous Openverse API, followed by local templates. See WEB_IMAGE_SEARCH.md.


Unsaved key drafts are discarded when switching providers. The old OpenAI configuration remains in legacy storage but cannot be activated through this screen.

## Free-only policy

- Gemini's supported text catalog includes `gemini-3.5-flash-lite` (initial default) and `gemini-3.1-flash-lite`. Saved 3.1 selections are retained.
- Groq's initial supported text catalog is `openai/gpt-oss-20b` and `openai/gpt-oss-120b`.
- OpenRouter allows `openrouter/free` and `:free` text models with zero reported catalog fees. Refresh checks catalog pricing; requests also include zero prompt/completion/request price ceilings. The free router can choose different actual models across requests.
- Account-specific access is tested before activation. Quota and billing plans can change after a check. A checked free-model catalog is not a statement about account billing; the app does not claim to verify Gemini/Groq account plans.
- No automatic switch to a paid model or different provider is configured. Text generation's streaming fallback uses the same selected model. Paid image APIs are disabled. Web image search is independent of the text API configuration and falls back to local templates.

## Storage and compatibility

Keys use AES-GCM with Android Keystore. Encryption must finish before preferences are changed; an encryption failure aborts the save. New ciphertext uses an `AES2:` marker. Existing AES/XOR configurations can be read for migration but must be rechecked before activation. Secret preferences are excluded from cloud backup and device transfer.

Connection checks are bound to the exact provider, key, and three model selections. Validation requests have their own usage records; they do not get added as fabricated zero-cost calls to the legacy token/cost totals. The detailed request ledger and provider-cost reconciliation are separate follow-up work. The settings panel explicitly labels the existing calculated cost totals as legacy estimates.

## Validation

- `ApiProviderTest`: provider boundaries, free-model eligibility, zero-fee catalog parsing and OpenRouter zero-price routing.
- `ApiConfigurationStorageTest` (Android): provider isolation, encrypted storage, legacy migration, invalid save preservation, and exact key/model verification identity.
- `ApiSettingsUiTest` (Android): switching providers loads the correct model catalog without copying an unsaved key into another provider.

Live acceptance still requires real free-tier accounts: test every provider with valid/invalid keys, unavailable models, exhausted quota, offline mode and a real streaming generation. Do not commit test credentials.

References:

- [Gemini models](https://ai.google.dev/api/models)
- [Groq models](https://console.groq.com/docs/models)
- [OpenRouter models](https://openrouter.ai/docs/api/api-reference/models/get-models)
- [OpenRouter price ceilings](https://openrouter.ai/blog/tutorials/how-to-get-the-lowest-cost-llm-inference-on-openrouter/)
