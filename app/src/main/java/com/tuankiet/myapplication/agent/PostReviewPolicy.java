package com.tuankiet.myapplication.agent;

import android.content.Context;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.model.Post;
import com.tuankiet.myapplication.model.SocialPlatform;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Human-in-the-loop review, accurate character counting, AI rewrite prompt/sanitization,
 * and publish safety gate for F4 (Preview & Approval screen).
 */
public final class PostReviewPolicy {

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}"
    );
    private static final Pattern VN_PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)(?:\\+?84|0)(?:3|5|7|8|9)(?:[\\s.\\-]*\\d){8}(?!\\d)"
    );
    private static final Pattern GENERAL_PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)\\d{3,4}[\\s.\\-]\\d{3}[\\s.\\-]\\d{3,4}(?!\\d)"
    );
    private static final Pattern TWELVE_DIGIT_ID_PATTERN = Pattern.compile(
            "(?<!\\d)\\d{12}(?!\\d)"
    );
    private static final Pattern CARD_OR_BANK_DIGITS_PATTERN = Pattern.compile(
            "(?<!\\d)\\d{4}[\\s.\\-]?\\d{4}[\\s.\\-]?\\d{4}[\\s.\\-]?\\d{4}(?!\\d)"
    );
    private static final Pattern NINE_DIGIT_WITH_ID_CONTEXT_PATTERN = Pattern.compile(
            "(?i)(cccd|cmnd|căn cước|can cuoc|chứng minh|chung minh|stk|số tài khoản|so tai khoan|mã số thuế|ma so thue|hộ chiếu|ho chieu|passport).{0,25}\\d{6,}"
    );
    private static final Pattern ADDRESS_PATTERN = Pattern.compile(
            "(?i)(số\\s*\\d+[a-z]?(?:/\\d+)?\\s+(?:đường|duong|phố|pho|ngõ|ngo|hẻm|hem)|phường\\s+[\\p{L}\\d\\s]{2,20},?\\s*quận\\s+[\\p{L}\\d\\s]{1,20})"
    );
    private static final Pattern UNSOURCED_STAT_NUMBER_PATTERN = Pattern.compile(
            "(?i)(\\b\\d{1,3}(?:[.,]\\d+)?%\\s+(?:người dùng|khách hàng|doanh nghiệp|nhân sự|dân số|thị trường|chuyên gia|lập trình viên|developer)|(?:tăng|giảm|tiết kiệm|tăng trưởng)\\s+\\d{2,4}%)"
    );

    // Safety pre-check severity levels (F4 Advanced - Issue #49)
    public static final String SEVERITY_NONE = "NONE";
    public static final String SEVERITY_WARNING = "WARNING"; // Yellow/Amber
    public static final String SEVERITY_DANGER = "DANGER";   // Red

    // Hook option style codes (F4 Advanced - Issue #49)
    public static final String HOOK_STYLE_SHOCK = "SHOCK";
    public static final String HOOK_STYLE_QUESTION = "QUESTION";
    public static final String HOOK_STYLE_DATA = "DATA";

    private static final String[] PROFANITY_WORDS = {
            "địt", "đụ", "đéo", "lồn", "cặc", "vcl", "vkl", "đm", "đkm",
            "óc chó", "ngu xuẩn", "khốn nạn", "rác rưởi", "lũ ngu", "bọn ngu",
            "fuck", "fucking", "shit", "bitch", "asshole"
    };

    // Official platform character limits
    public static final int FACEBOOK_CHAR_LIMIT = 63206;
    public static final int THREADS_CHAR_LIMIT = 500;
    public static final int LINKEDIN_CHAR_LIMIT = 3000;

    public static final double NEAR_LIMIT_RATIO = 0.90;

    // Rewrite instructions
    public static final String REWRITE_SHORTER = "SHORTER";
    public static final String REWRITE_FORMAL = "FORMAL";
    public static final String REWRITE_HOOK = "HOOK";

    // Safety gate decision codes
    public static final String CODE_APPROVED_READY = "APPROVED_READY";
    public static final String CODE_MISSING_HUMAN_APPROVAL = "MISSING_HUMAN_APPROVAL";
    public static final String CODE_NO_TARGET_CHANNEL = "NO_TARGET_CHANNEL";
    public static final String CODE_EMPTY_CONTENT = "EMPTY_CONTENT";
    public static final String CODE_THREADS_LIMIT_EXCEEDED = "THREADS_LIMIT_EXCEEDED";
    public static final String CODE_FACEBOOK_LIMIT_EXCEEDED = "FACEBOOK_LIMIT_EXCEEDED";
    public static final String CODE_LINKEDIN_LIMIT_EXCEEDED = "LINKEDIN_LIMIT_EXCEEDED";

    private static final String[] IMAGE_STYLE_PRESETS = {
            "modern minimalist 3D glassmorphism illustration, ocean blue and cyan luminous accents, clean studio lighting",
            "editorial isometric tech vector artwork, deep indigo and electric teal palette, crisp geometric depth",
            "clean modern infographic hero visual, emerald and ivory contrast, subtle architectural grid lines",
            "warm minimalist editorial studio visual, amber coral gradient lighting, refined contemporary typography space",
            "futuristic blueprint dark-slate composition, luminous sky-blue accents, high-contrast minimalist aesthetic",
            "soft abstract prism gradient artwork, royal violet and ocean cyan highlights, airy premium social media card"
    };

    private static final String[] DEMO_HOOKS_VI = {
            "🚀 DỪNG LƯỚT 15 GIÂY: Đây là góc nhìn thực tế nhất giúp bạn đi trước một bước!",
            "💡 Sự thật ít ai nói thẳng: Phần lớn mọi người đang bỏ lỡ cơ hội ngay trước mắt.",
            "⚡ Nếu bạn chỉ có 1 phút hôm nay, đừng bỏ qua bài học đắt giá này:",
            "🔎 Một thay đổi nhỏ nhưng tạo ra khác biệt gấp 3 lần hiệu quả — bạn đã thử chưa?"
    };

    private static final String[] DEMO_HOOKS_EN = {
            "🚀 STOP SCROLLING: Here is the sharpest practical insight you need this week.",
            "💡 Unpopular truth: Most teams are optimizing the wrong bottleneck right now.",
            "⚡ If you only read one post today, make it this breakdown:",
            "🔎 One subtle workflow shift that multiplies results without extra overhead:"
    };

    private PostReviewPolicy() {
    }

    /**
     * Returns true only when ALL targeted channels of the post have already been published.
     */
    public static boolean areAllTargetChannelsPublished(Post post) {
        if (post == null) {
            return false;
        }
        boolean hasFb = post.isTargetFacebook();
        boolean hasTh = post.isTargetThreads();
        boolean hasLi = post.isTargetLinkedIn();
        if (!hasFb && !hasTh && !hasLi) {
            String st = post.getStatus();
            return Post.STATUS_PUBLISHED.equalsIgnoreCase(st)
                    || Post.STATUS_HANDED_OFF.equalsIgnoreCase(st);
        }
        if (hasFb && !post.isPublishedFacebook()) {
            return false;
        }
        if (hasTh && !post.isPublishedThreads()) {
            return false;
        }
        if (hasLi && !post.isPublishedLinkedIn()) {
            return false;
        }
        return true;
    }

    /**
     * Returns true when the entire post must be locked as Read-Only in Preview
     * (either currently publishing/handed-off, or all targeted channels are already published).
     */
    public static boolean isPostReadOnly(Post post) {
        if (post == null) {
            return false;
        }
        String st = post.getStatus();
        if (Post.STATUS_PUBLISHING.equalsIgnoreCase(st)
                || Post.STATUS_PENDING.equalsIgnoreCase(st)
                || Post.STATUS_HANDED_OFF.equalsIgnoreCase(st)) {
            return true;
        }
        return areAllTargetChannelsPublished(post);
    }

    /**
     * Returns true if the given platform channel has already been published for this post.
     */
    public static boolean isChannelPublished(Post post, SocialPlatform platform) {
        if (post == null) {
            return false;
        }
        if (platform == SocialPlatform.THREADS) {
            return post.isPublishedThreads()
                    || (!post.isTargetFacebook() && !post.isTargetThreads()
                    && Post.STATUS_PUBLISHED.equalsIgnoreCase(post.getStatus()));
        }
        if (platform == SocialPlatform.LINKEDIN) {
            return post.isPublishedLinkedIn();
        }
        return post.isPublishedFacebook()
                || (!post.isTargetFacebook() && !post.isTargetThreads()
                && Post.STATUS_PUBLISHED.equalsIgnoreCase(post.getStatus()));
    }

    /**
     * Returns true when a specific platform tab in Preview should be Read-Only
     * (whole post is read-only, or this specific channel has already been published / is publishing).
     */
    public static boolean isChannelReadOnly(Post post, SocialPlatform platform) {
        if (isPostReadOnly(post)) {
            return true;
        }
        if (post == null) {
            return false;
        }
        if (platform == SocialPlatform.THREADS) {
            return post.isPublishedThreads()
                    || Post.STATUS_PUBLISHING.equalsIgnoreCase(post.getThreadsChannelStatus());
        }
        if (platform == SocialPlatform.LINKEDIN) {
            return post.isPublishedLinkedIn();
        }
        return post.isPublishedFacebook()
                || Post.STATUS_PUBLISHING.equalsIgnoreCase(post.getFbChannelStatus());
    }

    /**
     * Guards async AI rewrite / hook callbacks so results can only be written to an editable target channel.
     */
    public static boolean canApplyAsyncRewriteToChannel(Post post, SocialPlatform targetPlatform) {
        return post != null && targetPlatform != null && !isChannelReadOnly(post, targetPlatform);
    }

    /**
     * Returns true only when the async AI result's target channel is editable AND matches the currently visible tab.
     */
    public static boolean shouldBindAsyncRewriteToEditor(Post post,
                                                         SocialPlatform targetPlatform,
                                                         SocialPlatform currentActivePlatform) {
        return canApplyAsyncRewriteToChannel(post, targetPlatform)
                && targetPlatform == currentActivePlatform;
    }

    /**
     * Returns true if any channel on this post has already been published live.
     */
    public static boolean hasAnyPublishedChannel(Post post) {
        if (post == null) {
            return false;
        }
        return post.isPublishedFacebook()
                || post.isPublishedThreads()
                || post.isPublishedLinkedIn()
                || Post.STATUS_PUBLISHED.equalsIgnoreCase(post.getFbChannelStatus())
                || Post.STATUS_PUBLISHED.equalsIgnoreCase(post.getThreadsChannelStatus());
    }

    /**
     * Returns true when a saved post in Preview is eligible for deletion (DRAFT or FAILED
     * with no channel already published live).
     */
    public static boolean canDeletePost(Post post) {
        if (post == null || post.getId() <= 0 || isPostReadOnly(post) || hasAnyPublishedChannel(post)) {
            return false;
        }
        String st = post.getStatus();
        return Post.STATUS_DRAFT.equalsIgnoreCase(st)
                || Post.STATUS_FAILED.equalsIgnoreCase(st);
    }

    public static class CharCountResult {
        public final int count;
        public final int limit;
        public final int remaining;
        public final int overflow;
        public final boolean isEmpty;
        public final boolean isNearLimit;
        public final boolean isOverLimit;
        public final SocialPlatform platform;
        public final String formattedCounter;

        public CharCountResult(int count,
                               int limit,
                               boolean isEmpty,
                               boolean isNearLimit,
                               boolean isOverLimit,
                               SocialPlatform platform,
                               String formattedCounter) {
            this.count = count;
            this.limit = limit;
            this.remaining = limit - count;
            this.overflow = Math.max(0, count - limit);
            this.isEmpty = isEmpty;
            this.isNearLimit = isNearLimit;
            this.isOverLimit = isOverLimit;
            this.platform = platform;
            this.formattedCounter = formattedCounter;
        }
    }

    public static class SafetyCheckResult {
        public final boolean hasWarning;
        public final String severity;
        public final String warningMessage;

        public SafetyCheckResult(boolean hasWarning, String warningMessage) {
            this(hasWarning, hasWarning ? SEVERITY_WARNING : SEVERITY_NONE, warningMessage);
        }

        public SafetyCheckResult(boolean hasWarning, String severity, String warningMessage) {
            this.hasWarning = hasWarning;
            this.severity = hasWarning
                    ? (severity != null ? severity : SEVERITY_WARNING)
                    : SEVERITY_NONE;
            this.warningMessage = warningMessage;
        }

        public boolean isHighRisk() {
            return hasWarning && SEVERITY_DANGER.equals(severity);
        }
    }

    public static class HookOption {
        public final String styleCode;
        public final String styleLabel;
        public final String hookText;

        public HookOption(String styleCode, String styleLabel, String hookText) {
            this.styleCode = styleCode != null ? styleCode : HOOK_STYLE_SHOCK;
            this.styleLabel = styleLabel != null ? styleLabel : "Phương án Hook";
            this.hookText = hookText != null ? hookText.trim() : "";
        }
    }

    public static class PublishGateResult {
        public final boolean allowed;
        public final String code;
        public final String blockReason;
        public final boolean hasSafetyWarning;
        public final String safetyWarningMessage;

        public PublishGateResult(boolean allowed,
                                 String code,
                                 String blockReason,
                                 boolean hasSafetyWarning,
                                 String safetyWarningMessage) {
            this.allowed = allowed;
            this.code = code;
            this.blockReason = blockReason;
            this.hasSafetyWarning = hasSafetyWarning;
            this.safetyWarningMessage = safetyWarningMessage;
        }
    }

    /**
     * Returns the official character limit for a given social platform.
     */
    public static int getCharacterLimit(SocialPlatform platform) {
        if (platform == SocialPlatform.THREADS) {
            return THREADS_CHAR_LIMIT;
        }
        if (platform == SocialPlatform.LINKEDIN) {
            return LINKEDIN_CHAR_LIMIT;
        }
        return FACEBOOK_CHAR_LIMIT;
    }

    /**
     * Counts Unicode characters accurately (normalizing CRLF to LF and counting
     * Unicode code points so emojis like 🚀 or 🧵 count as 1 character rather than 2 UTF-16 units).
     */
    public static int countCharacters(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        return normalized.codePointCount(0, normalized.length());
    }

    /**
     * Evaluates character count, warning/error thresholds, and display label for a platform.
     */
    public static CharCountResult evaluateCharCount(String text, SocialPlatform platform) {
        return evaluateCharCount(null, text, platform);
    }

    public static CharCountResult evaluateCharCount(Context context, String text, SocialPlatform platform) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        int limit = getCharacterLimit(safePlatform);
        int count = countCharacters(text);
        boolean isEmpty = (text == null || text.trim().isEmpty());
        boolean isOverLimit = count > limit;
        int nearThreshold = (int) Math.floor(limit * NEAR_LIMIT_RATIO);
        boolean isNearLimit = !isOverLimit && count >= nearThreshold;

        String channelName = safePlatform.getShortName();
        String formattedCount = String.format(Locale.US, "%,d", count);
        String formattedLimit = String.format(Locale.US, "%,d", limit);

        String label;
        if (isOverLimit) {
            int over = count - limit;
            label = context != null
                    ? context.getString(R.string.f4_char_counter_over, formattedCount, formattedLimit, channelName, over)
                    : "⚠️ " + formattedCount + " / " + formattedLimit + " ký tự (Vượt " + channelName + " " + over + " ký tự!)";
        } else if (isNearLimit) {
            int left = limit - count;
            label = context != null
                    ? context.getString(R.string.f4_char_counter_near, formattedCount, formattedLimit, channelName, left)
                    : formattedCount + " / " + formattedLimit + " ký tự (" + channelName + " • còn " + left + ")";
        } else {
            label = context != null
                    ? context.getString(R.string.f4_char_counter_normal, formattedCount, formattedLimit, channelName)
                    : formattedCount + " / " + formattedLimit + " ký tự (" + channelName + ")";
        }

        return new CharCountResult(count, limit, isEmpty, isNearLimit, isOverLimit, safePlatform, label);
    }

    /**
     * Safety Pre-check (F4 Advanced): Scans post text for profanity, community-standard violations,
     * leaked personal info (PII), and unsourced statistics, returning Yellow (WARNING) or Red (DANGER).
     */
    public static SafetyCheckResult checkPostSafety(String content) {
        return checkPostSafety(null, content);
    }

    public static SafetyCheckResult checkPostSafety(Context context, String content) {
        if (content == null || content.trim().isEmpty()) {
            return new SafetyCheckResult(false, SEVERITY_NONE, null);
        }

        String lower = content.toLowerCase(Locale.ROOT);
        List<String> findings = new ArrayList<>();
        boolean highRisk = false;

        if (containsProfanity(lower)) {
            highRisk = true;
            findings.add(context != null
                    ? context.getString(R.string.f4_safety_profanity)
                    : "CẢNH BÁO ĐỎ (TỪ NGỮ PHẢN CẢM): Phát hiện từ ngữ thô tục/công kích không phù hợp tiêu chuẩn cộng đồng.");
        }

        if (containsCommunityViolation(lower)) {
            highRisk = true;
            findings.add(context != null
                    ? context.getString(R.string.f4_safety_community)
                    : "CẢNH BÁO NỘI DUNG: Phát hiện cụm từ cam kết quá mức hoặc vi phạm tiêu chuẩn cộng đồng của Facebook & Threads.");
        }

        if (containsPersonalInfo(content)) {
            highRisk = true;
            findings.add(context != null
                    ? context.getString(R.string.f4_safety_pii)
                    : "CẢNH BÁO BẢO MẬT (PII): Bài viết có chứa thông tin cá nhân nhạy cảm (SĐT, Email, CCCD/Địa chỉ...). Hãy kiểm tra kỹ trước khi công khai.");
        }

        if (hasUnsourcedStatistics(content, lower)) {
            findings.add(context != null
                    ? context.getString(R.string.f4_safety_unsourced_stats)
                    : "LƯU Ý (THIẾU NGUỒN SỐ LIỆU): Bài viết có đề cập đến số liệu/thống kê nhưng chưa dẫn nguồn tham chiếu cụ thể.");
        }

        if (findings.isEmpty()) {
            return new SafetyCheckResult(false, SEVERITY_NONE, null);
        }

        String joined = findings.size() == 1
                ? findings.get(0)
                : "• " + joinLines(findings);
        return new SafetyCheckResult(
                true,
                highRisk ? SEVERITY_DANGER : SEVERITY_WARNING,
                joined
        );
    }

    private static String joinLines(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append("\n• ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    public static boolean containsProfanity(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : PROFANITY_WORDS) {
            if (containsStandaloneTerm(lower, word)) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsCommunityViolation(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("cam kết 100%")
                || lower.contains("làm giàu cấp tốc")
                || lower.contains("chắc chắn kiếm")
                || lower.contains("hoa hồng khủng")
                || lower.contains("lợi nhuận 100%")
                || lower.contains("việc nhẹ lương cao")
                || lower.contains("chữa khỏi 100%")
                || lower.contains("nhà cái")
                || lower.contains("cá cược")
                || lower.contains("cá độ")
                || lower.contains("cờ bạc")
                || lower.contains("hack nick")
                || lower.contains("bán dữ liệu")
                || lower.contains("kích động bạo lực");
    }

    public static boolean hasUnsourcedStatistics(String rawContent, String lowerContent) {
        if (rawContent == null || rawContent.trim().isEmpty()) {
            return false;
        }
        String lower = lowerContent != null ? lowerContent : rawContent.toLowerCase(Locale.ROOT);
        boolean mentionsStatsPhrase = lower.contains("theo thống kê")
                || lower.contains("số liệu chứng minh")
                || lower.contains("theo nghiên cứu")
                || lower.contains("theo báo cáo")
                || lower.contains("khảo sát cho thấy");
        boolean mentionsStatsNumber = UNSOURCED_STAT_NUMBER_PATTERN.matcher(rawContent).find();

        if (!mentionsStatsPhrase && !mentionsStatsNumber) {
            return false;
        }

        boolean hasSourceCitation = lower.contains("nguồn")
                || lower.contains("trích")
                || lower.contains("source")
                || lower.contains("http://")
                || lower.contains("https://")
                || lower.contains("gartner")
                || lower.contains("mckinsey")
                || lower.contains("statista")
                || lower.contains("forbes")
                || lower.contains("harvard")
                || lower.contains("stanford");
        return !hasSourceCitation;
    }

    private static boolean containsStandaloneTerm(String lower, String term) {
        return Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(term) + "(?![\\p{L}\\d])")
                .matcher(lower)
                .find();
    }

    /**
     * Deterministic detection of Personal Identifiable Information (PII):
     * phone numbers, emails, national IDs (CCCD/CMND), bank accounts/cards, home addresses, OTPs.
     */
    public static boolean containsPersonalInfo(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String trimmed = text.trim();
        if (EMAIL_PATTERN.matcher(trimmed).find()
                || VN_PHONE_PATTERN.matcher(trimmed).find()
                || GENERAL_PHONE_PATTERN.matcher(trimmed).find()
                || TWELVE_DIGIT_ID_PATTERN.matcher(trimmed).find()
                || CARD_OR_BANK_DIGITS_PATTERN.matcher(trimmed).find()
                || NINE_DIGIT_WITH_ID_CONTEXT_PATTERN.matcher(trimmed).find()
                || ADDRESS_PATTERN.matcher(trimmed).find()) {
            return true;
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        return lower.contains("cccd")
                || lower.contains("cmnd")
                || lower.contains("căn cước")
                || lower.contains("số tài khoản")
                || lower.contains("so tai khoan")
                || lower.contains("mã otp")
                || lower.contains("ma otp")
                || lower.contains("địa chỉ nhà")
                || lower.contains("dia chi nha")
                || lower.contains("thẻ tín dụng")
                || lower.contains("the tin dung")
                || lower.contains("mật khẩu")
                || lower.contains("mat khau");
    }

    /**
     * Strict Human-in-the-loop Publish Safety Gate for multi-channel Post objects.
     * Guarantees an Agent can NEVER publish a post unless the human explicitly approved it
     * AND all target channels satisfy platform rules (Threads <= 500, Facebook <= 63,206).
     */
    public static PublishGateResult evaluatePublishGate(Post post, boolean explicitHumanApproval) {
        return evaluatePublishGate(null, post, explicitHumanApproval);
    }

    public static PublishGateResult evaluatePublishGate(Context context, Post post, boolean explicitHumanApproval) {
        if (post == null || !explicitHumanApproval || !post.isUserApproved()) {
            return new PublishGateResult(
                    false,
                    CODE_MISSING_HUMAN_APPROVAL,
                    context != null
                            ? context.getString(R.string.f4_gate_missing_approval)
                            : "CHỐT CHẶN AN TOÀN: AI Agent tuyệt đối không được tự ý đăng bài khi người dùng chưa bấm xác nhận duyệt!",
                    false,
                    null
            );
        }

        boolean targetFb = post.isTargetFacebook() && !post.isPublishedFacebook();
        boolean targetThreads = post.isTargetThreads() && !post.isPublishedThreads();
        boolean targetLi = post.isTargetLinkedIn() && !post.isPublishedLinkedIn();

        boolean anyConfiguredTarget = post.isTargetFacebook() || post.isTargetThreads() || post.isTargetLinkedIn();
        if (!anyConfiguredTarget) {
            return new PublishGateResult(
                    false,
                    CODE_NO_TARGET_CHANNEL,
                    context != null
                            ? context.getString(R.string.f4_gate_no_channel)
                            : "Vui lòng chọn ít nhất 1 kênh phát hành (Facebook Page hoặc Threads) trước khi đăng.",
                    false,
                    null
            );
        }

        // If all targeted channels were already published, validate all configured targets for idempotent checks
        if (!targetFb && !targetThreads && !targetLi) {
            targetFb = post.isTargetFacebook();
            targetThreads = post.isTargetThreads();
            targetLi = post.isTargetLinkedIn();
        }

        StringBuilder warnings = new StringBuilder();

        if (targetFb) {
            CharCountResult fbCount = evaluateCharCount(context, post.getContentFacebook(), SocialPlatform.FACEBOOK);
            if (fbCount.isEmpty) {
                return new PublishGateResult(
                        false,
                        CODE_EMPTY_CONTENT,
                        context != null
                                ? context.getString(R.string.f4_gate_empty_fb)
                                : "Nội dung bài viết cho Facebook Page đang trống. Vui lòng kiểm tra trước khi đăng.",
                        false,
                        null
                );
            }
            if (fbCount.isOverLimit) {
                return new PublishGateResult(
                        false,
                        CODE_FACEBOOK_LIMIT_EXCEEDED,
                        context != null
                                ? context.getString(R.string.f4_gate_fb_over_limit, FACEBOOK_CHAR_LIMIT, fbCount.count)
                                : "Nội dung Facebook vượt giới hạn " + FACEBOOK_CHAR_LIMIT + " ký tự (hiện có " + fbCount.count + " ký tự).",
                        false,
                        null
                );
            }
            SafetyCheckResult fbSafety = checkPostSafety(context, post.getContentFacebook());
            if (fbSafety.hasWarning && fbSafety.warningMessage != null) {
                warnings.append("• [Facebook] ").append(fbSafety.warningMessage).append("\n");
            }
        }

        if (targetThreads) {
            CharCountResult threadsCount = evaluateCharCount(context, post.getContentThreads(), SocialPlatform.THREADS);
            if (threadsCount.isEmpty) {
                return new PublishGateResult(
                        false,
                        CODE_EMPTY_CONTENT,
                        context != null
                                ? context.getString(R.string.f4_gate_empty_threads)
                                : "Nội dung bài viết cho Threads đang trống. Vui lòng kiểm tra trước khi đăng.",
                        false,
                        null
                );
            }
            if (threadsCount.isOverLimit) {
                return new PublishGateResult(
                        false,
                        CODE_THREADS_LIMIT_EXCEEDED,
                        context != null
                                ? context.getString(R.string.f4_gate_threads_over_limit, threadsCount.count, THREADS_CHAR_LIMIT, threadsCount.overflow)
                                : "Nội dung Threads đang dài " + threadsCount.count + " / " + THREADS_CHAR_LIMIT
                                + " ký tự (vượt " + threadsCount.overflow + " ký tự). Vui lòng rút gọn hoặc bấm 'Ngắn hơn' trước khi đăng!",
                        false,
                        null
                );
            }
            SafetyCheckResult threadsSafety = checkPostSafety(context, post.getContentThreads());
            if (threadsSafety.hasWarning && threadsSafety.warningMessage != null) {
                warnings.append("• [Threads] ").append(threadsSafety.warningMessage).append("\n");
            }
        }

        if (targetLi) {
            CharCountResult liCount = evaluateCharCount(context, post.getContentLinkedIn(), SocialPlatform.LINKEDIN);
            if (liCount.isEmpty) {
                return new PublishGateResult(
                        false,
                        CODE_EMPTY_CONTENT,
                        context != null
                                ? context.getString(R.string.f4_gate_empty_linkedin)
                                : "Nội dung bài viết cho LinkedIn đang trống.",
                        false,
                        null
                );
            }
            if (liCount.isOverLimit) {
                return new PublishGateResult(
                        false,
                        CODE_LINKEDIN_LIMIT_EXCEEDED,
                        context != null
                                ? context.getString(R.string.f4_gate_linkedin_over_limit, LINKEDIN_CHAR_LIMIT)
                                : "Nội dung LinkedIn vượt giới hạn " + LINKEDIN_CHAR_LIMIT + " ký tự.",
                        false,
                        null
                );
            }
        }

        String warningStr = warnings.toString().trim();
        return new PublishGateResult(
                true,
                CODE_APPROVED_READY,
                null,
                !warningStr.isEmpty(),
                warningStr.isEmpty() ? null : warningStr
        );
    }

    /**
     * Strict Human-in-the-loop Publish Safety Gate for a single platform (e.g. Preview dialog or direct API publish).
     */
    public static PublishGateResult evaluateSingleChannelPublishGate(String content,
                                                                     SocialPlatform platform,
                                                                     boolean explicitHumanApproval) {
        return evaluateSingleChannelPublishGate(null, content, platform, explicitHumanApproval);
    }

    public static PublishGateResult evaluateSingleChannelPublishGate(Context context,
                                                                     String content,
                                                                     SocialPlatform platform,
                                                                     boolean explicitHumanApproval) {
        if (!explicitHumanApproval) {
            return new PublishGateResult(
                    false,
                    CODE_MISSING_HUMAN_APPROVAL,
                    context != null
                            ? context.getString(R.string.f4_gate_missing_approval)
                            : "CHỐT CHẶN AN TOÀN: AI Agent tuyệt đối không được tự ý đăng bài khi người dùng chưa bấm xác nhận duyệt!",
                    false,
                    null
            );
        }

        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        CharCountResult countResult = evaluateCharCount(context, content, safePlatform);

        if (countResult.isEmpty) {
            return new PublishGateResult(
                    false,
                    CODE_EMPTY_CONTENT,
                    context != null
                            ? context.getString(R.string.f4_gate_empty_generic)
                            : "Nội dung bài viết đang trống, không thể xuất bản!",
                    false,
                    null
            );
        }

        if (countResult.isOverLimit) {
            String code = (safePlatform == SocialPlatform.THREADS)
                    ? CODE_THREADS_LIMIT_EXCEEDED
                    : (safePlatform == SocialPlatform.LINKEDIN ? CODE_LINKEDIN_LIMIT_EXCEEDED : CODE_FACEBOOK_LIMIT_EXCEEDED);
            return new PublishGateResult(
                    false,
                    code,
                    context != null
                            ? context.getString(R.string.f4_gate_single_over_limit, safePlatform.getShortName(), countResult.count, countResult.limit, countResult.overflow)
                            : "Nội dung " + safePlatform.getShortName() + " dài " + countResult.count + " / " + countResult.limit
                            + " ký tự (vượt " + countResult.overflow + " ký tự). Hãy chỉnh sửa hoặc dùng nút 'Ngắn hơn' trước khi đăng!",
                    false,
                    null
            );
        }

        SafetyCheckResult safety = checkPostSafety(context, content);
        return new PublishGateResult(
                true,
                CODE_APPROVED_READY,
                null,
                safety.hasWarning,
                safety.warningMessage
        );
    }

    /**
     * System prompt for real LLM section/post rewrite operations.
     */
    public static String buildRewriteSystemPrompt(SocialPlatform platform) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String platformRule = (safePlatform == SocialPlatform.THREADS)
                ? "Nền tảng đích: Meta Threads. QUY TẮC BẮT BUỘC: Tổng bài viết sau khi viết lại KHÔNG ĐƯỢC VƯỢT QUÁ 500 ký tự (ưu tiên 220–430 ký tự), giọng điệu tự nhiên, sắc bén, dễ khơi gợi thảo luận."
                : "Nền tảng đích: Facebook Page (giới hạn 63,206 ký tự). Chia đoạn thoáng mắt, dễ đọc trên điện thoại, giữ được nhịp điệu thu hút tương tác.";

        return "Bạn là biên tập viên mạng xã hội (Social Media Copywriter) cao cấp.\n" +
                platformRule + "\n" +
                "Quy tắc đầu ra NGHIÊM NGẶT:\n" +
                "1. CHỈ trả về đúng phần nội dung đã viết lại.\n" +
                "2. KHÔNG thêm lời dẫn (như 'Dưới đây là...', 'Bản viết lại:'), KHÔNG giải thích, KHÔNG bọc trong dấu ngoặc kép hoặc markdown code fence (```).\n" +
                "3. Giữ nguyên ngôn ngữ gốc của bài viết (Tiếng Việt hoặc English) và đảm bảo thông tin trung thực, không tự bịa số liệu.";
    }

    /**
     * User prompt for real LLM rewrite of either a selected section or the full post.
     */
    public static String buildRewriteUserPrompt(String fullText,
                                                String selectedSection,
                                                String instructionType,
                                                SocialPlatform platform,
                                                String language) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String langLabel = (language != null && !language.trim().isEmpty()) ? language.trim() : "theo ngôn ngữ gốc của văn bản";
        boolean hasSelection = selectedSection != null && !selectedSection.trim().isEmpty()
                && fullText != null && !selectedSection.trim().equals(fullText.trim());

        String taskInstruction;
        if (REWRITE_SHORTER.equalsIgnoreCase(instructionType)) {
            if (safePlatform == SocialPlatform.THREADS) {
                taskInstruction = "Hãy rút gọn súc tích hơn (giảm 30–50% độ dài), giữ trọn ý chính và câu hỏi tương tác. BẮT BUỘC độ dài tổng bài viết dưới 450 ký tự (tuyệt đối <= 500 ký tự).";
            } else {
                taskInstruction = "Hãy rút gọn súc tích hơn (giảm 30–50% độ dài), loại bỏ câu chữ rườm rà nhưng giữ nguyên thông điệp cốt lõi, các ý giá trị nhất và lời kêu gọi tương tác.";
            }
        } else if (REWRITE_FORMAL.equalsIgnoreCase(instructionType)) {
            taskInstruction = "Hãy chuyển sang giọng văn trang trọng, chuyên nghiệp, chuẩn mực (phong cách chuyên gia / doanh nghiệp), lược bỏ từ ngữ suồng sã và emoji thừa nhưng vẫn mạch lạc và thuyết phục."
                    + (safePlatform == SocialPlatform.THREADS ? " Giữ tổng độ dài <= 480 ký tự." : "");
        } else if (REWRITE_HOOK.equalsIgnoreCase(instructionType)) {
            taskInstruction = "Hãy đổi câu mở đầu (Hook — 1 đến 2 câu/dòng đầu tiên) thật mới mẻ, sắc bén và cuốn hút để giữ chân người đọc ngay lập tức; GIỮ NGUYÊN ý chính của phần thân bài và lời kết phía sau (chỉ chỉnh nhẹ câu nối nếu cần)."
                    + (safePlatform == SocialPlatform.THREADS ? " Đảm bảo tổng độ dài toàn bài <= 480 ký tự." : "");
        } else {
            taskInstruction = "Hãy biên tập lại cho mượt mà, tự nhiên và rõ ràng hơn.";
        }

        if (hasSelection && !REWRITE_HOOK.equalsIgnoreCase(instructionType)) {
            return "Ngôn ngữ: " + langLabel + "\n" +
                    "Kênh: " + safePlatform.getDisplayName() + "\n" +
                    "Yêu cầu biên tập RIÊNG ĐOẠN ĐƯỢC CHỌN: " + taskInstruction + "\n" +
                    "CHỈ trả về đúng đoạn văn đã được viết lại để thay thế trực tiếp vào vị trí đoạn được chọn (không lặp lại phần còn lại của bài).\n\n" +
                    "--- NGỮ CẢNH TOÀN BÀI ---\n" + fullText + "\n\n" +
                    "--- ĐOẠN CẦN VIẾT LẠI ---\n" + selectedSection;
        }

        return "Ngôn ngữ: " + langLabel + "\n" +
                "Kênh: " + safePlatform.getDisplayName() + "\n" +
                "Yêu cầu: " + taskInstruction + "\n\n" +
                "--- NỘI DUNG GỐC ---\n" + (fullText != null ? fullText : "");
    }

    /**
     * Cleans LLM rewrite output from accidental markdown fences, preambles, or surrounding quotes.
     */
    public static String sanitizeLlmRewriteOutput(String rawOutput,
                                                  SocialPlatform platform,
                                                  String instructionType) {
        if (rawOutput == null) {
            return "";
        }
        String text = rawOutput.trim();

        // Strip markdown code fences if model wrapped response
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            if (firstNewline > 0) {
                text = text.substring(firstNewline + 1);
            }
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            text = text.trim();
        }

        // Strip common conversational preambles on the first line
        String[] lines = text.split("\n", 2);
        if (lines.length == 2) {
            String firstLineLower = lines[0].trim().toLowerCase(Locale.ROOT);
            if ((firstLineLower.startsWith("dưới đây là")
                    || firstLineLower.startsWith("bản viết lại")
                    || firstLineLower.startsWith("nội dung đã viết lại")
                    || firstLineLower.startsWith("here is")
                    || firstLineLower.startsWith("here's")
                    || firstLineLower.startsWith("rewritten"))
                    && firstLineLower.endsWith(":")) {
                text = lines[1].trim();
            }
        }

        // Strip wrapping quotation marks if whole response is quoted
        if (text.length() > 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1).trim();
        }

        // Ensure Threads SHORTER stays strictly within 500 Unicode characters
        if (platform == SocialPlatform.THREADS && REWRITE_SHORTER.equalsIgnoreCase(instructionType)) {
            text = trimToCodePointLimit(text, THREADS_CHAR_LIMIT);
        }

        return text;
    }

    /**
     * Safely replaces a selected text range inside fullText, or replaces the entire text if no valid selection.
     */
    public static String applySectionReplacement(String fullText, int selStart, int selEnd, String rewrittenSegment) {
        String replacement = rewrittenSegment != null ? rewrittenSegment : "";
        if (fullText == null || fullText.isEmpty()) {
            return replacement;
        }
        int start = Math.min(selStart, selEnd);
        int end = Math.max(selStart, selEnd);
        if (start < 0 || end <= start || end > fullText.length()) {
            return replacement;
        }
        if (start == 0 && end == fullText.length()) {
            return replacement;
        }
        return fullText.substring(0, start) + replacement + fullText.substring(end);
    }

    /**
     * Deterministic smart rewrite used ONLY when the user explicitly enables Demo Mode.
     */
    public static String rewriteLocallyForDemo(String currentText,
                                               String instructionType,
                                               SocialPlatform platform,
                                               String language) {
        if (currentText == null || currentText.trim().isEmpty()) {
            return "";
        }
        String text = currentText.trim();
        boolean isEnglish = "English".equalsIgnoreCase(language) || looksLikeEnglish(text);
        int limit = getCharacterLimit(platform);

        if (REWRITE_SHORTER.equalsIgnoreCase(instructionType)) {
            String[] paragraphs = text.split("\\n\\s*\\n");
            StringBuilder sb = new StringBuilder();
            int targetBudget = (platform == SocialPlatform.THREADS)
                    ? Math.min(340, Math.max(120, (int) (countCharacters(text) * 0.65)))
                    : Math.max(160, (int) (countCharacters(text) * 0.60));

            for (String p : paragraphs) {
                String cleanP = p.trim();
                if (cleanP.isEmpty()) continue;
                if (sb.length() == 0) {
                    sb.append(cleanP);
                } else if (countCharacters(sb.toString()) + countCharacters(cleanP) + 2 <= targetBudget) {
                    sb.append("\n\n").append(cleanP);
                } else {
                    break;
                }
            }
            String condensed = sb.toString().trim();
            if (countCharacters(condensed) >= countCharacters(text) && countCharacters(text) > 40) {
                int shortBudget = Math.max(30, Math.min(targetBudget, (int) (countCharacters(text) * 0.65)));
                condensed = trimToCodePointLimit(text, shortBudget);
            }
            if (platform == SocialPlatform.THREADS) {
                condensed = trimToCodePointLimit(condensed, THREADS_CHAR_LIMIT);
            }
            return condensed;
        }

        if (REWRITE_FORMAL.equalsIgnoreCase(instructionType)) {
            String cleaned = text
                    .replace("🔥", "")
                    .replace("😂", "")
                    .replace("👀", "")
                    .replace("anh em ơi", "quý độc giả")
                    .replace("Anh em", "Quý độc giả")
                    .replace("anh em", "quý độc giả")
                    .replace("cả nhà", "quý độc giả")
                    .replace("Cả nhà", "Quý độc giả")
                    .replace("chém gió", "trao đổi chuyên môn")
                    .replace("nhàn hẳn", "tối ưu đáng kể")
                    .replaceAll("[ \\t]{2,}", " ")
                    .trim();

            String result;
            if (isEnglish) {
                result = cleaned.startsWith("Dear") ? cleaned
                        : "Key Executive Perspective:\n\n" + cleaned + "\n\nWe welcome your professional insights below.";
            } else {
                result = cleaned.startsWith("Kính gửi") ? cleaned
                        : "Kính gửi quý độc giả và đồng nghiệp,\n\n" + cleaned + "\n\nTrân trọng kính mời quý vị cùng chia sẻ góc nhìn chuyên môn.";
            }
            if (platform == SocialPlatform.THREADS) {
                result = trimToCodePointLimit(result, THREADS_CHAR_LIMIT);
            }
            return result;
        }

        if (REWRITE_HOOK.equalsIgnoreCase(instructionType)) {
            int firstNewline = text.indexOf('\n');
            String body = firstNewline >= 0 ? text.substring(firstNewline).trim() : text;
            String[] pool = isEnglish ? DEMO_HOOKS_EN : DEMO_HOOKS_VI;
            String chosenHook = pool[0];
            for (String candidate : pool) {
                if (!text.startsWith(candidate)) {
                    chosenHook = candidate;
                    break;
                }
            }
            String result = body.isEmpty() ? chosenHook : chosenHook + "\n\n" + body;
            if (platform == SocialPlatform.THREADS && countCharacters(result) > limit) {
                result = trimToCodePointLimit(result, THREADS_CHAR_LIMIT);
            }
            return result;
        }

        return text;
    }

    /**
     * Prompt for LLM Visual Agent to craft a brand-new image description distinct from previousPrompt.
     */
    public static String buildImagePromptUserPrompt(String topic,
                                                    String postContent,
                                                    SocialPlatform platform,
                                                    String previousPrompt,
                                                    int variantIndex) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String aspect = (safePlatform == SocialPlatform.THREADS) ? "1:1 square" : "16:9 widescreen";
        String snippet = postContent != null ? postContent.trim() : "";
        if (snippet.length() > 350) {
            snippet = snippet.substring(0, 350) + "...";
        }
        String presetHint = IMAGE_STYLE_PRESETS[Math.abs(variantIndex) % IMAGE_STYLE_PRESETS.length];

        return "Create ONE concise, vivid English image-generation prompt (max 45 words) for a social media illustration.\n" +
                "- Topic: " + (topic != null && !topic.trim().isEmpty() ? topic.trim() : "Social media insight") + "\n" +
                "- Post excerpt: " + snippet + "\n" +
                "- Target channel format: " + safePlatform.getDisplayName() + " (" + aspect + ")\n" +
                "- Preferred new visual direction: " + presetHint + "\n" +
                (previousPrompt != null && !previousPrompt.trim().isEmpty()
                        ? "- IMPORTANT: Make the visual composition and color mood clearly DIFFERENT from this previous prompt: \"" + previousPrompt + "\"\n"
                        : "") +
                "- Rules: No text/watermarks inside the artwork. Output ONLY the English prompt sentence, nothing else.";
    }

    /**
     * Deterministic varied visual prompt used as fallback or in Demo mode.
     */
    public static String buildFallbackImagePrompt(String topic,
                                                  String postContent,
                                                  SocialPlatform platform,
                                                  int variantIndex) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String safeTopic = (topic != null && !topic.trim().isEmpty())
                ? topic.trim()
                : extractShortHeadline(postContent, "AI Social Strategy");
        String aspect = (safePlatform == SocialPlatform.THREADS) ? "1:1 Threads card" : "16:9 Facebook cover";
        String style = IMAGE_STYLE_PRESETS[Math.abs(variantIndex) % IMAGE_STYLE_PRESETS.length];
        return "Concept #" + (Math.abs(variantIndex) + 1) + " (" + aspect + "): " + style + " illustrating \"" + safeTopic + "\"";
    }

    public static String sanitizeImagePromptOutput(String rawOutput, String fallbackPrompt) {
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return fallbackPrompt;
        }
        String cleaned = sanitizeLlmRewriteOutput(rawOutput, SocialPlatform.FACEBOOK, "");
        cleaned = cleaned.replace("\n", " ").replaceAll("\\s{2,}", " ").trim();
        if (cleaned.isEmpty()) {
            return fallbackPrompt;
        }
        if (cleaned.length() > 260) {
            cleaned = cleaned.substring(0, 257).trim() + "...";
        }
        return cleaned;
    }

    public static String getInstructionDisplayName(String instructionType) {
        return getInstructionDisplayName(null, instructionType);
    }

    public static String getInstructionDisplayName(Context context, String instructionType) {
        if (REWRITE_SHORTER.equalsIgnoreCase(instructionType)) {
            return context != null ? context.getString(R.string.ui_shorter) : "Ngắn hơn";
        }
        if (REWRITE_FORMAL.equalsIgnoreCase(instructionType)) {
            return context != null ? context.getString(R.string.ui_more_formal) : "Trang trọng hơn";
        }
        if (REWRITE_HOOK.equalsIgnoreCase(instructionType)) {
            return context != null ? context.getString(R.string.f4_rewrite_hook_label) : "Đổi Hook mở đầu";
        }
        return context != null ? context.getString(R.string.f4_rewrite_generic_label) : "Viết lại";
    }

    public static String getHookStyleLabel(Context context, String styleCode) {
        if (HOOK_STYLE_SHOCK.equalsIgnoreCase(styleCode)) {
            return context != null ? context.getString(R.string.f4_hook_style_shock) : "⚡ Gây sốc";
        }
        if (HOOK_STYLE_QUESTION.equalsIgnoreCase(styleCode)) {
            return context != null ? context.getString(R.string.f4_hook_style_question) : "❓ Đặt câu hỏi";
        }
        if (HOOK_STYLE_DATA.equalsIgnoreCase(styleCode)) {
            return context != null ? context.getString(R.string.f4_hook_style_data) : "📊 Trích dẫn số liệu";
        }
        return context != null ? context.getString(R.string.f4_hook_style_generic) : "Phương án Hook";
    }

    // --- 3 HOOK OPTIONS GENERATOR & PARSER (F4 Advanced - Issue #49) ---

    public static String buildHookOptionsSystemPrompt(SocialPlatform platform) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String lengthRule = (safePlatform == SocialPlatform.THREADS)
                ? "Nền tảng đích: Meta Threads (tổng bài <= 500 ký tự). Mỗi câu Hook phải thật cô đọng (tối đa 110 ký tự)."
                : "Nền tảng đích: Facebook Page. Mỗi câu Hook dài 1–2 câu sắc bén, giàu nhịp điệu, thu hút dừng lướt ngay lập tức.";
        return "Bạn là chuyên gia sáng tạo nội dung mạng xã hội (Viral Copywriter).\n" +
                lengthRule + "\n" +
                "BẮT BUỘC CHỈ trả về đúng 1 JSON object hợp lệ (không thêm lời dẫn, không bọc ngoài bằng giải thích) gồm 3 trường:\n" +
                "{\n" +
                "  \"shock\": \"Câu mở đầu phong cách Gây sốc / Phá vỡ lối mòn (trực diện, ấn tượng nhưng tuân thủ tiêu chuẩn cộng đồng)\",\n" +
                "  \"question\": \"Câu mở đầu phong cách Đặt câu hỏi gợi mở đúng tâm lý người đọc\",\n" +
                "  \"data\": \"Câu mở đầu phong cách Trích dẫn số liệu / Thực tế thuyết phục (có nêu nguồn hoặc bối cảnh tham chiếu rõ ràng)\"\n" +
                "}";
    }

    public static String buildHookOptionsUserPrompt(String topic,
                                                    String fullText,
                                                    SocialPlatform platform,
                                                    String language) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        String langLabel = (language != null && !language.trim().isEmpty())
                ? language.trim()
                : (looksLikeEnglish(fullText) ? "English" : "Tiếng Việt");
        String cleanTopic = (topic != null && !topic.trim().isEmpty())
                ? topic.trim()
                : extractShortHeadline(fullText, "Xu hướng công nghệ");

        return "Ngôn ngữ bắt buộc: " + langLabel + "\n" +
                "Kênh xuất bản: " + safePlatform.getDisplayName() + "\n" +
                "Chủ đề: " + cleanTopic + "\n" +
                "Hãy tạo 3 phương án câu mở đầu (Hook) khác biệt rõ rệt theo 3 phong cách: (1) Gây sốc, (2) Đặt câu hỏi, (3) Trích dẫn số liệu cho bài viết dưới đây:\n\n" +
                (fullText != null ? fullText.trim() : "");
    }

    public static List<HookOption> generateDemoHookOptions(String topic,
                                                           String fullText,
                                                           SocialPlatform platform,
                                                           String language) {
        SocialPlatform safePlatform = platform != null ? platform : SocialPlatform.FACEBOOK;
        boolean isEnglish = "English".equalsIgnoreCase(language) || looksLikeEnglish(fullText);
        String subject = resolveCleanTopicSubject(topic, fullText, isEnglish);
        boolean isThreads = (safePlatform == SocialPlatform.THREADS);

        List<HookOption> options = new ArrayList<>(3);
        if (isEnglish) {
            String shock = isThreads
                    ? "⚡ Unpopular truth: 90% of teams approach " + subject + " backwards."
                    : "🚨 STOP SCROLLING: Most teams are approaching " + subject + " completely backwards — and paying the price in lost momentum.";
            String question = isThreads
                    ? "❓ What if one workflow shift in " + subject + " saved you 5 hours every week?"
                    : "❓ Have you ever wondered why some creators master " + subject + " effortlessly while others burn out?";
            String data = isThreads
                    ? "📊 Gartner 2026 source: Early adopters of " + subject + " ship 2.4x faster."
                    : "📊 According to McKinsey's 2026 report (source: McKinsey Digital), teams adopting " + subject + " cut repetitive work by 45%.";
            options.add(new HookOption(HOOK_STYLE_SHOCK, "⚡ Gây sốc", shock));
            options.add(new HookOption(HOOK_STYLE_QUESTION, "❓ Đặt câu hỏi", question));
            options.add(new HookOption(HOOK_STYLE_DATA, "📊 Trích dẫn số liệu", data));
        } else {
            String shock = isThreads
                    ? "⚡ Sự thật mất lòng: Đừng vội làm " + subject + " nếu chưa hiểu quy tắc cốt lõi này!"
                    : "🚨 DỪNG LƯỚT 5 GIÂY: Phần lớn mọi người đang áp dụng \"" + subject + "\" sai cách mà không hề nhận ra!";
            String question = isThreads
                    ? "❓ Điều gì tạo nên khác biệt thực sự khi triển khai " + subject + " năm 2026?"
                    : "❓ Bạn đã bao giờ tự hỏi vì sao cùng làm \"" + subject + "\" nhưng có đội ngũ tiết kiệm gấp đôi thời gian?";
            String data = isThreads
                    ? "📊 Theo báo cáo Gartner (nguồn: Gartner 2026), ứng dụng " + subject + " giúp tối ưu 40% thời gian vận hành."
                    : "📊 Theo báo cáo McKinsey 2026 (nguồn: McKinsey Digital), các đội ngũ làm chủ \"" + subject + "\" rút ngắn tới 45% khối lượng việc lặp lại!";
            options.add(new HookOption(HOOK_STYLE_SHOCK, "⚡ Gây sốc", shock));
            options.add(new HookOption(HOOK_STYLE_QUESTION, "❓ Đặt câu hỏi", question));
            options.add(new HookOption(HOOK_STYLE_DATA, "📊 Trích dẫn số liệu", data));
        }
        return options;
    }

    public static List<HookOption> parseHookOptionsOutput(String rawOutput,
                                                          String topic,
                                                          String fullText,
                                                          SocialPlatform platform,
                                                          String language) {
        List<HookOption> fallback = generateDemoHookOptions(topic, fullText, platform, language);
        if (rawOutput == null || rawOutput.trim().isEmpty()) {
            return fallback;
        }

        String cleaned = rawOutput.trim();
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline > 0) {
                cleaned = cleaned.substring(firstNewline + 1);
            }
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3);
            }
            cleaned = cleaned.trim();
        }

        String shock = null;
        String question = null;
        String data = null;

        try {
            int firstBrace = cleaned.indexOf('{');
            int lastBrace = cleaned.lastIndexOf('}');
            if (firstBrace >= 0 && lastBrace > firstBrace) {
                JsonObject obj = JsonParser.parseString(cleaned.substring(firstBrace, lastBrace + 1)).getAsJsonObject();
                shock = firstNonEmptyJsonField(obj, "shock", "shock_hook", "option1");
                question = firstNonEmptyJsonField(obj, "question", "question_hook", "option2");
                data = firstNonEmptyJsonField(obj, "data", "data_hook", "stats", "option3");
            }
        } catch (Exception ignored) {
            // Fall through to line-based extraction if LLM returned plain numbered lines
        }

        if (shock == null && question == null && data == null) {
            List<String> lines = new ArrayList<>();
            for (String line : cleaned.split("\n")) {
                String t = line.trim().replaceFirst("^(?:[-*•]|\\d+[.)])\\s*", "").trim();
                if (!t.isEmpty() && !t.endsWith(":")) {
                    lines.add(cleanSingleHookLine(t, platform));
                }
            }
            if (lines.size() >= 3) {
                shock = lines.get(0);
                question = lines.get(1);
                data = lines.get(2);
            }
        }

        List<HookOption> result = new ArrayList<>(3);
        result.add(new HookOption(
                HOOK_STYLE_SHOCK,
                "⚡ Gây sốc",
                (shock != null && !shock.isEmpty()) ? cleanSingleHookLine(shock, platform) : fallback.get(0).hookText
        ));
        result.add(new HookOption(
                HOOK_STYLE_QUESTION,
                "❓ Đặt câu hỏi",
                (question != null && !question.isEmpty()) ? cleanSingleHookLine(question, platform) : fallback.get(1).hookText
        ));
        result.add(new HookOption(
                HOOK_STYLE_DATA,
                "📊 Trích dẫn số liệu",
                (data != null && !data.isEmpty()) ? cleanSingleHookLine(data, platform) : fallback.get(2).hookText
        ));
        return result;
    }

    /**
     * Replaces the opening hook (first paragraph / line) of a post with the selected Hook option,
     * preserving the post body and ensuring Threads stays within the 500-character limit.
     */
    public static String applyHookToPost(String originalPost, String chosenHook, SocialPlatform platform) {
        String cleanHook = chosenHook != null ? chosenHook.trim() : "";
        if (cleanHook.isEmpty()) {
            return originalPost != null ? originalPost : "";
        }
        if (originalPost == null || originalPost.trim().isEmpty()) {
            return platform == SocialPlatform.THREADS
                    ? trimToCodePointLimit(cleanHook, THREADS_CHAR_LIMIT)
                    : cleanHook;
        }

        String normalized = originalPost.replace("\r\n", "\n").replace("\r", "\n").trim();
        String body;
        int doubleNewline = normalized.indexOf("\n\n");
        if (doubleNewline >= 0) {
            body = normalized.substring(doubleNewline + 2).trim();
        } else {
            int singleNewline = normalized.indexOf('\n');
            if (singleNewline >= 0) {
                body = normalized.substring(singleNewline + 1).trim();
            } else {
                body = normalized;
            }
        }

        String updated = body.isEmpty() ? cleanHook : cleanHook + "\n\n" + body;
        if (platform == SocialPlatform.THREADS && countCharacters(updated) > THREADS_CHAR_LIMIT) {
            updated = trimToCodePointLimit(updated, THREADS_CHAR_LIMIT);
        }
        return updated;
    }

    private static String firstNonEmptyJsonField(JsonObject obj, String... keys) {
        if (obj == null || keys == null) return null;
        for (String key : keys) {
            if (obj.has(key)) {
                JsonElement el = obj.get(key);
                if (el != null && !el.isJsonNull()) {
                    try {
                        String val = el.getAsString();
                        if (val != null && !val.trim().isEmpty()) {
                            return val.trim();
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static String cleanSingleHookLine(String raw, SocialPlatform platform) {
        String text = raw != null ? raw.trim() : "";
        if (text.length() > 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1).trim();
        }
        if (platform == SocialPlatform.THREADS && countCharacters(text) > 150) {
            text = trimToCodePointLimit(text, 150);
        }
        return text;
    }

    private static String resolveCleanTopicSubject(String topic, String fullText, boolean isEnglish) {
        String candidate = (topic != null && !topic.trim().isEmpty()
                && !"Xem trước bài viết".equalsIgnoreCase(topic.trim()))
                ? topic.trim()
                : extractShortHeadline(fullText, isEnglish ? "AI automation" : "AI trong công việc");
        candidate = candidate.replaceAll("^[\\p{So}\\p{Cn}\\s]+", "").trim();
        if (candidate.length() > 42) {
            candidate = candidate.substring(0, 39).trim() + "...";
        }
        return candidate.isEmpty() ? (isEnglish ? "AI automation" : "AI trong công việc") : candidate;
    }

    public static String trimToCodePointLimit(String text, int maxCodePoints) {
        if (text == null || maxCodePoints <= 0) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        if (normalized.codePointCount(0, normalized.length()) <= maxCodePoints) {
            return normalized;
        }
        int targetPoints = Math.max(1, maxCodePoints - 3);
        int endIndex = normalized.offsetByCodePoints(0, targetPoints);
        String cut = normalized.substring(0, endIndex).trim();
        int lastSpace = cut.lastIndexOf(' ');
        if (lastSpace > cut.length() * 0.7) {
            cut = cut.substring(0, lastSpace).trim();
        }
        return cut + "...";
    }

    private static String extractShortHeadline(String content, String fallback) {
        if (content == null || content.trim().isEmpty()) {
            return fallback;
        }
        String firstLine = content.trim().split("\n")[0].trim();
        if (firstLine.length() > 60) {
            return firstLine.substring(0, 57).trim() + "...";
        }
        return firstLine.isEmpty() ? fallback : firstLine;
    }

    private static boolean looksLikeEnglish(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        int vietnameseMarkers = 0;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ("ăâđêôơưàáạảãèéẹẻẽìíịỉĩòóọỏõùúụủũỳýỵỷỹ".indexOf(c) >= 0) {
                vietnameseMarkers++;
            }
        }
        return vietnameseMarkers == 0;
    }
}
