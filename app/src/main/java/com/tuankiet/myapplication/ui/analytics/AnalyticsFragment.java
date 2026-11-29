package com.tuankiet.myapplication.ui.analytics;

import android.os.Bundle;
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
        loadAnalytics();
    }

    private void loadAnalytics() {
        boolean isOffline = !NetworkUtils.isNetworkAvailable(requireContext());
        if (isOffline && isAdded()) {
            Toast.makeText(getContext(), "📴 Chế độ Offline: Đang hiển thị dữ liệu lịch sử từ SQLite cục bộ", Toast.LENGTH_SHORT).show();
        }

        AnalyticsData data = repository.getAnalyticsData();

        // Persist at most one snapshot per day
        DatabaseHelper.getInstance(requireContext()).upsertDailyAnalyticsSnapshot(
                "ALL", data.getTotalReach(), data.getTotalLikes(), data.getTotalComments(), 0, 1540
        );

        // Asynchronously fetch real follower count & update snapshot
        new Thread(() -> {
            try {
                SecurePreferenceManager prefs = SecurePreferenceManager.getInstance(requireContext());
                int fbFollowers = RealSocialPublisher.fetchRealFollowerCountSync(
                        SocialPlatform.FACEBOOK, prefs.getFacebookToken(), prefs.getFacebookPageId()
                );
                int thFollowers = RealSocialPublisher.fetchRealFollowerCountSync(
                        SocialPlatform.THREADS, prefs.getThreadsToken(), prefs.getThreadsUserId()
                );
                int totalFollowers = fbFollowers + thFollowers;
                if (totalFollowers <= 0) {
                    totalFollowers = 1540;
                }
                DatabaseHelper.getInstance(requireContext()).upsertDailyAnalyticsSnapshot(
                        "ALL", data.getTotalReach(), data.getTotalLikes(), data.getTotalComments(), 0, totalFollowers
                );
            } catch (Exception ignored) {}
        }).start();

        // 0. Overview KPI Cards
        binding.tvTotalReach.setText(String.format("%,d", data.getTotalReach()));
        binding.tvTotalLikes.setText(String.format("%,d", data.getTotalLikes()));
        binding.tvTotalComments.setText(String.format("%,d", data.getTotalComments()));
        binding.tvAvgRate.setText(String.format("%.2f%%", data.getAverageEngagementRate()));

        // 1. Chart Data from SQLite / repository
        List<AnalyticsData.DayMetric> history = DatabaseHelper.getInstance(requireContext()).getAnalyticsHistory();
        if (history != null && !history.isEmpty()) {
            binding.customChartView.setData(history);
        } else if (data.getWeeklyTimeline() != null) {
            binding.customChartView.setData(data.getWeeklyTimeline());
        }

        // 1.1 Follower Growth Chart Data (Item 27)
        List<AnalyticsData.DayMetric> followerHistory = DatabaseHelper.getInstance(requireContext()).getFollowerTrendHistory();
        if (followerHistory != null && !followerHistory.isEmpty()) {
            binding.followerChartView.setData(followerHistory);
            AnalyticsData.DayMetric latest = followerHistory.get(followerHistory.size() - 1);
            binding.tvFollowerCountHeader.setText(String.format("%,d người theo dõi", latest.getTotal()));
        }

        // 2. Comparison Table
        binding.tvFbReach.setText(String.format("%,d", data.getFacebookReach()));
        binding.tvFbLikes.setText(String.format("%,d", data.getFacebookLikes()));
        binding.tvFbComments.setText(String.format("%,d", data.getFacebookComments()));
        binding.tvFbRate.setText(String.format("%.2f%%", data.getFacebookEngagementRate()));

        binding.tvThreadsReach.setText(String.format("%,d", data.getThreadsReach()));
        binding.tvThreadsLikes.setText(String.format("%,d", data.getThreadsLikes()));
        binding.tvThreadsComments.setText(String.format("%,d", data.getThreadsComments()));
        binding.tvThreadsRate.setText(String.format("%.2f%%", data.getThreadsEngagementRate()));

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
        loadAnalytics();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}

