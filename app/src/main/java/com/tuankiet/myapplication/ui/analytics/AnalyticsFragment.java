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
        boolean isOffline = !NetworkUtils.isNetworkAvailable(requireContext());
        if (isOffline && isAdded()) {
            Toast.makeText(getContext(), getString(R.string.message_offline_showing_saved_data), Toast.LENGTH_SHORT).show();
        }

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
        String summary = data.getWeeklyAiSummary() != null
                ? data.getWeeklyAiSummary().replace("LinkedIn", "Threads")
                : "";
        binding.tvWeeklySummary.setText(summary);
        String advice = data.getNextWeekAdvice() != null
                ? data.getNextWeekAdvice().replace("LinkedIn", "Threads")
                : "";
        if (advice.trim().isEmpty() || advice.contains("Duy trì đăng bài đều đặn")) {
            advice = getString(R.string.ui_default_weekly_advice);
        }
        binding.tvNextWeekAdvice.setText(advice);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) {
            loadAnalytics();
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
                        if (forceRefresh && didSync) {
                            Toast.makeText(getContext(), getString(R.string.message_analytics_updated), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}

