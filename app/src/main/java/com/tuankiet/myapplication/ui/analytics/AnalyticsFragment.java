package com.tuankiet.myapplication.ui.analytics;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.Context;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.FragmentAnalyticsBinding;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.util.NetworkUtils;
import com.tuankiet.myapplication.util.RealSocialPublisher;

import java.util.List;
import java.util.Locale;

public class AnalyticsFragment extends Fragment {

    private FragmentAnalyticsBinding binding;
    private MockDataRepository repository;
    private boolean syncInProgress;
    private final java.util.concurrent.ExecutorService reportExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
    private com.tuankiet.myapplication.util.WeeklyInsightsGenerator reportGenerator;
    private boolean reportLoading;
    private int reportVersion;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentAnalyticsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        repository = MockDataRepository.getInstance(requireContext());
        reportGenerator = new com.tuankiet.myapplication.util.WeeklyInsightsGenerator(requireContext());
        binding.btnWeeklyInsights.setOnClickListener(v -> loadWeeklyReport(true));

        binding.swipeRefreshAnalytics.setColorSchemeColors(
                getResources().getColor(R.color.primary),
                getResources().getColor(R.color.status_blue)
        );
        binding.swipeRefreshAnalytics.setOnRefreshListener(() -> syncFollowers(true));
        binding.btnRefreshAnalytics.setOnClickListener(v -> {
            if (!syncInProgress) {
                binding.swipeRefreshAnalytics.setRefreshing(true);
                syncFollowers(true);
            }
        });
    }

    private void loadAnalytics() {
        AnalyticsData data = repository.getAnalyticsData();

        // 0. Overview KPI Cards
        binding.tvTotalLikes.setText(String.format(Locale.US, "%,d", data.getTotalLikes()));
        binding.tvTotalComments.setText(String.format(Locale.US, "%,d", data.getTotalComments()));
        binding.tvWeeklyGrowth.setText(data.getWeeklyEngagement()<0?getString(R.string.analytics_growth_unknown):
            getString(R.string.analytics_growth,data.getWeeklyEngagement()));
        binding.tvErFormula.setText(R.string.analytics_er_formula);
        binding.tvFbEr.setText(data.getFacebookEngagementRate()<0?getString(R.string.analytics_er_unknown):
            getString(R.string.analytics_er,data.getFacebookEngagementRate(),data.getFacebookFollowers()));
        binding.tvThreadsEr.setText(data.getThreadsEngagementRate()<0?getString(R.string.analytics_er_unknown):
            getString(R.string.analytics_er,data.getThreadsEngagementRate(),data.getThreadsFollowers()));

        // 1. Chart Data from SQLite / repository
        List<AnalyticsData.DayMetric> history = DatabaseHelper.getInstance(requireContext()).getAnalyticsHistory();
        boolean hasEngagementHistory = history != null && !history.isEmpty();
        binding.customChartView.setVisibility(hasEngagementHistory ? View.VISIBLE : View.GONE);
        binding.tvEngagementChartEmpty.setVisibility(hasEngagementHistory ? View.GONE : View.VISIBLE);
        if (hasEngagementHistory) {
            binding.customChartView.setData(history);
        }

        // 1.1 Follower Growth Chart Data (Item 27)
        List<AnalyticsData.DayMetric> followerHistory = DatabaseHelper.getInstance(requireContext()).getFollowerTrendHistory();
        boolean hasFollowerHistory = followerHistory != null && !followerHistory.isEmpty();
        binding.followerChartView.setVisibility(hasFollowerHistory ? View.VISIBLE : View.GONE);
        binding.tvFollowerChartEmpty.setVisibility(hasFollowerHistory ? View.GONE : View.VISIBLE);
        binding.tvFollowerCountHeader.setText(getString(R.string.ui_not_enough_follower_data));
        if (hasFollowerHistory) {
            binding.followerChartView.setData(followerHistory);
            AnalyticsData.DayMetric latest=followerHistory.get(0);
            for(AnalyticsData.DayMetric sample:followerHistory)if(sample.isKnown())latest=sample;
            String note = (latest.getFacebookEngagement() < 0 || latest.getThreadsEngagement() < 0)
                    ? getString(R.string.ui_single_channel_note)
                    : "";
            binding.tvFollowerCountHeader.setText(String.format(Locale.getDefault(),
                    getString(R.string.ui_followers_count), latest.getTotal()) + note);
        }

        // 2. Comparison Table (Real Likes & Comments + Dynamic Progress Bars)
        String likesLabel = getString(R.string.ui_metric_likes);
        String commentsLabel = getString(R.string.ui_metric_comments);
        binding.tvFbReach.setText(String.format(Locale.US, "%,d %s · %,d %s",
                data.getFacebookLikes(), likesLabel, data.getFacebookComments(), commentsLabel));
        binding.tvThreadsReach.setText(String.format(Locale.US, "%,d %s · %,d %s",
                data.getThreadsLikes(), likesLabel, data.getThreadsComments(), commentsLabel));

        int fbTotal = data.getFacebookLikes() + data.getFacebookComments();
        int thTotal = data.getThreadsLikes() + data.getThreadsComments();
        int maxChannelTotal = Math.max(1, Math.max(fbTotal, thTotal));
        binding.pbFacebookCompare.setProgress(fbTotal > 0 ? Math.max(8, Math.round(fbTotal * 100f / maxChannelTotal)) : 0);
        binding.pbThreadsCompare.setProgress(thTotal > 0 ? Math.max(8, Math.round(thTotal * 100f / maxChannelTotal)) : 0);

        // 3. AI Weekly Summary Report
        String topPost = data.getTopPerformingPost();
        if (topPost == null || topPost.trim().isEmpty() || topPost.contains("Chưa có bài viết đủ dữ liệu")) {
            topPost = getString(R.string.ui_no_top_post_yet);
        }
        binding.tvTopPost.setText(topPost);
        if (binding.tvWeeklySummary.getText().length() == 0) binding.tvWeeklySummary.setText(R.string.f78_report_loading);
        binding.tvNextWeekAdvice.setVisibility(View.GONE);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) {
            loadAnalytics();
            loadWeeklyReport(false);
            syncFollowers(false);
        }
    }

    private void syncFollowers(boolean forceRefresh) {
        if (syncInProgress || !isAdded()) {
            if (binding != null && !syncInProgress) binding.swipeRefreshAnalytics.setRefreshing(false);
            return;
        }
        Context appContext = requireContext().getApplicationContext();
        if (!NetworkUtils.isNetworkAvailable(appContext)) {
            if (binding != null) binding.swipeRefreshAnalytics.setRefreshing(false);
            if (forceRefresh) Toast.makeText(requireContext(), R.string.f78_sync_offline, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!forceRefresh) {
            SecurePreferenceManager throttlePrefs = SecurePreferenceManager.getInstance(appContext);
            long lastSync = throttlePrefs.getLastAnalyticsSyncTime();
            long now = System.currentTimeMillis();
            if (now >= lastSync && now - lastSync < 15 * 60 * 1000L) {
                return;
            }
        }

        syncInProgress = true;
        new Thread(() -> {
            boolean synced = false;
            try {
                synced = RealSocialPublisher.syncAllPublishedAnalyticsSync(appContext, forceRefresh);
            } catch (RuntimeException e) {
                Log.e("AnalyticsFragment", "Follower sync failed", e);
            } finally {
                final boolean didSync = synced;
                mainHandler.post(() -> {
                    syncInProgress = false;
                    if (isAdded() && binding != null) {
                        binding.swipeRefreshAnalytics.setRefreshing(false);
                        loadAnalytics();
                        if (forceRefresh) Toast.makeText(getContext(), didSync ?
                                R.string.message_analytics_updated : R.string.f78_sync_unavailable, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void loadWeeklyReport(boolean force) {
        if (binding == null || reportLoading) return;
        reportLoading = true;
        final FragmentAnalyticsBinding requested = binding;
        final com.tuankiet.myapplication.util.WeeklyInsightsGenerator generator = reportGenerator;
        final int version = ++reportVersion;
        binding.btnWeeklyInsights.setEnabled(false);
        binding.btnWeeklyInsights.setText(R.string.f78_report_loading);
        binding.tvWeeklyBudgetNotice.setVisibility(View.GONE);
        final Context appContext = requireContext().getApplicationContext();
        reportExecutor.execute(() -> {
            try {
                if (!SecurePreferenceManager.getInstance(appContext).getConfig().isDemoMode()
                        && NetworkUtils.isNetworkAvailable(appContext)) {
                    com.tuankiet.myapplication.util.LlmBudgetManager.Status budget =
                            com.tuankiet.myapplication.util.LlmBudgetManager.current(appContext);
                    if (budget.level == com.tuankiet.myapplication.util.LlmBudgetManager.Level.WARNING) {
                        mainHandler.post(() -> {
                            if (binding != requested || version != reportVersion) return;
                            binding.tvWeeklyBudgetNotice.setText(R.string.f78_budget_warning);
                            binding.tvWeeklyBudgetNotice.setTextColor(androidx.core.content.ContextCompat.getColor(appContext, R.color.status_amber));
                            binding.tvWeeklyBudgetNotice.setVisibility(View.VISIBLE);
                        });
                    }
                }
                String report = generator.generate(force);
                mainHandler.post(() -> {
                    if (binding != requested || version != reportVersion) return;
                    reportLoading = false;
                    binding.btnWeeklyInsights.setEnabled(true);
                    binding.btnWeeklyInsights.setText(R.string.f78_analyze_week);
                    binding.tvWeeklySummary.setText(report);
                });
            } catch (java.io.IOException | RuntimeException error) {
                mainHandler.post(() -> {
                    if (binding != requested || version != reportVersion) return;
                    reportLoading = false;
                    binding.btnWeeklyInsights.setEnabled(true);
                    binding.btnWeeklyInsights.setText(R.string.f78_analyze_week);
                    if (error instanceof com.tuankiet.myapplication.util.LlmBudgetManager.ExceededException) {
                        if (binding.tvWeeklySummary.getText().toString().equals(getString(R.string.f78_report_loading)))
                            binding.tvWeeklySummary.setText(R.string.f78_budget_blocked);
                        binding.tvWeeklyBudgetNotice.setText(R.string.f78_budget_blocked);
                        binding.tvWeeklyBudgetNotice.setTextColor(androidx.core.content.ContextCompat.getColor(appContext, R.color.status_red));
                        binding.tvWeeklyBudgetNotice.setVisibility(View.VISIBLE);
                        if (!force || !isResumed() || !isVisible()) return;
                        new androidx.appcompat.app.AlertDialog.Builder(requireContext()).setMessage(R.string.f78_budget_blocked)
                                .setPositiveButton(R.string.nav_settings, (dialog, which) ->
                                        ((com.tuankiet.myapplication.MainActivity) requireActivity()).navigateToTab(R.id.nav_settings))
                                .setNegativeButton(R.string.f78_enable_demo, (dialog, which) -> {
                                    if (!isAdded() || binding != requested) return;
                                    SecurePreferenceManager.getInstance(appContext).setDemoMode(true);
                                    loadWeeklyReport(true);
                                })
                                .setNeutralButton(android.R.string.cancel, null).show();
                    } else {
                        Toast.makeText(requireContext(), R.string.f78_report_error, Toast.LENGTH_SHORT).show();
                        if (binding.tvWeeklySummary.getText().toString().equals(getString(R.string.f78_report_loading)))
                            binding.tvWeeklySummary.setText(R.string.f78_report_error);
                    }
                });
            }
        });
    }

    @Override
    public void onDestroyView() {
        reportVersion++;
        reportLoading = false;
        if (reportGenerator != null) reportGenerator.cancel();
        super.onDestroyView();
        binding = null;
    }
    @Override public void onDestroy() {
        reportExecutor.shutdownNow();
        super.onDestroy();
    }

}

