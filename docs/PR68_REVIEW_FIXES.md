# PR68 review acceptance — 2026-12-07

Branch: `feature/67-free-api-web-images`. Tracking: #67, PR #68.

## 1. Existing database v9

`onOpen` adds either missing image column idempotently on a writable database. Reads tolerate missing optional columns. Android regression uses a unique temporary v9 database, removes both columns, reads a legacy cursor, reopens without a version upgrade, and verifies the existing draft and subsequent writes survive. No application data is reset.

## 2. Gemini fallback

Both normal and SSE requests try the selected model first, followed by eligible free models from the cached account catalog (initial catalog only if no cache exists). Duplicates, other providers and unsupported models are excluded. HTTP 429/503, other transient server errors and unavailable models permit fallback. HTTP 400/401/403 stop immediately. Tests simulate 429 → 503 → success for both endpoints and verify the actual model recorded.

## 3. Text model catalog

**Subsequent audit:** the catalog below describes the initial review fix. The [model audit](MODEL_CATALOG.md) supersedes it: both 2.5 Flash and restricted legacy 2.5 Flash-Lite are excluded from the app, old caches are cleaned, and Settings retains only the fetched account catalog.

Gemini additionally allows 2.5 Flash/Flash-Lite and Gemma 4 31B/26B A4B. Groq adds Qwen 3.8 27B alongside GPT-OSS 20B/120B. Every selection still requires API catalog availability and a successful probe before activation.

The Llama 3.1/3.3 IDs suggested in review were retired for free/developer accounts on 2026-08-16. Qwen 3.8 replaces Qwen 3.6, retired on 2026-09-14. They are therefore not advertised as current free options. A model having a free tier does not verify the account billing plan.

Sources checked on 2026-12-07:

- [Groq supported models](https://console.groq.com/docs/models)
- [Groq model retirement dates](https://console.groq.com/docs/deprecations)
- [Gemini/Gemma pricing](https://aistudio.google.com/docs/pricing)

## 4. Connection probe

Optional `response_format` is omitted. Plain/fenced JSON accepts only boolean `ok: true`. Groq `reasoning_effort: low` is restricted to GPT-OSS. Gemini probe does not require structured-output support and ignores thought parts. OpenRouter zero-price routing is retained. Fixtures verify router/Qwen requests and successful fenced responses.

## 5. Image redirects

The downloader follows at most five 301/302/303/307/308 redirects explicitly. Each resolved Location must use HTTPS, contain no credentials, and target a public destination. DNS public-address checks remain active for every connection, including IPv6 unique-local rejection. The overall timeout, file-size and decode bounds remain enforced. Android fixtures cover relative/cross-host redirects, saved image bytes, missing Location, HTTP downgrade, private IPv4/IPv6 targets and redirect loops.

## 6. Settings layout

All three task selectors are together in the API card and visible initially. The expand button controls usage statistics only. UI tests verify provider switching, selections, visible grouping and key-check state.

![Grouped task models](images/pr68-settings-models.png)

## Verification

- Debug APK and instrumentation APK built successfully.
- JVM: **82/82 passed**.
- Android review regressions: **10/10 passed** (database 3, settings 3, downloader 4).
- Related Android regressions: **21/21 passed** (API storage 5, post queue 2, image-language flow 5, review restoration 5, image choices 1, search extraction/fallback 3).
- Android Lint: **0 errors, 469 warnings**; task succeeded. The report generator logged quick-fix suggestion errors for existing Vietnamese ellipsis strings; these did not stop analysis/report generation.
- `git diff --check` passed.

API error responses and redirects are deterministic intercepted fixtures, not live provider acceptance. Real Gemini/Groq/OpenRouter account quota, billing and live generation were not revalidated in this review pass. No real posts were published.
