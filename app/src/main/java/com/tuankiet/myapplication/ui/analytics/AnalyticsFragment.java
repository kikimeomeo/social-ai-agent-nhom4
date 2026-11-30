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

import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.data.SecurePreferenceManager;
import com.tuankiet.myapplication.databinding.FragmentAnalyticsBinding;
import com.tuankiet.myapplication.model.AnalyticsData;
import com.tuankiet.myapplication.model.SocialPlatform;
import com.tuankiet.myapplication.repository.MockDataRepository;
import com.tuankiet.myapplication.util.NetworkUtils;
import com.tuankiet.myapplication.util.RealSocialPublisher;

import java.util.List;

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
    }

    private void loadAnalytics() {
        boolean isOffline = !NetworkUtils.isNetworkAvailable(requireContext());
        if (isOffline && isAdded()) {
            Toast.makeText(getContext(), getString(com.tuankiet.myapplication.R.string.message_offline_showing_saved_data), Toast.LENGTH_SHORT).show();
        }

        AnalyticsData data = repository.getAnalyticsData();

        // 0. Overview KPI Cards
        binding.tvTotalReach.setText("—");
        binding.tvTotalLikes.setText(String.format("%,d", data.getTotalLikes()));
        binding.tvTotalComments.setText(String.format("%,d", data.getTotalComments()));
        binding.tvAvgRate.setText("—");

        // 1. Chart Data from SQLite / repository
        List<AnalyticsData.DayMetric> history = DatabaseHelper.getInstance(requireContext()).getAnalyticsHistory();
        binding.customChartView.setData(history);

        // 1.1 Follower Growth Chart Data (Item 27)
        List<AnalyticsData.DayMetric> followerHistory = DatabaseHelper.getInstance(requireContext()).getFollowerTrendHistory();
        binding.followerChartView.setData(followerHistory);
        binding.tvFollowerCountHeader.setText("Chưa đủ dữ liệu người theo dõi");
        if (followerHistory != null && !followerHistory.isEmpty()) {
            AnalyticsData.DayMetric latest = followerHistory.get(followerHistory.size() - 1);
            binding.tvFollowerCountHeader.setText(String.format("%,d người theo dõi", latest.getTotal())
                    + (latest.getFacebookEngagement() < 0 || latest.getThreadsEngagement() < 0 ? " (dữ liệu một kênh)" : ""));
        }

        // 2. Comparison Table
        binding.tvFbReach.setText("—");
        binding.tvFbLikes.setText(String.format("%,d", data.getFacebookLikes()));
        binding.tvFbComments.setText(String.format("%,d", data.getFacebookComments()));
        binding.tvFbRate.setText("—");

        binding.tvThreadsReach.setText("—");
        binding.tvThreadsLikes.setText(String.format("%,d", data.getThreadsLikes()));
        binding.tvThreadsComments.setText(String.format("%,d", data.getThreadsComments()));
        binding.tvThreadsRate.setText("—");

        // 3. AI Weekly Summary Report
        binding.tvTopPost.setText(data.getTopPerformingPost());
        String summary = data.getWeeklyAiSummary() != null
                ? data.getWeeklyAiSummary().replace("LinkedIn", "Threads")
                : "";
        binding.tvWeeklySummary.setText(summary);
        String advice = data.getNextWeekAdvice() != null
                ? data.getNextWeekAdvice().replace("LinkedIn", "Threads")
                : "";
        binding.tvNextWeekAdvice.setText(advice);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) {
            loadAnalytics();
            syncFollowers();
        }
    }

    private void syncFollowers() {
        if (syncInProgress || !isAdded()) return;
        Context appContext = requireContext().getApplicationContext();
        if (!NetworkUtils.isNetworkAvailable(appContext)) return;

        SecurePreferenceManager throttlePrefs = SecurePreferenceManager.getInstance(appContext);
        long lastSync = throttlePrefs.getLastAnalyticsSyncTime();
        long now = System.currentTimeMillis();
        if (now >= lastSync && now - lastSync < 15 * 60 * 1000L) {
            return;
        }

        syncInProgress = true;
        new Thread(() -> {
            try {
                boolean complete = true;
                SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(appContext);
                DatabaseHelper db = DatabaseHelper.getInstance(appContext);
                db.recoverPublishedChannelIds();
                for (DatabaseHelper.ChannelPost post : db.getPublishedChannels()) {
                    String token = post.platform == SocialPlatform.FACEBOOK
                            ? prefs.getFacebookToken() : prefs.getThreadsToken();
                    RealSocialPublisher.PostMetricsResult metrics = RealSocialPublisher.fetchRealPostMetricsSync(
                            post.externalId, post.platform, token);
                    if (metrics != null) db.saveChannelMetrics(post, metrics.likes, metrics.comments, metrics.shares);
                    else complete = false;
                }
                AnalyticsData data = repository.getAnalyticsData();
                int facebook = RealSocialPublisher.fetchRealFollowerCountSync(
                        SocialPlatform.FACEBOOK, prefs.getFacebookToken(), prefs.getFacebookPageId());
                int threads = RealSocialPublisher.fetchRealFollowerCountSync(
                        SocialPlatform.THREADS, prefs.getThreadsToken(), prefs.getThreadsUserId());
                if (prefs.getFacebookToken() != null && !prefs.getFacebookToken().isEmpty() && facebook < 0) complete = false;
                if (prefs.getThreadsToken() != null && !prefs.getThreadsToken().isEmpty() && threads < 0) complete = false;
                if (complete && (facebook >= 0 || threads >= 0)) prefs.setLastAnalyticsSyncTime(System.currentTimeMillis());
                if (facebook >= 0) db.upsertDailyAnalyticsSnapshot("FACEBOOK", data.getFacebookReach(),
                        data.getFacebookLikes(), data.getFacebookComments(), 0, facebook);
                if (threads >= 0) db.upsertDailyAnalyticsSnapshot("THREADS", data.getThreadsReach(),
                        data.getThreadsLikes(), data.getThreadsComments(), 0, threads);
            } catch (RuntimeException e) {
                Log.e("AnalyticsFragment", "Follower sync failed", e);
            } finally {
                mainHandler.post(() -> {
                    syncInProgress = false;
                    if (isAdded() && binding != null) loadAnalytics();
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

