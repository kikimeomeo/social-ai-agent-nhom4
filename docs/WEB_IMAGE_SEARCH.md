# On-device web image search

Branch: `feature/67-free-api-web-images`.
Tracking issue: https://github.com/kikimeomeo/social-ai-agent-nhom4/issues/67

## User flow

Post generation automatically finds up to three web images, downloads usable results, and selects the first. Both the create screen and full preview show a row of choices. Selecting another image updates the attachment and clears approval. **Find other images** reuses the original user input and its optional English translation, advances the search page, and excludes URLs from the previous group. Source links open externally. If no usable image can be downloaded, the post receives a clearly labelled local template and creation still succeeds.

The primary search query is the original user input, preserving Vietnamese and avoiding summarization or truncation. The existing outline request asks for a literal English translation in `[IMAGE_SEARCH_EN: ...]`; this is used only when the primary query cannot provide enough downloadable images. The marker is removed before the outline is passed to writers. Search order is Google with the original input, Google with the English fallback, then Bing and Openverse in the same language order if still needed. A login/CAPTCHA skips further queries on the blocked provider. Demo and malformed responses do not fabricate an English translation. The selected image-text model supplies only a literal English fallback translation. If it shares the post model, the existing outline response can supply it; otherwise the image-text model is called only when primary-language results are insufficient. There is no AI image generation request. See [API_PROMPTS.md](API_PROMPTS.md) for exported prompt samples.

## Search and downloads

`WebImageSearch` runs on a worker thread and owns a WebView created/destroyed on the main thread. It reads the rendered public search DOM using `evaluateJavascript` without exposing a native JavaScript bridge. Google Images is first; Bing Images is used after a login/CAPTCHA, missing results, or timeout. Openverse is the third provider and uses its anonymous HTTPS API rather than WebView, with a reserved time budget. HTTP 429 or invalid API responses degrade to the remaining available images or a local template without retry loops. Challenges are not solved and sign-in is not attempted. Google result cards may be opened to obtain original-host image URLs; Google-hosted thumbnails and the logo are excluded. A bounded service budget also covers downloads. Interrupting generation terminates the search and discards files downloaded by the cancelled request.

`WebImageDownloader` requires HTTPS, follows up to five redirects with HTTPS and public-destination checks at each hop, and rejects private/local network destinations (including IPv6 unique-local addresses), limits files to 8 MiB, and validates decoded JPEG/PNG/WebP dimensions (at least 300 x 200, at most 20 megapixels). Files are stored in persistent internal `files/web_images`.

Search extraction depends on the provider DOM and may break after website changes. Source metadata includes the available source-page URL, image URL, provider and title. Openverse additionally preserves creator/creator URL, license/version/URL and attribution text. The preview displays credit and the reported license with links; plain Google/Bing images never receive invented license metadata. Search results do not prove ownership, license or relevance, and may include watermarked or low-resolution stock images. The UI does not invent license claims.

## Draft persistence

Database version 9 added `image_options` JSON and `image_search_page`; version 10 adds the request-usage ledger and analytics denominators while retaining these image fields. INSERT, UPDATE and reads preserve all three choices, their sources and local files. The selected attachment remains in `image_url`; older drafts are retained by an additive migration. Opening an existing v9 test database also repairs either missing image column without changing the DB version or dropping drafts. Cursor reads tolerate legacy projections without these optional columns. Preview copies and callbacks preserve the options. Posting continues to use the selected `image_url`; selecting an image never posts anything.

Unreferenced files older than seven days are removed on subsequent searches. Files referenced by saved posts (including alternative choices) are retained. No API credentials are included in search requests.

## Verification

- JVM tests cover keyword extraction and draft image JSON round trips.
- Android tests cover database reopening/migration, three-image selection in full preview, invalid downloads, duplicate/thumbnail filtering, and switching Google to Bing on a simulated challenge.
- Opt-in `WebImageSearchLiveTest` checks distinct Google candidates and available downloads; individual source failures (including HTTP 429) are recorded. Its orchestrator integration requires available downloaded choices (up to three), verifies first-image selection, and checks that the next group excludes all previous URLs. Deterministic fixtures verify the full three-slot case; live sources may legitimately supply fewer images after rate limits.
- Opt-in `CreateWebImagesLiveTest` runs the entire create flow using Demo text and real web images, selects the second available image (or the first if only one exists) and captures `files/web-images-acceptance.png`. It restores the original Demo setting and never publishes.
- Network tests require instrumentation argument `liveImages=true`; normal test runs skip them. Live results and availability vary.

## Review-state regression fixes

Image-search locks are owned by request completion, not by image-view rendering callbacks. Thumbnail selection, attachment removal and starting another generation are disabled while a search is pending. Responses from invalidated requests cannot update a new review view.

The create fragment saves its unsaved Post, current step and platform through activity recreation. The full preview saves its edited working copy and the parent reconnects its callbacks after restoration. Tests verify text, selected image and source metadata across recreation, including edits made in the full preview.

Attachments without web metadata are labelled "Attached image". Only known internally generated template filenames are identified as templates. `ReviewStateRegressionTest` covers all three reported defects and the restored preview callback.

## Issue #67 completion

All three task model selectors are available. Openverse fills missing images after Google/Bing. Tests cover anonymous API request/query parsing, rate limits, metadata persistence, source credits, provider order and lazy image-model translation.

## Latency adjustment

Search/download orchestration uses a 35-second budget instead of 65 seconds, reserves 10 seconds for Openverse, caps each provider query at 7 seconds and each image download at 4 seconds. This budget does not include a separate LLM translation request or the content-generation stages. WebView polls begin earlier, preserve partial results on each poll, and return stable partial results rather than waiting for all three slots. A regression test verifies a single available image returns without waiting for the full search timeout. Network results can legitimately be fewer after shorter timeouts.

## Parallel generation and aspect ratios

The image task is submitted before the outline API request, using the original user input immediately. It runs on the worker pool alongside outline and channel writing; the completed image result is joined during packaging. Both text and images are ready when review opens. A cached outline translation is reused if it is already available; otherwise the image model is called only if a fallback translation is needed. Cancellation tracks the actual image Future so it can be interrupted with the generation run.

Create and full-preview image frames use wrap-content height, adjustViewBounds and fitCenter with a 520dp maximum height. Portrait and landscape images are shown without center-cropping; tall images may have side margins at the height cap. Thumbnails also show the entire image. This affects preview presentation only and does not crop or change the downloaded attachment.

`ParallelVisualGenerationTest` requires writing and image tasks to overlap using synchronization latches. The aspect-ratio regression test switches between 600x1000 portrait and 1000x500 landscape fixtures in both screens, then checks the frame dimensions and scale type.
