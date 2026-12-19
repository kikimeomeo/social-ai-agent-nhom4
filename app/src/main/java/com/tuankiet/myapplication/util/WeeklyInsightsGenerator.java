package com.tuankiet.myapplication.util;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.LLMConfig;
import com.tuankiet.myapplication.repository.MockDataRepository;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Persistent daily report cache. Local reports are explicitly identified. */
public final class WeeklyInsightsGenerator {
    private static final Object CACHE_LOCK = new Object();
    private final Context context;
    private final ApiConnectionService service;

    public WeeklyInsightsGenerator(Context context) {
        // AppCompat locales only wrap Activity resources on Android 24–32.
        android.content.res.Configuration configuration = new android.content.res.Configuration(context.getResources().getConfiguration());
        androidx.core.os.LocaleListCompat selected = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales();
        if (!selected.isEmpty()) configuration.setLocales(android.os.LocaleList.forLanguageTags(selected.toLanguageTags()));
        this.context = context.getApplicationContext().createConfigurationContext(configuration);
        service = new ApiConnectionService(context.getApplicationContext());
    }

    public void cancel() { service.cancel(); }

    public String generate(boolean force) throws IOException {
        synchronized (CACHE_LOCK) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Canceled");
            LLMConfig config = SecurePreferenceManager.getInstance(context).getConfig();
            String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
            boolean local = config.isDemoMode() || !NetworkUtils.isNetworkAvailable(context);
            String key = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date()) + "|" + language + "|" + local + "|" +
                    config.getProvider() + "|" + config.getPostGenerationModel();
            java.util.List<String> accountScope = new java.util.ArrayList<>();
            for (com.tuankiet.myapplication.model.SocialAccount account : MockDataRepository.getInstance(context).getAccounts())
                accountScope.add(account.getPlatform() + ":" + account.getId() + ":" + account.isConnected());
            java.util.Collections.sort(accountScope);
            key += "|v2|" + accountScope;
            SharedPreferences cache = context.getSharedPreferences("weekly_insights", Context.MODE_PRIVATE);
            AnalyticsData data = MockDataRepository.getInstance(context).getAnalyticsData();
            java.util.List<AnalyticsData.DayMetric> followerHistory =
                    com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context).getFollowerTrendHistory();
            String signature = data.getWeeklyEngagement() + "|" + data.getFacebookFollowers() + "|" +
                    data.getThreadsFollowers() + "|" + data.getTopPerformingPost();
            for (AnalyticsData.DayMetric metric : data.getWeeklyTimeline()) signature += "|" + metric.getDayLabel() + "|" + metric.isKnown() + "|" + metric.getTotal();
            for (AnalyticsData.DayMetric metric : followerHistory) signature += "|f|" + metric.getDayLabel() + "|" +
                    metric.getFacebookEngagement() + "|" + metric.getThreadsEngagement();
            if (!force && key.equals(cache.getString("key", ""))) {
                String report = cache.getString("report", "");
                return signature.equals(cache.getString("data", "")) ? report : report + "\n" +
                        context.getString(com.tuankiet.myapplication.R.string.f78_report_stale);
            }
            boolean english = "en".equals(language);
            String report;
            if (local) report = localReport(data, english);
            else {
                JsonObject input = new JsonObject();
                input.addProperty("observed_engagement_change_7_days", data.getWeeklyEngagement() < 0 ? null : data.getWeeklyEngagement());
                input.addProperty("facebook_followers", data.getFacebookFollowers() < 0 ? null : data.getFacebookFollowers());
                input.addProperty("threads_followers", data.getThreadsFollowers() < 0 ? null : data.getThreadsFollowers());
                input.addProperty("top_post", data.getTopPerformingPost());
                JsonArray samples = new JsonArray();
                for (AnalyticsData.DayMetric metric : data.getWeeklyTimeline()) {
                    JsonObject sample = new JsonObject();
                    sample.addProperty("day", metric.getDayLabel());
                    sample.addProperty("observed_total", metric.isKnown() ? metric.getTotal() : null);
                    samples.add(sample);
                }
                input.add("weekly_snapshots", samples);
                JsonArray followers = new JsonArray();
                for (AnalyticsData.DayMetric metric : followerHistory) {
                    JsonObject sample = new JsonObject();
                    sample.addProperty("day", metric.getDayLabel());
                    sample.addProperty("facebook", metric.getFacebookEngagement() < 0 ? null : metric.getFacebookEngagement());
                    sample.addProperty("threads", metric.getThreadsEngagement() < 0 ? null : metric.getThreadsEngagement());
                    followers.add(sample);
                }
                input.add("follower_snapshots", followers);
                String prompt = "Write a short weekly social analytics report in " + (english ? "English" : "Vietnamese") +
                        ". Use only the following measurements. Snapshots are cumulative, never add them as new interactions. " +
                        "Missing values are unknown. Do not invent growth percentages, causes, reach, or followers. " +
                        "Return JSON only with summary (string) and actions (exactly 3 short strings). Data: " + input;
                String text = service.generateWeeklyText(context, config, prompt).trim();
                if (text.startsWith("```")) text = text.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
                try {
                    JsonObject parsed = JsonParser.parseString(text).getAsJsonObject();
                    JsonArray actions = parsed.getAsJsonArray("actions");
                    if (actions == null || actions.size() != 3) throw new IllegalArgumentException("Expected 3 actions");
                    StringBuilder result = new StringBuilder(parsed.get("summary").getAsString());
                    for (int i = 0; i < 3; i++) result.append("\n").append(i + 1).append(". ").append(actions.get(i).getAsString());
                    report = context.getString(com.tuankiet.myapplication.R.string.f78_ai_source) + "\n" + result;
                } catch (RuntimeException malformed) { throw new IOException("Invalid weekly report", malformed); }
            }
            String timestamp = java.text.DateFormat.getDateTimeInstance().format(new Date());
            report = report + "\n\n" + timestamp;
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Canceled");
            cache.edit().putString("key", key).putString("report", report).putString("data", signature).apply();
            return report;
        }
    }

    public static String localReport(AnalyticsData data, boolean english) {
        String change = data.getWeeklyEngagement() < 0 ?
                (english ? "Not enough measurements to compare this week." : "Chưa đủ các lần đo để so sánh tuần này.") :
                (english ? "Observed engagement change over 7 days: " : "Thay đổi tương tác quan sát trong 7 ngày: ") + data.getWeeklyEngagement();
        return (english ? "Local report (Demo/offline)\n" : "Báo cáo tại máy (Demo/ngoại tuyến)\n") + change +
                (english ? "\n1. Refresh connected channels to improve measurement coverage.\n2. Review the best measured post before selecting the next topic.\n3. Keep a consistent publishing schedule and compare the next snapshot." :
                        "\n1. Làm mới kênh đã kết nối để bổ sung số liệu.\n2. Xem bài có số liệu tốt nhất trước khi chọn chủ đề tiếp theo.\n3. Duy trì lịch đăng đều và so sánh ở lần đo tiếp theo.");
    }
}
